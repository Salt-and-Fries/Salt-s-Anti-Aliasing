package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.compat.LoadedMods;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.MsaaSampleLevel;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import org.betterLostItems.salts_anti_aliasing.mixin.client.GpuDeviceAccessor;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;
import org.lwjgl.vulkan.VkImageResolve;

/**
 * Owns native Vulkan multisample scene rendering and resolves the scene color into Minecraft's main
 * target after world rendering.
 */
public final class VulkanSceneMsaaController {
    private static final VulkanSceneMsaaController INSTANCE = new VulkanSceneMsaaController();
    private static final String TARGET_LABEL = "Salt's Vulkan MSAA Scene";

    private boolean disabledAfterFailure;
    private boolean active;
    private TextureTarget msaaTarget;
    private RenderTarget mainTarget;
    private GpuTextureView transparencyDepthView;
    private int msaaTargetSamples = 1;
    private int resolvedSamples = 1;
    private VulkanDevice allocationDevice;
    private int allocationRequestedSamples;
    private int lastReportedRequestedSamples;
    private int lastReportedActualSamples;
    private int failedWidth = -1;
    private int failedHeight = -1;
    private int failedRequestedSamples = -1;
    private boolean failedUseDepth;

    private VulkanSceneMsaaController() {
    }

    public long allocatedTargetBytes() {
        long irisBytes = LoadedMods.irisAaSupported() ? IrisMsaaPasses.allocatedBytes() : 0L;
        return VulkanOwnedTargetMemory.bytes(msaaTarget) + irisBytes;
    }

    public static VulkanSceneMsaaController instance() {
        return INSTANCE;
    }

    public int resolvedSamples() { return resolvedSamples; }

    public static int spatialSampleMask() {
        if (LoadedMods.irisShaderPackActive() && !LoadedMods.irisAaSupported()) return 0;
        return VulkanMsaaCapabilities.sceneSampleMask(vulkanDevice(), GpuFormat.RGBA8_UNORM, true, 8);
    }
    void irisResolved(int samples) { resolvedSamples = samples; RenderingHealth.samples(samples); }

    public void retry() {
        clearFailureState();
        if (LoadedMods.irisAaSupported()) {
            IrisMsaaPasses.requestRetry();
            org.betterLostItems.salts_anti_aliasing.client.compat.iris.IrisAaCompatibility.requestRetry();
        }
    }

    public void beginSceneRendering(GameRenderer gameRenderer, AntiAliasingConfig config) {
        RenderSystem.assertOnRenderThread();
        clearFrameState();

        resolvedSamples = 1;
        if (!config.usesSceneMsaa() || (config.mode.usesSpatialUpscaleQualityControl()
                && VulkanSceneScaleController.instance().overrideMainTarget() == null
                && VulkanSceneSgsrController.instance().overrideMainTarget() == null)) {
            leaveMsaaMode();
            return;
        }
        if (LoadedMods.irisShaderPackActive()) {
            if (!LoadedMods.irisAaSupported()) {
                RenderingHealth.failure(AntiAliasingMode.MSAA, "this Iris version has no MSAA integration");
            }
            leaveMsaaMode();
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }

        // Dynamic rendering became optional in 26.4. Classic transparency can still draw
        // directly into an MSAA render pass, but OIT needs a separate depth resolve.
        if (minecraft.options.improvedTransparency().get()
                && vulkanDevice().vkDevice().getCapabilities().vkCmdBeginRenderingKHR == 0L) {
            leaveMsaaMode();
            RenderingHealth.failure(AntiAliasingMode.MSAA,
                    "MSAA with improved transparency requires Vulkan dynamic rendering");
            return;
        }

        RenderTarget mainTarget = gameRenderer.mainRenderTarget();
        if (!mainTarget.hasDepth() || mainTarget.width <= 0 || mainTarget.height <= 0) {
            return;
        }

        int requestedSamples = MsaaSampleLevel.clamp(config.sceneSamples()).samples();
        if (disabledAfterFailure) {
            if (matchesFailedConfiguration(
                    mainTarget.width,
                    mainTarget.height,
                    mainTarget.hasDepth(),
                    requestedSamples
            )) {
                return;
            }
            clearFailureState();
        }

        try {
            ensureMsaaTargetWithFallback(
                    mainTarget.width,
                    mainTarget.height,
                    mainTarget.hasDepth(),
                    config.sceneSamples()
            );
            this.mainTarget = mainTarget;
            active = true;
            VulkanMsaaState.beginScene(config.sceneAlphaToCoverage());
        } catch (RuntimeException exception) {
            disableAfterFailure(
                    "Disabling Vulkan MSAA scene rendering for the current configuration after a setup failure",
                    exception,
                    mainTarget.width,
                    mainTarget.height,
                    mainTarget.hasDepth(),
                    requestedSamples
            );
        }
    }

