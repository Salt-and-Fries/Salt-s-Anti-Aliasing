package org.betterLostItems.salts_anti_aliasing.validation.mixin;

import net.minecraft.client.renderer.GameRenderer;
import net.vulkanmod.vulkan.Renderer;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** VulkanMod clears hand depth immediately only when the output attachment is bound. */
@Mixin(GameRenderer.class)
abstract class HandDepthTargetMixin {
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lcom/mojang/blaze3d/systems/CommandEncoder;clearDepthTexture(Lcom/mojang/blaze3d/textures/GpuTexture;D)V"))
    private void salts$verifyHandDepthTarget(CallbackInfo info) {
        if (!Renderer.isRecording() || !SaltsVulkanModClient.configSnapshot().usesInternalResolutionPath()) return;
        var renderer = Renderer.getInstance();
        var bound = renderer.getBoundFramebuffer();
        var main = renderer.getMainPass().getMainFramebuffer();
        if (bound == null || bound != main || SaltsVulkanModClient.sceneOverride() != null)
            throw new AssertionError("Scaled world did not restore the main framebuffer before the hand depth clear");
    }
}
