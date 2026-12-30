package org.betterLostItems.salts_anti_aliasing.client.platform;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.FMLPaths;

// The Mixin plugin can run before the late ModList singleton exists.
public final class LoaderAccess {
    private LoaderAccess() {}

    public static Path gameDir() { return FMLPaths.GAMEDIR.get(); }
    public static Path configDir() { return FMLPaths.CONFIGDIR.get(); }
    public static boolean isLoaded(String id) { return version(id).isPresent(); }

    public static Optional<String> version(String id) {
        return FMLLoader.getCurrent().getLoadingModList().getMods().stream()
                .filter(mod -> mod.getModId().equals(id)).map(mod -> mod.getVersion().toString()).findFirst();
    }

    public static List<String> mods() {
        return FMLLoader.getCurrent().getLoadingModList().getMods().stream()
                .map(mod -> mod.getModId() + ":" + mod.getVersion()).toList();
    }
}