    public void endSceneRendering(GameRenderer gameRenderer, AntiAliasingConfig config) {
        RenderSystem.assertOnRenderThread();
        if (!active) {
            clearFrameState();
            return;
        }

        RenderTarget mainTarget = this.mainTarget;
        TextureTarget msaaTarget = this.msaaTarget;

        try {
            active = false;
            if (mainTarget == null || mainTarget.getColorTexture() == null
                    || msaaTarget == null || msaaTarget.getColorTexture() == null)
                throw new IllegalStateException("Lost active world MSAA attachment");
            try (var gpuTiming = VulkanGpuProfiler.scope("MSAA.resolve")) { resolveColor(msaaTarget, mainTarget); }
            resolvedSamples = msaaTargetSamples;
            RenderingHealth.samples(resolvedSamples);
            if (config.mode == AntiAliasingMode.MSAA)
                RenderingHealth.success(config.mode, mainTarget.width, mainTarget.height);
        } catch (RuntimeException exception) {
            // A setup failure can leave vanilla rendering intact. Here the only fresh scene
            // is multisampled. Continuing would feed last frame's pixels to the next pass.
            RenderingHealth.failure(config.mode, exception.getMessage());
            throw exception;
        } finally {
            clearFrameState();
        }
    }

    public RenderTarget overrideMainTarget() {
        return active ? msaaTarget : null;
    }

    /** Called outside render passes after the opaque scene is complete. */
    public void prepareTransparencyDepth() {
        if (!active || mainTarget == null) {
            return;
        }
        // Read the original single-sample target without the scene redirection hook.
        active = false;
        try {
            transparencyDepthView = mainTarget.getDepthTextureView();
        } finally {
            active = true;
        }
        VulkanDepthResolver.resolve(vulkanDevice(), msaaTarget, transparencyDepthView);
    }

    public GpuTextureView transparencyDepthView(RenderTarget target) {
        return active && target == msaaTarget && transparencyDepthView != null
                ? transparencyDepthView : target.getDepthTextureView();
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

        if (resolvedTarget == msaaTarget || resolvedSource == msaaTarget) {
            return true;
        }

        resolvedTarget.copyDepthFrom(resolvedSource);
        return true;
    }

    private void ensureMsaaTargetWithFallback(
            int width,
            int height,
            boolean useDepth,
            MsaaSampleLevel requestedLevel
    ) {
        RuntimeException lastFailure = null;
        int requestedSamples = MsaaSampleLevel.clamp(requestedLevel).samples();
        VulkanDevice device = vulkanDevice();
        if (allocationDevice != null && allocationDevice != device) {
            destroyResources();
        }
        if (msaaTarget != null && allocationRequestedSamples == requestedSamples
                && msaaTarget.width == width && msaaTarget.height == height && msaaTarget.hasDepth() == useDepth) {
            return;
        }
        int mask = VulkanMsaaCapabilities.sceneSampleMask(device, GpuFormat.RGBA8_UNORM, useDepth, requestedSamples);
        int[] attempts = VulkanMsaaCompatibility.allocationSampleCounts(mask, requestedSamples);
        if (attempts.length == 0) {
            throw new IllegalStateException("Vulkan device does not support multisampled scene color/depth targets");
        }

        int supportedSamples = attempts[0];
        for (int samples : attempts) {
            try {
                ensureMsaaTarget(width, height, useDepth, samples);
                allocationDevice = device;
                allocationRequestedSamples = requestedSamples;
                reportSampleFallback(requestedSamples, samples, supportedSamples, lastFailure);
                return;
            } catch (RuntimeException exception) {
                if (!VulkanFailures.retryWithFewerSamples(exception)) throw exception;
                // Unsupported sample counts are filtered before allocation. Retrying other
                // backend errors (notably a lost device) cannot free any memory.
                lastFailure = exception;
                MetricsDiagnostics.warnOnce(
                        "vulkan.msaa.allocation-failure." + width + "x" + height + "." + useDepth + "." + samples,
                        "vulkan.msaa",
                        "target_allocation_attempt_failed",
                        exception,
                        "width", width,
                        "height", height,
                        "useDepth", useDepth,
                        "requestedSamples", requestedSamples,
                        "capabilitySelectedSamples", supportedSamples,
                        "attemptedSamples", samples
                );
                destroyResources();
            }
        }

        throw new IllegalStateException("Unable to create a Vulkan MSAA scene target", lastFailure);
    }

