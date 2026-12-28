package org.betterLostItems.salts_anti_aliasing.client.compat.iris;

import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.junit.jupiter.api.Test;

import static org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode.*;
import static org.junit.jupiter.api.Assertions.*;

class IrisAaSuppressionTest {
    @Test void repeatedTicksBadFramesRecoveryAndPackChanges() {
        var policy = new IrisAaSuppression();
        policy.update("one", TAA, frame(1, true));
        assertTrue(policy.active());
        for (int i = 0; i < 10; i++) policy.update("one", TAA, frame(2, false));
        assertTrue(policy.active());
        policy.update("one", TAA, frame(3, true));
        for (int i = 4; i <= 6; i++) policy.update("one", TAA, frame(i, false));
        assertFalse(policy.active());
        policy.update("one", TAA, frame(7, true));
        assertFalse(policy.active());
        policy.update("one", TAA, frame(8, true));
        policy.update("one", TAA, frame(9, true));
        assertTrue(policy.active());
        policy.update("two", TAA, frame(9, true));
        assertFalse(policy.active());
        policy.update("two", TAA, frame(10, true));
        assertTrue(policy.active());
        policy.update("two", OFF, frame(10, true));
        assertFalse(policy.active());
    }

    @Test void changingBetweenActiveModesDoesNotUnlockOrReloadThePack() {
        var policy = new IrisAaSuppression();
        policy.update("one", TAA, frame(1, true));
        policy.update("one", FXAA, frame(1, true)); // New setting, previous frame.
        assertTrue(policy.active());
        for (int i = 2; i <= 5; ++i) {
            var effective = i == 2 ? FXAA : OFF;
            policy.update("one", FXAA, new RenderingHealth.Outcome(i, FXAA, effective, 10, 10, 10, 10,
                    1, effective == FXAA, "", ""));
            assertEquals(i < 5, policy.active());
        }
        policy.update("one", OFF, frame(6, true));
        assertFalse(policy.active());
    }

    @Test void manualRetryAfterFourFailuresIsScopedToThatPack() {
        var reload = new IrisReload();
        for (int i = 0; i < 3; i++) {
            reload.failed("pack");
            for (int t = 0; t < (20 << i); t++)
                assertEquals(IrisReload.Action.WAIT, reload.tick("pack", true));
            assertEquals(IrisReload.Action.RETRY, reload.tick("pack", true));
        }
        reload.failed("pack");
        assertEquals(IrisReload.Action.NORMAL, reload.tick("pack", true));
        reload.requestRetry();
        assertEquals(IrisReload.Action.RETRY, reload.tick("pack", true));
        reload.succeeded();
        assertEquals(IrisReload.Action.NORMAL, reload.tick("pack", true));
        reload.failed("pack");
        reload.requestRetry();
        assertEquals(IrisReload.Action.NORMAL, reload.tick("another", true));
    }

    private static RenderingHealth.Outcome frame(long generation, boolean ok) {
        return new RenderingHealth.Outcome(generation, TAA, ok ? TAA : OFF, 10, 10, 10, 10, 1, ok, "", "");
    }
}
