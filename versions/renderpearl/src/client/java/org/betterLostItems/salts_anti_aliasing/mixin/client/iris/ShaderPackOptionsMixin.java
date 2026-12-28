package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Map;
import net.irisshaders.iris.shaderpack.option.OptionSet;
import net.irisshaders.iris.shaderpack.option.ShaderPackOptions;
import net.irisshaders.iris.shaderpack.option.values.MutableOptionValues;
import org.betterLostItems.salts_anti_aliasing.client.compat.iris.IrisAaCompatibility;
import org.betterLostItems.salts_anti_aliasing.client.compat.iris.IrisAaOptionValues;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(value = ShaderPackOptions.class, remap = false)
abstract class ShaderPackOptionsMixin {
    @WrapOperation(
            method = "<init>(Lnet/irisshaders/iris/shaderpack/include/IncludeGraph;Ljava/util/Map;Ljava/util/Properties;Ljava/lang/String;)V",
            at = @At(value = "NEW", target = "(Lnet/irisshaders/iris/shaderpack/option/OptionSet;Ljava/util/Map;)Lnet/irisshaders/iris/shaderpack/option/values/MutableOptionValues;"))
    private MutableOptionValues saltsAntiAliasing$overridePackAa(
            OptionSet options, Map<String, String> preferences, Operation<MutableOptionValues> original) {
        return new IrisAaOptionValues(options, preferences, IrisAaCompatibility.shouldSuppress(),
                net.irisshaders.iris.Iris.getIrisConfig().getShaderPackName().orElse(""));
    }
}
