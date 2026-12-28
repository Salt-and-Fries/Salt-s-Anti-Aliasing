package org.betterLostItems.salts_anti_aliasing.client.platform;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import net.fabricmc.loader.api.FabricLoader;

public final class LoaderAccess {
    private LoaderAccess() {}

    public static Path gameDir() { return FabricLoader.getInstance().getGameDir(); }
    public static Path configDir() { return FabricLoader.getInstance().getConfigDir(); }
    public static boolean isLoaded(String id) { return FabricLoader.getInstance().isModLoaded(id); }

    public static Optional<String> version(String id) {
        return FabricLoader.getInstance().getModContainer(id)
                .map(container -> container.getMetadata().getVersion().getFriendlyString());
    }

    public static List<String> mods() {
        return FabricLoader.getInstance().getAllMods().stream().map(container -> container.getMetadata())
                .map(mod -> mod.getId() + ":" + mod.getVersion().getFriendlyString()).toList();
    }
}
