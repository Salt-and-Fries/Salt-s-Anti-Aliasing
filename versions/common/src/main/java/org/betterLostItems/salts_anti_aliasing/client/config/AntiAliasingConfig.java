package org.betterLostItems.salts_anti_aliasing.client.config;

import com.google.gson.annotations.SerializedName;

/**
 * Mutable configuration object persisted to disk and copied before render code reads it, keeping
 * live edits isolated from stored defaults.
 */
public final class AntiAliasingConfig {
    public static final int CURRENT_CONFIG_VERSION = 3;
    public static final float MIN_SHARPEN_STRENGTH = 0.0f;
    public static final float MAX_SHARPEN_STRENGTH = 1.0f;
    public static final float DEFAULT_SHARPEN_STRENGTH = 0.0f;
    public static final boolean DEFAULT_MSAA_ALPHA_TO_COVERAGE = false;
    private static final float LEGACY_DEFAULT_SHARPEN_STRENGTH = 0.25f;

    public Integer configVersion;
    public AntiAliasingMode mode = AntiAliasingMode.OFF;
    /** Kept for migration and round trips. Method-specific presets set the actual size. */
    public QualityPreset qualityPreset = QualityPreset.MEDIUM;
    public float sharpenStrength = DEFAULT_SHARPEN_STRENGTH;
    public MsaaSampleLevel msaaSampleLevel = MsaaSampleLevel.defaultLevel();
    public boolean msaaAlphaToCoverage = DEFAULT_MSAA_ALPHA_TO_COVERAGE;
    public SsaaScaleLevel ssaaScaleLevel = SsaaScaleLevel.defaultLevel();
    public NisUpscaleQualityPreset nisUpscaleQualityPreset = NisUpscaleQualityPreset.defaultPreset();
    public DlssQualityPreset dlssQualityPreset = DlssQualityPreset.defaultPreset();
    public SgsrQualityPreset sgsr1QualityPreset = SgsrQualityPreset.defaultPreset();
    public SgsrQualityPreset sgsr2QualityPreset = SgsrQualityPreset.defaultPreset();
    public XessQualityPreset xessQualityPreset = XessQualityPreset.defaultPreset();
    public FsrQualityPreset fsrQualityPreset = FsrQualityPreset.defaultPreset();
    /** Historical preference. Native modes always use the output dimensions. */
    public float internalResolutionScale = 1.0f;
    public RenderTuning tuning = new RenderTuning();
    @SerializedName("fsrSharpness")
    private Float legacyFsrSharpness;
    public boolean keepHudAtNativeResolution = true;
    public boolean debugViewsEnabled = false;
    public boolean recordMetrics = false;
    public String dlssBridgePath = "";
    public String dlssPluginPath = "";
    public String dlssLogPath = "";
    public int dlssApplicationId = 0;
    public String fsrBridgePath = "";
    public String fsrRuntimePath = "";
    public String fsrLogPath = "";

    /**
     * Creates an independent mutable copy so callers can inspect or edit configuration without
     * mutating the live instance unexpectedly.
     * @return an independent copy of the current object
     */
    public AntiAliasingConfig copy() {
        AntiAliasingConfig copy = new AntiAliasingConfig();
        copy.configVersion = configVersion;
        copy.mode = mode;
        copy.qualityPreset = qualityPreset;
        copy.sharpenStrength = sharpenStrength;
        copy.msaaSampleLevel = msaaSampleLevel;
        copy.msaaAlphaToCoverage = msaaAlphaToCoverage;
        copy.ssaaScaleLevel = ssaaScaleLevel;
        copy.nisUpscaleQualityPreset = nisUpscaleQualityPreset;
        copy.dlssQualityPreset = dlssQualityPreset;
        copy.sgsr1QualityPreset = sgsr1QualityPreset;
        copy.sgsr2QualityPreset = sgsr2QualityPreset;
        copy.xessQualityPreset = xessQualityPreset;
        copy.fsrQualityPreset = fsrQualityPreset;
        copy.internalResolutionScale = internalResolutionScale;
        copy.tuning = tuning == null ? new RenderTuning() : tuning.copy();
        copy.keepHudAtNativeResolution = keepHudAtNativeResolution;
        copy.debugViewsEnabled = debugViewsEnabled;
        copy.recordMetrics = recordMetrics;
        copy.dlssBridgePath = dlssBridgePath;
        copy.dlssPluginPath = dlssPluginPath;
        copy.dlssLogPath = dlssLogPath;
        copy.dlssApplicationId = dlssApplicationId;
        copy.fsrBridgePath = fsrBridgePath;
        copy.fsrRuntimePath = fsrRuntimePath;
        copy.fsrLogPath = fsrLogPath;
        return copy;
    }