    private void reportSampleFallback(
            int requestedSamples,
            int actualSamples,
            int supportedSamples,
            RuntimeException allocationFailure
    ) {
        if (actualSamples == requestedSamples) {
            lastReportedRequestedSamples = 0;
            lastReportedActualSamples = 0;
            return;
        }

        if (lastReportedRequestedSamples == requestedSamples && lastReportedActualSamples == actualSamples) {
            return;
        }

        lastReportedRequestedSamples = requestedSamples;
        lastReportedActualSamples = actualSamples;
        SaltsAntiAliasing.LOGGER.warn(
                "Vulkan MSAA requested {}x but using {}x after capability/allocation fallback",
                requestedSamples,
                actualSamples
        );
        MetricsDiagnostics.warn(
                "vulkan.msaa",
                "sample_count_fallback",
                "requestedSamples", requestedSamples,
                "capabilitySelectedSamples", supportedSamples,
                "actualSamples", actualSamples,
                "fallbackReason", requestedSamples > supportedSamples ? "device_capability" : "allocation_failure",
                "allocationFailureType", allocationFailure == null ? null : allocationFailure.getClass().getName(),
                "allocationFailureMessage", allocationFailure == null ? null : allocationFailure.getMessage()
        );
    }

    private void ensureMsaaTarget(int width, int height, boolean useDepth, int samples) {
        if (msaaTarget == null || msaaTarget.hasDepth() != useDepth || msaaTargetSamples != samples) {
            destroyResources();
            VulkanMsaaState.withTextureSampleCount(samples, () -> {
                msaaTarget = new OwnedTextureTarget(TARGET_LABEL, width, height, GpuFormat.RGBA8_UNORM, useDepth ? GpuFormat.D32_FLOAT : null);
                return null;
            });
            msaaTargetSamples = samples;
            MetricsDiagnostics.info(
                    "vulkan.msaa",
                    "target_created",
                    "label", TARGET_LABEL,
                    "width", width,
                    "height", height,
                    "useDepth", useDepth,
                    "colorFormat", GpuFormat.RGBA8_UNORM,
                    "samples", samples
            );
            return;
        }

        if (msaaTarget.width != width || msaaTarget.height != height) {
            int previousWidth = msaaTarget.width;
            int previousHeight = msaaTarget.height;
            VulkanMsaaState.withTextureSampleCount(samples, () -> {
                msaaTarget.resize(width, height);
                return null;
            });
            MetricsDiagnostics.info(
                    "vulkan.msaa",
                    "target_resized",
                    "label", TARGET_LABEL,
                    "previousWidth", previousWidth,
                    "previousHeight", previousHeight,
                    "width", width,
                    "height", height,
                    "useDepth", useDepth,
                    "samples", samples
            );
        }
    }

    private void resolveColor(TextureTarget sourceTarget, RenderTarget target) {
        resolveColor(sourceTarget, target, msaaTargetSamples);
    }

