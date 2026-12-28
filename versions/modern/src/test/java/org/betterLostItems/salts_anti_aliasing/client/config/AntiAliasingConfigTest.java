package org.betterLostItems.salts_anti_aliasing.client.config;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class AntiAliasingConfigTest {
    private static final Gson GSON = new Gson();

    @Test
    void defaultsUniversalSharpnessToZero() {
        AntiAliasingConfig config = new AntiAliasingConfig();
        config.sanitize();

        assertEquals(0.0f, config.sharpenStrength);
        assertEquals(RenderTuning.Sharpener.ADAPTIVE_CONTRAST, config.tuning.sharpener);
        assertEquals(AntiAliasingConfig.CURRENT_CONFIG_VERSION, config.configVersion);
    }

    @Test
    void defaultsMsaaAlphaToCoverageOffAndCopiesAnExplicitChoice() {
        AntiAliasingConfig config = new AntiAliasingConfig();
        config.sanitize();

        assertFalse(config.msaaAlphaToCoverage);

        config.msaaAlphaToCoverage = true;
        assertTrue(config.copy().msaaAlphaToCoverage);
    }

    @Test
    void oldConfigsWithoutTheMsaaOptionRemainOff() {
        AntiAliasingConfig config = GSON.fromJson("""
                {
                  "configVersion": 2,
                  "mode": "MSAA"
                }
                """, AntiAliasingConfig.class);

        config.sanitize();

        assertFalse(config.msaaAlphaToCoverage);
    }

    @Test
    void clampsUniversalSharpnessAcrossTheFullSliderRange() {
        AntiAliasingConfig config = new AntiAliasingConfig();
        config.sanitize();

        config.sharpenStrength = 2.0f;
        config.sanitize();
        assertEquals(1.0f, config.sharpenStrength);

        config.sharpenStrength = -1.0f;
        config.sanitize();
        assertEquals(0.0f, config.sharpenStrength);
    }

    @Test
    void preservesTheEightHundredPercentSsaaScale() {
        AntiAliasingConfig config = GSON.fromJson("""
                {
                  "mode": "SSAA",
                  "ssaaScaleLevel": "X800"
                }
                """, AntiAliasingConfig.class);

        config.sanitize();

        assertEquals(SsaaScaleLevel.X800, config.ssaaScaleLevel);
        assertEquals(8.0f, config.sceneRenderScale());
    }

    @Test
    void migratesFsrSharpnessIntoTheUniversalSetting() {
        AntiAliasingConfig config = GSON.fromJson("""
                {
                  "mode": "FSR3_SUPER_RESOLUTION",
                  "sharpenStrength": 0.25,
                  "fsrSharpness": 0.8
                }
                """, AntiAliasingConfig.class);

        config.sanitize();

        assertEquals(0.8f, config.sharpenStrength, 0.0001f);
        assertFalse(GSON.toJson(config).contains("fsrSharpness"));
    }

    @Test
    void mapsLegacyCombinedModeWithoutLosingItsSharpeningChoice() {
        AntiAliasingConfig config = GSON.fromJson("""
                {
                  "mode": "SMAA_NIS_SHARPEN",
                  "sharpenStrength": 0.6,
                  "fsrSharpness": 0.25
                }
                """, AntiAliasingConfig.class);

        config.sanitize();

        assertEquals(AntiAliasingMode.SMAA, config.mode);
        assertEquals(RenderTuning.Sharpener.NIS, config.tuning.sharpener);
        assertEquals(0.6f, config.sharpenStrength, 0.0001f);
    }

    @Test
    void migratesStandaloneNisAndKeepsLaterFilterChoices() {
        var config = GSON.fromJson("""
                {"mode":"NIS_SHARPEN", "sharpenStrength":0.25, "tuning":null}
                """, AntiAliasingConfig.class);
        config.sanitize();
        assertEquals(AntiAliasingMode.OFF, config.mode);
        assertEquals(0.25f, config.sharpenStrength);
        assertEquals(RenderTuning.Sharpener.NIS, config.copy().tuning.sharpener);

        config.mode = AntiAliasingMode.FXAA;
        for (var filter : RenderTuning.Sharpener.values()) {
            config.tuning.sharpener = filter;
            var reloaded = GSON.fromJson(GSON.toJson(config), AntiAliasingConfig.class);
            reloaded.sanitize();
            assertEquals(AntiAliasingMode.FXAA, reloaded.mode);
            assertEquals(filter, reloaded.tuning.sharpener);
            assertEquals(0.25f, reloaded.sharpenStrength);
        }
    }

    @Test
    void discardsTheOldUnusedGeneralDefaultForUnsharpenedModes() {
        AntiAliasingConfig config = GSON.fromJson("""
                {
                  "mode": "FXAA",
                  "sharpenStrength": 0.25,
                  "fsrSharpness": 0.25
                }
                """, AntiAliasingConfig.class);

        config.sanitize();

        assertEquals(0.0f, config.sharpenStrength);
    }

    @Test
    void preservesAUserSelectedLegacyValueAfterSwitchingModes() {
        AntiAliasingConfig config = GSON.fromJson("""
                {
                  "mode": "FXAA",
                  "sharpenStrength": 0.6,
                  "fsrSharpness": 0.25
                }
                """, AntiAliasingConfig.class);

        config.sanitize();

        assertEquals(0.6f, config.sharpenStrength, 0.0001f);
    }
}
