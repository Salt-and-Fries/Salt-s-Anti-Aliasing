package org.betterLostItems.salts_anti_aliasing.client.gui;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.network.chat.Component;

abstract class AaDropdownWidget extends AbstractWidget {
    AaDropdownWidget(int width, int height) {
        super(0, 0, width, height, Component.empty());
    }

    protected abstract void drawDropdown(GuiGraphicsExtractor graphics, int mouseX, int mouseY);

    @Override
    protected void extractWidgetRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        drawDropdown(graphics, mouseX, mouseY);
    }
}
