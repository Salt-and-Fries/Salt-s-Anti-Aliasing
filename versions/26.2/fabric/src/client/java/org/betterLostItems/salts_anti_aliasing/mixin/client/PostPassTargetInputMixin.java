package org.betterLostItems.salts_anti_aliasing.mixin.client;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.blaze3d.textures.GpuTextureView;
import net.minecraft.client.renderer.PostPass;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneMsaaController;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** PostPass collects its input views before starting the render pass. */
@Mixin(PostPass.TargetInput.class)
public abstract class PostPassTargetInputMixin {
    @ModifyReturnValue(method = "texture", at = @At("RETURN"))
    private GpuTextureView saltsAntiAliasing$resolveSceneInput(GpuTextureView view) {
        return VulkanSceneMsaaController.instance().resolvePostInput(view);
    }
}
