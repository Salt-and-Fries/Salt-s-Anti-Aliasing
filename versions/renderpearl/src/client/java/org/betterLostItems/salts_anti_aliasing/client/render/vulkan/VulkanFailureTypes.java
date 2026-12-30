package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.renderpearl.api.device.GpuDeviceLossException;
import com.mojang.renderpearl.api.device.GpuOutOfMemoryException;

final class VulkanFailureTypes {
    private VulkanFailureTypes() {}

    static boolean isDeviceLoss(Throwable failure) { return failure instanceof GpuDeviceLossException; }
    static boolean isOutOfMemory(Throwable failure) { return failure instanceof GpuOutOfMemoryException; }
    static RuntimeException deviceLost() { return new GpuDeviceLossException("Vulkan device lost"); }
}
