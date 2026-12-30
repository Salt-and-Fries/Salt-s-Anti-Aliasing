package org.betterLostItems.salts_anti_aliasing.client.render.common;

import org.betterLostItems.salts_anti_aliasing.client.config.*;
import java.util.function.Consumer;

/** Every slider publishes its sanitized value. Screen close commits the preview to disk. */
public abstract class SettingsControls {
    protected final ConfigManager configManager;

    protected SettingsControls(ConfigManager manager) {
        this.configManager = manager;
    }

    public abstract void editSettingsLive(Consumer<AntiAliasingConfig> editor);

    public void editTuning(Consumer<RenderTuning> editor) {
        editSettingsLive(config -> editor.accept(config.tuning));
    }

    public void saveSettings() {
        configManager.save();
    }

    public float sharpenStrength() {
        return configManager.snapshot().sharpenStrength;
    }

    public float setSharpenStrength(float sharpenStrength) {
        editSettingsLive(config -> config.sharpenStrength = sharpenStrength);
        return sharpenStrength();
    }

    public MsaaSampleLevel msaaSampleLevel() {
        return configManager.snapshot().msaaSampleLevel;
    }

    public MsaaSampleLevel setMsaaSampleLevel(MsaaSampleLevel sampleLevel) {
        editSettingsLive(config -> config.msaaSampleLevel = sampleLevel);
        return msaaSampleLevel();
    }

    public boolean msaaAlphaToCoverage() {
        return configManager.snapshot().msaaAlphaToCoverage;
    }

    public boolean setMsaaAlphaToCoverage(boolean enabled) {
        editSettingsLive(config -> config.msaaAlphaToCoverage = enabled);
        return msaaAlphaToCoverage();
    }

    public SsaaScaleLevel ssaaScaleLevel() {
        return configManager.snapshot().ssaaScaleLevel;
    }

    public SsaaScaleLevel setSsaaScaleLevel(SsaaScaleLevel scaleLevel) {
        editSettingsLive(config -> config.ssaaScaleLevel = scaleLevel);
        return ssaaScaleLevel();
    }

    public NisUpscaleQualityPreset upscaleQualityPreset() {
        return configManager.snapshot().nisUpscaleQualityPreset;
    }

    public NisUpscaleQualityPreset setUpscaleQualityPreset(NisUpscaleQualityPreset preset) {
        editSettingsLive(config -> config.nisUpscaleQualityPreset = preset);
        return upscaleQualityPreset();
    }

    public DlssQualityPreset dlssQualityPreset() {
        return configManager.snapshot().dlssQualityPreset;
    }

    public DlssQualityPreset setDlssQualityPreset(DlssQualityPreset preset) {
        editSettingsLive(config -> config.dlssQualityPreset = preset);
        return dlssQualityPreset();
    }


    public SgsrQualityPreset sgsrQualityPreset() {
        var config = configManager.snapshot();
        return config.mode.usesSgsr2QualityControl() ? config.sgsr2QualityPreset : config.sgsr1QualityPreset;
    }
    public SgsrQualityPreset setSgsrQualityPreset(SgsrQualityPreset quality) {
        editSettingsLive(config -> {
            if (config.mode.usesSgsr2QualityControl()) config.sgsr2QualityPreset = quality;
            else config.sgsr1QualityPreset = quality;
        });
        return sgsrQualityPreset();
    }

    public XessQualityPreset xessQualityPreset() { return configManager.snapshot().xessQualityPreset; }
    public XessQualityPreset setXessQualityPreset(XessQualityPreset preset) {
        editSettingsLive(config -> config.xessQualityPreset = preset);
        return xessQualityPreset();
    }

    public FsrQualityPreset fsrQualityPreset() {
        return configManager.snapshot().fsrQualityPreset;
    }

    public FsrQualityPreset setFsrQualityPreset(FsrQualityPreset preset) {
        editSettingsLive(config -> config.fsrQualityPreset = preset);
        return fsrQualityPreset();
    }

}
