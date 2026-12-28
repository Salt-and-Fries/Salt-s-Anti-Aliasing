package org.betterLostItems.salts_anti_aliasing.client.config;

/** Reset the active method, leaving global sharpening, motion and hand options to Reset All. */
public final class MethodSettings {
    private MethodSettings() {}

    public static void reset(AntiAliasingConfig config) {
        var defaults = new AntiAliasingConfig();
        var tuning = config.tuning;
        tuning.debugView = RenderTuning.DebugView.NONE;
        config.debugViewsEnabled = false;
        for (var setting : NumericTuningSetting.forMode(config.mode, true)) {
            if (setting != NumericTuningSetting.DLSS_PARTICLE_ALPHA_THRESHOLD)
                setting.reset(tuning, defaults.tuning);
        }
        switch (config.mode) {
            case MSAA -> {
                config.msaaSampleLevel = defaults.msaaSampleLevel;
                config.msaaAlphaToCoverage = defaults.msaaAlphaToCoverage;
            }
            case SSAA -> {
                config.ssaaScaleLevel = defaults.ssaaScaleLevel;
                tuning.ssaaFilter = defaults.tuning.ssaaFilter;
                tuning.ssaaLinearLight = defaults.tuning.ssaaLinearLight;
            }
            case SMAA -> tuning.smaaQuality = defaults.tuning.smaaQuality;
            case TAA -> {
                tuning.taaHistoryFilter = defaults.tuning.taaHistoryFilter;
                tuning.taaJitterPhases = defaults.tuning.taaJitterPhases;
            }
            case SGSR1_UPSCALE -> {
                config.sgsr1QualityPreset = defaults.sgsr1QualityPreset;
                tuning.sgsr1EdgeDirection = defaults.tuning.sgsr1EdgeDirection;
            }
            case SGSR2_SUPER_RESOLUTION -> config.sgsr2QualityPreset = defaults.sgsr2QualityPreset;
            case XESS_SUPER_RESOLUTION -> config.xessQualityPreset = defaults.xessQualityPreset;
            case DLSS_SUPER_RESOLUTION -> {
                config.dlssQualityPreset = defaults.dlssQualityPreset;
                tuning.dlssModel = defaults.tuning.dlssModel;
                tuning.dlssColorInput = defaults.tuning.dlssColorInput;
            }
            case FSR2_SUPER_RESOLUTION, FSR3_SUPER_RESOLUTION, FSR3_SUPER_RESOLUTION_FRAME_GENERATION ->
                config.fsrQualityPreset = defaults.fsrQualityPreset;
            case NIS_UPSCALE, FSR1_UPSCALE -> config.nisUpscaleQualityPreset = defaults.nisUpscaleQualityPreset;
            default -> {}
        }
        if (config.mode.usesSpatialUpscaleQualityControl()) tuning.resetSpatialAa(defaults.tuning);
    }
}
