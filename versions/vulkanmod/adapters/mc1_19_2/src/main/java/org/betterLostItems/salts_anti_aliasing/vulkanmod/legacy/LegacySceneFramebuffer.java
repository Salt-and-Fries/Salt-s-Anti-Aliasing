package org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy;

import net.vulkanmod.vulkan.Framebuffer;
import net.vulkanmod.vulkan.texture.VulkanImage;

import static org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM;

/** VulkanMod 0.3 allocates color before depth. Its normal cleanUp requires both images. */
public final class LegacySceneFramebuffer extends Framebuffer {
    public LegacySceneFramebuffer(int width, int height) {
        super(width, height, VK_FORMAT_R8G8B8A8_UNORM, false);
    }

    @Override protected void createDepthResources(boolean linear) {
        try {
            super.createDepthResources(linear);
        } catch (RuntimeException | Error failure) {
            releasePartial(getDepthAttachment(), failure);
            releasePartial(getColorAttachment(), failure);
            throw failure;
        }
    }

    private static void releasePartial(VulkanImage image, Throwable failure) {
        if (image == null) return;
        try { image.free(); }
        catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
    }
}
