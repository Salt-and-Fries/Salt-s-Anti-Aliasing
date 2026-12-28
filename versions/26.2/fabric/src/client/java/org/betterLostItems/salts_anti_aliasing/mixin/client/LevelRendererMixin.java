package org.betterLostItems.salts_anti_aliasing.mixin.client;

import net.minecraft.client.renderer.LevelRenderer;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneFsrController;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures the opaque scene color before translucent feature rendering so AMD FSR can build a
 * reactive mask from opaque versus full scene color.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(
            method = "lambda$addMainPass$0",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;executeTranslucent()V"
            )
    )
    private void saltsAntiAliasing$captureFsrOpaqueScene(CallbackInfo callbackInfo) {
        VulkanSceneFsrController.instance().captureOpaqueScene();
    }
}
