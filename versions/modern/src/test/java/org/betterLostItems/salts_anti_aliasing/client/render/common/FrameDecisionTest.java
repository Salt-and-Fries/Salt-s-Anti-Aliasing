package org.betterLostItems.salts_anti_aliasing.client.render.common;

import org.betterLostItems.salts_anti_aliasing.client.config.*;
import org.betterLostItems.salts_anti_aliasing.client.render.api.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode.*;

class FrameDecisionTest {
    @AfterEach void clear() { RenderingHealth.clear(); }

    @Test void gatedConsumersObserveOnlyCurrentDeliveryAndRetainLatchedSetupFailure() {
        var mode = DLSS_SUPER_RESOLUTION;
        RenderingHealth.begin(mode, mode, 1280, 720);
        RenderingHealth.failure(mode, "failed allocation");
        for (int i = 0; i < 3; i++) {
            RenderingHealth.unavailable(mode);
            assertFalse(RenderingHealth.delivered(mode));
            assertEquals("failed allocation", RenderingHealth.finish().reason());
            RenderingHealth.begin(mode, mode, 1280, 720);
        }
        RenderingHealth.success(mode, 854, 480);
        assertTrue(RenderingHealth.delivered(mode));
        RenderingHealth.finish();
        assertFalse(RenderingHealth.delivered(mode));
    }

    @Test void abortedWorldCannotPublishAnEarlierSceneResolveOrAnOffFrame() {
        for (var mode : implementedModes()) {
            RenderingHealth.begin(mode, mode, 1280, 720);
            RenderingHealth.success(mode, 1280, 720);
            RenderingHealth.cancel();
            assertFalse(RenderingHealth.delivered(mode));
            var frame = RenderingHealth.finish();
            assertFalse(frame.success());
            assertEquals("world rendering cancelled", frame.reason());
            assertEquals(OFF, frame.effective());
        }
    }

    @Test void onlyCompletedFramesCanClaimSuccess() {
        for (var mode : implementedModes()) {
            var config = new AntiAliasingConfig();
            config.mode = mode;
            var decision = FrameDecision.resolve(config, 1921, 1081, m -> true);
            assertEquals(mode, decision.effective());
            RenderingHealth.begin(decision);
            RenderingHealth.secondaryFailure("hand");
            RenderingHealth.success(mode, 1281, 721);
            var first = RenderingHealth.finish();
            assertTrue(first.success());
            assertEquals("hand", first.secondaryFailure());
            RenderingHealth.begin(decision);
            RenderingHealth.failure(mode, "resize");
            RenderingHealth.success(mode, 1281, 721);
            var second = RenderingHealth.finish();
            assertTrue(second.generation() > first.generation());
            assertEquals("resize", second.reason());
            assertFalse(second.success());
            assertEquals(OFF, second.effective());
        }
    }

    @Test void interpolationRequiresACompletePresentationButRetainsDeliveredUpscaling() {
        var mode = FSR3_SUPER_RESOLUTION_FRAME_GENERATION;
        RenderingHealth.begin(mode, mode, 1920, 1080);
        RenderingHealth.success(mode, 1280, 720);
        RenderingHealth.frameGenerationSkipped("HUD-less capture");
        RenderingHealth.secondaryFailure("hand");
        var result = RenderingHealth.finish();
        assertFalse(result.success());
        assertEquals(FSR3_SUPER_RESOLUTION, result.effective());
        assertEquals("HUD-less capture", result.reason());
        assertEquals("hand", result.secondaryFailure());
        RenderingHealth.begin(mode, mode, 1920, 1080);
        RenderingHealth.frameGenerationSkipped("no capture");
        assertEquals(OFF, RenderingHealth.finish().effective());
        RenderingHealth.begin(mode, mode, 1920, 1080);
        RenderingHealth.success(mode, 1280, 720);
        assertTrue(RenderingHealth.finish().success());
    }

    @Test void surfaceFallbackDoesNotOverwritePreference() {
        var config = new AntiAliasingConfig();
        config.mode = FSR3_SUPER_RESOLUTION_FRAME_GENERATION;
        var pending = FrameDecision.resolve(config, 1920, 1080, mode -> false);
        assertEquals(OFF, pending.effective());
        var fallback = FrameDecision.resolve(config, 1920, 1080, mode -> !mode.usesFsrFrameGeneration());
        assertEquals(FSR3_SUPER_RESOLUTION, fallback.effective());
        assertTrue(config.mode.usesFsrFrameGeneration());
        var recovered = FrameDecision.resolve(config, 1920, 1080, mode -> true);
        assertEquals(config.mode, recovered.effective());
    }

    @Test void offCanStillHaveAnEnabledDisplayEffectFailure() {
        RenderingHealth.begin(OFF, OFF, 1280, 720);
        RenderingHealth.failure(OFF, "sharpen pipeline unavailable");
        assertFalse(RenderingHealth.finish().success());
        assertTrue(RenderingHealth.describe(OFF).contains("sharpen pipeline unavailable"));
        RenderingHealth.begin(OFF, OFF, 1280, 720);
        RenderingHealth.finish();
        assertEquals("Off - native scene", RenderingHealth.describe(OFF));
    }

    @Test void capabilitiesAreImmutableEvenWhenCallerRetainsTheSet() {
        var supplied = EnumSet.of(RenderCapability.INTERNAL_RESOLUTION);
        var pass = new RenderPassSpec("test", supplied, List.of(), List.of());
        supplied.clear();
        assertEquals(1, pass.requiredCapabilities().size());
        assertThrows(UnsupportedOperationException.class, () -> pass.requiredCapabilities().clear());
    }
}
