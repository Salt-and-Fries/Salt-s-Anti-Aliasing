package org.betterLostItems.salts_anti_aliasing.client.compat.iris;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import net.irisshaders.iris.shaderpack.include.AbsolutePackPath;
import net.irisshaders.iris.shaderpack.option.BooleanOption;
import net.irisshaders.iris.shaderpack.option.OptionLocation;
import net.irisshaders.iris.shaderpack.option.OptionSet;
import net.irisshaders.iris.shaderpack.option.OptionType;
import net.irisshaders.iris.shaderpack.option.StringOption;
import org.junit.jupiter.api.Test;

class IrisAaOptionValuesTest {
    private static final OptionLocation LOCATION = new OptionLocation(AbsolutePackPath.fromAbsolutePath("/settings.glsl"), 1);

    @Test
    void appliesRecognizedOffValuesAndPreservesPlayerPreferences() {
        OptionSet.Builder options = OptionSet.builder();
        options.addBooleanOption(LOCATION, new BooleanOption(OptionType.DEFINE, "TAA", "", false));
        options.addBooleanOption(LOCATION, new BooleanOption(OptionType.DEFINE, "BLOOM", "", true));
        options.addStringOption(LOCATION, StringOption.create(OptionType.DEFINE, "TAA_DEFINE", "[-1 0 1]", "-1"));
        options.addStringOption(LOCATION, StringOption.create(OptionType.DEFINE, "FXAA_DEFINE", "[-1 1]", "1"));
        options.addStringOption(LOCATION, StringOption.create(OptionType.DEFINE, "FXAA_STRENGTH", "[-1 25 75 100]", "75"));
        options.addStringOption(LOCATION, StringOption.create(OptionType.DEFINE, "AA_MODE", "[OFF TAA]", "TAA"));
        IrisAaOptionValues values = new IrisAaOptionValues(options.build(), Map.of(
                "TAA", "true", "TAA_DEFINE", "1", "FXAA_STRENGTH", "100"), true, "ComplementaryReimagined_r5.10.1.zip");

        assertTrue(values.isLocked("TAA"));
        assertTrue(values.isLocked("TAA_DEFINE"));
        assertTrue(values.isLocked("FXAA_DEFINE"));
        assertFalse(values.getBooleanValueOrDefault("TAA"));
        assertEquals("0", values.getStringValueOrDefault("TAA_DEFINE"));
        assertEquals("-1", values.getStringValueOrDefault("FXAA_DEFINE"));
        assertEquals("-1", values.getStringValueOrDefault("FXAA_STRENGTH"));
        assertEquals("OFF", values.getStringValueOrDefault("AA_MODE"));
        assertFalse(values.isLocked("BLOOM"));

        values.addAll(Map.of("BLOOM", "false"));
        var preferences = values.mutableCopy();
        assertTrue(preferences.getBooleanValueOrDefault("TAA"));
        assertEquals("1", preferences.getStringValueOrDefault("TAA_DEFINE"));
        assertEquals("1", preferences.getStringValueOrDefault("FXAA_DEFINE"));
        assertEquals("100", preferences.getStringValueOrDefault("FXAA_STRENGTH"));
        assertEquals("TAA", preferences.getStringValueOrDefault("AA_MODE"));
        assertFalse(preferences.getBooleanValueOrDefault("BLOOM"));
    }

    @Test
    void skipsAmbiguousModesAndOnlyReloadsWhenSuppressionChanges() {
        OptionSet.Builder options = OptionSet.builder();
        options.addStringOption(LOCATION, StringOption.create(OptionType.DEFINE, "AA_MODE", "[0 1 2]", "2"));
        IrisAaOptionValues ambiguous = new IrisAaOptionValues(options.build(), Map.of(), true, "Custom.zip");
        assertEquals("2", ambiguous.getStringValueOrDefault("AA_MODE"));
        assertFalse(ambiguous.isLocked("AA_MODE"));
        assertFalse(ambiguous.shouldReload(false));

        options.addStringOption(LOCATION, StringOption.create(OptionType.DEFINE, "AA_TYPE", "[0 1 2 3]", "2"));
        IrisAaOptionValues custom = new IrisAaOptionValues(options.build(), Map.of(), true, "Unknown.zip");
        assertEquals("2", custom.getStringValueOrDefault("AA_TYPE"));
        assertFalse(custom.isLocked("AA_TYPE"));
        assertTrue(new IrisAaOptionValues(options.build(), Map.of(), true, "MakeUp-UltraFast.zip").isLocked("AA_TYPE"));
        IrisAaOptionValues unlocked = new IrisAaOptionValues(options.build(), Map.of(), false, "MakeUp-UltraFast.zip");
        assertEquals("2", unlocked.getStringValueOrDefault("AA_TYPE"));
        assertFalse(unlocked.isLocked("AA_TYPE"));
        assertFalse(unlocked.shouldReload(false));
        assertTrue(unlocked.shouldReload(true));
        assertFalse(unlocked.shouldReload(true));
        assertFalse(unlocked.shouldReload(false));
        assertTrue(unlocked.shouldReload(true));
    }
}
