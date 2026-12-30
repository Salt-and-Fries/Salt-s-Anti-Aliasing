package org.betterLostItems.salts_anti_aliasing.client.render.common;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.device.DeviceInfo;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning;
import java.util.function.Consumer;
import org.betterLostItems.salts_anti_aliasing.client.config.ConfigManager;
import org.betterLostItems.salts_anti_aliasing.client.config.DlssQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.config.FsrQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.config.XessQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.config.SgsrQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneSgsrController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneXessController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.xess.XessRuntime;
import org.betterLostItems.salts_anti_aliasing.client.config.MsaaSampleLevel;
import org.betterLostItems.salts_anti_aliasing.client.config.NisUpscaleQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.config.SsaaScaleLevel;
import org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugAnalyzer;
import org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugStats;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import org.betterLostItems.salts_anti_aliasing.client.metrics.PerformanceMetricsRecorder;
import org.betterLostItems.salts_anti_aliasing.client.render.api.RenderBackend;
import org.betterLostItems.salts_anti_aliasing.client.render.api.RenderBackendType;
import static org.betterLostItems.salts_anti_aliasing.client.render.common.ModernCapabilities.requiredCapabilities;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanRenderBackend;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanHandAaController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneDlssController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneFsrController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneMsaaController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanScenePostProcessor;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneScaleController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneTemporalController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanTextureDetail;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.DlssRuntime;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.DlssRuntimeStatus;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntime;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntimeStatus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Coordinates the shared anti-aliasing state machine for the Fabric RenderPearl Vulkan renderer.
 */
public final class RenderRuntime extends SettingsControls {
    private final RenderBackend backend;
    private final ScenePostProcessor scenePostProcessor;
    private final EdgeDebugAnalyzer edgeDebugAnalyzer;
    private final PerformanceMetricsRecorder performanceMetricsRecorder;
    private boolean rebuildPipelineWhenBackendReady;
    private AntiAliasingConfig renderFrameConfig;

    private RenderRuntime(
            ConfigManager configManager,
            RenderBackend backend,
            ScenePostProcessor scenePostProcessor,
            EdgeDebugAnalyzer edgeDebugAnalyzer,
            PerformanceMetricsRecorder performanceMetricsRecorder
    ) {
        super(configManager);
        this.backend = backend;
        this.scenePostProcessor = scenePostProcessor;
        this.edgeDebugAnalyzer = edgeDebugAnalyzer;
        this.performanceMetricsRecorder = performanceMetricsRecorder;
    }

    /**
     * Builds the Fabric RenderPearl runtime from disk config and the active Minecraft renderer.
     */
    public static RenderRuntime bootstrap() {
        ConfigManager configManager = ConfigManager.createDefault();
        configManager.load();
        PerformanceMetricsRecorder performanceMetricsRecorder = new PerformanceMetricsRecorder(
                configManager::recordMetricsEnabled,
                () -> RenderingHealth.lastFrame().effective(),
                configManager::snapshot
        );
        MetricsDiagnostics.recordEnvironment();
        if (MetricsDiagnostics.enabled()) MetricsDiagnostics.info(
                "configuration",
                "configuration_loaded",
                "configuration", MetricsDiagnostics.configSnapshot(configManager.snapshot())
        );
        DlssRuntime.instance().configure(configManager.snapshot());
        FsrRuntime.instance().configure(configManager.snapshot());

        RenderBackend backend = new VulkanRenderBackend();
        recordGpuContext(backend);
        EdgeDebugAnalyzer edgeDebugAnalyzer = new EdgeDebugAnalyzer();
        RenderRuntime runtime = new RenderRuntime(
                configManager,
                backend,
                new VulkanScenePostProcessor(edgeDebugAnalyzer),
                edgeDebugAnalyzer,
                performanceMetricsRecorder
        );
        runtime.rebuildPipeline();
        return runtime;
    }

    /**
     * Returns the saved mode, even when Vulkan is inactive and rendering is blocked.
     */
    public AntiAliasingMode activeMode() {
        return configManager.mode();
    }

    /**
     * Returns a copy of the saved configuration.
     */
    public AntiAliasingConfig configSnapshot() {
        return configManager.snapshot();
    }

