package org.betterLostItems.salts_anti_aliasing.validation.mixin;

import org.betterLostItems.salts_anti_aliasing.validation.ClassicCapabilities;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.VulkanSurfaceUsage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(value = VulkanSurfaceUsage.class, remap = false)
abstract class ClassicUsageMixin {
    @ModifyVariable(method = "negotiate", at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private static int restrictSurface(int supported) {
        return supported & ~ClassicCapabilities.MISSING;
    }

    @Inject(method = "negotiate", at = @At("RETURN"))
    private static void checkSurface(CallbackInfoReturnable<VulkanSurfaceUsage> result) {
        ClassicCapabilities.surface(result.getReturnValue());
    }
}
