package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.betterLostItems.salts_anti_aliasing.client.config.SceneBudget;

/** Sample only during allocation, using the backend's allocator and its existing extension support. */
final class VulkanTargetBudget {
    private VulkanTargetBudget() {}

    static void check(String label, int width, int height, int colorBytes, boolean depth) {
        var device = VulkanSceneMsaaController.vulkanDevice();
        long pixels = (long) width * height * VulkanMsaaState.currentTextureSampleCount();
        long largestImage = pixels * Math.max(colorBytes, depth ? 4 : 0);
        var request = new SceneBudget(pixels, pixels * (colorBytes + (depth ? 4 : 0)));
        var budget = VulkanHeapBudget.read(device.vkDevice(), device.vma());
        if (budget.impossible(largestImage))
            throw new ImageTooLarge(label + " exceeds the largest Vulkan heap. " + request.describe());
        budget.warnIfTight(label, request);
    }

    static final class ImageTooLarge extends IllegalStateException {
        ImageTooLarge(String message) { super(message); }
    }
}