    /** Sliders preview live; the containing screen commits once on close. */
    public void editSettings(Consumer<AntiAliasingConfig> editor) { configManager.edit(editor); rebuildPipeline(); }
    public void editSettingsLive(Consumer<AntiAliasingConfig> editor) { configManager.editLive(editor); }

    private volatile boolean retryRequested;

    public void retryRendering() {
        FsrRuntime.instance().retryFrameGeneration();
        retryRequested = true;
    }

    public String allocationStatusText() {
        var result = RenderingHealth.lastFrame();
        var estimate = org.betterLostItems.salts_anti_aliasing.client.config.SceneBudget.estimate(
                configSnapshot(), result.outputWidth(), result.outputHeight());
        return String.format(java.util.Locale.ROOT, "AA targets %.1f MiB / %s",
                org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanOwnedTargetMemory.totalBytes()/1048576.0,
                estimate.describe());
    }
    public String frameGenerationStatusText() {
        FsrRuntime f=FsrRuntime.instance();
        return "Game frames: "+f.renderedPresentCount()+" / accepted presents: "+f.frameGenerationPresentCount();
    }

    public String dlssMemoryStatusText() {
        long bytes = DlssRuntime.instance().estimatedVramBytes();
        return bytes < 0 ? "DLSS SDK VRAM estimate: unavailable"
                : String.format(java.util.Locale.ROOT,"DLSS SDK VRAM estimate: %.1f MiB", bytes / 1048576.0);
    }

    public String dlssMotionCoverageText() {
        var c = org.betterLostItems.salts_anti_aliasing.client.render.vulkan.EntityMotionGeometry.coverage();
        int particles = org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanParticleMotionRenderer.lastRenderedQuads();
        return "Moving vertices: " + c.movingVertices() + " / particles: " + particles;
    }

    public String dlssMotionCoverageDetails() {
        var c = org.betterLostItems.salts_anti_aliasing.client.render.vulkan.EntityMotionGeometry.coverage();
        return "Captured object vertices: " + c.capturedVertices() + " / budget " + c.vertexBudget()
                + "\nStable meshes: " + c.stableMeshes() + "; newly visible: " + c.newMeshes()
                + "\nChanged topology: " + c.topologyChanges() + "; capped: " + c.cappedMeshes()
                + "; unidentified captured submissions: " + c.unidentifiedMeshes()
                + "\nParticle billboards captured: "
                + org.betterLostItems.salts_anti_aliasing.client.render.vulkan.ParticleMotionGeometry.capturedQuads()
                + "; new/unmatched: "
                + org.betterLostItems.salts_anti_aliasing.client.render.vulkan.ParticleMotionGeometry.unmatchedQuads()
                  + "; capped: " + org.betterLostItems.salts_anti_aliasing.client.render.vulkan.ParticleMotionGeometry.droppedQuads()
                + "\nCounts cover intercepted renderers; third-party renderers may need explicit support.";
    }

    public String renderStatusText() {
        if (activeMode() == AntiAliasingMode.DLSS_SUPER_RESOLUTION && !dlssRuntimeStatus().ready())
            return dlssRuntimeStatus().message();
        if (activeMode().usesXessQualityControl() && canUseAntiAliasing() && !XessRuntime.instance().isReady()) return XessRuntime.instance().message();
        if(!canUseAntiAliasing())return "Select Vulkan in Video Settings to use anti aliasing";
        if(Minecraft.getInstance().level==null)return "Ready - enter a world to preview";
        String status = RenderingHealth.describe(activeMode());
        int samples = VulkanSceneMsaaController.instance().resolvedSamples();
        return configSnapshot().usesSceneMsaa() && samples > 1 ? status + " / " + samples + "x MSAA" : status;
    }

    public void resetMethodSettings() {
        editSettings(org.betterLostItems.salts_anti_aliasing.client.config.MethodSettings::reset);
        retryRendering();
    }

    public void resetAllSettings() {
        configManager.resetControls();
        rebuildPipeline();
        retryRendering();
    }

    /**
     * Reports whether Minecraft is currently running on Vulkan.
     */
    public boolean isVulkanActive() {
        return backend.isAvailable();
    }

    /**
     * Reports whether a non-off AA mode can be applied in this session.
     */
    public boolean canUseAntiAliasing() {
        return isVulkanActive();
    }

