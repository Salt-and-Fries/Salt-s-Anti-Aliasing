package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import org.lwjgl.vulkan.VK12;

/** Close cached pass buffers while the backend allocator/command encoder still exist. */
public final class VulkanPassResources {
    private VulkanPassResources() {}
    public static void release(VulkanDevice device) {
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntime.instance().waitForPresents();
        int result = VulkanFailures.checkDevice(VK12.vkDeviceWaitIdle(device.vkDevice()));
        if (result != VK12.VK_SUCCESS) throw new IllegalStateException("Vulkan teardown failed: " + result);
        VulkanMsaaPipelineVariants.clearVariants();
        WorldOverrides.releaseAfterIdle();
        VulkanParticleMotionRenderer.release();
        VulkanEntityMotionRenderer.release();
        VulkanMotionVectorRenderer.releaseAll();
        VulkanFsrTemporalMaskRenderer.release();
        VulkanTemporalDebugRenderer.release();
        VulkanGpuProfiler.release();
        ParticleMotionGeometry.clear();
    }
}
