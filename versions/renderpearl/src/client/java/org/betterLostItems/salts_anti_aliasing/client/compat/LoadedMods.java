package org.betterLostItems.salts_anti_aliasing.client.compat;

import org.betterLostItems.salts_anti_aliasing.client.platform.LoaderAccess;
import net.irisshaders.iris.api.v0.IrisApi;

/**
 * Implements loaded mods behavior for Salt's Anti Aliasing. Compatibility glue code that cooperates
 * with optional mods without making them hard dependencies.
 */
public final class LoadedMods {
    private static final boolean SODIUM_LOADED = LoaderAccess.isLoaded("sodium");
    private static final boolean IRIS_LOADED = LoaderAccess.isLoaded("iris");
    private static final boolean IRIS_AA_SUPPORTED = LoaderAccess.version("iris")
            .filter(LoadedMods::supportsIris)
            .isPresent();

    private static boolean supportsIris(String version) {
        // The two pipeline integrations target different RenderPearl APIs.
        String game = LoaderAccess.version("minecraft").orElseThrow();
        return switch (game) {
            case "26.3" -> version.equals("1.12.3") || version.startsWith("1.12.3+");
            case "26.4" -> version.equals("1.12.4+mc26.4");
            default -> false;
        };
    }

    /**
     * Creates a loaded mods instance with the collaborators or initial state supplied by the
     * caller.
     */
    private LoadedMods() {
    }

    /**
     * Handles sodium loaded as part of the anti-aliasing render, configuration, or compatibility
     * flow.
     * @return whether the operation or state is enabled
     */
    public static boolean sodiumLoaded() {
        return SODIUM_LOADED;
    }

    public static boolean irisAaSupported() {
        return IRIS_AA_SUPPORTED;
    }

    public static boolean irisShaderPackActive() {
        return IRIS_LOADED && IrisApi.getInstance().isShaderPackInUse();
    }
}