    /** Only jitter frames that have an active temporal consumer, including native setup success. */
    public boolean isTemporalRenderingActive() {
        if (!canUseAntiAliasing()) {
            return false;
        }
        AntiAliasingConfig config = configForRenderFrame();
        if (config.mode == AntiAliasingMode.TAA) return scenePostProcessor.isTemporalResolveAvailable();
        return (config.usesTaa() || config.mode.usesHistoryBuffers()) && hasReconstructionTarget(config.mode);
    }

    private static boolean hasReconstructionTarget(AntiAliasingMode mode) {
        return switch (mode) {
            case NIS_UPSCALE, FSR1_UPSCALE -> VulkanSceneScaleController.instance().overrideMainTarget() != null;
            case SGSR1_UPSCALE -> VulkanSceneSgsrController.instance().overrideMainTarget() != null;
            case XESS_SUPER_RESOLUTION -> VulkanSceneXessController.instance().overrideMainTarget() != null;
            case SGSR2_SUPER_RESOLUTION -> VulkanSceneSgsrController.instance().overrideMainTarget() != null;
            case DLSS_SUPER_RESOLUTION -> VulkanSceneDlssController.instance().overrideMainTarget() != null;
            case FSR2_SUPER_RESOLUTION, FSR3_SUPER_RESOLUTION, FSR3_SUPER_RESOLUTION_FRAME_GENERATION ->
                    VulkanSceneFsrController.instance().overrideMainTarget() != null;
            default -> false;
        };
    }

    public void prepareTemporalJitter(GameRenderer gameRenderer) {
        AntiAliasingConfig config = configForRenderFrame();
        RenderTarget target = gameRenderer.mainRenderTarget();
        VulkanTextureDetail.beginScene(config, target.width, gameRenderer.gameRenderState().windowRenderState.width);
        var temporal = VulkanSceneTemporalController.instance();
        boolean temporalActive = isTemporalRenderingActive();
        if (temporalActive) temporal.configureTuning(config.tuning);
        int phaseCount = switch (config.mode) {
            case DLSS_SUPER_RESOLUTION -> VulkanSceneDlssController.instance().activeJitterPhaseCount();
            case XESS_SUPER_RESOLUTION -> VulkanSceneXessController.instance().activeJitterPhaseCount();
            case SGSR2_SUPER_RESOLUTION -> VulkanSceneSgsrController.instance().activeJitterPhaseCount();
            default -> VulkanSceneFsrController.instance().activeJitterPhaseCount();
        };
        temporal.prepareFrameJitter(temporalActive, target.width, target.height, phaseCount, config.mode);
    }

    /**
     * Reports whether a specific mode can be selected without being resolved to a fallback mode.
     */
    public boolean canSelectMode(AntiAliasingMode mode) {
        AntiAliasingMode requestedMode = AntiAliasingMode.clampImplemented(mode);
        if (requestedMode == AntiAliasingMode.OFF || requestedMode.usesXessQualityControl() || requestedMode == AntiAliasingMode.DLSS_SUPER_RESOLUTION) {
            return true;
        }

        return canUseAntiAliasing()
                && (isModeSupported(requestedMode) || isNativeModeWaitingForVulkan(requestedMode));
    }

    /** DLSS can be selected for setup before its native renderer is available. */
    public boolean canConfigureMode(AntiAliasingMode mode) {
        return canUseAntiAliasing() && canSelectMode(mode)
                && (mode != AntiAliasingMode.DLSS_SUPER_RESOLUTION || dlssRuntimeStatus().ready())
                && (!mode.usesXessQualityControl() || XessRuntime.instance().isReady());
    }

    /**
     * Describes why a mode cannot be selected in the current runtime.
     */
    public String modeUnavailableReason(AntiAliasingMode mode) {
        AntiAliasingMode requestedMode = AntiAliasingMode.clampImplemented(mode);
        if (requestedMode.usesXessQualityControl()) {
            if (!canUseAntiAliasing()) return "XeSS requires Minecraft's Vulkan graphics API.";
            if (!XessRuntime.instance().isReady()) return XessRuntime.instance().message();
        }
        if (canSelectMode(requestedMode)) {
            return "";
        }
        if (requestedMode != AntiAliasingMode.OFF && !canUseAntiAliasing()) {
            return "Anti-aliasing requires Minecraft's Vulkan graphics API.";
        }

        return switch (requestedMode) {
            case XESS_SUPER_RESOLUTION -> XessRuntime.instance().message();
            case DLSS_SUPER_RESOLUTION -> dlssRuntimeStatus().message();
            case FSR2_SUPER_RESOLUTION,
                 FSR3_SUPER_RESOLUTION,
                 FSR3_SUPER_RESOLUTION_FRAME_GENERATION -> fsrRuntimeStatus().message();
            default -> "This mode is not supported by the current graphics backend.";
        };
    }

