package org.betterLostItems.salts_anti_aliasing.mixin.client;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Camera;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.ParticleMotionGeometry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ParticleEngine.class)
public class ParticleEngineMixin {
    @WrapMethod(method = "extract")
    private void saltsAntiAliasing$extractParticles(ParticlesRenderState particles, Frustum frustum,
            Camera camera, float partialTick, Operation<Void> original) {
        ParticleMotionGeometry.extract(camera.isPanoramicMode(),
                () -> original.call(particles, frustum, camera, partialTick));
    }

    @Inject(method = "clearParticles", at = @At("HEAD"))
    private void saltsAntiAliasing$clearParticleHistory(CallbackInfo ci) {
        ParticleMotionGeometry.clear();
    }
}
