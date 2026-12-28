package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.lwjgl.vulkan.KHRDynamicRendering;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkSubpassEndInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = VulkanCommandEncoder.class, remap = false)
abstract class IrisMsaaVulkanCommandEncoderMixin {
    @Shadow public abstract VkCommandBuffer commandBuffer();

    @WrapOperation(method = "submitRenderPass", at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/VK12;vkCmdEndRenderPass2(Lorg/lwjgl/vulkan/VkCommandBuffer;Lorg/lwjgl/vulkan/VkSubpassEndInfo;)V"))
    private void saltsAntiAliasing$endDynamicPass(VkCommandBuffer command, VkSubpassEndInfo end,
            Operation<Void> original) {
        if (IrisMsaaPasses.insidePass()) KHRDynamicRendering.vkCmdEndRenderingKHR(command);
        else original.call(command, end);
    }

    // A frontend pass may submit directly, so VulkanWorldCommands.close is not a reliable boundary.
    @WrapMethod(method = "submitRenderPass")
    private void saltsAntiAliasing$finishMultisampledPass(Operation<Void> original) {
        if (!IrisMsaaPasses.insidePass()) {
            original.call();
            return;
        }
        try {
            original.call();
            IrisMsaaPasses.synchronizeResolve(commandBuffer());
        } finally {
            IrisMsaaPasses.passEnded();
        }
    }
}