    /**
     * Advances to the next implemented anti-aliasing mode when Vulkan is active.
     */
    public AntiAliasingMode cycleMode() {
        if (!canUseAntiAliasing()) {
            return activeMode();
        }

        return setMode(nextSupportedMode(activeMode()));
    }

    /**
     * Applies a requested mode. DLSS remains selectable so its setup screen can be reached.
     */
    public AntiAliasingMode setMode(AntiAliasingMode mode) {
        AntiAliasingMode requestedMode = AntiAliasingMode.clampImplemented(mode);
        if (requestedMode != AntiAliasingMode.OFF && !requestedMode.usesXessQualityControl() && requestedMode != AntiAliasingMode.DLSS_SUPER_RESOLUTION && !canUseAntiAliasing()) {
            SaltsAntiAliasing.LOGGER.info(
                    "Ignoring Salt's Anti Aliasing mode {} because Minecraft is not running Vulkan",
                    requestedMode.displayName()
            );
            MetricsDiagnostics.warn(
                    "runtime",
                    "mode_change_rejected",
                    "requestedMode", requestedMode,
                    "activeMode", activeMode(),
                    "reason", "Vulkan backend is not active"
            );
            return activeMode();
        }

        AntiAliasingMode previousMode = activeMode();
        AntiAliasingMode clampedMode = resolveSupportedMode(requestedMode);
        MetricsDiagnostics.info(
                "runtime",
                "mode_change_requested",
                "previousMode", previousMode,
                "requestedMode", requestedMode,
                "resolvedMode", clampedMode,
                "requiredCapabilities", requiredCapabilities(requestedMode),
                "availableCapabilities", backend.capabilities()
        );
        configManager.edit(config -> {config.mode = clampedMode;config.tuning.debugView=RenderTuning.DebugView.NONE;config.debugViewsEnabled=false;});
        edgeDebugAnalyzer.reset(clampedMode);
        rebuildPipeline();
        return activeMode();
    }

    public List<MsaaSampleLevel> spatialSamples() {
        return canUseAntiAliasing() ? RenderTuning.spatialSamples(VulkanSceneMsaaController.spatialSampleMask()) : List.of();
    }

    public DlssRuntimeStatus dlssRuntimeStatus() {
        return DlssRuntime.instance().status();
    }

    public FsrRuntimeStatus fsrRuntimeStatus() {
        return FsrRuntime.instance().status();
    }

    public String backendName() {
        return backend.type().displayName();
    }

    public RenderBackendType backendType() {
        return backend.type();
    }

    public String describePlan() {
        var outcome = RenderingHealth.lastFrame();
        return backendName() + " / " + RenderingHealth.describe(activeMode()) + " / frame " + outcome.generation();
    }

    public boolean debugViewsEnabled() {
        return configManager.snapshot().debugViewsEnabled;
    }

    public boolean toggleDebugViews() {
        configManager.edit(config -> {
            config.debugViewsEnabled = !config.debugViewsEnabled;
            config.tuning.debugView = config.debugViewsEnabled ? RenderTuning.DebugView.EDGES : RenderTuning.DebugView.NONE;
        });
        boolean enabled = configManager.snapshot().debugViewsEnabled;
        if (!enabled) {
            edgeDebugAnalyzer.reset(activeMode());
        }
        return enabled;
    }

    public EdgeDebugStats edgeDebugStats() {
        return edgeDebugAnalyzer.latestStats();
    }

    public void applyScenePostProcessing(GameRenderer gameRenderer) {
        if (frameGenerationPostEffectsApplied) return;
        rebuildPipelineIfBackendReady();
        if (!canUseAntiAliasing()) {
            return;
        }

        AntiAliasingConfig config = configForRenderFrame();
        scenePostProcessor.applyFinalEffects(gameRenderer, config);
        VulkanSceneFsrController.instance().captureFrameGenerationHudlessColor();
    }

