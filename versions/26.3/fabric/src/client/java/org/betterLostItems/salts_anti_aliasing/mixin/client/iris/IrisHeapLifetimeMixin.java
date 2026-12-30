package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import net.irisshaders.iris.vulkan.VulkanRenderBackend;
import net.irisshaders.iris.vulkan.VulkanShaderCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Iris 1.12.3 caches pipelines by shader and bindings, but their layouts belong
 * to a specific pack's sampler heap. Never reuse them across heap lifetimes. */
@Mixin(value = VulkanRenderBackend.class, remap = false)
abstract class IrisHeapLifetimeMixin {
    @Shadow private VulkanShaderCache shaderCache;
    @Shadow public abstract void retire(Runnable action);

    @Inject(method = "createPackResources", at = @At("HEAD"))
    private void salts$rotatePackCache(CallbackInfoReturnable<?> callback) {
        if (shaderCache == null) return;
        var previous = shaderCache;
        previous.finishCompilation();
        shaderCache = null;
        retire(previous::close);
    }
}
