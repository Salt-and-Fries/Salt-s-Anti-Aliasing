package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.GpuFormat;

/** Minecraft assigns each texture and view immediately. Roll those assignments back even
 * when resize is invoked by the superclass constructor and never returns to our caller. */
final class OwnedTextureTarget extends TextureTarget {
    OwnedTextureTarget(String label, int width, int height, boolean depth, GpuFormat color) {
        super(label, width, height, depth, color);
    }

    @Override public void createBuffers(int width, int height) {
        VulkanTargetBudget.check(label, width, height, format.blockSize(), useDepth);
        TargetConstruction.allocate(() -> super.createBuffers(width, height), this::destroyBuffers);
    }

    @Override public void destroyBuffers() {
        super.destroyBuffers();
        width = height = 0;
    }
}