    private boolean frameGenerationPostEffectsApplied;

    /** Finish the FG world input before native-resolution hand color is drawn over it. */
    public void beforeHandRendering(GameRenderer renderer) {
        if (!configForRenderFrame().mode.usesFsrFrameGeneration()) return;
        applyScenePostProcessing(renderer);
        frameGenerationPostEffectsApplied = true;
    }

    public RenderTarget beginHandAntiAliasing(GameRenderer renderer, GpuTextureView color, GpuTextureView depth) {
        return VulkanHandAaController.instance().begin(renderer, color, depth, configForRenderFrame());
    }

    public void finishRenderFrame() {
        RenderingHealth.finish();
        renderFrameConfig = null;
    }

    public AntiAliasingConfig configForRenderFrame() {
        return renderFrameConfig == null ? effectiveConfigSnapshot() : renderFrameConfig;
    }

    public void releasePostEffects() {
        scenePostProcessor.release();
        renderFrameConfig = null;
    }

    public void maintainWithoutWorld(GameRenderer renderer) {
        if(Minecraft.getInstance().level!=null)return;
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanGpuProfiler.beginFrame();
        var inactive=effectiveConfigSnapshot();inactive.mode=AntiAliasingMode.OFF;
        VulkanSceneMsaaController.instance().beginSceneRendering(renderer,inactive);
        VulkanSceneScaleController.instance().beginSceneRendering(renderer,inactive);
        VulkanSceneDlssController.instance().beginSceneRendering(renderer,inactive);
        VulkanSceneXessController.instance().beginSceneRendering(renderer,inactive);
        VulkanSceneSgsrController.instance().beginSceneRendering(renderer,inactive);
        VulkanSceneFsrController.instance().beginSceneRendering(renderer,inactive);
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneTemporalController.instance().resetForInactiveMode();
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.EntityMotionGeometry.beginFrame(inactive);
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.ParticleMotionGeometry.clear();
        RenderingHealth.clear();
        scenePostProcessor.maintain(inactive);
    }

    public void recordRenderedFrame(long frameTimeNs, int displayedFps) {
        rebuildPipelineIfBackendReady();
        performanceMetricsRecorder.recordFrame(frameTimeNs, displayedFps);
    }

    public void shutdownMetrics() {
        configManager.save();
        MetricsDiagnostics.info(
                "lifecycle",
                "metrics_shutdown",
                "activeMode", activeMode(),
                "pipeline", describePlan()
        );
        performanceMetricsRecorder.close();
    }

    public void flushMetrics() {
        MetricsDiagnostics.infoOnce(
                "lifecycle.metrics-shutdown-requested",
                "lifecycle",
                "metrics_shutdown_requested",
                "activeMode", activeMode(),
                "pipeline", describePlan()
        );
        performanceMetricsRecorder.flushSnapshot();
    }

    /**
     * Releases native renderer integrations after Minecraft has destroyed its GPU surface.
     */
    public void shutdownNativeIntegrations() {
        MetricsDiagnostics.info(
                "lifecycle",
                "native_integrations_shutdown",
                "dlssStatus", DlssRuntime.instance().status(),
                "fsrStatus", FsrRuntime.instance().status()
        );
        DlssRuntime.instance().shutdown();
        XessRuntime.instance().shutdown();
        FsrRuntime.instance().shutdown();
    }

