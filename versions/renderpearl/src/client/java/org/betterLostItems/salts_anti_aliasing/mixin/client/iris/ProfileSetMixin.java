package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import net.irisshaders.iris.shaderpack.option.ProfileSet;
import net.irisshaders.iris.shaderpack.option.values.OptionValues;
import org.betterLostItems.salts_anti_aliasing.client.compat.iris.IrisAaOptionValues;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(value = ProfileSet.class, remap = false)
abstract class ProfileSetMixin {
    // Profiles can disable whole shader programs, so match them using the player's preferences.
    @ModifyVariable(method = "scan", at = @At("HEAD"), argsOnly = true)
    private OptionValues saltsAntiAliasing$preserveProfile(OptionValues values) {
        return IrisAaOptionValues.preferences(values);
    }
}
