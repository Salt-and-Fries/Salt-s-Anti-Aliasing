package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.backend.PipelineState;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import net.irisshaders.iris.targets.WorldRenderTargets;
import net.irisshaders.iris.vulkan.VulkanCommandBridge;
import net.irisshaders.iris.vulkan.VulkanGraphicsPipeline.WorldState;
import net.irisshaders.iris.vulkan.VulkanSynchronization;
import net.irisshaders.iris.vulkan.VulkanTextureOps;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.MsaaSampleLevel;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRDynamicRendering;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkMemoryBarrier2;
import org.lwjgl.vulkan.VkRenderingAttachmentInfo;
import org.lwjgl.vulkan.VkRenderingInfo;

import static org.lwjgl.vulkan.VK12.*;

/** Iris keeps its single-sample G-buffers. World draws use companions which resolve into them. */
public final class IrisMsaaPasses {
    private static final Settings OFF = new Settings(1, false);
    private static volatile Settings compiled = OFF;
    private static Settings appliedRequest = OFF;
    private static Settings reloadAttempt;
    private static Fallback fallback;
    private static final Map<ImageKey, Image> IMAGES = new HashMap<>();
    private static final Set<ImageKey> POPULATED = new HashSet<>();
    private static IrisMsaaSeedCopies seedCopies;
    private static boolean openingWorldPass;
    private static boolean insidePass;
    // Keep the compiled MSAA pipeline generation intact until Iris can safely reload.
    // In the interim its own Minecraft-owned variant supports a 1x dynamic render pass.
    private static boolean lateFallback;
    private static int passWidth;
    private static int passHeight;

    private IrisMsaaPasses() {}

    private static Settings requested() {
        var runtime = SaltsAntiAliasingClient.runtimeOrNull();
        if (runtime == null || !runtime.canUseAntiAliasing()) return OFF;
        var config = runtime.configSnapshot();
        if (!config.usesSceneMsaa()) return OFF;
        return new Settings(MsaaSampleLevel.clamp(config.sceneSamples()).samples(), config.sceneAlphaToCoverage());
    }

    public static boolean shouldReloadPipeline() {
        Settings desired = requested();
        if ((!lateFallback && desired.equals(appliedRequest)) || desired.equals(reloadAttempt)) return false;
        reloadAttempt = desired;
        return true;
    }

    static void requestRetry() {
        if (fallback == null || lateFallback) return;
        fallback = null;
        appliedRequest = OFF;
        reloadAttempt = null;
    }

    public static boolean usesPackAaFallback() {
        return fallback != null && fallback.settings().equals(requested())
                && Objects.equals(fallback.pack(), requestedPack());
    }

    private static String requestedPack() {
        return Iris.getIrisConfig().getShaderPackName().orElse(null);
    }

    public static IrisRenderingPipeline createPipeline(ProgramSet programs,
            Function<ProgramSet, IrisRenderingPipeline> create) {
        Settings request = requested();
        appliedRequest = request;
        lateFallback = false;
        reloadAttempt = null;
        if (usesPackAaFallback()) {
            compiled = OFF;
            RenderingHealth.failure(AntiAliasingMode.MSAA, fallback.reason());
            return create.apply(programs);
        }
        fallback = null;
        compiled = supportedSettings(programs, request);
        if (request.samples() > 1 && compiled.samples() <= 1) {
            setFallback(request, "the shader pack's Vulkan attachments cannot use this sample count");
        }
        try {
            IrisRenderingPipeline pipeline = create.apply(programs);
            if (compiled.samples() > 1) fallback = null;
            return pipeline;
        } catch (RuntimeException failure) {
            VulkanFailures.requireRecoverable(failure);
            if (compiled.samples() <= 1) throw failure;
            SaltsAntiAliasing.LOGGER.warn("Could not compile multisampled Iris pipelines; retaining the shader pack without MSAA", failure);
            setFallback(request, "Iris could not compile a multisampled pipeline");
            return create.apply(programs);
        }
    }

