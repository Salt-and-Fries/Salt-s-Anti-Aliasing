package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import net.irisshaders.iris.vulkan.VulkanGraphicsShader;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = VulkanGraphicsShader.class, remap = false)
abstract class IrisMsaaGraphicsShaderMixin {
    // Iris 1.12.3's library cache assumes single samples and legacy render-pass compatibility.
    @WrapOperation(method = "<init>", at = @At(value = "INVOKE", target =
            "Lnet/irisshaders/iris/vulkan/VulkanPipelineLibraries;isSupported(Lcom/mojang/renderpearl/backend/vulkan/VulkanDevice;)Z"))
    private boolean saltsAntiAliasing$compileMonolithicMsaaPipelines(VulkanDevice device, Operation<Boolean> original) {
        return !IrisMsaaPasses.usesMultisamplePipelines() && original.call(device);
    }
}
