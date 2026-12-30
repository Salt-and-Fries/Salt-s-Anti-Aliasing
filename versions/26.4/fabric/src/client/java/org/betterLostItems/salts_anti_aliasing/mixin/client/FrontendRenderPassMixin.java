package org.betterLostItems.salts_anti_aliasing.mixin.client;

import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.PassSampleCount;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanMsaaPipelineVariants;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanMsaaState;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanTextureDetail;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Selects compiled MSAA variants before RenderPearl validates and binds a pipeline. */
@Mixin(FrontendRenderPass.class)
public abstract class FrontendRenderPassMixin implements PassSampleCount {
    @org.spongepowered.asm.mixin.Unique private int saltsAntiAliasing$samples = 1;

    @Override public void saltsAntiAliasing$setSamples(int samples) {
        saltsAntiAliasing$samples = samples;
    }

    @Shadow @Final
    private FrontendGpuDevice device;

    @Shadow public abstract RenderPassLayout.Subpass activeSubpass();

    @ModifyVariable(method = "setPipeline", at = @At("HEAD"), argsOnly = true)
    private CompiledRenderPipeline saltsAntiAliasing$selectMultisampledPipeline(CompiledRenderPipeline pipeline) {
        if (!(((GpuDeviceAccessor) device).saltsAntiAliasing$backend() instanceof VulkanDevice)) {
            return pipeline;
        }
        pipeline = VulkanTextureDetail.select(pipeline, activeSubpass());
        int samples = saltsAntiAliasing$samples;
        if (samples <= 1) return pipeline;
        return VulkanMsaaPipelineVariants.compiledVariant(
                pipeline, samples, VulkanMsaaState.currentSceneAlphaToCoverage(), activeSubpass()
        );
    }
}
