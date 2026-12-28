package org.betterLostItems.salts_anti_aliasing.client.config;

import org.betterLostItems.salts_anti_aliasing.client.render.common.SettingsControls;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class LiveSettingsTest {
    @Test void publishesEachPreviewExactlyOnce(@TempDir Path dir) {
        var manager = new ConfigManager(dir.resolve("settings.json"));
        manager.load();
        var published = new ArrayList<AntiAliasingConfig>();
        var controls = new SettingsControls(manager) {
            public void editSettingsLive(Consumer<AntiAliasingConfig> editor) {
                manager.editLive(editor);
                published.add(manager.snapshot());
            }
        };
        controls.setSharpenStrength(.2f);
        controls.setSharpenStrength(.7f);
        controls.setMsaaSampleLevel(MsaaSampleLevel.X8);
        controls.setMsaaAlphaToCoverage(true);
        controls.saveSettings();
        assertEquals(4, published.size());
        assertEquals(.2f, published.get(0).sharpenStrength);
        assertEquals(.7f, published.get(1).sharpenStrength);
        assertFalse(published.get(0).sceneInputsChanged(published.get(1)));
        assertEquals(MsaaSampleLevel.X8, published.get(2).msaaSampleLevel);
        assertTrue(published.get(3).msaaAlphaToCoverage);
        manager.load();
        assertTrue(manager.snapshot().msaaAlphaToCoverage);
    }

    @Test void spatialResetPreservesStandaloneAndGlobalTuning() {
        var config = new AntiAliasingConfig();
        config.sanitize();
        config.mode = AntiAliasingMode.NIS_UPSCALE;
        config.tuning.taaHistoryWeight = .63f;
        config.tuning.taaJitterPhases = 8;
        config.tuning.entityMotion = false;
        config.tuning.spatialAa = RenderTuning.SpatialAa.TAA;
        config.tuning.smaaThreshold = .25f;
        config.sharpenStrength = .25f;
        MethodSettings.reset(config);
        config.mode = AntiAliasingMode.TAA;
        config.sanitize();
        assertEquals(.63f, config.tuning.taaHistoryWeight);
        assertEquals(8, config.tuning.taaJitterPhases);
        assertFalse(config.tuning.entityMotion);
        assertEquals(.25f, config.tuning.smaaThreshold);
        assertEquals(.25f, config.sharpenStrength);
    }

    @Test void estimatedAttachmentSizeUsesLongArithmetic() {
        var config = new AntiAliasingConfig();
        config.mode = AntiAliasingMode.SSAA;
        config.ssaaScaleLevel = SsaaScaleLevel.X800;
        var estimate = SceneBudget.estimate(config, 3840, 2160);
        assertEquals(4050L * 1024 * 1024, estimate.bytes());
        assertEquals(3840L * 2160 * 64, estimate.pixels());
    }
}
