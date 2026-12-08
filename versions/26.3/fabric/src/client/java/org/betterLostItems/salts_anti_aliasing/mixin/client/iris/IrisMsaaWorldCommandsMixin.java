package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.renderpearl.api.commands.RenderPass.RenderArea;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.util.List;
import net.irisshaders.iris.vulkan.VulkanWorldCommands;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.lwjgl.vulkan.KHRDynamicRendering;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = VulkanWorldCommands.class, remap = false)
abstract class IrisMsaaWorldCommandsMixin {
    @WrapMethod(method = "setAttachments")
    private void saltsAntiAliasing$switchWorldAttachments(List<GpuTextureView> colors, GpuTextureView depth,
            RenderArea area, Operation<Void> original) {
        if (IrisMsaaPasses.insidePass()) {
            IrisMsaaPasses.openWorldPass(() -> original.call(colors, depth, area));
        } else {
            original.call(colors, depth, area);
        }
    }

    @WrapOperation(method = "setAttachments", at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/VK10;vkCmdEndRenderPass(Lorg/lwjgl/vulkan/VkCommandBuffer;)V"))
    private void saltsAntiAliasing$endMultisampledAttachments(VkCommandBuffer command, Operation<Void> original) {
        if (IrisMsaaPasses.insidePass()) {
            KHRDynamicRendering.vkCmdEndRenderingKHR(command);
            IrisMsaaPasses.passEnded();
            IrisMsaaPasses.synchronizeResolve(command);
        } else {
            original.call(command);
        }
    }

    // Iris uses this method to select vkCmdEndRenderPass instead of Minecraft's dynamic-rendering end.
    @Inject(method = "isOwned", at = @At("HEAD"), cancellable = true)
    private void saltsAntiAliasing$useMinecraftPassEnd(CallbackInfoReturnable<Boolean> callback) {
        if (IrisMsaaPasses.insidePass()) callback.setReturnValue(false);
    }

}
