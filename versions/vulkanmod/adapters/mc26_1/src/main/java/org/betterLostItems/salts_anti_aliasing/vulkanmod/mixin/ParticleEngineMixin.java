package org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.motion.ParticleMotionGeometry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
public class ParticleEngineMixin {
    @WrapMethod(method = "extract")
    private void saltsAntiAliasing$particleView(ParticlesRenderState state, Frustum frustum, Camera camera,
                                                float tick, Operation<Void> original) {
        // 26.1 extracts panorama faces before renderLevel enters its normal view scope.
        // Cover both the bank swap and every quad emitted by this auxiliary extraction.
        if (!camera.isPanoramicMode()) {
            ParticleMotionGeometry.beginExtraction();
            original.call(state, frustum, camera, tick);
            return;
        }
        SaltsVulkanModClient.enterView();
        try { original.call(state, frustum, camera, tick); }
        finally { SaltsVulkanModClient.exitView(); }
    }

    @Inject(method = "clearParticles", at = @At("HEAD"))
    private void saltsAntiAliasing$clearParticleHistory(CallbackInfo ci) {
        ParticleMotionGeometry.clear();
    }
}
