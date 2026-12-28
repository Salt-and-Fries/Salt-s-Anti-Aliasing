package org.betterLostItems.salts_anti_aliasing.client.compat.iris;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.irisshaders.iris.shaderpack.option.OptionSet;
import net.irisshaders.iris.shaderpack.option.values.MutableOptionValues;
import net.irisshaders.iris.shaderpack.option.values.OptionValues;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;

/** Applies shader-pack AA overrides before Iris preprocesses the shaders. */
public final class IrisAaOptionValues extends MutableOptionValues {
    private static final Set<String> AA_SWITCHES = Set.of(
            "ANTI_ALIASING", "ANTIALIASING", "TEMPORAL_AA", "TAA", "FXAA", "SMAA", "MSAA", "SSAA", "DLAA",
            "ENABLE_TAA", "ENABLE_FXAA", "ENABLE_SMAA", "TAA_ENABLED", "FXAA_ENABLED", "SMAA_ENABLED");
    private static final Set<String> AA_SELECTORS = Set.of(
            "AA_TYPE", "AA_MODE", "AA_METHOD", "ANTI_ALIASING_MODE", "ANTIALIASING_MODE");
    private static final Set<String> OFF_VALUES = Set.of("OFF", "NONE", "DISABLED", "FALSE", "AA_OFF", "AA_NONE");

    private final Map<String, String> offValues;
    private final Map<String, String> savedValues;
    private final boolean suppressed;
    private boolean reloadAttempted;

    public IrisAaOptionValues(OptionSet options, Map<String, String> preferences, boolean suppress, String packName) {
        super(options, preferences);
        Map<String, String> overrides = new HashMap<>();
        options.getBooleanOptions().keySet().forEach(name -> {
            if (AA_SWITCHES.contains(name.toUpperCase(Locale.ROOT))) {
                overrides.put(name, "false");
            }
        });
        options.getStringOptions().forEach((name, option) -> {
            String offValue = offValue(name, option.getOption().getAllowedValues(), packName);
            if (offValue != null) {
                overrides.put(name, offValue);
            }
        });
        offValues = Map.copyOf(overrides);
        suppressed = suppress && !offValues.isEmpty();
        if (suppressed) {
            Map<String, String> original = new HashMap<>();
            offValues.keySet().forEach(name -> original.put(name, options.isBooleanOption(name)
                    ? Boolean.toString(getBooleanValueOrDefault(name)) : getStringValueOrDefault(name)));
            savedValues = Map.copyOf(original);
            addAll(offValues);
            SaltsAntiAliasing.LOGGER.info("Disabled Iris shader-pack anti-aliasing while Salt's AA is active: {}", offValues);
        } else {
            savedValues = Map.of();
        }
    }

    private static String offValue(String name, List<String> allowed, String packName) {
        String option = name.toUpperCase(Locale.ROOT);
        // These numeric values have defined meanings in Complementary and MakeUp Ultra Fast.
        String pack = packName.toLowerCase(Locale.ROOT);
        if (pack.startsWith("complementary")) {
            if (option.equals("TAA_DEFINE") && allowed.equals(List.of("-1", "0", "1"))) return "0";
            if (option.equals("FXAA_DEFINE") && allowed.equals(List.of("-1", "1"))) return "-1";
            if (option.equals("FXAA_STRENGTH") && allowed.containsAll(List.of("-1", "75", "100"))) return "-1";
        }
        if (pack.startsWith("makeup") && option.equals("AA_TYPE") && allowed.equals(List.of("0", "1", "2", "3"))) return "0";
        if (!AA_SWITCHES.contains(option) && !AA_SELECTORS.contains(option)) return null;
        return allowed.stream().filter(value -> OFF_VALUES.contains(value.toUpperCase(Locale.ROOT)))
                .findFirst().orElse(null);
    }

    public boolean isLocked(String name) {
        return suppressed && offValues.containsKey(name);
    }

    boolean shouldReload(boolean suppress) {
        if (offValues.isEmpty() || suppressed == suppress) {
            reloadAttempted = false;
            return false;
        }
        if (reloadAttempted) return false;
        reloadAttempted = true;
        return true;
    }

    @Override
    public MutableOptionValues mutableCopy() {
        // Iris uses copies for saving and for pending edits. Those need the player's preferences.
        MutableOptionValues preferences = super.mutableCopy();
        if (suppressed) preferences.addAll(savedValues);
        return preferences;
    }

    @Override
    public int getOptionsChanged() {
        // Iris reports this as the number of user changes to the quality profile.
        return suppressed ? mutableCopy().getOptionsChanged() : super.getOptionsChanged();
    }

    public static OptionValues preferences(OptionValues values) {
        return values instanceof IrisAaOptionValues aa && aa.suppressed ? aa.mutableCopy() : values;
    }
}
