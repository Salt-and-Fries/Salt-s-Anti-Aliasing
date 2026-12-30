package org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.vulkanmod.vulkan.Renderer;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.AcquiredImageWait;
import org.spongepowered.asm.mixin.Shadow;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntime;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.DlssRuntime;
import org.lwjgl.vulkan.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import java.nio.IntBuffer;

@Mixin(value = Renderer.class, remap = false)
abstract class PresentationMixin {
    @Shadow int recursion;

    // These Renderer versions otherwise read an undefined image index on OUT_OF_DATE.
    // Unwind through their MemoryStack first. Let the normal frame prologue rebuild
    // the swapchain, fences, semaphores and command buffers before trying again.
    @WrapMethod(method = "beginFrame")
    private void salts$retryFrame(Operation<Void> begin) {
        for (int retries = 0; ; retries++) {
            try {
                begin.call();
                return;
            } catch (AcquiredImageWait.OutOfDate stale) {
                // No command buffer began, so endFrame cannot balance this entry.
                recursion--;
                Renderer.scheduleSwapChainUpdate();
                if (retries >= 15) throw new IllegalStateException("VulkanMod swapchain remained out of date", stale);
            }
        }
    }

    @Redirect(method = "beginFrame", at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/KHRSwapchain;vkAcquireNextImageKHR(Lorg/lwjgl/vulkan/VkDevice;JJJJLjava/nio/IntBuffer;)I"))
    private int salts$acquire(VkDevice device, long swapchain, long timeout, long semaphore, long fence, IntBuffer index) {
        int result = FsrRuntime.instance().acquireNextFrameGenerationImage(device, swapchain, timeout, semaphore, fence, index);
        AcquiredImageWait.requireAcquired(result, semaphore);
        return result;
    }
    @Redirect(method = "submitFrame", at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/KHRSwapchain;vkQueuePresentKHR(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkPresentInfoKHR;)I"))
    private int salts$present(VkQueue queue, VkPresentInfoKHR info) {
        DlssRuntime.instance().present(queue.address(), info.address(), false);
        try { return FsrRuntime.instance().presentFrameGenerationSwapchain(queue, info); }
        finally { DlssRuntime.instance().present(queue.address(), info.address(), true); }
    }
}
