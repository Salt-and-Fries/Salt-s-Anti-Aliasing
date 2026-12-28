package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.lwjgl.vulkan.VkDevice;

/** Borrowed device/allocator: VulkanMod retains ownership of their lifetimes and submission. */
public final class VulkanContext {
    private final VkDevice device;
    private final long allocator;
    private final java.util.Map<Integer, Integer> features = new java.util.HashMap<>();

    public VkDevice device() { return device; }
    public long allocator() { return allocator; }

    int formatFeatures(int format) {
        return features.computeIfAbsent(format, key -> {
            try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
                var properties = org.lwjgl.vulkan.VkFormatProperties.calloc(stack);
                org.lwjgl.vulkan.VK10.vkGetPhysicalDeviceFormatProperties(device.getPhysicalDevice(), key, properties);
                return properties.optimalTilingFeatures();
            }
        });
    }
    private static volatile Runnable idleBarrier = () -> {};

    public static void idleBarrier(Runnable barrier) {
        idleBarrier = java.util.Objects.requireNonNull(barrier);
    }
    public VulkanContext(VkDevice device, long allocator) {
        this.device = device;
        this.allocator = allocator;
        if (device == null || allocator == 0) throw new IllegalArgumentException("Incomplete Vulkan context");
    }

    static final class VulkanFailure extends IllegalStateException {
        final int result;
        VulkanFailure(int result, String operation) {
            super(operation + " failed with VkResult " + result);
            this.result = result;
        }
    }

    /** A failed submission wait or device loss invalidates any attempt to continue recording. */
    public static void requireUsableDevice(RuntimeException failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof VulkanFailure vk && vk.result == org.lwjgl.vulkan.VK10.VK_ERROR_DEVICE_LOST)
                throw failure;
        }
    }

    public static void check(int result, String operation) {
        if (result != 0) throw new VulkanFailure(result, operation);
    }
    public static int waitIdle(VkDevice device) {
        idleBarrier.run();
        return org.lwjgl.vulkan.VK10.vkDeviceWaitIdle(device);
    }
    public void debugName(int type, long object, String name) {
        if (!device.getPhysicalDevice().getInstance().getCapabilities().VK_EXT_debug_utils) return;
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var info = org.lwjgl.vulkan.VkDebugUtilsObjectNameInfoEXT.calloc(stack).sType$Default()
                    .objectType(type).objectHandle(object).pObjectName(stack.UTF8(name));
            check(org.lwjgl.vulkan.EXTDebugUtils.vkSetDebugUtilsObjectNameEXT(device, info), "Name GPU resource");
        }
    }
}
