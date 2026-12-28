package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import java.util.EnumMap;

/** Render-thread cache of immutable layouts. These own no device resources. */
final class SaltPassLayouts {
    private static final EnumMap<GpuFormat, RenderPassLayout> SINGLE = new EnumMap<>(GpuFormat.class);
    private static final EnumMap<GpuFormat, EnumMap<GpuFormat, RenderPassLayout>> PAIRS = new EnumMap<>(GpuFormat.class);

    private SaltPassLayouts() {}

    static RenderPassLayout color(GpuFormat format) {
        return SINGLE.computeIfAbsent(format, key -> RenderPassLayout.simple("Salt's " + key, key));
    }

    static RenderPassLayout pair(GpuFormat color, GpuFormat other) {
        var row = PAIRS.computeIfAbsent(color, ignored -> new EnumMap<>(GpuFormat.class));
        var layout = row.get(other);
        if (layout == null) {
            layout = RenderPassLayout.simple("Salt's " + color + " / " + other, color, other);
            row.put(other, layout);
        }
        return layout;
    }
}