    private static void setFallback(Settings settings, String reason) {
        fallback = new Fallback(requestedPack(), settings, reason);
        compiled = OFF;
        RenderingHealth.failure(AntiAliasingMode.MSAA, reason);
    }

    private static Settings supportedSettings(ProgramSet programs, Settings request) {
        if (request.samples() <= 1) return OFF;
        VulkanDevice device = VulkanCommandBridge.getDevice();
        var formats = new HashSet<GpuFormat>();
        formats.add(GpuFormat.D32_FLOAT);
        for (var target : programs.getPackDirectives().getRenderTargetDirectives().getRenderTargetSettings().values()) {
            formats.add(Iris.getRenderBackend().getRenderTargetFormat(target.getInternalFormat().toGpuFormat()));
        }
        int samples = commonSamples(request.samples(),
                formats.stream().mapToInt(format -> VulkanMsaaCapabilities.companionMask(device, format)).toArray());
        if (device.vkDevice().getCapabilities().vkCmdPushDescriptorSetKHR == 0L) samples = 1;
        if (samples <= 1) {
            SaltsAntiAliasing.LOGGER.warn("The Iris shader pack's Vulkan attachment formats or device do not support MSAA");
            return OFF;
        }
        SaltsAntiAliasing.LOGGER.info("Using {}x MSAA for Iris world rendering (requested {}x)", samples, request.samples());
        return new Settings(samples, request.alphaToCoverage());
    }

    static int commonSamples(int requested, int... masks) {
        int supported = ~0;
        for (int mask : masks) supported &= mask;
        return VulkanMsaaCompatibility.bestSupportedSampleCount(supported, requested);
    }

    public static boolean useSingleSamplePass() { return insidePass && lateFallback; }

    public static int samples(WorldState world) {
        return world != null && !world.shadow() ? compiled.samples() : 1;
    }

    public static boolean alphaToCoverage(RenderPipeline pipeline, int samples) {
        return VulkanMsaaPipelineVariants.usesAlphaToCoverage(pipeline, samples, compiled.alphaToCoverage());
    }

    public static boolean usesMultisamplePipelines() {
        return compiled.samples() > 1;
    }

    public static void startFrame() {
        POPULATED.clear();
        IMAGES.entrySet().removeIf(entry -> {
            if (!entry.getKey().texture().isClosed()) return false;
            entry.getValue().close();
            return true;
        });
    }

    public static void invalidateCopies() {
        POPULATED.clear();
    }

    public static void release() {
        insidePass = false;
        IMAGES.values().forEach(Image::close);
        IMAGES.clear();
        POPULATED.clear();
        if (seedCopies != null) {
            seedCopies.close();
            seedCopies = null;
        }
    }

    public static long allocatedBytes() {
        long bytes = 0L;
        for (Image image : IMAGES.values()) {
            GpuTexture texture = image.texture();
            bytes += (long) texture.getWidth(0) * texture.getHeight(0) * texture.getFormat().blockSize()
                    * VulkanMsaaState.sampleCount(image.view());
        }
        return bytes;
    }

    public static boolean insidePass() { return insidePass; }

    public static void passEnded() { insidePass = false; }

    public static void synchronizeResolve(VkCommandBuffer command) {
        try (var stack = MemoryStack.stackPush()) {
            var barrier = VkMemoryBarrier2.calloc(1, stack).sType$Default()
                    .srcStageMask(KHRSynchronization2.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT_KHR
                            | KHRSynchronization2.VK_PIPELINE_STAGE_2_EARLY_FRAGMENT_TESTS_BIT_KHR
                            | KHRSynchronization2.VK_PIPELINE_STAGE_2_LATE_FRAGMENT_TESTS_BIT_KHR)
                    .srcAccessMask(KHRSynchronization2.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT_KHR
                            | KHRSynchronization2.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT_KHR)
                    .dstStageMask(KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR)
                    .dstAccessMask(KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                            | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR);
            KHRSynchronization2.vkCmdPipelineBarrier2KHR(command,
                    VkDependencyInfo.calloc(stack).sType$Default().pMemoryBarriers(barrier));
        }
        if (lateFallback) {
            RenderingHealth.failure(AntiAliasingMode.MSAA, fallback.reason());
            return;
        }
        VulkanSceneMsaaController.instance().irisResolved(compiled.samples());
        RenderingHealth.success(AntiAliasingMode.MSAA, passWidth, passHeight);
    }

