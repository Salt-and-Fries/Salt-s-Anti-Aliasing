package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.lwjgl.vulkan.VkCommandBuffer;

@Mixin(value = VulkanCommandEncoder.class, remap = false)
abstract class IrisMsaaVulkanCommandEncoderMixin {
    @Shadow public abstract VkCommandBuffer commandBuffer();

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
