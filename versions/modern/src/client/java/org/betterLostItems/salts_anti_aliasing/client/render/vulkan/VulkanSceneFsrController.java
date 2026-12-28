package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.phys.Vec3;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrEvaluateParameters;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrOptimalSettings;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntime;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.KHRSynchronization2;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkDependencyInfo;
import org.lwjgl.vulkan.VkImageMemoryBarrier2;

/**
 * Owns the AMD FSR2/FSR3 scene target, motion-vector target, reactive-mask inputs,
 * and native FidelityFX dispatch.
 */
public final class VulkanSceneFsrController extends FsrPlatform {
    private static final VulkanSceneFsrController INSTANCE = new VulkanSceneFsrController();
    private static final String SCENE_TARGET_LABEL = "Salt's FSR Scene";
    private static final String LINEAR_SCENE_TARGET_LABEL = "Salt's FSR Linear Scene";
    private static final String MOTION_VECTOR_TARGET_LABEL = "Salt's FSR Motion Vectors";
    private static final String OPAQUE_SCENE_TARGET_LABEL = "Salt's FSR Opaque Scene";
    private static final String LINEAR_OPAQUE_SCENE_TARGET_LABEL = "Salt's FSR Linear Opaque Scene";
    private static final String PREVIOUS_LINEAR_SCENE_TARGET_LABEL = "Salt's FSR Previous Linear Scene";
    private static final String PREVIOUS_LINEAR_OPAQUE_SCENE_TARGET_LABEL =
            "Salt's FSR Previous Linear Opaque Scene";
    private static final String REACTIVE_MASK_TARGET_LABEL = "Salt's FSR Reactive Mask";
    private static final String TRANSPARENCY_MASK_TARGET_LABEL = "Salt's FSR Transparency Mask";
    private static final String UPSCALED_COLOR_TARGET_LABEL = "Salt's FSR Upscaled Color";
    private static final String HUDLESS_COLOR_TARGET_LABEL = "Salt's FSR HUDless Color";
    private static final Vector4f ZERO = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);
    private static final float DEFAULT_CAMERA_NEAR = 0.05f;
    private static final float DEFAULT_CAMERA_FAR = 64.0f;
    private static final float DEFAULT_CAMERA_FOV_Y = (float) Math.toRadians(70.0);
    private static final float DEFAULT_FRAME_TIME_MS = 16.6667f;
    private static final long FRAME_TIME_DISCONTINUITY_NS = 250_000_000L;
    private static final float VIEW_SPACE_TO_METERS = 1.0f;

    public void retry() {
        lastRecoverySignature = null;
        disabledAfterFailure = false;
        invalidateHistory();
    }
    public RenderTarget motionTarget() { return motionVectorTarget; }
    public RenderTarget rejectionTarget() { return reactiveMaskTarget; }
    private final NativeFeatureRetirement retirement=new NativeFeatureRetirement();
    private boolean disabledAfterFailure;
    private boolean destroyResourcesAfterFrame;
    private boolean active;
    private boolean opaqueSceneCaptured;
    private TextureTarget sceneTarget;
    private TextureTarget linearSceneTarget;
    private TextureTarget motionVectorTarget;
    private TextureTarget opaqueSceneTarget;
    private TextureTarget linearOpaqueSceneTarget;
    private TextureTarget previousLinearSceneTarget;
    private TextureTarget previousLinearOpaqueSceneTarget;
    private RenderTarget reactiveMaskTarget;
    private TextureTarget transparencyMaskTarget;
    private RenderTarget upscaledColorTarget;
    private TextureTarget hudlessColorTarget;
    private TextureTarget presentationHudlessTarget;
    private TextureTarget presentationMotionDepthTarget;
    private boolean hudlessCapturedThisFrame;

    public RenderTarget hudlessWorldOverlayTarget() {
        return hudlessCapturedThisFrame && Minecraft.getInstance().gui.screen()==null ? hudlessColorTarget : null;
    }
    private RenderTarget mainTarget;
    private AntiAliasingMode activeMode = AntiAliasingMode.OFF;
    private AntiAliasingConfig activeConfig;
    private FsrOptimalSettings optimalSettings = FsrOptimalSettings.fallback(null, 1, 1);
    private long lastDispatchTimeNs;
    private long lastSuccessfulTemporalFrameIndex = -1L;
    private FsrFrameSignature lastFrameSignature;
    private boolean nativeSharpeningSucceededThisFrame;
    private boolean maskHistoryValid;
    private boolean frameGenerationHudlessCapturePending;
    private RenderTarget frameGenerationHudlessSource;
    private FsrControllerRecoverySignature lastRecoverySignature;
    private RuntimeException opaqueFailure;

    private VulkanSceneFsrController() {
    }

    public long allocatedTargetBytes() {
        return VulkanOwnedTargetMemory.bytes(sceneTarget, linearSceneTarget, motionVectorTarget, opaqueSceneTarget,
                linearOpaqueSceneTarget, previousLinearSceneTarget, previousLinearOpaqueSceneTarget, reactiveMaskTarget,
                transparencyMaskTarget, upscaledColorTarget, hudlessColorTarget, presentationHudlessTarget,
                presentationMotionDepthTarget);
    }

    public static VulkanSceneFsrController instance() {
        return INSTANCE;
    }

    /**
     * Returns the SDK-prescribed jitter sequence for the active FSR quality preset.
     */
    public int activeJitterPhaseCount() {
        if (!active || activeConfig == null || !isFsrMode(activeMode)) {
            return 0;
        }
        return optimalSettings.jitterPhaseCount();
    }

    public void beginSceneRendering(GameRenderer gameRenderer, AntiAliasingConfig config) {
        RenderSystem.assertOnRenderThread();
        hudlessCapturedThisFrame = false;
        if (!generatesFrames(config)) {
            retirePresentationTargets();
            destroyTarget(hudlessColorTarget);
            hudlessColorTarget = null;
        }
        nativeSharpeningSucceededThisFrame = false;
        destroyResourcesIfPending();
        frameGenerationHudlessCapturePending = false;
        frameGenerationHudlessSource = null;
        clearFrameState();

        if (!isFsrMode(config.mode)) {
            lastRecoverySignature = null;
            destroyResources();
            retirement.inactive(() -> FsrRuntime.instance().releaseRenderResources());
            return;
        }
        RenderTarget mainTarget = gameRenderer.mainRenderTarget();
        resetDisabledStateWhenRetryIsSafe(config, mainTarget.width, mainTarget.height);
        if (disabledAfterFailure || !FsrRuntime.instance().isUpscalingReady()) {
            retirement.inactive(() -> FsrRuntime.instance().releaseRenderResources());
            return;
        }
        retirement.active();

        if (config.mode.usesFsrFrameGeneration() && !FsrRuntime.instance().isFrameGenerationSwapchainActive()) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }

        if (!hasDepth(mainTarget) || mainTarget.width <= 0 || mainTarget.height <= 0) {
            return;
        }

        activeMode = config.mode;
        activeConfig = config;
        try {
            optimalSettings = FsrRuntime.instance().queryOptimalSettings(
                    config.fsrQualityPreset,
                    mainTarget.width,
                    mainTarget.height
            );
            ensureTargets(optimalSettings.renderWidth(), optimalSettings.renderHeight(), mainTarget.width, mainTarget.height,
                    generatesFrames(config));
            opaqueSceneCaptured = false;
            this.mainTarget = mainTarget;
            active = true;
            if (MetricsDiagnostics.enabled()) MetricsDiagnostics.infoOnce(
                    "fsr-scene-setup-" + config.mode + '-' + config.fsrQualityPreset + '-'
                            + mainTarget.width + 'x' + mainTarget.height + '-'
                            + optimalSettings.renderWidth() + 'x' + optimalSettings.renderHeight(),
                    "fsr_scene",
                    "scene_setup_complete",
                    MetricsDiagnostics.fields(
                            "mode", config.mode,
                            "qualityPreset", config.fsrQualityPreset,
                            "frameGenerationRequested", config.mode.usesFsrFrameGeneration(),
                            "outputWidth", mainTarget.width,
                            "outputHeight", mainTarget.height,
                            "renderWidth", optimalSettings.renderWidth(),
                            "renderHeight", optimalSettings.renderHeight(),
                            "jitterPhaseCount", optimalSettings.jitterPhaseCount(),
                            "sharpness", config.sharpenStrength
                    )
            );
        } catch (RuntimeException exception) {
            disableAfterFailure(
                    "Disabling AMD FSR after a setup failure",
                    exception,
                    config.mode.usesFsrFrameGeneration()
            );
        }
    }

    public void endSceneRendering(GameRenderer gameRenderer, AntiAliasingConfig config) {
        RenderSystem.assertOnRenderThread();
        nativeSharpeningSucceededThisFrame = false;
        if (!active) {
            clearFrameState();
            return;
        }

        AntiAliasingConfig frameConfig = activeConfig == null ? config : activeConfig;
        active = false; // The destination must already resolve to the real main target on all exits.
        try {
            boolean valid = VulkanSceneTemporalController.instance().hasValidFrameMatrices();
            FsrResolution.finish(valid,
                    () -> reconstruct(frameConfig),
                    () -> {
                        if (generatesFrames(frameConfig)) FsrRuntime.instance().discardPreparedFrame();
                        invalidateHistory();
                    },
                    () -> resolveSceneColor(sceneTarget, mainTarget),
                    failure -> disableAfterFailure("Disabling AMD FSR after a reconstruction failure", failure,
                            frameConfig.mode.usesFsrFrameGeneration()));
            if (!valid) RenderingHealth.failure(frameConfig.mode, "Missing FSR camera transform");
        } finally {
            clearFrameState();
        }
    }

    private void reconstruct(AntiAliasingConfig config) {
        if (!opaqueSceneCaptured && opaqueFailure == null) copyOpaqueColor();
        if (opaqueFailure != null) throw opaqueFailure;
        try(var gpuTiming=VulkanGpuProfiler.scope(config.mode+".decode")) { prepareLinearColorInputs(); }
        try(var gpuTiming=VulkanGpuProfiler.scope(config.mode+".motion")) { generateMotionVectors(); }
        if (generatesFrames(config)) {
            if ((presentationMotionDepthTarget != null && (presentationMotionDepthTarget.width != sceneTarget.width
                    || presentationMotionDepthTarget.height != sceneTarget.height))
                    || (presentationHudlessTarget != null && (presentationHudlessTarget.width != mainTarget.width
                    || presentationHudlessTarget.height != mainTarget.height))) {
                retirePresentationTargets();
            }
            presentationMotionDepthTarget = ensureTarget(presentationMotionDepthTarget,"Salt's FG Presentation Motion/Depth",
                    sceneTarget.width,sceneTarget.height,true,Format.RG16_FLOAT);
            presentationHudlessTarget = ensureTarget(presentationHudlessTarget,"Salt's FG Presentation Color",
                    mainTarget.width,mainTarget.height,false,Format.RGBA8_UNORM);
            VulkanPresentationInputRenderer.render(sceneTarget,motionVectorTarget,presentationMotionDepthTarget);
            FsrRuntime.instance().setPresentationInputs(image(presentationMotionDepthTarget.getDepthTexture()),
                    image(presentationMotionDepthTarget.getColorTexture()));
        }
        FsrFrameState frameState = prepareFrameState(config);
        try(var gpuTiming=VulkanGpuProfiler.scope(config.mode+".masks")) { generateTemporalMasks(frameState.resetHistory()); }
        int result; try(var gpuTiming=VulkanGpuProfiler.scope(config.mode+".native")) { result=evaluateFsr(config,frameState); }
        FsrResolution.checkResult(result);
        try (var gpuTiming = VulkanGpuProfiler.scope(config.mode + ".encode")) {
            VulkanFsrColorTransferRenderer.instance().encode(upscaledColorTarget, mainTarget);
        }
        advanceTemporalMaskHistory();
        lastSuccessfulTemporalFrameIndex = frameState.temporalFrameIndex();
        lastFrameSignature = frameState.signature();
        nativeSharpeningSucceededThisFrame = config.sharpenStrength > 0.0f;
        if (generatesFrames(config)) {
            frameGenerationHudlessCapturePending = true;
            frameGenerationHudlessSource = mainTarget;
        } else if (config.mode.usesFsrFrameGeneration()) {
            RenderingHealth.frameGenerationSkipped("Frame generation paused for debug view");
        }
        RenderingHealth.success(config.mode, sceneTarget.width, sceneTarget.height);
    }

    private static boolean generatesFrames(AntiAliasingConfig config) {
        return config.mode.usesFsrFrameGeneration()
                && config.tuning.debugView == org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning.DebugView.NONE;
    }

    private void invalidateHistory() {
        maskHistoryValid = false;
        lastSuccessfulTemporalFrameIndex = -1L;
        lastFrameSignature = null;
        nativeSharpeningSucceededThisFrame = false;
        frameGenerationHudlessCapturePending = false;
        frameGenerationHudlessSource = null;
        hudlessCapturedThisFrame = false;
        VulkanSceneTemporalController.instance().requestHistoryReset("fsr_frame_incomplete");
    }

    /**
     * Reports whether the current rendered frame received sharpening inside a successful native
     * FidelityFX evaluation. The result is consumed by the final-effects stage so it cannot leak
     * into a later frame that used the linear fallback path.
     */
    public boolean consumeNativeSharpeningSucceededThisFrame() {
        boolean succeeded = nativeSharpeningSucceededThisFrame;
        nativeSharpeningSucceededThisFrame = false;
        return succeeded;
    }

    /**
     * Captures the post-processed world before first-person hand and GUI rendering. Those layers
     * have no corresponding world depth/motion and must be restored through HUD-less composition,
     * rather than warped using the background's vectors. With no hand pass, the GUI boundary calls it.
     */
    public void captureFrameGenerationHudlessColor() {
        RenderSystem.assertOnRenderThread();
        if (!frameGenerationHudlessCapturePending) {
            return;
        }

        RenderTarget source = frameGenerationHudlessSource;
        frameGenerationHudlessCapturePending = false;
        frameGenerationHudlessSource = null;
        if (source != null
                && hudlessColorTarget != null
                && FsrRuntime.instance().isFrameGenerationSwapchainActive()) {
            try {
                copyColor(source, hudlessColorTarget, "Salt's FSR HUDless Color Copy");
                hudlessCapturedThisFrame = true;
            } catch (RuntimeException exception) {
                rejectPresentation(exception);
                SaltsAntiAliasing.LOGGER.error(
                        "Disabling AMD FSR3 frame generation after the HUDless scene capture failed",
                        exception
                );
                MetricsDiagnostics.error(
                        "fsr_scene",
                        "hudless_scene_capture_failed",
                        MetricsDiagnostics.fields(
                                "sourceAvailable", source != null,
                                "targetAvailable", hudlessColorTarget != null,
                                "frameGenerationSwapchainActive",
                                FsrRuntime.instance().isFrameGenerationSwapchainActive()
                        ),
                        exception
                );
            }
        } else {
            discardMissingPresentation();
        }
    }

    private void discardMissingPresentation() {
        FsrRuntime.instance().discardPreparedFrame();
        invalidateHistory();
        RenderingHealth.frameGenerationSkipped("Frame generation lost the HUD-less scene");
    }

    /** Runs after GUI world overlays and before the proxy swapchain consumes the frame. */
    public void prepareFrameGenerationPresentation() {
        if (frameGenerationHudlessCapturePending
                || (hudlessCapturedThisFrame && (hudlessColorTarget == null || presentationHudlessTarget == null))) {
            discardMissingPresentation();
            return;
        }
        if (hudlessCapturedThisFrame) {
            try {
                VulkanColorBlitter.blitColor(hudlessColorTarget, presentationHudlessTarget, true);
            } catch (RuntimeException failure) {
                rejectPresentation(failure);
                SaltsAntiAliasing.LOGGER.error("Could not prepare frame-generation presentation", failure);
            } finally {
                hudlessCapturedThisFrame = false;
            }
        }
    }

    private void rejectPresentation(RuntimeException failure) {
        VulkanFailures.requireRecoverable(failure);
        FsrRuntime.instance().discardPreparedFrame();
        FsrRuntime.instance().onFrameGenerationEvaluationFailure(-2);
        RenderingHealth.frameGenerationSkipped("Frame generation: " + failure.getMessage());
        invalidateHistory();
        disabledAfterFailure = true;
        destroyResourcesAfterFrame = true;
    }

    public void captureOpaqueScene() {
        RenderSystem.assertOnRenderThread();
        if (!active || opaqueSceneCaptured || sceneTarget == null || opaqueSceneTarget == null) {
            return;
        }

        if (opaqueFailure == null) copyOpaqueColor();
    }

    private void copyOpaqueColor() {
        try {
            copyColor(sceneTarget, opaqueSceneTarget, "Salt's FSR Opaque Scene Copy");
            opaqueSceneCaptured = true;
        } catch (RuntimeException failure) {
            VulkanFailures.requireRecoverable(failure);
            // The transparency hook must resume on the redirected target. Restore the
            // complete scene once, after transparency, and reject the incomplete inputs.
            opaqueFailure = failure;
        }
    }

    public RenderTarget overrideMainTarget() {
        return active ? sceneTarget : null;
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

    private int evaluateFsr(AntiAliasingConfig config, FsrFrameState frameState) {
        boolean frameGeneration = generatesFrames(config);
        if (sceneTarget == null
                || linearSceneTarget == null
                || mainTarget == null
                || motionVectorTarget == null
                || opaqueSceneTarget == null
                || linearOpaqueSceneTarget == null
                || reactiveMaskTarget == null
                || transparencyMaskTarget == null
                || upscaledColorTarget == null
                || (frameGeneration && (hudlessColorTarget == null || presentationHudlessTarget == null))) {
            MetricsDiagnostics.warnOnce(
                    "fsr-evaluate-targets-unavailable",
                    "fsr_scene",
                    "evaluation_targets_unavailable",
                    MetricsDiagnostics.fields(
                            "scene", sceneTarget != null,
                            "linearScene", linearSceneTarget != null,
                            "main", mainTarget != null,
                            "motionVectors", motionVectorTarget != null,
                            "opaqueScene", opaqueSceneTarget != null,
                            "linearOpaqueScene", linearOpaqueSceneTarget != null,
                            "reactiveMask", reactiveMaskTarget != null,
                            "transparencyMask", transparencyMaskTarget != null,
                            "upscaledColor", upscaledColorTarget != null,
                            "hudlessColor", hudlessColorTarget != null
                    )
            );
            return -1;
        }

        long inputColorImage = image(linearSceneTarget.getColorTexture());
        long inputColorView = view(linearSceneTarget.getColorTextureView());
        long outputColorImage = image(upscaledColorTarget.getColorTexture());
        long outputColorView = view(upscaledColorTarget.getColorTextureView());
        long depthImage = image(sceneTarget.getDepthTexture());
        long depthView = view(sceneTarget.getDepthTextureView());
        long motionVectorImage = image(motionVectorTarget.getColorTexture());
        long motionVectorView = view(motionVectorTarget.getColorTextureView());
        long opaqueColorImage = image(linearOpaqueSceneTarget.getColorTexture());
        long opaqueColorView = view(linearOpaqueSceneTarget.getColorTextureView());
        long reactiveMaskImage = image(reactiveMaskTarget.getColorTexture());
        long reactiveMaskView = view(reactiveMaskTarget.getColorTextureView());
        long transparencyMaskImage = image(transparencyMaskTarget.getColorTexture());
        long transparencyMaskView = view(transparencyMaskTarget.getColorTextureView());
        long hudlessColorImage = frameGeneration ? image(presentationHudlessTarget.getColorTexture()) : 0L;
        long hudlessColorView = frameGeneration ? view(presentationHudlessTarget.getColorTextureView()) : 0L;
        if (inputColorImage == 0L
                || inputColorView == 0L
                || outputColorImage == 0L
                || outputColorView == 0L
                || depthImage == 0L
                || depthView == 0L
                || motionVectorImage == 0L
                || motionVectorView == 0L
                || opaqueColorImage == 0L
                || opaqueColorView == 0L
                || reactiveMaskImage == 0L
                || reactiveMaskView == 0L
                || transparencyMaskImage == 0L
                || transparencyMaskView == 0L
                || (frameGeneration && (hudlessColorImage == 0L || hudlessColorView == 0L))) {
            MetricsDiagnostics.warnOnce(
                    "fsr-evaluate-native-handles-unavailable",
                    "fsr_scene",
                    "native_resource_handles_unavailable",
                    MetricsDiagnostics.fields(
                            "inputColorImage", hex(inputColorImage),
                            "inputColorView", hex(inputColorView),
                            "outputColorImage", hex(outputColorImage),
                            "outputColorView", hex(outputColorView),
                            "depthImage", hex(depthImage),
                            "depthView", hex(depthView),
                            "motionVectorImage", hex(motionVectorImage),
                            "motionVectorView", hex(motionVectorView),
                            "opaqueColorImage", hex(opaqueColorImage),
                            "opaqueColorView", hex(opaqueColorView),
                            "reactiveMaskImage", hex(reactiveMaskImage),
                            "reactiveMaskView", hex(reactiveMaskView),
                            "transparencyMaskImage", hex(transparencyMaskImage),
                            "transparencyMaskView", hex(transparencyMaskView),
                            "hudlessColorImage", hex(hudlessColorImage),
                            "hudlessColorView", hex(hudlessColorView)
                    )
            );
            return -2;
        }

        var vulkanCommandEncoder = commandEncoder();
        if (vulkanCommandEncoder == null) return -3;

        VulkanSceneTemporalController temporal = VulkanSceneTemporalController.instance();
        CameraParameters cameraParameters = CameraParameters.current(temporal);
        VkCommandBuffer commandBuffer = vulkanCommandEncoder.allocateAndBeginTransientCommandBuffer();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            prepareEvaluateResources(commandBuffer, stack);
        }
        FsrEvaluateParameters parameters = new FsrEvaluateParameters(
                commandBuffer.address(),
                fsrVersion(config.mode),
                frameGeneration,
                inputColorImage,
                inputColorView,
                outputColorImage,
                outputColorView,
                depthImage,
                depthView,
                motionVectorImage,
                motionVectorView,
                opaqueColorImage,
                opaqueColorView,
                reactiveMaskImage,
                reactiveMaskView,
                transparencyMaskImage,
                transparencyMaskView,
                hudlessColorImage,
                hudlessColorView,
                sceneTarget.width,
                sceneTarget.height,
                upscaledColorTarget.width,
                upscaledColorTarget.height,
                temporal.currentJitterTexelX(),
                temporal.currentJitterTexelY(),
                frameState.resetHistory(),
                frameState.temporalFrameIndex(),
                1.0f,
                1.0f,
                config.sharpenStrength,
                frameState.timing().deltaMs(),
                cameraParameters.nearPlane(),
                cameraParameters.farPlane(),
                cameraParameters.fovY(),
                VIEW_SPACE_TO_METERS,
                cameraParameters.positionX(),
                cameraParameters.positionY(),
                cameraParameters.positionZ(),
                cameraParameters.upX(),
                cameraParameters.upY(),
                cameraParameters.upZ(),
                cameraParameters.rightX(),
                cameraParameters.rightY(),
                cameraParameters.rightZ(),
                cameraParameters.forwardX(),
                cameraParameters.forwardY(),
                cameraParameters.forwardZ()
        );

        int result = FsrRuntime.instance().evaluate(parameters);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            completeEvaluateResources(commandBuffer, stack);
        }
        int endResult = VulkanFailures.checkDevice(VK12.vkEndCommandBuffer(commandBuffer));
        if (endResult != VK12.VK_SUCCESS) {
            MetricsDiagnostics.error("fsr_scene", "command_buffer_end_failed", MetricsDiagnostics.fields(
                    "result", endResult,
                    "commandBuffer", hex(commandBuffer.address()),
                    "nativeEvaluationResult", result,
                    "frameGeneration", parameters.frameGeneration(),
                    "temporalFrameIndex", frameState.temporalFrameIndex()
            ), null);
            return endResult;
        }
        vulkanCommandEncoder.execute(commandBuffer);
        // Frame generation also holds inputs for the separately managed presentation path.
        if (parameters.frameGeneration()) vulkanCommandEncoder.submit();
        return result;
    }

    private FsrFrameState prepareFrameState(AntiAliasingConfig config) {
        VulkanSceneTemporalController temporal = VulkanSceneTemporalController.instance();
        FrameTiming timing = sampleFrameTiming();
        long temporalFrameIndex = temporal.frameIndex();
        FsrFrameSignature signature = new FsrFrameSignature(
                fsrVersion(config.mode),
                generatesFrames(config),
                sceneTarget.width,
                sceneTarget.height,
                upscaledColorTarget.width,
                upscaledColorTarget.height,
                config.fsrQualityPreset.ordinal()
        );
        boolean resetHistory = temporal.resetHistoryThisFrame()
                || timing.discontinuity()
                || temporalFrameIndex != lastSuccessfulTemporalFrameIndex + 1L
                || !signature.equals(lastFrameSignature);
        if (resetHistory) {
            MetricsDiagnostics.info("fsr_scene", "history_reset_requested", MetricsDiagnostics.fields(
                    "temporalReset", temporal.resetHistoryThisFrame(),
                    "timingDiscontinuity", timing.discontinuity(),
                    "frameSequenceDiscontinuity", temporalFrameIndex != lastSuccessfulTemporalFrameIndex + 1L,
                    "configurationChanged", !signature.equals(lastFrameSignature),
                    "temporalFrameIndex", temporalFrameIndex,
                    "lastSuccessfulTemporalFrameIndex", lastSuccessfulTemporalFrameIndex,
                    "frameTimeMs", timing.deltaMs(),
                    "signature", signature
            ));
        }
        return new FsrFrameState(timing, temporalFrameIndex, signature, resetHistory);
    }

    private void prepareEvaluateResources(VkCommandBuffer commandBuffer, MemoryStack stack) {
        VkImageMemoryBarrier2.Buffer barriers = VkImageMemoryBarrier2.calloc(7, stack);
        configureImageBarrier(
                barriers.get(0),
                vulkanImage(linearSceneTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_GENERAL,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
        );
        configureImageBarrier(
                barriers.get(1),
                vulkanImage(sceneTarget.getDepthTexture()),
                VK12.VK_IMAGE_ASPECT_DEPTH_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_GENERAL,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
        );
        configureImageBarrier(
                barriers.get(2),
                vulkanImage(motionVectorTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_GENERAL,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
        );
        configureImageBarrier(
                barriers.get(3),
                vulkanImage(linearOpaqueSceneTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_GENERAL,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
        );
        configureImageBarrier(
                barriers.get(4),
                vulkanImage(reactiveMaskTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_GENERAL,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
        );
        configureImageBarrier(
                barriers.get(5),
                vulkanImage(transparencyMaskTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_GENERAL,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL
        );
        configureImageBarrier(
                barriers.get(6),
                vulkanImage(upscaledColorTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_WRITE_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_GENERAL,
                VK12.VK_IMAGE_LAYOUT_GENERAL
        );
        pipelineBarrier(commandBuffer, stack, barriers);
    }

    private void completeEvaluateResources(VkCommandBuffer commandBuffer, MemoryStack stack) {
        VkImageMemoryBarrier2.Buffer barriers = VkImageMemoryBarrier2.calloc(7, stack);
        configureImageBarrier(
                barriers.get(0),
                vulkanImage(linearSceneTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK12.VK_IMAGE_LAYOUT_GENERAL
        );
        configureImageBarrier(
                barriers.get(1),
                vulkanImage(sceneTarget.getDepthTexture()),
                VK12.VK_IMAGE_ASPECT_DEPTH_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK12.VK_IMAGE_LAYOUT_GENERAL
        );
        configureImageBarrier(
                barriers.get(2),
                vulkanImage(motionVectorTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK12.VK_IMAGE_LAYOUT_GENERAL
        );
        configureImageBarrier(
                barriers.get(3),
                vulkanImage(linearOpaqueSceneTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK12.VK_IMAGE_LAYOUT_GENERAL
        );
        configureImageBarrier(
                barriers.get(4),
                vulkanImage(reactiveMaskTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK12.VK_IMAGE_LAYOUT_GENERAL
        );
        configureImageBarrier(
                barriers.get(5),
                vulkanImage(transparencyMaskTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_READ_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL,
                VK12.VK_IMAGE_LAYOUT_GENERAL
        );
        configureImageBarrier(
                barriers.get(6),
                vulkanImage(upscaledColorTarget.getColorTexture()),
                VK12.VK_IMAGE_ASPECT_COLOR_BIT,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_COMPUTE_SHADER_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_SHADER_WRITE_BIT_KHR,
                KHRSynchronization2.VK_PIPELINE_STAGE_2_ALL_COMMANDS_BIT_KHR,
                KHRSynchronization2.VK_ACCESS_2_MEMORY_READ_BIT_KHR
                        | KHRSynchronization2.VK_ACCESS_2_MEMORY_WRITE_BIT_KHR,
                VK12.VK_IMAGE_LAYOUT_GENERAL,
                VK12.VK_IMAGE_LAYOUT_GENERAL
        );
        pipelineBarrier(commandBuffer, stack, barriers);
    }

    private static void configureImageBarrier(
            VkImageMemoryBarrier2 barrier,
            long image,
            int aspectMask,
            long sourceStage,
            long sourceAccess,
            long destinationStage,
            long destinationAccess,
            int oldLayout,
            int newLayout
    ) {
        barrier.sType$Default()
                .srcStageMask(sourceStage)
                .srcAccessMask(sourceAccess)
                .dstStageMask(destinationStage)
                .dstAccessMask(destinationAccess)
                .oldLayout(oldLayout)
                .newLayout(newLayout)
                .srcQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED)
                .dstQueueFamilyIndex(VK12.VK_QUEUE_FAMILY_IGNORED)
                .image(image);
        barrier.subresourceRange()
                .aspectMask(aspectMask)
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

    private void generateMotionVectors() {
        if (sceneTarget == null || motionVectorTarget == null) {
            return;
        }

        if (!VulkanMotionVectorRenderer.fsr().render(
                sceneTarget,
                motionVectorTarget,
                VulkanSceneTemporalController.instance()
        )) {
            clearColorTarget(motionVectorTarget);
        }
    }

    private void prepareLinearColorInputs() {
        if (sceneTarget == null
                || opaqueSceneTarget == null
                || linearSceneTarget == null
                || linearOpaqueSceneTarget == null) {
            return;
        }

        VulkanFsrColorTransferRenderer renderer = VulkanFsrColorTransferRenderer.instance();
        renderer.decodePair(sceneTarget, opaqueSceneTarget, linearSceneTarget, linearOpaqueSceneTarget);
    }

    private void generateTemporalMasks(boolean fsrHistoryReset) {
        if (linearSceneTarget == null
                || linearOpaqueSceneTarget == null
                || previousLinearSceneTarget == null
                || previousLinearOpaqueSceneTarget == null
                || motionVectorTarget == null
                || reactiveMaskTarget == null
                || transparencyMaskTarget == null) {
            return;
        }

        VulkanSceneTemporalController temporal = VulkanSceneTemporalController.instance();
        boolean masksWritten = maskHistoryValid && !fsrHistoryReset && VulkanFsrTemporalMaskRenderer.instance().render(
                linearSceneTarget,
                linearOpaqueSceneTarget,
                previousLinearSceneTarget,
                previousLinearOpaqueSceneTarget,
                motionVectorTarget,
                reactiveMaskTarget,
                transparencyMaskTarget,
                temporal
        );
        if (!masksWritten) {
            clearColorTarget(reactiveMaskTarget);
            clearColorTarget(transparencyMaskTarget);
        }
    }

    private void advanceTemporalMaskHistory() {
        // Keep the decoded images after their consumers finish recording. Next frame decodes
        // into the other pair, with the renderer ordering the attachment writes after mask reads.
        TextureTarget previousScene = previousLinearSceneTarget;
        previousLinearSceneTarget = linearSceneTarget;
        linearSceneTarget = previousScene;

        TextureTarget previousOpaque = previousLinearOpaqueSceneTarget;
        previousLinearOpaqueSceneTarget = linearOpaqueSceneTarget;
        linearOpaqueSceneTarget = previousOpaque;
        maskHistoryValid = true;
    }

    private void ensureTargets(int renderWidth, int renderHeight, int outputWidth, int outputHeight, boolean frameGeneration) {
        boolean maskHistorySizeChanged = previousLinearSceneTarget == null
                || previousLinearOpaqueSceneTarget == null
                || previousLinearSceneTarget.width != renderWidth
                || previousLinearSceneTarget.height != renderHeight
                || previousLinearOpaqueSceneTarget.width != renderWidth
                || previousLinearOpaqueSceneTarget.height != renderHeight;
        sceneTarget = ensureTarget(sceneTarget, SCENE_TARGET_LABEL, renderWidth, renderHeight, true, Format.RGBA8_UNORM);
        linearSceneTarget = ensureTarget(
                linearSceneTarget,
                LINEAR_SCENE_TARGET_LABEL,
                renderWidth,
                renderHeight,
                false,
                Format.RGBA16_FLOAT
        );
        motionVectorTarget = ensureTarget(
                motionVectorTarget,
                MOTION_VECTOR_TARGET_LABEL,
                renderWidth,
                renderHeight,
                false,
                Format.RG16_FLOAT
        );
        opaqueSceneTarget = ensureTarget(
                opaqueSceneTarget,
                OPAQUE_SCENE_TARGET_LABEL,
                renderWidth,
                renderHeight,
                false,
                Format.RGBA8_UNORM
        );
        linearOpaqueSceneTarget = ensureTarget(
                linearOpaqueSceneTarget,
                LINEAR_OPAQUE_SCENE_TARGET_LABEL,
                renderWidth,
                renderHeight,
                false,
                Format.RGBA16_FLOAT
        );
        previousLinearSceneTarget = ensureTarget(
                previousLinearSceneTarget,
                PREVIOUS_LINEAR_SCENE_TARGET_LABEL,
                renderWidth,
                renderHeight,
                false,
                Format.RGBA16_FLOAT
        );
        previousLinearOpaqueSceneTarget = ensureTarget(
                previousLinearOpaqueSceneTarget,
                PREVIOUS_LINEAR_OPAQUE_SCENE_TARGET_LABEL,
                renderWidth,
                renderHeight,
                false,
                Format.RGBA16_FLOAT
        );
        if (maskHistorySizeChanged) {
            maskHistoryValid = false;
        }
        reactiveMaskTarget = ensureStorageTarget(
                reactiveMaskTarget,
                REACTIVE_MASK_TARGET_LABEL,
                renderWidth,
                renderHeight,
                Format.R8_UNORM
        );
        transparencyMaskTarget = ensureTarget(
                transparencyMaskTarget,
                TRANSPARENCY_MASK_TARGET_LABEL,
                renderWidth,
                renderHeight,
                false,
                Format.R8_UNORM
        );
        if (frameGeneration) {
            hudlessColorTarget = ensureTarget(hudlessColorTarget, HUDLESS_COLOR_TARGET_LABEL,
                    outputWidth, outputHeight, false, Format.RGBA8_UNORM);
        }
        upscaledColorTarget = ensureStorageTarget(
                upscaledColorTarget,
                UPSCALED_COLOR_TARGET_LABEL,
                outputWidth,
                outputHeight,
                Format.RGBA16_FLOAT
        );
    }

    private TextureTarget ensureTarget(
            TextureTarget target,
            String label,
            int width,
            int height,
            boolean useDepth,
            Format format
    ) {
        if (target == null || hasDepth(target) != useDepth) {
            if (target != null) {
                recordTargetDestroyed(label, target, "incompatible_depth_setting");
                target.destroyBuffers();
            }
            TextureTarget created = createTarget(label, width, height, useDepth, format);
            recordTargetCreated(label, created, format, useDepth, false);
            return created;
        }

        if (target.width != width || target.height != height) {
            int previousWidth = target.width;
            int previousHeight = target.height;
            target.resize(width, height);
            recordTargetResized(label, previousWidth, previousHeight, width, height);
        }
        return target;
    }

    private RenderTarget ensureStorageTarget(
            RenderTarget target,
            String label,
            int width,
            int height,
            Format format
    ) {
        if (!(target instanceof VulkanStorageColorTarget)) {
            if (target != null) {
                recordTargetDestroyed(label, target, "incompatible_storage_target");
                target.destroyBuffers();
            }
            RenderTarget created = new VulkanStorageColorTarget(label, width, height, format.gpu);
            recordTargetCreated(label, created, format, false, true);
            return created;
        }

        if (target.width != width || target.height != height) {
            int previousWidth = target.width;
            int previousHeight = target.height;
            target.resize(width, height);
            recordTargetResized(label, previousWidth, previousHeight, width, height);
        }
        return target;
    }

    private void clearColorTarget(RenderTarget target) {
        if (target == null || target.getColorTexture() == null) {
            return;
        }

        RenderSystem.getDevice().createCommandEncoder().clearColorTexture(target.getColorTexture(), ZERO);
    }

    private void resolveSceneColor(TextureTarget sceneTarget, RenderTarget mainTarget) {
        copyColor(sceneTarget, mainTarget, "Salt's FSR Fallback Resolve");
    }

    private void copyColor(RenderTarget source, RenderTarget destination, String label) {
        if (source == null
                || destination == null
                || source.getColorTexture() == null
                || destination.getColorTexture() == null) {
            MetricsDiagnostics.warnOnce(
                    "fsr-copy-unavailable-" + label,
                    "fsr_scene",
                    "color_copy_skipped",
                    MetricsDiagnostics.fields(
                            "label", label,
                            "sourceAvailable", source != null,
                            "destinationAvailable", destination != null,
                            "sourceColorAvailable", source != null && source.getColorTexture() != null,
                            "destinationColorAvailable", destination != null
                                    && destination.getColorTexture() != null
                    )
            );
            throw new IllegalStateException("Missing FSR copy attachment for " + label);
        }

        VulkanColorBlitter.blitColor(source, destination);
    }

    @Override
    RenderTarget mappedTarget(RenderTarget target) {
        if (!active || target != mainTarget) {
            return null;
        }

        return sceneTarget;
    }

    private void disableAfterFailure(
            String message,
            RuntimeException exception,
            boolean frameGenerationRequested
    ) {
        VulkanFailures.requireRecoverable(exception);
        AntiAliasingMode failedMode = activeMode;
        boolean hadMainTarget = mainTarget != null;
        if (frameGenerationRequested) {
            FsrRuntime.instance().onFrameGenerationEvaluationFailure(-1);
        }
        disabledAfterFailure = true;
        RenderingHealth.failure(failedMode, exception.getMessage());
        destroyResourcesAfterFrame = mainTarget != null;
        if (!destroyResourcesAfterFrame) {
            destroyResources();
        }
        clearFrameState();
        SaltsAntiAliasing.LOGGER.error(message, exception);
        MetricsDiagnostics.error("fsr_scene", "controller_disabled", MetricsDiagnostics.fields(
                "message", message,
                "mode", failedMode,
                "frameGenerationRequested", frameGenerationRequested,
                "destroyResourcesDeferred", destroyResourcesAfterFrame,
                "mainTargetAvailable", hadMainTarget,
                "recoveryGeneration", FsrRuntime.instance().recoveryGeneration()
        ), exception);
    }

    private void resetDisabledStateWhenRetryIsSafe(AntiAliasingConfig config, int width, int height) {
        int qualityPreset = config.fsrQualityPreset.ordinal();
        long runtimeGeneration = FsrRuntime.instance().recoveryGeneration();
        if (lastRecoverySignature != null && lastRecoverySignature.mode() == config.mode
                && lastRecoverySignature.qualityPreset() == qualityPreset
                && lastRecoverySignature.width() == width && lastRecoverySignature.height() == height
                && lastRecoverySignature.runtimeGeneration() == runtimeGeneration) {
            return;
        }

        lastRecoverySignature = new FsrControllerRecoverySignature(config.mode, qualityPreset, width, height, runtimeGeneration);
        boolean recovering = disabledAfterFailure;
        disabledAfterFailure = false;
        lastDispatchTimeNs = 0L;
        lastSuccessfulTemporalFrameIndex = -1L;
        lastFrameSignature = null;
        maskHistoryValid = false;
        MetricsDiagnostics.info("fsr_scene", "controller_recovery_state_reset", MetricsDiagnostics.fields(
                "wasDisabled", recovering,
                "mode", config.mode,
                "qualityPresetOrdinal", qualityPreset,
                "runtimeRecoveryGeneration", runtimeGeneration
        ));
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
        if (sceneTarget != null
                || linearSceneTarget != null
                || motionVectorTarget != null
                || opaqueSceneTarget != null
                || linearOpaqueSceneTarget != null
                || previousLinearSceneTarget != null
                || previousLinearOpaqueSceneTarget != null
                || reactiveMaskTarget != null
                || transparencyMaskTarget != null
                || upscaledColorTarget != null
                || hudlessColorTarget != null) {
            MetricsDiagnostics.info("fsr_scene", "render_targets_destroyed", MetricsDiagnostics.fields(
                    "renderWidth", sceneTarget == null ? null : sceneTarget.width,
                    "renderHeight", sceneTarget == null ? null : sceneTarget.height,
                    "outputWidth", upscaledColorTarget == null ? null : upscaledColorTarget.width,
                    "outputHeight", upscaledColorTarget == null ? null : upscaledColorTarget.height,
                    "scene", sceneTarget != null,
                    "linearScene", linearSceneTarget != null,
                    "motionVectors", motionVectorTarget != null,
                    "opaqueScene", opaqueSceneTarget != null,
                    "linearOpaqueScene", linearOpaqueSceneTarget != null,
                    "previousLinearScene", previousLinearSceneTarget != null,
                    "previousLinearOpaqueScene", previousLinearOpaqueSceneTarget != null,
                    "reactiveMask", reactiveMaskTarget != null,
                    "transparencyMask", transparencyMaskTarget != null,
                    "upscaledColor", upscaledColorTarget != null,
                    "hudlessColor", hudlessColorTarget != null
            ));
        }
        destroyTarget(sceneTarget);
        destroyTarget(linearSceneTarget);
        destroyTarget(motionVectorTarget);
        destroyTarget(opaqueSceneTarget);
        destroyTarget(linearOpaqueSceneTarget);
        destroyTarget(previousLinearSceneTarget);
        destroyTarget(previousLinearOpaqueSceneTarget);
        destroyTarget(reactiveMaskTarget);
        destroyTarget(transparencyMaskTarget);
        destroyTarget(upscaledColorTarget);
        destroyTarget(hudlessColorTarget);
        retirePresentationTargets();
        sceneTarget = null;
        linearSceneTarget = null;
        motionVectorTarget = null;
        opaqueSceneTarget = null;
        linearOpaqueSceneTarget = null;
        previousLinearSceneTarget = null;
        previousLinearOpaqueSceneTarget = null;
        reactiveMaskTarget = null;
        transparencyMaskTarget = null;
        upscaledColorTarget = null;
        hudlessColorTarget = null;
        maskHistoryValid = false;
        frameGenerationHudlessCapturePending = false;
        frameGenerationHudlessSource = null;
    }

    private void retirePresentationTargets() {
        if (presentationHudlessTarget == null && presentationMotionDepthTarget == null) return;
        // The backend defers frees on the graphics queue, but knows nothing about the SDK presenter.
        FsrRuntime.instance().waitForPresents();
        destroyTarget(presentationHudlessTarget);
        presentationHudlessTarget = null;
        destroyTarget(presentationMotionDepthTarget);
        presentationMotionDepthTarget = null;
    }

    private void destroyTarget(RenderTarget target) {
        if (target != null) {
            target.destroyBuffers();
        }
    }

    void abort() {
        boolean discard = activeMode.usesFsrFrameGeneration() || frameGenerationHudlessCapturePending || hudlessCapturedThisFrame;
        clearFrameState();
        invalidateHistory();
        if (discard) FsrRuntime.instance().discardPreparedFrame();
    }

    private void clearFrameState() {
        active = false;
        opaqueFailure = null;
        opaqueSceneCaptured = false;
        mainTarget = null;
        activeMode = AntiAliasingMode.OFF;
        activeConfig = null;
    }

    private static boolean isFsrMode(AntiAliasingMode mode) {
        return mode == AntiAliasingMode.FSR2_SUPER_RESOLUTION
                || mode == AntiAliasingMode.FSR3_SUPER_RESOLUTION
                || mode == AntiAliasingMode.FSR3_SUPER_RESOLUTION_FRAME_GENERATION;
    }

    private static int fsrVersion(AntiAliasingMode mode) {
        return mode == AntiAliasingMode.FSR2_SUPER_RESOLUTION ? 2 : 3;
    }

    private FrameTiming sampleFrameTiming() {
        long now = System.nanoTime();
        long previous = lastDispatchTimeNs;
        lastDispatchTimeNs = now;
        long elapsed = now - previous;
        if (previous == 0L || elapsed <= 0L || elapsed > FRAME_TIME_DISCONTINUITY_NS) {
            return new FrameTiming(DEFAULT_FRAME_TIME_MS, true);
        }
        return new FrameTiming(elapsed / 1_000_000.0f, false);
    }

    private static void recordTargetCreated(
            String label,
            RenderTarget target,
            Format format,
            boolean useDepth,
            boolean storageCapable
    ) {
        MetricsDiagnostics.info("fsr_scene", "render_target_created", MetricsDiagnostics.fields(
                "label", label,
                "width", target.width,
                "height", target.height,
                "format", format.toString(),
                "depthEnabled", useDepth,
                "storageCapable", storageCapable,
                "implementation", target.getClass().getName()
        ));
    }

    private static void recordTargetResized(
            String label,
            int previousWidth,
            int previousHeight,
            int width,
            int height
    ) {
        MetricsDiagnostics.info("fsr_scene", "render_target_resized", MetricsDiagnostics.fields(
                "label", label,
                "previousWidth", previousWidth,
                "previousHeight", previousHeight,
                "width", width,
                "height", height
        ));
    }

    private static void recordTargetDestroyed(String label, RenderTarget target, String reason) {
        MetricsDiagnostics.info("fsr_scene", "render_target_replaced", MetricsDiagnostics.fields(
                "label", label,
                "reason", reason,
                "width", target.width,
                "height", target.height,
                "depthEnabled", hasDepth(target),
                "implementation", target.getClass().getName()
        ));
    }

    private static String hex(long value) {
        return "0x" + Long.toUnsignedString(value, 16);
    }

    private record CameraParameters(
            float nearPlane,
            float farPlane,
            float fovY,
            float positionX,
            float positionY,
            float positionZ,
            float upX,
            float upY,
            float upZ,
            float rightX,
            float rightY,
            float rightZ,
            float forwardX,
            float forwardY,
            float forwardZ
    ) {
        private static CameraParameters current(VulkanSceneTemporalController temporal) {
            Camera camera = Minecraft.getInstance().gameRenderer.mainCamera();
            if (camera == null || !camera.isInitialized()) {
                return fallback();
            }

            Vec3 position = camera.position();
            Vector3fc up = camera.upVector();
            Vector3fc left = camera.leftVector();
            Vector3fc forward = camera.forwardVector();
            float nearPlane = Math.max(0.0001f, temporal.cameraNearPlane());
            float farPlane = Math.max(nearPlane, temporal.cameraFarPlane());
            float fovY = temporal.cameraFovY();
            return new CameraParameters(
                    nearPlane,
                    farPlane,
                    fovY > 0.0f ? fovY : (float) Math.toRadians(camera.getFov()),
                    (float) position.x,
                    (float) position.y,
                    (float) position.z,
                    up.x(),
                    up.y(),
                    up.z(),
                    -left.x(),
                    -left.y(),
                    -left.z(),
                    forward.x(),
                    forward.y(),
                    forward.z()
            );
        }

        private static CameraParameters fallback() {
            return new CameraParameters(
                    DEFAULT_CAMERA_NEAR,
                    DEFAULT_CAMERA_FAR,
                    DEFAULT_CAMERA_FOV_Y,
                    0.0f,
                    0.0f,
                    0.0f,
                    0.0f,
                    1.0f,
                    0.0f,
                    1.0f,
                    0.0f,
                    0.0f,
                    0.0f,
                    0.0f,
                    -1.0f
            );
        }
    }

    private record FrameTiming(float deltaMs, boolean discontinuity) {
    }

    private record FsrFrameState(
            FrameTiming timing,
            long temporalFrameIndex,
            FsrFrameSignature signature,
            boolean resetHistory
    ) {
    }

    private record FsrFrameSignature(
            int fsrVersion,
            boolean frameGeneration,
            int renderWidth,
            int renderHeight,
            int outputWidth,
            int outputHeight,
            int qualityPreset
    ) {
    }

    private record FsrControllerRecoverySignature(
            AntiAliasingMode mode,
            int qualityPreset,
            int width,
            int height,
            long runtimeGeneration
    ) {
    }
}
