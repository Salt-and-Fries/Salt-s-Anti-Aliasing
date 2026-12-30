package org.betterLostItems.salts_anti_aliasing.validation.mixin;

import org.betterLostItems.salts_anti_aliasing.validation.ClassicCapabilities;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.NativeVulkanSetup;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

@Mixin(value = NativeVulkanSetup.class, remap = false)
abstract class ClassicDeviceMixin {
    @Inject(method = "deviceExtensions", at = @At("RETURN"))
    private static void hideDynamicRendering(CallbackInfoReturnable<Set<String>> result) {
        if (ClassicCapabilities.MISSING != 0) result.getReturnValue().remove("VK_KHR_dynamic_rendering");
    }
}
