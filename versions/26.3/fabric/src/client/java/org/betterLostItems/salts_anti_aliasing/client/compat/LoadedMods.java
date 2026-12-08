package org.betterLostItems.salts_anti_aliasing.client.compat;

import net.fabricmc.loader.api.FabricLoader;
import net.irisshaders.iris.api.v0.IrisApi;

/**
 * Implements loaded mods behavior for Salt's Anti Aliasing. Compatibility glue code that cooperates
 * with optional mods without making them hard dependencies.
 */
public final class LoadedMods {
    private static final boolean SODIUM_LOADED = FabricLoader.getInstance().isModLoaded("sodium");
    private static final boolean IRIS_LOADED = FabricLoader.getInstance().isModLoaded("iris");
    private static final boolean IRIS_AA_SUPPORTED = FabricLoader.getInstance().getModContainer("iris")
            .map(mod -> mod.getMetadata().getVersion().getFriendlyString().split("\\+", 2)[0].equals("1.12.3"))
            .orElse(false);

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
