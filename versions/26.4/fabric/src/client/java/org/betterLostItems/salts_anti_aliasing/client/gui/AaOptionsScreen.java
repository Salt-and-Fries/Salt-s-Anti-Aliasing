package org.betterLostItems.salts_anti_aliasing.client.gui;

import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.network.chat.Component;

/** Suppress hover below an expanded menu, keeping normal pointer input for the top layer. */
abstract class AaOptionsScreen extends OptionsSubScreen {
    AaOptionsScreen(Screen previous, Options options, Component title) {
        super(previous, options, title);
    }

    protected abstract AntiAliasingModeDropdownOverlay activeOverlay();

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        var overlay = activeOverlay();
        if (overlay == null) {
            super.extractRenderState(graphics);
            return;
        }
        if (getFocused() != null) clearFocus();
        graphics.extractWithoutMouse(() -> super.extractRenderState(graphics));
        overlay.extractRenderState(graphics);
    }
}