    public void beginSceneRendering(GameRenderer gameRenderer) {
        frameGenerationPostEffectsApplied = false;
        rebuildPipelineIfBackendReady();
        var output = gameRenderer.mainRenderTarget();
        AntiAliasingConfig config = renderFrameConfig = configManager.snapshot();
        var decision = FrameDecision.resolve(config, output.width, output.height, this::executable);
        decision.applyTo(config);
        if (retryRequested) {
            retryRequested=false;
            scenePostProcessor.retry();
            VulkanSceneScaleController.instance().retry();
            VulkanSceneDlssController.instance().retry();
            VulkanSceneXessController.instance().retry();
            VulkanSceneSgsrController.instance().retry();
            VulkanSceneFsrController.instance().retry();
            VulkanSceneMsaaController.instance().retry();
            RenderingHealth.clear();
        }
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanGpuProfiler.beginFrame();
        RenderingHealth.begin(decision);
        scenePostProcessor.maintain(config);
        VulkanSceneDlssController.instance().beginSceneRendering(gameRenderer, config);
        VulkanSceneXessController.instance().beginSceneRendering(gameRenderer, config);
        VulkanSceneSgsrController.instance().beginSceneRendering(gameRenderer, config);
        VulkanSceneFsrController.instance().beginSceneRendering(gameRenderer, config);
        VulkanSceneScaleController.instance().beginSceneRendering(gameRenderer, config);
        if (config.mode.usesDedicatedUpscalePass() && !hasReconstructionTarget(config.mode)) {
            // Only this frame's copy is changed. No pre-AA, terrain bias, hand MSAA or motion
            // capture should survive a provider that could not acquire a world target.
            RenderingHealth.unavailable(config.mode);
            config.mode = AntiAliasingMode.OFF;
            VulkanHandAaController.instance().maintain(config);
        }
        // Nested MSAA must resolve into the scaled scene before the upscaler reads it.
        VulkanSceneMsaaController.instance().beginSceneRendering(gameRenderer, config);
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.EntityMotionGeometry.beginFrame(
                config, decision.temporal() && isTemporalRenderingActive());
    }

    public void endSceneRendering(GameRenderer gameRenderer) {
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanTextureDetail.endScene();
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.EntityMotionGeometry.endWorldCapture();
        rebuildPipelineIfBackendReady();
        AntiAliasingConfig config = configForRenderFrame();
        VulkanSceneMsaaController.instance().endSceneRendering(gameRenderer, config);
        VulkanSceneDlssController.instance().endSceneRendering(gameRenderer, config);
        VulkanSceneXessController.instance().endSceneRendering(gameRenderer, config);
        VulkanSceneSgsrController.instance().endSceneRendering(gameRenderer, config);
        VulkanSceneFsrController.instance().endSceneRendering(gameRenderer, config);
        VulkanSceneScaleController.instance().endSceneRendering(gameRenderer, config);
        if (config.mode == AntiAliasingMode.TAA && canUseAntiAliasing()) {
            scenePostProcessor.applyTemporalResolve(gameRenderer, config);
        }
    }

    public void requestPipelineRebuildWhenBackendReady() {
        rebuildPipelineWhenBackendReady = true;
        MetricsDiagnostics.info(
                "pipeline",
                "pipeline_rebuild_requested",
                "backendAvailable", canUseAntiAliasing(),
                "activeMode", activeMode()
        );
        rebuildPipelineIfBackendReady();
    }

    /**
     * Reconciles device and presentation state without changing saved preferences.
     */
    public void rebuildPipeline() {
        // Configure from the persistent request. A per-frame fallback must not cancel
        // the request and thereby clear a proxy rejection on the very next rebuild.
        AntiAliasingConfig desired = configManager.snapshot();
        boolean previousFrameGenerationRequest = FsrRuntime.instance().isFrameGenerationSwapchainRequested();
        DlssRuntime.instance().configure(desired);
        FsrRuntime.instance().configure(desired);
        boolean frameGenerationSurfaceReconfigurationRequested = FsrRuntime.instance()
                .consumeFrameGenerationSurfaceReconfigurationRequested();
        if ((previousFrameGenerationRequest != desired.mode.usesFsrFrameGeneration()
                || frameGenerationSurfaceReconfigurationRequested) && canUseAntiAliasing()) {
            Minecraft.getInstance().invalidateSurfaceConfiguration();
        }
        if (MetricsDiagnostics.enabled()) MetricsDiagnostics.info("pipeline", "pipeline_configured",
                "backend", backend.type(), "capabilities", backend.capabilities(),
                "requested", desired.mode, "effective", effectiveConfigSnapshot().mode);
    }

    private boolean executable(AntiAliasingMode mode) {
        // SDK capability makes the option selectable. Only a live proxy can deliver it.
        // Keep FSR3 reconstruction active during surface creation and explicit retries.
        return canUseAntiAliasing() && isModeSupported(mode)
                && (!mode.usesFsrFrameGeneration() || FsrRuntime.instance().isFrameGenerationSwapchainActive());
    }