    static void resolveColor(TextureTarget sourceTarget, RenderTarget target, int expectedSamples) {
        GpuTexture sourceTexture = sourceTarget.getColorTexture();
        GpuTexture targetTexture = target.getColorTexture();
        if (!(sourceTexture instanceof VulkanGpuTexture sourceVulkanTexture)
                || !(targetTexture instanceof VulkanGpuTexture targetVulkanTexture)) {
            throw new IllegalStateException("Vulkan MSAA resolve requires Vulkan texture objects");
        }

        int sourceSamples = sampleCount(sourceTexture);
        int destinationSamples = sampleCount(targetTexture);
        VulkanMsaaCompatibility.validateColorResolve(
                sourceSamples,
                destinationSamples,
                sourceTexture.getWidth(0),
                sourceTexture.getHeight(0),
                targetTexture.getWidth(0),
                targetTexture.getHeight(0),
                sourceTexture.getFormat() == targetTexture.getFormat()
        );
        if (sourceSamples != expectedSamples) {
            throw new IllegalStateException(
                    "Vulkan MSAA resolve source has " + sourceSamples
                            + "x samples, but the target expects " + expectedSamples + "x"
            );
        }

        VulkanCommandEncoder encoder = vulkanDevice().createCommandEncoder();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkCommandBuffer commandBuffer = encoder.allocateAndBeginTransientCommandBuffer();
            resolveBarrier(commandBuffer, stack, sourceVulkanTexture, targetVulkanTexture);
            VkImageResolve.Buffer resolveRegion = VkImageResolve.calloc(1, stack);
            resolveRegion.srcSubresource()
                    .aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0)
                    .baseArrayLayer(0)
                    .layerCount(1);
            resolveRegion.dstSubresource()
                    .aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0)
                    .baseArrayLayer(0)
                    .layerCount(1);
            resolveRegion.srcOffset().set(0, 0, 0);
            resolveRegion.dstOffset().set(0, 0, 0);
            resolveRegion.extent().set(target.width, target.height, 1);

            VK12.vkCmdResolveImage(
                    commandBuffer,
                    sourceVulkanTexture.vkImage(),
                    VK12.VK_IMAGE_LAYOUT_GENERAL,
                    targetVulkanTexture.vkImage(),
                    VK12.VK_IMAGE_LAYOUT_GENERAL,
                    resolveRegion
            );
            resolvedBarrier(commandBuffer, stack, sourceVulkanTexture, targetVulkanTexture);
            int endResult = VulkanFailures.checkDevice(VK12.vkEndCommandBuffer(commandBuffer));
            if (endResult != VK12.VK_SUCCESS) throw new IllegalStateException("Cannot end MSAA color resolve command buffer: " + endResult);
            encoder.execute(commandBuffer);
        }
    }

    private static void resolveBarrier(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            VulkanGpuTexture sourceTexture,
            VulkanGpuTexture targetTexture
    ) {
        VkImageMemoryBarrier2.Buffer barriers = VkImageMemoryBarrier2.calloc(2, stack);
        configureImageBarrier(
                barriers.get(0),
                sourceTexture,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_RESOLVE_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_READ_BIT_KHR
        );
        configureImageBarrier(
                barriers.get(1),
                targetTexture,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_RESOLVE_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR
        );
        pipelineBarrier(commandBuffer, stack, barriers);
    }

    private static void resolvedBarrier(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            VulkanGpuTexture sourceTexture,
            VulkanGpuTexture targetTexture
    ) {
        VkImageMemoryBarrier2.Buffer barriers = VkImageMemoryBarrier2.calloc(2, stack);
        configureImageBarrier(
                barriers.get(0),
                sourceTexture,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_RESOLVE_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_READ_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
        );
        configureImageBarrier(
                barriers.get(1),
                targetTexture,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_RESOLVE_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_TRANSFER_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COLOR_ATTACHMENT_OUTPUT_BIT_KHR
                        | KHRSynchronization2.VK_PIPELINE_STAGE_2_FRAGMENT_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_COLOR_ATTACHMENT_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_COLOR_ATTACHMENT_WRITE_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_SHADER_SAMPLED_READ_BIT_KHR
        );
        pipelineBarrier(commandBuffer, stack, barriers);
    }

    private static void configureImageBarrier(
            VkImageMemoryBarrier2 barrier,
            VulkanGpuTexture texture,
            long sourceStage,
            long sourceAccess,
            long destinationStage,
            long destinationAccess
    ) {
        barrier.sType$Default()
                .srcStageMask(sourceStage)
                .srcAccessMask(sourceAccess)
                .dstStageMask(destinationStage)
                .dstAccessMask(destinationAccess)
                .oldLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                .newLayout(VK12.VK_IMAGE_LAYOUT_GENERAL)
                .srcQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED)
                .image(texture.vkImage());
        barrier.subresourceRange()
                .aspectMask(VK12.VK_IMAGE_ASPECT_COLOR_BIT)
                .baseMipLevel(0)
                .levelCount(1)
                .baseArrayLayer(0)
                .layerCount(1);
    }

    private static void pipelineBarrier(
            VkCommandBuffer commandBuffer,
            MemoryStack stack,
            VkImageMemoryBarrier2.Buffer barriers
    ) {
        VkDependencyInfo dependencyInfo = VkDependencyInfo.calloc(stack)
                .sType$Default()
                .pImageMemoryBarriers(barriers);
        KHRSynchronization2.vkCmdPipelineBarrier2KHR(commandBuffer, dependencyInfo);
    }

    static VulkanDevice vulkanDevice() {
        GpuDevice device = RenderSystem.getDevice();
        GpuDeviceBackend backend = ((GpuDeviceAccessor) device).saltsAntiAliasing$backend();
        if (backend instanceof VulkanDevice vulkanDevice) {
            return vulkanDevice;
        }

        throw new IllegalStateException("Minecraft is not running on the Vulkan backend");
    }

    private RenderTarget mappedTarget(RenderTarget target) {
        if (!active || target != mainTarget) {
            return null;
        }

        return msaaTarget;
    }

    private void disableAfterFailure(
            String message,
            RuntimeException exception,
            int width,
            int height,
            boolean useDepth,
            int requestedSamples
    ) {
        VulkanFailures.requireRecoverable(exception);
        RenderingHealth.failure(AntiAliasingMode.MSAA, exception.getMessage());
        disabledAfterFailure = true;
        failedWidth = width;
        failedHeight = height;
        failedUseDepth = useDepth;
        failedRequestedSamples = requestedSamples;
        destroyResources();
        clearFrameState();
        SaltsAntiAliasing.LOGGER.error(message, exception);
        MetricsDiagnostics.error(
                "vulkan.msaa",
                "controller_disabled_after_failure",
                exception,
                "message", message,
                "width", width,
                "height", height,
                "useDepth", useDepth,
                "requestedSamples", requestedSamples
        );
    }

    private boolean matchesFailedConfiguration(
            int width,
            int height,
            boolean useDepth,
            int requestedSamples
    ) {
        return failedWidth == width
                && failedHeight == height
                && failedUseDepth == useDepth
                && failedRequestedSamples == requestedSamples;
    }

    private static int sampleCount(GpuTexture texture) {
        return texture instanceof VulkanSampledTexture sampledTexture
                ? sampledTexture.saltsAntiAliasing$sampleCount()
                : 1;
    }

    private void leaveMsaaMode() {
        if (msaaTarget != null) {
            destroyResources();
        }
        clearFailureState();
    }

    private void clearFailureState() {
        disabledAfterFailure = false;
        failedWidth = -1;
        failedHeight = -1;
        failedUseDepth = false;
        failedRequestedSamples = -1;
        allocationRequestedSamples = 0;
    }

    void releaseAfterIdle() {
        clearFrameState();
        if (LoadedMods.irisAaSupported()) IrisMsaaPasses.release();
        destroyResources();
    }

    private void destroyResources() {
        if (msaaTarget != null) {
            MetricsDiagnostics.info(
                    "vulkan.msaa",
                    "target_destroyed",
                    "label", TARGET_LABEL,
                    "width", msaaTarget.width,
                    "height", msaaTarget.height,
                    "useDepth", msaaTarget.hasDepth(),
                    "samples", msaaTargetSamples
            );
            msaaTarget.destroyBuffers();
            msaaTarget = null;
        }
        msaaTargetSamples = 1;
        allocationDevice = null;
        allocationRequestedSamples = 0;
    }

    void clearFrameState() {
        active = false;
        mainTarget = null;
        transparencyDepthView = null;
        VulkanMsaaState.endScene();
    }
}
