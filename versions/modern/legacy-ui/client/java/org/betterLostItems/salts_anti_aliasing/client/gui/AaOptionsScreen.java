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
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        var overlay = activeOverlay();
        if (overlay == null) {
            super.extractRenderState(graphics, mouseX, mouseY, partialTick);
            return;
        }
        if (getFocused() != null) clearFocus();
        super.extractRenderState(graphics, Integer.MIN_VALUE / 2, Integer.MIN_VALUE / 2, partialTick);
        overlay.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }
}