    public AntiAliasingConfig effectiveConfigSnapshot() {
        var snapshot = configManager.snapshot();
        FrameDecision.resolve(snapshot, 0, 0, this::executable).applyTo(snapshot);
        return snapshot;
    }

    private void rebuildPipelineIfBackendReady() {
        if (FsrRuntime.instance().consumeFrameGenerationSwapchainAvailabilityChanged()) {
            rebuildPipelineWhenBackendReady = true;
        }
        if (rebuildPipelineWhenBackendReady && canUseAntiAliasing()) {
            rebuildPipelineWhenBackendReady = false;
            rebuildPipeline();
        }
    }

    private AntiAliasingMode nextSupportedMode(AntiAliasingMode mode) {
        AntiAliasingMode nextMode = AntiAliasingMode.clampImplemented(mode);
        do {
            nextMode = nextMode.nextImplemented();
        } while (nextMode != AntiAliasingMode.DLSS_SUPER_RESOLUTION && !isModeSupported(nextMode));

        return nextMode;
    }

    private AntiAliasingMode resolveSupportedMode(AntiAliasingMode mode) {
        if (mode == AntiAliasingMode.DLSS_SUPER_RESOLUTION || mode.usesXessQualityControl() || isModeSupported(mode) || isNativeModeWaitingForVulkan(mode)) {
            return mode;
        }
        if (mode == AntiAliasingMode.FSR3_SUPER_RESOLUTION_FRAME_GENERATION
                && isModeSupported(AntiAliasingMode.FSR3_SUPER_RESOLUTION)) {
            return AntiAliasingMode.FSR3_SUPER_RESOLUTION;
        }
        return AntiAliasingMode.OFF;
    }

    private boolean isModeSupported(AntiAliasingMode mode) {
        return backend.supportsAll(requiredCapabilities(mode));
    }

    private boolean isNativeModeWaitingForVulkan(AntiAliasingMode mode) {
        return switch (mode) {
            case DLSS_SUPER_RESOLUTION -> DlssRuntime.instance().status() == DlssRuntimeStatus.VULKAN_DEVICE_MISSING;
            case FSR2_SUPER_RESOLUTION, FSR3_SUPER_RESOLUTION, FSR3_SUPER_RESOLUTION_FRAME_GENERATION ->
                    FsrRuntime.instance().status() == FsrRuntimeStatus.VULKAN_DEVICE_MISSING;
            default -> false;
        };
    }

    private static void recordGpuContext(RenderBackend backend) {
        try {
            GpuDevice device = RenderSystem.tryGetDevice();
            DeviceInfo deviceInfo = device == null ? null : device.getDeviceInfo();
            MetricsDiagnostics.infoOnce(
                    "environment.gpu",
                    "environment",
                    "gpu_context",
                    "backendDescription", RenderSystem.getBackendDescription(),
                    "backendType", backend.type(),
                    "backendAvailable", backend.isAvailable(),
                    "gpuDebuggingEnabled", device != null && device.isDebuggingEnabled(),
                    "deviceName", deviceInfo == null ? "unavailable" : deviceInfo.name(),
                    "vendorName", deviceInfo == null ? "unavailable" : deviceInfo.vendorName(),
                    "driverInfo", deviceInfo == null ? "unavailable" : deviceInfo.driverInfo(),
                    "deviceType", deviceInfo == null ? "unavailable" : deviceInfo.type(),
                    "deviceBackend", deviceInfo == null ? "unavailable" : deviceInfo.backendName(),
                    "timestampPeriod", deviceInfo == null ? 0.0f : deviceInfo.timestampPeriod(),
                    "deviceLimits", deviceInfo == null ? "unavailable" : deviceInfo.limits(),
                    "deviceFeatures", deviceInfo == null ? "unavailable" : deviceInfo.features(),
                    "deviceExtensions", deviceInfo == null ? List.of() : deviceInfo.underlyingExtensions(),
                    "hintsAndWorkarounds", deviceInfo == null ? "unavailable" : deviceInfo.hintsAndWorkarounds()
            );
        } catch (RuntimeException exception) {
            MetricsDiagnostics.error("environment", "gpu_context_failed", exception);
        }
    }

}
