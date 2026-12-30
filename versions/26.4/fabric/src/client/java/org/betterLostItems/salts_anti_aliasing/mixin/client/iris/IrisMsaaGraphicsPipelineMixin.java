package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import java.nio.LongBuffer;
import net.irisshaders.iris.vulkan.VulkanGraphicsPipeline.WorldState;
import net.irisshaders.iris.vulkan.VulkanGraphicsPipeline;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK10;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkGraphicsPipelineCreateInfo;
import org.lwjgl.vulkan.VkPipelineMultisampleStateCreateInfo;
import org.lwjgl.vulkan.VkPipelineRenderingCreateInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = VulkanGraphicsPipeline.class, remap = false)
abstract class IrisMsaaGraphicsPipelineMixin {
    private static final String CREATE = "<init>(Lorg/lwjgl/vulkan/VkDevice;Lnet/irisshaders/iris/vulkan/VulkanSamplerHeap;"
            + "Ljava/util/Map;[IILjava/util/List;Ljava/util/List;Ljava/util/BitSet;"
            + "Lnet/irisshaders/iris/vulkan/VulkanGraphicsPipeline$WorldState;I"
            + "Lnet/irisshaders/iris/vulkan/VulkanGraphicsPipeline$ShaderLibrary;J)V";

    @Shadow @Final private VkDevice device;
    @Unique private long saltsAntiAliasing$multisampled;

    // Iris 1.12.4 no longer creates a dynamic alternative for Minecraft. Preserve its original
    // pass-compatible pipeline for regular passes and allocation failures. Create the companion
    // while the shader modules are still alive and retire both with the same Iris owner.
    @WrapOperation(method = CREATE, at = @At(value = "INVOKE", ordinal = 0, target =
            "Lorg/lwjgl/vulkan/VK10;vkCreateGraphicsPipelines(Lorg/lwjgl/vulkan/VkDevice;JLorg/lwjgl/vulkan/VkGraphicsPipelineCreateInfo$Buffer;Lorg/lwjgl/vulkan/VkAllocationCallbacks;Ljava/nio/LongBuffer;)I"))
    private int saltsAntiAliasing$compileCompanion(VkDevice device, long cache,
            VkGraphicsPipelineCreateInfo.Buffer infos, VkAllocationCallbacks allocator, LongBuffer output,
            Operation<Integer> original, @Local(argsOnly = true) WorldState world, @Local(argsOnly = true) int[] formats) {
        int samples = IrisMsaaPasses.samples(world);
        if (samples > 1) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                var source = infos.get(0);
                var rendering = VkPipelineRenderingCreateInfo.calloc(stack).sType$Default()
                        .depthAttachmentFormat(world.depthFormat());
                if (formats.length > 0) rendering.pColorAttachmentFormats(stack.ints(formats));
                var multisampling = VkPipelineMultisampleStateCreateInfo.calloc(stack)
                        .set(source.pMultisampleState()).rasterizationSamples(samples)
                        .alphaToCoverageEnable(IrisMsaaPasses.alphaToCoverage(world.pipeline(), samples));
                var variant = VkGraphicsPipelineCreateInfo.calloc(1, stack);
                variant.get(0).set(source).renderPass(VK10.VK_NULL_HANDLE)
                        .pNext(rendering).pMultisampleState(multisampling);
                var handle = stack.callocLong(1);
                int result = original.call(device, cache, variant, allocator, handle);
                saltsAntiAliasing$multisampled = handle.get(0);
                if (result != VK10.VK_SUCCESS) return result;
            }
        }
        return original.call(device, cache, infos, allocator, output);
    }

    // Replace both reads, including Iris's last-bound handle comparison.
    @ModifyExpressionValue(method = "bind", at = @At(value = "FIELD", target =
            "Lnet/irisshaders/iris/vulkan/VulkanGraphicsPipeline;pipeline:J"), require = 2)
    private long saltsAntiAliasing$choosePipeline(long singleSample) {
        return saltsAntiAliasing$multisampled != 0L && IrisMsaaPasses.insidePass()
                ? saltsAntiAliasing$multisampled : singleSample;
    }

    @Inject(method = "close", at = @At("HEAD"))
    private void saltsAntiAliasing$releaseCompanion(CallbackInfo ci) {
        if (saltsAntiAliasing$multisampled != 0L) {
            VK10.vkDestroyPipeline(device, saltsAntiAliasing$multisampled, null);
            saltsAntiAliasing$multisampled = 0L;
        }
    }
}
