package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.irisshaders.iris.targets.RenderTargets;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = RenderTargets.class, remap = false)
abstract class IrisRenderTargetsMixin {
    @Shadow private GpuTexture currentDepthTexture;

    @ModifyExpressionValue(method = "resizeIfNeeded", at = @At(value = "FIELD",
            target = "Lnet/irisshaders/iris/targets/RenderTargets;cachedDepthBufferVersion:I", opcode = Opcodes.GETFIELD))
    private int saltsAntiAliasing$checkDepthTextureIdentity(int cachedVersion, int newVersion, GpuTexture newDepthTexture) {
        // Separate scene targets can have the same Iris version counter. Let Iris rebind the new image.
        return currentDepthTexture == newDepthTexture ? cachedVersion : ~newVersion;
    }
}
