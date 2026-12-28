package org.betterLostItems.salts_anti_aliasing.client.compat;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.betterLostItems.salts_anti_aliasing.client.compat.iris.IrisMixinPlugin;
import org.junit.jupiter.api.Test;

class IrisCompatibilityTest {
    @Test
    void selectsPipelineHooksForSupportedIrisBuilds() {
        assertTrue(IrisCompatibility.supports("26.3", "1.12.3"));
        assertTrue(IrisCompatibility.supports("26.3", "1.12.3+mc26.3"));
        assertTrue(IrisCompatibility.supports("26.4", "1.12.4+mc26.4"));
        assertTrue(IrisCompatibility.supports("26.4", "1.12.5+mc26.4.1"));
        assertTrue(IrisCompatibility.supports("26.4.1", "1.12.5+mc26.4.1"));
        assertTrue(IrisMixinPlugin.mixinsFor(true).contains("IrisMixin"));
    }

    @Test
    void rejectsUnknownOrMismatchedPipelines() {
        assertFalse(IrisCompatibility.supports("26.3", "1.12.5+mc26.4.1"));
        assertFalse(IrisCompatibility.supports("26.4.1", "1.12.4+mc26.4"));
        assertFalse(IrisCompatibility.supports("26.4.1", "1.12.5+mc26.3"));
        assertFalse(IrisCompatibility.supports("26.4.1", "1.12.6+mc26.4.1"));
        assertFalse(IrisCompatibility.supports("", "1.12.5+mc26.4.1"));
        assertTrue(IrisMixinPlugin.mixinsFor(false).isEmpty());
    }
}
