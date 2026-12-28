package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.DlssColorInput;
import org.betterLostItems.salts_anti_aliasing.client.config.DlssModelPreset;
import org.betterLostItems.salts_anti_aliasing.client.config.DlssQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.DlssEvaluateParameters;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.DlssOptimalSettings;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.DlssRuntime;
import org.betterLostItems.salts_anti_aliasing.mixin.client.CommandEncoderAccessor;
import org.joml.Vector4f;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.system.MemoryStack;


/**
 * Owns the DLSS Super Resolution scene target, motion-vector target, and native Streamline
 * evaluate call.
 */
public final class VulkanSceneDlssController {
    private static final VulkanSceneDlssController INSTANCE = new VulkanSceneDlssController();
    private static final String SCENE_TARGET_LABEL = "Salt's DLSS Scene";
    private static final String MOTION_VECTOR_TARGET_LABEL = "Salt's DLSS Motion Vectors";
    private static final Vector4f ZERO = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);

    private record Configuration(DlssQualityPreset quality, DlssModelPreset model, DlssColorInput color,
            GpuFormat format, int width, int height) {}

    private Configuration lastConfiguration;
    public void retry() { disabledAfterFailure=false; resetHistoryPending=true; }
    public RenderTarget motionTarget() { return motionVectorTarget; }
    private final NativeFeatureRetirement retirement=new NativeFeatureRetirement();
    private volatile boolean disabledAfterFailure;
    boolean captureDisabled() { return disabledAfterFailure; }
    private boolean destroyResourcesAfterFrame;
    private boolean active;
    private TextureTarget sceneTarget;
    private TextureTarget motionVectorTarget;
    private VulkanStorageColorTarget outputTarget;
    private boolean resetHistoryPending = true;
    private boolean linearColor;
    public boolean linearColor() { return sceneTarget != null && linearColor; }
    private RenderTarget mainTarget;
    private DlssOptimalSettings optimalSettings = DlssOptimalSettings.fallback(1, 1);

    private VulkanSceneDlssController() {
    }

    public long allocatedTargetBytes() { return VulkanOwnedTargetMemory.bytes(sceneTarget,motionVectorTarget,outputTarget); }

    public static VulkanSceneDlssController instance() {
        return INSTANCE;
    }

    /** DLSS coverage is independent of the native TAA tuning and changes with render scale. */
    public int activeJitterPhaseCount() {
        return active && mainTarget != null
                ? optimalSettings.jitterPhaseCount(mainTarget.width, mainTarget.height)
                : 0;
    }

    public void beginSceneRendering(GameRenderer gameRenderer, AntiAliasingConfig config) {
        RenderSystem.assertOnRenderThread();
        destroyResourcesIfPending();
        clearFrameState();

        if (config.mode != AntiAliasingMode.DLSS_SUPER_RESOLUTION) {
            lastConfiguration = null;
            destroyResources();
            retirement.inactive(() -> DlssRuntime.instance().releaseRenderResources());
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }

        RenderTarget mainTarget = gameRenderer.mainRenderTarget();
        if (!mainTarget.hasDepth() || mainTarget.getColorTexture() == null || mainTarget.width <= 0 || mainTarget.height <= 0) {
            return;
        }
        GpuFormat format = mainTarget.getColorTexture().getFormat();
        if (lastConfiguration == null || lastConfiguration.quality() != config.dlssQualityPreset
                || lastConfiguration.model() != config.tuning.dlssModel || lastConfiguration.color() != config.tuning.dlssColorInput
                || lastConfiguration.format() != format || lastConfiguration.width() != mainTarget.width
                || lastConfiguration.height() != mainTarget.height) {
            retry();
            lastConfiguration = new Configuration(config.dlssQualityPreset, config.tuning.dlssModel,
                    config.tuning.dlssColorInput, format, mainTarget.width, mainTarget.height);
        }
        if (disabledAfterFailure || !DlssRuntime.instance().isReady()) {
            retirement.inactive(() -> DlssRuntime.instance().releaseRenderResources());
            return;
        }
        retirement.active();

        try {
            boolean requestedLinear = config.tuning.dlssColorInput.linear(
                    format.name().contains("FLOAT"));
            if (sceneTarget != null && requestedLinear != linearColor) {
                // Streamline does not recreate a feature for an HDR-flag-only change.
                // Retire all submitted work before releasing that feature and its textures.
                CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
                try (var fence = encoder.createFence()) {
                    encoder.submit();
                    if (!fence.awaitCompletion(2_000_000_000L))
                        throw new IllegalStateException("Timed out retiring the previous DLSS color encoding");
                }
                DlssRuntime.instance().releaseRenderResources();
                destroyResources();
            }
            linearColor = requestedLinear;
            optimalSettings = DlssRuntime.instance().queryOptimalSettings(
                    config.dlssQualityPreset,
                    config.tuning.dlssModel,
                    linearColor,
                    mainTarget.width,
                    mainTarget.height
            );
            ensureTargets(optimalSettings.renderWidth(), optimalSettings.renderHeight(), mainTarget.width, mainTarget.height);
            this.mainTarget = mainTarget;
            active = true;
        } catch (RuntimeException exception) {
            VulkanFailures.requireRecoverable(exception);
            disableAfterFailure("Disabling DLSS after a setup failure", exception);
        }
    }

    public void endSceneRendering(GameRenderer gameRenderer, AntiAliasingConfig config) {
        RenderSystem.assertOnRenderThread();
        if (!active) {
            clearFrameState();
            return;
        }

        try {
            active = false;
            if (!VulkanSceneTemporalController.instance().hasValidFrameMatrices()) {
                org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth.failure(config.mode, "Missing camera transform");
                resolveSceneColor(sceneTarget, mainTarget);
                resetHistoryPending = true;
                return;
            }
            try(var gpuTiming=VulkanGpuProfiler.scope("DLSS.motion")) { generateMotionVectors(); }
            int result; try(var gpuTiming=VulkanGpuProfiler.scope("DLSS.native")) { result=evaluateDlss(); }
            if (result != 0) {
                SaltsAntiAliasing.LOGGER.warn("DLSS evaluate failed with result {}; falling back to linear scene resolve", result);
                MetricsDiagnostics.warn(
                        "dlss.controller",
                        "linear_resolve_fallback",
                        "result", result,
                        "optimalSettings", optimalSettings,
                        "sceneSize", sceneTarget == null ? "unavailable" : sceneTarget.width + "x" + sceneTarget.height,
                        "outputSize", mainTarget == null ? "unavailable" : mainTarget.width + "x" + mainTarget.height
                );
                resolveSceneColor(sceneTarget, mainTarget);
                org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth.failure(config.mode,"DLSS result "+result);
                disabledAfterFailure = true;
                destroyResourcesAfterFrame = true;
            } else {
                VulkanColorBlitter.blitColor(outputTarget, mainTarget);
                org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth.success(config.mode,sceneTarget.width,sceneTarget.height);
                MetricsDiagnostics.infoOnce("dlss.evaluate.success." + sceneTarget.width + "x" + sceneTarget.height
                                + "." + mainTarget.width + "x" + mainTarget.height,
                        "dlss.controller", "evaluation_succeeded", "renderWidth", sceneTarget.width,
                        "renderHeight", sceneTarget.height, "outputWidth", mainTarget.width, "outputHeight", mainTarget.height);
            }
            resetHistoryPending = false;
        } catch (RuntimeException exception) {
            VulkanFailures.restore(exception, () -> resolveSceneColor(sceneTarget, mainTarget));
            disableAfterFailure("Disabling DLSS after an evaluate failure", exception);
        } finally {
            clearFrameState();
        }
    }

    public RenderTarget overrideMainTarget() {
        return active ? sceneTarget : null;
    }

    public GpuTexture overrideColorTexture(RenderTarget target) {
        RenderTarget redirectedTarget = mappedTarget(target);
        return redirectedTarget == null ? null : redirectedTarget.getColorTexture();
    }

    public GpuTextureView overrideColorTextureView(RenderTarget target) {
        RenderTarget redirectedTarget = mappedTarget(target);
        return redirectedTarget == null ? null : redirectedTarget.getColorTextureView();
    }

    public GpuTexture overrideDepthTexture(RenderTarget target) {
        RenderTarget redirectedTarget = mappedTarget(target);
        return redirectedTarget == null ? null : redirectedTarget.getDepthTexture();
    }

    public GpuTextureView overrideDepthTextureView(RenderTarget target) {
        RenderTarget redirectedTarget = mappedTarget(target);
        return redirectedTarget == null ? null : redirectedTarget.getDepthTextureView();
    }

    public boolean redirectCopyDepth(RenderTarget target, RenderTarget sourceTarget) {
        RenderTarget redirectedTarget = mappedTarget(target);
        RenderTarget redirectedSource = mappedTarget(sourceTarget);
        if (redirectedTarget == null && redirectedSource == null) {
            return false;
        }

        RenderTarget resolvedTarget = redirectedTarget != null ? redirectedTarget : target;
        RenderTarget resolvedSource = redirectedSource != null ? redirectedSource : sourceTarget;
        if (resolvedTarget == resolvedSource) {
            return true;
        }

        if (resolvedTarget.getDepthTexture() == null || resolvedSource.getDepthTexture() == null) {
            return true;
        }

        resolvedTarget.copyDepthFrom(resolvedSource);
        return true;
    }

    private int evaluateDlss() {
        if (sceneTarget == null || mainTarget == null || motionVectorTarget == null) {
            return -1;
        }
        long inputColorImage = image(sceneTarget.getColorTexture());
        long inputColorView = view(sceneTarget.getColorTextureView());
        long outputColorImage = image(outputTarget.getColorTexture());
        long outputColorView = view(outputTarget.getColorTextureView());
        long depthImage = image(sceneTarget.getDepthTexture());
        long depthView = view(sceneTarget.getDepthTextureView());
        long motionVectorImage = image(motionVectorTarget.getColorTexture());
        long motionVectorView = view(motionVectorTarget.getColorTextureView());
        if (inputColorImage == 0L
                || inputColorView == 0L
                || outputColorImage == 0L
                || outputColorView == 0L
                || depthImage == 0L
                || depthView == 0L
                || motionVectorImage == 0L
                || motionVectorView == 0L) {
            MetricsDiagnostics.warnOnce(
                    "dlss.controller.missing-handles",
                    "dlss.controller",
                    "evaluate_handles_incomplete",
                    "inputColorImage", hex(inputColorImage),
                    "inputColorView", hex(inputColorView),
                    "outputColorImage", hex(outputColorImage),
                    "outputColorView", hex(outputColorView),
                    "depthImage", hex(depthImage),
                    "depthView", hex(depthView),
                    "motionVectorImage", hex(motionVectorImage),
                    "motionVectorView", hex(motionVectorView)
            );
            return -2;
        }

        VulkanSceneTemporalController temporal = VulkanSceneTemporalController.instance();
        CommandEncoder commandEncoder = RenderSystem.getDevice().createCommandEncoder();
        CommandEncoderBackend backend = ((CommandEncoderAccessor) commandEncoder).saltsAntiAliasing$backend();
        if (!(backend instanceof VulkanCommandEncoder vulkanCommandEncoder)) {
            MetricsDiagnostics.warnOnce(
                    "dlss.controller.command-encoder",
                    "dlss.controller",
                    "non_vulkan_command_encoder",
                    "backendType", backend == null ? "null" : backend.getClass().getName()
            );
            return -3;
        }

        VkCommandBuffer commandBuffer = vulkanCommandEncoder.allocateAndBeginTransientCommandBuffer();
        DlssEvaluateParameters parameters = new DlssEvaluateParameters(
                commandBuffer.address(),
                inputColorImage,
                inputColorView,
                outputColorImage,
                outputColorView,
                depthImage,
                depthView,
                motionVectorImage,
                motionVectorView,
                sceneTarget.width,
                sceneTarget.height,
                mainTarget.width,
                mainTarget.height,
                temporal.currentJitterTexelX(),
                temporal.currentJitterTexelY(),
                temporal.resetHistoryThisFrame() || resetHistoryPending,
                temporal.frameIndex(),
                1.0f / Math.max(1, sceneTarget.width),
                1.0f / Math.max(1, sceneTarget.height),
                temporal.currentViewProjectionArray(),
                temporal.previousViewProjectionArray(),
                temporal.currentProjectionArray(),
                temporal.dlssCameraParameters(),
                resourceFormats(),
                resourceUsages()
        );

        int result;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            nativeResourceBarrier(commandBuffer, stack);
            result = DlssRuntime.instance().evaluate(parameters);
            nativeResourceBarrier(commandBuffer, stack);
        }
        int endResult = VulkanFailures.checkDevice(VK12.vkEndCommandBuffer(commandBuffer));
        if (endResult != VK12.VK_SUCCESS) {
            MetricsDiagnostics.warn(
                    "dlss.controller",
                    "command_buffer_end_failed",
                    "result", endResult,
                    "commandBuffer", hex(commandBuffer.address())
            );
            return endResult;
        }
        vulkanCommandEncoder.execute(commandBuffer);
        // RenderPearl submits reconstruction and its dependent color copy with the frame.
        return result;
    }

    private GpuTexture[] nativeResources() {
        return new GpuTexture[] {sceneTarget.getColorTexture(), outputTarget.getColorTexture(),
                sceneTarget.getDepthTexture(), motionVectorTarget.getColorTexture()};
    }

    private int[] resourceFormats() {
        return java.util.Arrays.stream(nativeResources()).mapToInt(texture -> VulkanConst.toVk(texture.getFormat())).toArray();
    }

    private int[] resourceUsages() {
        return java.util.Arrays.stream(nativeResources()).mapToInt(texture ->
                VulkanStorageTextureUsage.toVulkanUsage(texture.usage(), texture.getFormat())).toArray();
    }

    private void nativeResourceBarrier(VkCommandBuffer commandBuffer, MemoryStack stack) {
        GpuTexture[] textures = nativeResources();
        var barriers = VkImageMemoryBarrier2.calloc(textures.length, stack);
        for (int index = 0; index < textures.length; index++) {
            var barrier = barriers.get(index).sType$Default()
                    .srcStageMask(KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR)
                    .srcAccessMask(KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR)
                    .dstStageMask(KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR)
                    .dstAccessMask(KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR)
                    .oldLayout(VK12.VK_IMAGE_LAYOUT_GENERAL).newLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                    .srcQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED)
                    .image(image(textures[index]));
            barrier.subresourceRange().aspectMask(VulkanConst.formatAspectMask(textures[index].getFormat()))
                    .baseMipLevel(0).levelCount(1).baseArrayLayer(0).layerCount(1);
        }
        // DLSS also reuses private buffers (including transfer-cleared counters) across frames.
        var privateResources = org.lwjgl.vulkan.VkMemoryBarrier2.calloc(1, stack);
        privateResources.get(0).sType$Default()
                .srcStageMask(KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR)
                .srcAccessMask(KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR)
                .dstStageMask(KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR)
                .dstAccessMask(KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR);
        KHRSynchronization2.vkCmdPipelineBarrier2KHR(commandBuffer,
                VkDependencyInfo.calloc(stack).sType$Default().pImageMemoryBarriers(barriers).pMemoryBarriers(privateResources));
    }

    private void clearMotionVectors() {
        if (motionVectorTarget == null || motionVectorTarget.getColorTexture() == null) {
            return;
        }

        RenderSystem.getDevice().createCommandEncoder().clearColorTexture(motionVectorTarget.getColorTexture(), ZERO);
    }

    private void generateMotionVectors() {
        if (sceneTarget == null || motionVectorTarget == null) {
            return;
        }

        if (!VulkanMotionVectorRenderer.dlss().render(
                sceneTarget,
                motionVectorTarget,
                VulkanSceneTemporalController.instance()
        )) {
            clearMotionVectors();
        }
        VulkanParticleMotionRenderer.render(sceneTarget, motionVectorTarget, VulkanSceneTemporalController.instance());
    }

    private void ensureTargets(int width, int height, int outputWidth, int outputHeight) {
        GpuFormat colorFormat = linearColor ? GpuFormat.RGBA16_FLOAT : GpuFormat.RGBA8_UNORM;
        if (outputTarget == null) {
            outputTarget = new VulkanStorageColorTarget("Salt's DLSS Output", outputWidth, outputHeight, colorFormat);
        } else if (outputTarget.width != outputWidth || outputTarget.height != outputHeight) {
            outputTarget.resize(outputWidth, outputHeight);
        }
        if (sceneTarget == null) {
            sceneTarget = new OwnedTextureTarget(SCENE_TARGET_LABEL, width, height, colorFormat, GpuFormat.D32_FLOAT);
            recordTargetChange("created", SCENE_TARGET_LABEL, sceneTarget, colorFormat);
        } else if (sceneTarget.width != width || sceneTarget.height != height) {
            int previousWidth = sceneTarget.width;
            int previousHeight = sceneTarget.height;
            sceneTarget.resize(width, height);
            recordTargetResize(SCENE_TARGET_LABEL, sceneTarget, previousWidth, previousHeight, colorFormat);
        }

        if (motionVectorTarget == null) {
            motionVectorTarget = new OwnedTextureTarget(MOTION_VECTOR_TARGET_LABEL, width, height, GpuFormat.RG16_FLOAT, GpuFormat.D32_FLOAT);
            recordTargetChange("created", MOTION_VECTOR_TARGET_LABEL, motionVectorTarget, GpuFormat.RG16_FLOAT);
        } else if (motionVectorTarget.width != width || motionVectorTarget.height != height) {
            int previousWidth = motionVectorTarget.width;
            int previousHeight = motionVectorTarget.height;
            motionVectorTarget.resize(width, height);
            recordTargetResize(
                    MOTION_VECTOR_TARGET_LABEL,
                    motionVectorTarget,
                    previousWidth,
                    previousHeight,
                    GpuFormat.RG16_FLOAT
            );
        }
    }

    private void resolveSceneColor(TextureTarget sceneTarget, RenderTarget mainTarget) {
        if (sceneTarget == null || mainTarget == null) {
            return;
        }

        VulkanColorBlitter.blitColor(sceneTarget, mainTarget);
    }

    private RenderTarget mappedTarget(RenderTarget target) {
        if (!active || target != mainTarget) {
            return null;
        }

        return sceneTarget;
    }

    private void disableAfterFailure(String message, RuntimeException exception) {
        disabledAfterFailure = true;
        org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth.failure(AntiAliasingMode.DLSS_SUPER_RESOLUTION,exception.getMessage());
        destroyResourcesAfterFrame = mainTarget != null;
        if (!destroyResourcesAfterFrame) {
            destroyResources();
        }
        clearFrameState();
        SaltsAntiAliasing.LOGGER.error(message, exception);
        MetricsDiagnostics.error(
                "dlss.controller",
                "controller_disabled_after_failure",
                exception,
                "message", message,
                "optimalSettings", optimalSettings,
                "destroyResourcesAfterFrame", destroyResourcesAfterFrame
        );
    }

    private void destroyResourcesIfPending() {
        if (!destroyResourcesAfterFrame) {
            return;
        }

        destroyResourcesAfterFrame = false;
        destroyResources();
    }

    void releaseAfterIdle() {
        clearFrameState();
        retirement.reset();
        destroyResources();
    }

    private void destroyResources() {
        // Shared with XeSS: an inactive DLSS controller must not retire its buffers every frame.
        if (sceneTarget != null) VulkanParticleMotionRenderer.release();
        resetHistoryPending = true;
        if (outputTarget != null) {
            outputTarget.destroyBuffers();
            outputTarget = null;
        }
        if (sceneTarget != null) {
            if (sceneTarget.getColorTexture() != null)
                recordTargetChange("destroyed", SCENE_TARGET_LABEL, sceneTarget, sceneTarget.getColorTexture().getFormat());
            sceneTarget.destroyBuffers();
            sceneTarget = null;
        }
        if (motionVectorTarget != null) {
            recordTargetChange("destroyed", MOTION_VECTOR_TARGET_LABEL, motionVectorTarget, GpuFormat.RG16_FLOAT);
            motionVectorTarget.destroyBuffers();
            motionVectorTarget = null;
        }
    }

    void clearFrameState() {
        active = false;
        mainTarget = null;
    }

    private static long image(GpuTexture texture) {
        return texture instanceof VulkanGpuTexture vulkanTexture ? vulkanTexture.vkImage() : 0L;
    }

    private static long view(GpuTextureView textureView) {
        return textureView instanceof VulkanGpuTextureView vulkanTextureView ? vulkanTextureView.vkImageView() : 0L;
    }

    private static void recordTargetChange(String action, String label, RenderTarget target, GpuFormat format) {
        MetricsDiagnostics.info(
                "dlss.resources",
                "target_" + action,
                "label", label,
                "width", target.width,
                "height", target.height,
                "useDepth", target.hasDepth(),
                "format", format
        );
    }

    private static void recordTargetResize(
            String label,
            RenderTarget target,
            int previousWidth,
            int previousHeight,
            GpuFormat format
    ) {
        MetricsDiagnostics.info(
                "dlss.resources",
                "target_resized",
                "label", label,
                "previousWidth", previousWidth,
                "previousHeight", previousHeight,
                "width", target.width,
                "height", target.height,
                "useDepth", target.hasDepth(),
                "format", format
        );
    }

    private static String hex(long value) {
        return value == 0L ? "0x0" : "0x" + Long.toUnsignedString(value, 16);
    }

}
