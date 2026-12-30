package org.betterLostItems.salts_anti_aliasing.validation.mixin;

import java.nio.IntBuffer;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntime;
import org.betterLostItems.salts_anti_aliasing.validation.AcquisitionProbe;
import org.lwjgl.vulkan.KHRSwapchain;
import org.lwjgl.vulkan.VkDevice;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = FsrRuntime.class, remap = false)
abstract class OutOfDateAcquireMixin {
    @Inject(method = "acquireNextFrameGenerationImage", at = @At("HEAD"), cancellable = true)
    private void salts$invalidate(VkDevice device, long swapchain, long timeout, long semaphore, long fence,
                                  IntBuffer index, CallbackInfoReturnable<Integer> result) {
        if (AcquisitionProbe.rejectNext()) {
            // The failed acquisition leaves no signalled semaphore and no usable index.
            index.put(0, Integer.MAX_VALUE);
            result.setReturnValue(KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR);
        }
    }
}
