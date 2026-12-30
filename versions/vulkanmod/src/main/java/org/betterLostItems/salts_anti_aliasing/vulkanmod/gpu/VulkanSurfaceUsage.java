package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import static org.lwjgl.vulkan.VK10.*;

/** The FSR proxy needs all three usages. Ordinary VulkanMod retains its original contract. */
public record VulkanSurfaceUsage(int flags, boolean frameGeneration) {
    private static final int PROXY = VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT
            | VK_IMAGE_USAGE_TRANSFER_DST_BIT;

    public static VulkanSurfaceUsage negotiate(int original, int supported) {
        if ((original & supported) != original)
            throw new IllegalArgumentException("Surface does not support VulkanMod's requested swapchain usage");
        boolean proxy = (supported & PROXY) == PROXY;
        return new VulkanSurfaceUsage(original | (supported & PROXY), proxy);
    }
}
