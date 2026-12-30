package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.GpuFormat;

/** Downsample on the GPU before the diagnostic copy, including at odd window sizes. */
public final class EdgeThumbnail {
    private EdgeThumbnail() {}

    public static RenderTarget capture(RenderTarget source, int stride) {
        if (stride == 1) return source;
        int width = Math.max(3, source.width / stride);
        int height = Math.max(3, source.height / stride);
        var target = new OwnedTextureTarget("Salt edge thumbnail", width, height, GpuFormat.RGBA8_UNORM, null);
        try {
            VulkanColorBlitter.blitColor(source, target);
            return target;
        } catch (RuntimeException | Error error) {
            target.destroyBuffers();
            throw error;
        }
    }
}