    public static <T> T openWorldPass(Supplier<T> open) {
        boolean previous = openingWorldPass;
        openingWorldPass = true;
        try {
            return open.get();
        } finally {
            openingWorldPass = previous;
        }
    }

    public static boolean begin(VkCommandBuffer command, MemoryStack stack, RenderPassDescriptor descriptor) {
        if (!openingWorldPass || !usesMultisamplePipelines()
                || !(Iris.getPipelineManager().getPipelineNullable() instanceof IrisRenderingPipeline iris)
                || iris.getWorldTargetPhase() == WorldRenderTargets.Phase.SHADOW) return false;

        int samples = compiled.samples();
        if (!lateFallback) {
            try {
                // No command has been recorded yet. Allocate and compile all seed copies
                // before any pass is opened or companion is marked populated.
                for (var color : descriptor.colorAttachments()) {
                    if (color != null && color.textureView() != null)
                        prepare(command, color.textureView(), samples, false, color.clearValue().isPresent());
                }
                var depth = descriptor.depthAttachment();
                if (depth != null && depth.textureView() != null)
                    prepare(command, depth.textureView(), samples, true, depth.clearValue().isPresent());
            } catch (RuntimeException failure) {
                VulkanFailures.requireRecoverable(failure);
                fallback = new Fallback(requestedPack(), appliedRequest, "Iris MSAA attachment setup failed");
                lateFallback = true;
                reloadAttempt = null;
                RenderingHealth.failure(AntiAliasingMode.MSAA, fallback.reason());
                SaltsAntiAliasing.LOGGER.warn("Using Iris single-sample world passes until the next shader reload", failure);
            }
        }
        var colors = VkRenderingAttachmentInfo.calloc(descriptor.colorAttachments().size(), stack);
        for (int i = 0; i < colors.capacity(); i++) {
            var attachment = descriptor.colorAttachments().get(i);
            var info = colors.get(i).sType$Default();
            if (attachment == null || attachment.textureView() == null) continue;
            var original = attachment.textureView();
            boolean clear = attachment.clearValue().isPresent();
            if (lateFallback) attachSingle(info, original, clear);
            else {
                var image = companion(command, original, samples, false, clear);
                int resolve = PipelineState.isInteger(original.texture().getFormat())
                        ? VK_RESOLVE_MODE_SAMPLE_ZERO_BIT : VK_RESOLVE_MODE_AVERAGE_BIT;
                attach(info, original, image.view(), resolve, clear);
            }
            attachment.clearValue().ifPresent(value -> VulkanTextureOps.clearValue(
                    info.clearValue().color(), original.texture().getFormat(), value));
        }

        var depth = descriptor.depthAttachment();
        VkRenderingAttachmentInfo depthInfo = null;
        if (depth != null && depth.textureView() != null) {
            var original = depth.textureView();
            boolean clear = depth.clearValue().isPresent();
            depthInfo = VkRenderingAttachmentInfo.calloc(stack).sType$Default();
            if (lateFallback) attachSingle(depthInfo, original, clear);
            else {
                var image = companion(command, original, samples, true, clear);
                attach(depthInfo, original, image.view(), VulkanDepthResolver.depthResolveMode(VulkanCommandBridge.getDevice(), stack), clear);
            }
            if (clear) depthInfo.clearValue().depthStencil().depth((float) depth.clearValue().getAsDouble());
        }

        Iris.getRenderBackend().sync(VulkanSynchronization.GRAPHICS, VulkanSynchronization.GRAPHICS_READS,
                VulkanSynchronization.GRAPHICS_WRITES);
        var rendering = VkRenderingInfo.calloc(stack).sType$Default().layerCount(1)
                .pColorAttachments(colors).pDepthAttachment(depthInfo);
        var area = descriptor.renderArea();
        rendering.renderArea().offset().set(area.x(), area.y());
        rendering.renderArea().extent().set(area.width(), area.height());
        KHRDynamicRendering.vkCmdBeginRenderingKHR(command, rendering);
        passWidth = area.width();
        passHeight = area.height();
        insidePass = true;
        if (MetricsDiagnostics.enabled()) {
            String label = descriptor.label().get();
            MetricsDiagnostics.infoOnce("iris.msaa." + label + "." + samples, "iris.msaa", "world_pass_resolve",
                    "label", label, "samples", samples, "colorAttachments", colors.capacity(), "depth", depthInfo != null);
        }
        return true;
    }

