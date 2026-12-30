package org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.*;
import net.vulkanmod.vulkan.Renderer;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.AcquiredImageWait;
import org.lwjgl.vulkan.*;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = Renderer.class, remap = false)
abstract class SubmissionWaitMixin {
    @WrapOperation(method = "flushCmds", at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/VK10;vkEndCommandBuffer(Lorg/lwjgl/vulkan/VkCommandBuffer;)I"))
    private int salts$finishGeometry(VkCommandBuffer commands, Operation<Integer> operation) {
        org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.NativeAttachmentSynchronization.afterGeometry(commands);
        return operation.call(commands);
    }

    @WrapOperation(method = "beginMainRenderPass", at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/VK10;vkBeginCommandBuffer(Lorg/lwjgl/vulkan/VkCommandBuffer;Lorg/lwjgl/vulkan/VkCommandBufferBeginInfo;)I"))
    private int salts$begin(VkCommandBuffer commands, VkCommandBufferBeginInfo info, Operation<Integer> operation) {
        int result = operation.call(commands, info);
        if (result == VK10.VK_SUCCESS) {
            org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.NativeAttachmentSynchronization.beforeGeometry(commands);
        }
        return result;
    }

    @WrapOperation(method = {"flushCmds", "submitFrame"}, at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/VK10;vkQueueSubmit(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkSubmitInfo;J)I"))
    private int salts$acquireWait(VkQueue queue, VkSubmitInfo info, long fence, Operation<Integer> operation) {
        return AcquiredImageWait.submit(info, fixed -> operation.call(queue, fixed, fence));
    }
}
