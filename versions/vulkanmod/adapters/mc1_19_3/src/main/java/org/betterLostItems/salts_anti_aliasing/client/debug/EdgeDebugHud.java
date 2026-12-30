package org.betterLostItems.salts_anti_aliasing.client.debug;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import com.mojang.blaze3d.vertex.PoseStack;
import org.betterLostItems.salts_anti_aliasing.client.gui.LegacyGraphics;
import org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderRuntime;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Draws the current edge-debug summary into Minecraft's HUD layer when debug views are enabled.
 */
public final class EdgeDebugHud {
    private static final int BOX_PADDING = 6;
    private static final int RIGHT_MARGIN = 8;
    private static final int BOTTOM_MARGIN = 52;
    private static final int BACKGROUND_COLOR = 0x90000000;
    private static final int TITLE_COLOR = 0xFFFFFFFF;
    private static final int TEXT_COLOR = 0xFFD0D0D0;

    /**
     * Creates a edge debug hud instance with the collaborators or initial state supplied by the
     * caller.
     */
    private EdgeDebugHud() {
    }

    /**
     * Handles render as part of the anti-aliasing render, configuration, or compatibility flow.
     * @param graphics graphics value supplied by the caller or Minecraft callback
     * @param deltaTracker Minecraft frame delta object for the render callback being intercepted
     */
    public static void render(PoseStack pose, float tick) {
        var graphics = new LegacyGraphics(pose);
        RenderRuntime runtime = SaltsAntiAliasingClient.runtimeOrNull();
        Minecraft minecraft = Minecraft.getInstance();
        if (runtime == null || !runtime.debugViewsEnabled() || minecraft.level == null) {
            return;
        }

        Font font = minecraft.font;
        EdgeDebugStats stats = runtime.edgeDebugStats();
        List<String> lines = new ArrayList<>();
        lines.add("Edge Debug");
        lines.add("Mode: " + stats.mode().displayName());
        if (stats.available()) {
            lines.add(stats.edgeCoverage() == 0 ? "No edges detected" : "Edge smoothness: " + stats.qualityScore() + "/100");
            lines.add("Coverage: " + percent(stats.edgeCoverage()));
            lines.add("Harsh: " + percent(stats.harshEdgeRatio()));
            lines.add("Smooth: " + percent(stats.smoothTransitionRatio()));
        } else {
            lines.add("Analyzing...");
        }

        int lineHeight = font.lineHeight + 2;
        int maxWidth = 0;
        for (String line : lines) {
            maxWidth = Math.max(maxWidth, font.width(line));
        }

        int boxWidth = maxWidth + BOX_PADDING * 2;
        int boxHeight = lines.size() * lineHeight + BOX_PADDING * 2 - 2;
        int x = graphics.guiWidth() - boxWidth - RIGHT_MARGIN;
        int y = graphics.guiHeight() - boxHeight - BOTTOM_MARGIN;
        graphics.fill(x, y, x + boxWidth, y + boxHeight, BACKGROUND_COLOR);

        for (int i = 0; i < lines.size(); i++) {
            int color = i == 0 ? TITLE_COLOR : TEXT_COLOR;
            graphics.drawString(font, lines.get(i), x + BOX_PADDING, y + BOX_PADDING + i * lineHeight, color, true);
        }
    }

    /**
     * Handles percent as part of the anti-aliasing render, configuration, or compatibility flow.
     * @param value value supplied by the caller or Minecraft callback
     * @return percentage string clamped for HUD display
     */
    private static String percent(float value) {
        return String.format(Locale.US, "%.1f%%", value * 100.0f);
    }
}
