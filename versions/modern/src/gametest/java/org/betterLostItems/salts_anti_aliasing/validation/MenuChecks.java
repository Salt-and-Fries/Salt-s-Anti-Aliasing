package org.betterLostItems.salts_anti_aliasing.validation;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.screens.Screen;
import org.betterLostItems.salts_anti_aliasing.client.gui.AntiAliasingConfigScreen;

final class MenuChecks {
    private MenuChecks() {}

    static void verify(ClientGameTestContext context) {
        boolean menu = FabricLoader.getInstance().isModLoaded("modmenu");
        if (Boolean.getBoolean("salts.validateModMenu") && !menu)
            throw new AssertionError("Mod Menu was requested but did not load");
        if (menu) {
            context.setScreen(ModMenuEntry::create);
            context.waitForScreen(AntiAliasingConfigScreen.class);
        }
        context.runOnClient(client -> {
            var screen = client.gui.screen();
            var setting = client.options.guiScale();
            int previous = setting.get();
            try {
                int wide = 0;
                for (int scale : new int[]{1, 2}) {
                    setting.set(scale);
                    client.resizeGui();
                    if (scale == 1) wide = screen.width;
                    if (scale == 2 && screen.width >= wide)
                        throw new AssertionError("GUI scale did not change screen width");
                    // GLFW identifies Tab by key. SDL supplies the shortcut key separately.
                    var tab = TestInput.tab();
                    screen.keyPressed(tab);
                    var first = screen.getCurrentFocusPath();
                    screen.keyPressed(tab);
                    var second = screen.getCurrentFocusPath();
                    if (first == null || second == null || first.equals(second))
                        throw new AssertionError("Tab did not advance AA settings focus at scale " + scale);
                }
            } finally {
                setting.set(previous);
                client.resizeGui();
            }
        });
        System.out.println("SALTS_MENU keyboard navigation at scales 1 and 2, modmenu=" + menu);
    }

    // Keep optional API descriptors off the class path of vanilla validation runs.
    private static final class ModMenuEntry {
        static Screen create() {
            return FabricLoader.getInstance().getEntrypointContainers("modmenu",
                            com.terraformersmc.modmenu.api.ModMenuApi.class).stream()
                    .filter(entry -> entry.getProvider().getMetadata().getId().equals("salts_anti_aliasing"))
                    .findFirst().orElseThrow().getEntrypoint().getModConfigScreenFactory().create(null);
        }
    }
}
