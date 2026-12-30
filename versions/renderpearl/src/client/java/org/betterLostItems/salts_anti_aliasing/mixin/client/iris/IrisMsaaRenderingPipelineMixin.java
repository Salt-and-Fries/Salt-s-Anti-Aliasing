package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = IrisRenderingPipeline.class, remap = false)
abstract class IrisMsaaRenderingPipelineMixin {
    @Inject(method = "beginLevelRendering", at = @At("HEAD"))
    private void saltsAntiAliasing$beginMultisampledFrame(CallbackInfo callback) {
        if (IrisMsaaPasses.usesMultisamplePipelines()) IrisMsaaPasses.startFrame();
    }

    @Inject(method = {"renderShadows", "beginTranslucents"}, at = @At("RETURN"))
    private void saltsAntiAliasing$resetAfterShaderWrites(CallbackInfo callback) {
        IrisMsaaPasses.invalidateCopies();
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private void saltsAntiAliasing$releaseMultisampleTargets(CallbackInfo callback) {
        IrisMsaaPasses.release();
    }
}
