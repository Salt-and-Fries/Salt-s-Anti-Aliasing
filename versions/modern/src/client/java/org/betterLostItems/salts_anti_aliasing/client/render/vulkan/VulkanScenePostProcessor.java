package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.CrossFrameResourcePool;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.resources.Identifier;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning;
import org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugAnalyzer;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import org.betterLostItems.salts_anti_aliasing.client.render.common.ScenePostProcessor;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;

/**
 * Executes Minecraft post chains against the scene after world rendering and before HUD/menu rendering
 * consumes the main target.
 */
public final class VulkanScenePostProcessor implements ScenePostProcessor {
    private static final Identifier NIS_SHARPEN_EFFECT = Identifier.parse(SaltsAntiAliasing.MOD_ID + ":nis_sharpen");
    private static final Identifier FXAA_EFFECT = Identifier.parse(SaltsAntiAliasing.MOD_ID + ":fxaa");
    private static final Identifier EDGE_DEBUG_EFFECT = Identifier.parse(SaltsAntiAliasing.MOD_ID + ":edge_debug");
    private static final Identifier SMAA_EFFECT = Identifier.parse(SaltsAntiAliasing.MOD_ID + ":smaa");

    private final CrossFrameResourcePool temporalResourcePool = new CrossFrameResourcePool(3);
    private final CrossFrameResourcePool finalEffectsResourcePool = new CrossFrameResourcePool(3);
    private final EdgeDebugAnalyzer edgeDebugAnalyzer;
    private AntiAliasingConfig previous;
    private float lastSharpenStrength;
    private RenderTuning.DebugView lastDebugView;
    @Override public void release() {
        temporalResourcePool.clear();
        finalEffectsResourcePool.clear();
        previous = null;
    }

    @Override public void retry() {
        VulkanHandAaController.instance().retry();
        temporalDisabledAfterFailure = false;
        finalEffectsDisabledAfterFailure = false;
        primaryDisabledAfterFailure = false;
        VulkanSceneTemporalController.instance().resetForInactiveMode();
    }
    @Override public void maintain(AntiAliasingConfig config) {
        VulkanHandAaController.instance().maintain(config);
        if (previous == null || previous.sceneInputsChanged(config)) {
            retry();
            previous = config.copy();
        }
        if (Float.compare(config.sharpenStrength, lastSharpenStrength) != 0
                || config.tuning.debugView != lastDebugView) {
            finalEffectsDisabledAfterFailure = false;
            lastSharpenStrength = config.sharpenStrength;
            lastDebugView = config.tuning.debugView;
        }
        if (config.mode != AntiAliasingMode.TAA) temporalResourcePool.clear();
        if (config.mode == AntiAliasingMode.OFF && config.sharpenStrength == 0 && !config.debugViewsEnabled)
            finalEffectsResourcePool.clear();
    }
    private boolean temporalDisabledAfterFailure;
    private boolean finalEffectsDisabledAfterFailure;
    private boolean primaryDisabledAfterFailure;

    /**
     * Creates a Vulkan scene post processor instance with the collaborators or initial state
     * supplied by the caller.
     * @param edgeDebugAnalyzer edge debug analyzer value supplied by the caller or Minecraft
     * callback
     */
    public VulkanScenePostProcessor(EdgeDebugAnalyzer edgeDebugAnalyzer) {
        this.edgeDebugAnalyzer = edgeDebugAnalyzer;
    }

    @Override
    public boolean isTemporalResolveAvailable() {
        return !temporalDisabledAfterFailure;
    }

    /**
     * Handles apply as part of the anti-aliasing render, configuration, or compatibility flow.
     * @param gameRenderer Minecraft game renderer whose scene target or post-processing phase is
     * being coordinated
     * @param config configuration object being normalized, copied, or committed
     */
    @Override
    public void applyTemporalResolve(GameRenderer gameRenderer, AntiAliasingConfig config) {
        if (temporalDisabledAfterFailure || config.mode != AntiAliasingMode.TAA) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            VulkanSceneTemporalController.instance().resetForInactiveMode();
            return;
        }

