package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import net.irisshaders.iris.vulkan.VulkanGraphicsPipeline;
import net.irisshaders.iris.vulkan.VulkanGraphicsPipeline.WorldState;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(value = VulkanGraphicsPipeline.class, remap = false)
abstract class IrisMsaaGraphicsPipelineMixin {
    private static final String CREATE = "<init>(Lorg/lwjgl/vulkan/VkDevice;Lnet/irisshaders/iris/vulkan/VulkanSamplerHeap;"
            + "Ljava/util/Map;[IILjava/util/List;Ljava/util/List;Ljava/util/BitSet;"
            + "Lnet/irisshaders/iris/vulkan/VulkanGraphicsPipeline$WorldState;I"
            + "Lnet/irisshaders/iris/vulkan/VulkanGraphicsPipeline$ShaderLibrary;JZ)V";

    @ModifyVariable(method = CREATE, at = @At("HEAD"), argsOnly = true)
    private static boolean saltsAntiAliasing$useDynamicRendering(boolean minecraftOwned,
            @Local(argsOnly = true) WorldState world, @Share("saltsMsaaSamples") LocalIntRef sampleCount) {
        int samples = minecraftOwned ? 1 : IrisMsaaPasses.samples(world);
        sampleCount.set(samples);
        return minecraftOwned || samples > 1;
    }

    @WrapOperation(method = CREATE, at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/VkPipelineMultisampleStateCreateInfo;rasterizationSamples(I)Lorg/lwjgl/vulkan/VkPipelineMultisampleStateCreateInfo;"))
    private VkPipelineMultisampleStateCreateInfo saltsAntiAliasing$selectSampleCount(
            VkPipelineMultisampleStateCreateInfo state, int originalSamples,
            Operation<VkPipelineMultisampleStateCreateInfo> original, @Local(argsOnly = true) WorldState world,
            @Share("saltsMsaaSamples") LocalIntRef sampleCount) {
        int samples = sampleCount.get();
        if (samples > 1) {
            state.alphaToCoverageEnable(IrisMsaaPasses.alphaToCoverage(world.pipeline(), samples));
        }
        return original.call(state, samples > 1 ? samples : originalSamples);
    }
}
