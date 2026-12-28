package org.betterLostItems.salts_anti_aliasing.client.compat.iris;

import java.util.Optional;
import net.irisshaders.iris.gui.GuiUtil;
import net.irisshaders.iris.gui.element.widget.CommentedElementWidget;
import net.irisshaders.iris.shaderpack.option.menu.OptionMenuOptionElement;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ComponentPath;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.navigation.FocusNavigationEvent;
import net.minecraft.network.chat.Component;

public final class LockedAaOptionWidget extends CommentedElementWidget<OptionMenuOptionElement> {
    private static final Component OFF = Component.translatable("options.off");
    private static final Component EXPLANATION = Component.translatable("options.salts_anti_aliasing.iris.aa_locked");
    private final Component label;

    public LockedAaOptionWidget(OptionMenuOptionElement element) {
        super(element);
        Component translated = GuiUtil.translateOrDefault(Component.literal(element.optionId), "option." + element.optionId);
        label = Component.literal(ChatFormatting.stripFormatting(translated.getString()));
    }

    @Override
    public void render(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float tickDelta, boolean hovered) {
        int x = bounds.position().x();
        int y = bounds.position().y();
        int width = bounds.width();
        Font font = Minecraft.getInstance().font;
        int valueWidth = font.width(OFF);
        int textY = y + (bounds.height() - font.lineHeight) / 2;
        GuiUtil.drawButton(graphics, x, y, width, bounds.height(), false, true);
        graphics.text(font, GuiUtil.shortenText(font, label.copy(), Math.max(0, width - valueWidth - 18)),
                x + 6, textY, 0xFFA0A0A0);
        graphics.text(font, OFF, x + width - valueWidth - 6, textY, 0xFFA0A0A0);
    }

    @Override
    public ComponentPath nextFocusPath(FocusNavigationEvent event) {
        return null;
    }

    @Override
    public Optional<Component> getCommentTitle() {
        return Optional.of(label);
    }

    @Override
    public Optional<Component> getCommentBody() {
        return Optional.of(EXPLANATION);
    }
}