        try {
            VulkanSceneTemporalController.instance().apply(gameRenderer, temporalResourcePool);
        } catch (RuntimeException exception) {
            VulkanFailures.requireRecoverable(exception);
            temporalDisabledAfterFailure = true;
            RenderingHealth.failure(config.mode,exception.getMessage());
            temporalResourcePool.clear();
            SaltsAntiAliasing.LOGGER.error("Disabling temporal resolve after a rendering failure", exception);
            MetricsDiagnostics.error("post_processing", "temporal_resolve_disabled", MetricsDiagnostics.fields(
                    "mode", config.mode,
                    "targetWidth", gameRenderer.mainRenderTarget().width,
                    "targetHeight", gameRenderer.mainRenderTarget().height,
                    "targetUsesDepth", gameRenderer.mainRenderTarget().getDepthTexture() != null
            ), exception);
        } finally {
            temporalResourcePool.endFrame();
        }
    }

    @Override
    public void applyFinalEffects(GameRenderer gameRenderer, AntiAliasingConfig config) {
        try {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level == null) {
                VulkanSceneTemporalController.instance().resetForInactiveMode();
                return;
            }

            if (!config.usesHistoryBuffers()) {
                VulkanSceneTemporalController.instance().resetForInactiveMode();
            }

            Identifier effectId = antiAliasingEffectFor(config.mode);
            if (effectId != null && !primaryDisabledAfterFailure) {
                try {
                    processEffect(minecraft, gameRenderer.mainRenderTarget(), effectId, config);
                } catch (RuntimeException failure) {
                    VulkanFailures.requireRecoverable(failure);
                    primaryDisabledAfterFailure = true;
                    finalEffectsResourcePool.clear();
                    RenderingHealth.failure(config.mode, failure.getMessage());
                    SaltsAntiAliasing.LOGGER.error("Disabling failed scene AA pass {}", effectId, failure);
                    return;
                }
            }
            if (finalEffectsDisabledAfterFailure) {
                RenderingHealth.secondaryFailure("Final effects disabled after a rendering failure");
                return;
            }
            boolean nativeFsrSharpeningSucceeded = VulkanSceneFsrController.instance()
                    .consumeNativeSharpeningSucceededThisFrame();
            if (shouldApplyGenericSharpening(
                    config.mode,
                    config.sharpenStrength,
                    nativeFsrSharpeningSucceeded
            )) {
                processEffect(minecraft, gameRenderer.mainRenderTarget(), NIS_SHARPEN_EFFECT, config);
            }

            var view=config.tuning.debugView;
            if(view==org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning.DebugView.MOTION_VECTORS
                    || view==org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning.DebugView.REACTIVE_MASK) {
                boolean motion=view==org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning.DebugView.MOTION_VECTORS;
                RenderTarget source=config.usesTaa()?VulkanSceneTemporalController.instance().motionTarget():
                    config.mode.usesSgsr2QualityControl()?
                        (motion?VulkanSceneSgsrController.instance().motionTarget():null):
                    config.mode.usesXessQualityControl()?
                        (motion?VulkanSceneXessController.instance().motionTarget():null):
                    config.mode==AntiAliasingMode.DLSS_SUPER_RESOLUTION?
                        (motion?VulkanSceneDlssController.instance().motionTarget():null):
                        (motion?VulkanSceneFsrController.instance().motionTarget():VulkanSceneFsrController.instance().rejectionTarget());
                if (config.mode.usesSgsr2QualityControl() && source!=null && motion)
                    VulkanTemporalDebugRenderer.render(source,gameRenderer.mainRenderTarget(),true,-.5f*source.width,-.5f*source.height);
                else VulkanTemporalDebugRenderer.render(source,gameRenderer.mainRenderTarget(),motion);
            }
            edgeDebugAnalyzer.captureIfNeeded(gameRenderer.mainRenderTarget(), config);
            if (config.debugViewsEnabled) {
                processEffect(minecraft, gameRenderer.mainRenderTarget(), EDGE_DEBUG_EFFECT, config);
            }
        } catch (RuntimeException exception) {
            VulkanFailures.requireRecoverable(exception);
            finalEffectsDisabledAfterFailure = true;
            RenderingHealth.secondaryFailure(exception.getMessage());
            finalEffectsResourcePool.clear();
            SaltsAntiAliasing.LOGGER.error("Disabling final scene effects after a rendering failure", exception);
            MetricsDiagnostics.error("post_processing", "final_effects_disabled", MetricsDiagnostics.fields(
                    "mode", config.mode,
                    "sharpenStrength", config.sharpenStrength,
                    "debugViewsEnabled", config.debugViewsEnabled,
                    "targetWidth", gameRenderer.mainRenderTarget().width,
                    "targetHeight", gameRenderer.mainRenderTarget().height
            ), exception);
        } finally {
            finalEffectsResourcePool.endFrame();
        }
    }

    /**
     * Handles process effect as part of the anti-aliasing render, configuration, or compatibility
     * flow.
     * @param minecraft minecraft value supplied by the caller or Minecraft callback
     * @param effectId effect id value supplied by the caller or Minecraft callback
     * @param config configuration object being normalized, copied, or committed
     */
    private void processEffect(Minecraft minecraft, RenderTarget mainTarget, Identifier effectId, AntiAliasingConfig config) {
        PostChain postChain = minecraft.getShaderManager().getPostChain(effectId, LevelTargetBundle.MAIN_TARGETS);
        if (postChain == null) {
            MetricsDiagnostics.warnOnce(
                    "post-chain-missing-" + effectId,
                    "post_processing",
                    "post_chain_unavailable",
                    MetricsDiagnostics.fields(
                            "effect", effectId.toString(),
                            "mode", config.mode,
                            "targetWidth", mainTarget.width,
                            "targetHeight", mainTarget.height
                    )
            );
            throw new IllegalStateException("Shader unavailable: "+effectId);
        }

        if (MetricsDiagnostics.enabled()) MetricsDiagnostics.infoOnce(
                "post-chain-active-" + effectId,
                "post_processing",
                "post_chain_activated",
                MetricsDiagnostics.fields(
                        "effect", effectId.toString(),
                        "mode", config.mode,
                        "sharpenStrength", config.sharpenStrength
                )
        );

        VulkanDynamicUniforms.updateTuning(postChain, config);
            try(var gpuTiming=VulkanGpuProfiler.scope(config.mode+"."+effectId.getPath())) { postChain.process(mainTarget, finalEffectsResourcePool); }
        if (effectId.equals(FXAA_EFFECT) || effectId.equals(SMAA_EFFECT))
            RenderingHealth.success(config.mode,mainTarget.width,mainTarget.height);
    }

    /**
     * Handles effect for as part of the anti-aliasing render, configuration, or compatibility flow.
     * @param config configuration object being normalized, copied, or committed
     * @return effect for produced by this helper
     */
    private static Identifier antiAliasingEffectFor(AntiAliasingMode mode) {
        return switch (mode) {
            case FXAA -> FXAA_EFFECT;
            case SMAA, SMAA_NIS_SHARPEN -> SMAA_EFFECT;
            default -> null;
        };
    }

    /**
     * Chooses the independent fallback sharpen pass. FSR modes skip it only when their native
     * evaluation actually sharpened this frame; failed evaluations resolve linearly and still
     * receive the user's requested sharpening amount.
     */
    static boolean shouldApplyGenericSharpening(
            AntiAliasingMode mode,
            float sharpenStrength,
            boolean nativeFsrSharpeningSucceeded
    ) {
        return sharpenStrength > 0.0f
                && (!mode.usesNativeFsrSharpening() || !nativeFsrSharpeningSucceeded);
    }
}
