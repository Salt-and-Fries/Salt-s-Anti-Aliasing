package org.betterLostItems.salts_anti_aliasing.validation.mixin;

import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.textures.GpuSampler;
import com.mojang.blaze3d.textures.GpuTextureView;
import org.betterLostItems.salts_anti_aliasing.validation.AntiAliasingParityTest;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Observe the views that actually reach 26.2's Improved Transparency shader. */
@Mixin(RenderPass.class)
abstract class MsaaSamplerValidationMixin {
    @Inject(method = "bindTexture", at = @At("HEAD"))
    private void salts$checkSampler(String name, GpuTextureView view, GpuSampler sampler, CallbackInfo ci) {
        if ("MainSampler".equals(name) || "MainDepthSampler".equals(name)) {
            AntiAliasingParityTest.checkSceneSampler(name, view);
        }
    }
}