    private static void attachSingle(VkRenderingAttachmentInfo info, GpuTextureView original, boolean clear) {
        info.imageView(((VulkanGpuTextureView) original).vkImageView()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                .loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
    }

    private static void attach(VkRenderingAttachmentInfo info, GpuTextureView original, GpuTextureView multisampled,
            int resolve, boolean clear) {
        info.imageView(((VulkanGpuTextureView) multisampled).vkImageView()).imageLayout(VK_IMAGE_LAYOUT_GENERAL)
                .resolveImageView(((VulkanGpuTextureView) original).vkImageView()).resolveImageLayout(VK_IMAGE_LAYOUT_GENERAL)
                .resolveMode(resolve).loadOp(clear ? VK_ATTACHMENT_LOAD_OP_CLEAR : VK_ATTACHMENT_LOAD_OP_LOAD)
                .storeOp(VK_ATTACHMENT_STORE_OP_STORE);
    }

    private static void prepare(VkCommandBuffer command, GpuTextureView original, int samples, boolean depth, boolean clear) {
        var key = new ImageKey(original.texture(), original.baseMipLevel());
        var image = IMAGES.get(key);
        if (image == null) {
            var format = original.texture().getFormat();
            if ((VulkanMsaaCapabilities.companionMask(VulkanCommandBridge.getDevice(), format) & samples) == 0)
                throw new IllegalStateException("Unsupported " + samples + "x Iris attachment " + format);
            image = createImage(original, samples);
            IMAGES.put(key, image);
        }
        if (!clear && !POPULATED.contains(key)) {
            if (seedCopies == null) seedCopies = new IrisMsaaSeedCopies(command.getDevice());
            seedCopies.prepare(image.texture().getFormat(), samples, depth);
        }
    }

    private static Image companion(VkCommandBuffer command, GpuTextureView original, int samples, boolean depth, boolean clear) {
        var key = new ImageKey(original.texture(), original.baseMipLevel());
        var image = IMAGES.get(key);
        if (POPULATED.add(key) && !clear) seedCopies.copy(command, original, image.view(), samples, depth);
        return image;
    }

    private static Image createImage(GpuTextureView original, int samples) {
        var device = RenderSystem.getDevice();
        var format = original.texture().getFormat();
        var texture = VulkanMsaaState.withTextureSampleCount(samples, () -> device.createTexture(
                "Salt's Iris MSAA " + original.texture().getLabel(), GpuTexture.USAGE_RENDER_ATTACHMENT, format,
                original.getWidth(0), original.getHeight(0), 1, 1));
        try {
            return new Image(texture, device.createTextureView(texture));
        } catch (RuntimeException | Error failure) {
            texture.close();
            throw failure;
        }
    }

    private record ImageKey(GpuTexture texture, int mip) {}

    private record Image(GpuTexture texture, GpuTextureView view) {
        void close() {
            view.close();
            texture.close();
        }
    }

    private record Settings(int samples, boolean alphaToCoverage) {}

    private record Fallback(String pack, Settings settings, String reason) {}
}
