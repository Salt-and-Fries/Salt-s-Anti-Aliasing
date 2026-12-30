package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.pipeline.IrisRenderingPipeline;
import net.irisshaders.iris.shaderpack.option.values.OptionValues;
import net.irisshaders.iris.shaderpack.programs.ProgramSet;
import org.betterLostItems.salts_anti_aliasing.client.compat.iris.IrisAaOptionValues;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneTemporalController;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Iris.class, remap = false)
abstract class IrisMixin {
    @WrapOperation(method = "createPipeline", at = @At(value = "NEW", target = "(Lnet/irisshaders/iris/shaderpack/programs/ProgramSet;)Lnet/irisshaders/iris/pipeline/IrisRenderingPipeline;"))
    private static IrisRenderingPipeline saltsAntiAliasing$configureMsaa(ProgramSet programs,
            Operation<IrisRenderingPipeline> original) {
        return IrisMsaaPasses.createPipeline(programs, original::call);
    }

    @ModifyExpressionValue(method = "lambda$queueDefaultShaderPackOptionValues$0", at = @At(value = "INVOKE", target = "Lnet/irisshaders/iris/shaderpack/option/ShaderPackOptions;getOptionValues()Lnet/irisshaders/iris/shaderpack/option/values/OptionValues;"))
    private static OptionValues saltsAntiAliasing$resetPreferences(OptionValues values) {
        return IrisAaOptionValues.preferences(values);
    }

    @Inject(method = "loadShaderpack", at = @At("RETURN"))
    private static void saltsAntiAliasing$resetTemporalHistory(CallbackInfo callbackInfo) {
        VulkanSceneTemporalController.instance().requestHistoryReset("iris_shader_pack_changed");
    }
}