    /**
     * Normalizes deserialized or edited values so invalid config cannot leak into render-target
     * sizing or pass planning.
     */
    public void sanitize() {
        migrateLegacyConfig();
        mode = AntiAliasingMode.clampImplemented(mode);
        if (qualityPreset == null) {
            qualityPreset = QualityPreset.MEDIUM;
        }
        msaaSampleLevel = MsaaSampleLevel.clamp(msaaSampleLevel);
        ssaaScaleLevel = SsaaScaleLevel.clamp(ssaaScaleLevel);
        nisUpscaleQualityPreset = NisUpscaleQualityPreset.clamp(nisUpscaleQualityPreset);
        dlssQualityPreset = DlssQualityPreset.clamp(dlssQualityPreset);
        sgsr1QualityPreset = SgsrQualityPreset.clamp(sgsr1QualityPreset);
        sgsr2QualityPreset = SgsrQualityPreset.clamp(sgsr2QualityPreset);
        xessQualityPreset = XessQualityPreset.clamp(xessQualityPreset);
        fsrQualityPreset = FsrQualityPreset.clamp(fsrQualityPreset);
        keepHudAtNativeResolution = true;
        sharpenStrength = clamp(sharpenStrength, MIN_SHARPEN_STRENGTH, MAX_SHARPEN_STRENGTH);
        internalResolutionScale = clamp(internalResolutionScale, 0.5f, 1.0f);
        if (tuning == null) tuning = new RenderTuning();
        tuning.sanitize();
        if (mode.usesSpatialUpscaleQualityControl() && !usesTaa() && tuning.debugView != RenderTuning.DebugView.EDGES)
            tuning.debugView = RenderTuning.DebugView.NONE;
        if ((mode == AntiAliasingMode.DLSS_SUPER_RESOLUTION || mode.usesXessQualityControl() || mode.usesSgsr2QualityControl())
                && tuning.debugView == RenderTuning.DebugView.REACTIVE_MASK) {
            tuning.debugView = RenderTuning.DebugView.NONE;
        }
        if (debugViewsEnabled && tuning.debugView == RenderTuning.DebugView.NONE)
            tuning.debugView = RenderTuning.DebugView.EDGES;
        debugViewsEnabled = tuning.debugView == RenderTuning.DebugView.EDGES;
        dlssBridgePath = sanitizePath(dlssBridgePath);
        dlssPluginPath = sanitizePath(dlssPluginPath);
        dlssLogPath = sanitizePath(dlssLogPath);
        dlssApplicationId = Math.max(0, dlssApplicationId);
        fsrBridgePath = sanitizePath(fsrBridgePath);
        fsrRuntimePath = sanitizePath(fsrRuntimePath);
        fsrLogPath = sanitizePath(fsrLogPath);
        legacyFsrSharpness = null;
        configVersion = CURRENT_CONFIG_VERSION;
    }

    /**
     * Reports whether the current mode needs a separate internal-resolution render target before
     * presenting to the native output.
     * @return whether this object requires the described render path
     */
    public boolean usesInternalResolutionPath() {
        return mode == AntiAliasingMode.SSAA || mode.usesDedicatedUpscalePass();
    }

    /**
     * Returns the resolution multiplier used for the 3D scene before final resolve or upscale
     * passes run.
     * @return render-scale multiplier used for the 3D scene
     */
    public float sceneRenderScale() {
        return inputScale() * (spatialAa() == RenderTuning.SpatialAa.SSAA ? tuning.spatialSsaaScale.scaleFactor() : 1f);
    }

    /** Only spatial upscalers consume the stored pre-AA selection. */
    public RenderTuning.SpatialAa spatialAa() {
        return mode.usesSpatialUpscaleQualityControl() ? tuning.spatialAa : RenderTuning.SpatialAa.OFF;
    }

    public boolean usesTaa() {
        return mode == AntiAliasingMode.TAA || spatialAa() == RenderTuning.SpatialAa.TAA;
    }

    public boolean usesHistoryBuffers() {
        return mode.usesHistoryBuffers() || usesTaa();
    }

    public boolean usesSceneMsaa() {
        return mode == AntiAliasingMode.MSAA || spatialAa() == RenderTuning.SpatialAa.MSAA;
    }

    public MsaaSampleLevel sceneSamples() {
        return spatialAa() == RenderTuning.SpatialAa.MSAA ? tuning.spatialMsaaSamples : msaaSampleLevel;
    }

