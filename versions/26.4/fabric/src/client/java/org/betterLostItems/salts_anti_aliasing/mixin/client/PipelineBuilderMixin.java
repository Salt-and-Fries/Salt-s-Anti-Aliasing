package org.betterLostItems.salts_anti_aliasing.mixin.client;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import java.util.concurrent.Executor;
import org.betterLostItems.salts_anti_aliasing.client.render.common.ShaderCompilationExecutor;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanMsaaPipelineVariants;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Preserve the asynchronous supplier and its original deferred GPU-finalization scheduling. */
@Mixin(targets = "com.mojang.blaze3d.pipeline.PipelineBuilder")
public abstract class PipelineBuilderMixin {
    @ModifyArg(method = "compilePipeline(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;Lcom/mojang/blaze3d/pipeline/ShaderSource;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;", at = @At(value = "INVOKE", target =
            "Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"), index = 1)
    private Executor saltsAntiAliasing$nativeCompilerStack(Executor original) {
        return ShaderCompilationExecutor.forPipelineCompilation(original);
    }

    // The asynchronous compiler delegates here too. Wrap Pending without changing the thread
    // on which RenderPearl completes GPU pipeline creation.
    private static final String COMPILE = "compilePipeline(Lcom/mojang/blaze3d/pipeline/RenderPipeline;Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout$Subpass;Lcom/mojang/blaze3d/pipeline/ShaderSource;)Lcom/mojang/renderpearl/api/pipeline/CompiledRenderPipeline$Pending;";

    @ModifyVariable(method = COMPILE, at = @At("HEAD"), argsOnly = true)
    private ShaderSource saltsAntiAliasing$patch(ShaderSource source, RenderPipeline pipeline) {
        return org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanTextureDetail.wrapSource(pipeline, source);
    }

    @Inject(method = COMPILE, at = @At("RETURN"), cancellable = true)
    private void saltsAntiAliasing$remember(RenderPipeline pipeline, RenderPassLayout.Subpass subpass,
            ShaderSource source, CallbackInfoReturnable<CompiledRenderPipeline.Pending> callback) {
        var pending = callback.getReturnValue();
        callback.setReturnValue(() -> VulkanMsaaPipelineVariants.rememberSource(pipeline, pending.finishCompile()));
    }
}
