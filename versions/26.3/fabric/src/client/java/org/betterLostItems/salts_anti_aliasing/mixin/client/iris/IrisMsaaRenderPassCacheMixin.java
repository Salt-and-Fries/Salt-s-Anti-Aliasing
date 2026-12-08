package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import net.irisshaders.iris.vulkan.VulkanRenderPassCache;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = VulkanRenderPassCache.class, remap = false)
abstract class IrisMsaaRenderPassCacheMixin {
    @Inject(method = "begin(Lorg/lwjgl/vulkan/VkCommandBuffer;Lorg/lwjgl/system/MemoryStack;Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)V",
            at = @At("HEAD"), cancellable = true)
    private void saltsAntiAliasing$beginMultisampledWorldPass(VkCommandBuffer command, MemoryStack stack,
            RenderPassDescriptor descriptor, CallbackInfo callback) {
        if (IrisMsaaPasses.begin(command, stack, descriptor)) callback.cancel();
    }
}