    public boolean sceneAlphaToCoverage() {
        return spatialAa() == RenderTuning.SpatialAa.MSAA ? tuning.spatialAlphaToCoverage : msaaAlphaToCoverage;
    }

    /** Changes that require rechecking the scene attachments and invalidating temporal state. */
    public boolean sceneInputsChanged(AntiAliasingConfig next) {
        return mode != next.mode || spatialAa() != next.spatialAa()
                || (usesSceneMsaa() && (sceneSamples() != next.sceneSamples()
                        || sceneAlphaToCoverage() != next.sceneAlphaToCoverage()))
                || inputScale() != next.inputScale() || sceneRenderScale() != next.sceneRenderScale();
    }

    public int inputDimension(int output) {
        return Math.max(1, Math.round(output * inputScale()));
    }

    /** Round the upscaler's input first so switching pre-AA never changes the quality preset's dimensions. */
    public int sceneDimension(int output) {
        int input = inputDimension(output);
        return spatialAa() == RenderTuning.SpatialAa.SSAA ? Math.round(input * tuning.spatialSsaaScale.scaleFactor()) : input;
    }

    public float inputScale() {
        return switch (mode) {
            case SSAA -> ssaaScaleLevel.scaleFactor();
            // Planning estimate only; the DLSS controller uses NVIDIA's actual optimal size.
            case DLSS_SUPER_RESOLUTION -> switch (dlssQualityPreset) {
                case DLAA -> 1.0f;
                case QUALITY -> 2.0f / 3.0f;
                case BALANCED -> 0.58f;
                case ULTRA_PERFORMANCE -> 1.0f / 3.0f;
                default -> 0.5f;
            };
            case SGSR1_UPSCALE -> sgsr1QualityPreset.scaleFactor();
            case SGSR2_SUPER_RESOLUTION -> sgsr2QualityPreset.scaleFactor();
            case XESS_SUPER_RESOLUTION -> xessQualityPreset.scaleFactor();
            case FSR2_SUPER_RESOLUTION, FSR3_SUPER_RESOLUTION, FSR3_SUPER_RESOLUTION_FRAME_GENERATION ->
                    fsrQualityPreset.scaleFactor();
            case NIS_UPSCALE, FSR1_UPSCALE, FSR1_RCAS -> nisUpscaleQualityPreset.scaleFactor();
            default -> 1f;
        };
    }

    boolean needsMigration() {
        return configVersion == null || configVersion < CURRENT_CONFIG_VERSION;
    }

    private void migrateLegacyConfig() {
        // Restore the named filter before the old combined mode becomes Off or SMAA.
        if (mode == AntiAliasingMode.NIS_SHARPEN || mode == AntiAliasingMode.SMAA_NIS_SHARPEN) {
            if (tuning == null) tuning = new RenderTuning();
            tuning.sharpener = RenderTuning.Sharpener.NIS;
        }
        // Version 2 already migrated sharpening. Do not reinterpret a saved 25% choice as a
        // legacy default when upgrading to the richer version 3 configuration.
        if (configVersion != null && configVersion >= 2) {
            mode = AntiAliasingMode.migrateLegacy(mode);
            return;
        }

        AntiAliasingMode legacyMode = mode;
        if (legacyMode != null && legacyMode.usesFsrQualityControl()) {
            sharpenStrength = legacyFsrSharpness == null
                    ? DEFAULT_SHARPEN_STRENGTH
                    : legacyFsrSharpness;
        } else if (legacyMode != AntiAliasingMode.NIS_SHARPEN
                && legacyMode != AntiAliasingMode.SMAA_NIS_SHARPEN
                && legacyMode != AntiAliasingMode.FSR1_RCAS
                && Float.compare(sharpenStrength, LEGACY_DEFAULT_SHARPEN_STRENGTH) == 0) {
            // The old untouched 25% general default was inactive for these modes, not a universal choice.
            sharpenStrength = DEFAULT_SHARPEN_STRENGTH;
        }

        mode = AntiAliasingMode.migrateLegacy(legacyMode);
    }

    /**
     * Clamps the supplied value to an inclusive range before it can affect rendering or persisted configuration.
     * @param value value supplied by the caller or Minecraft callback
     * @param min min value supplied by the caller or Minecraft callback
     * @param max max value supplied by the caller or Minecraft callback
     * @return value clamped to the supported range
     */
    private static float clamp(float value, float min, float max) {
        if (Float.isNaN(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static String sanitizePath(String value) {
        return value == null ? "" : value.trim();
    }
}
