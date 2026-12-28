package org.betterLostItems.salts_anti_aliasing.mixin.client;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.PassSampleCount;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanMsaaState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Capture the effective color/depth sample count once, before opening the backend pass. */
@Mixin(FrontendCommandEncoder.class)
public abstract class PassSampleMixin {
    private static final String CREATE = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;";

    @Inject(method = CREATE, at = @At("HEAD"))
    private void saltsAntiAliasing$inspectAttachments(RenderPassDescriptor descriptor,
            CallbackInfoReturnable<RenderPass> callback, @Share("saltsSamples") LocalIntRef samples) {
        samples.set(VulkanMsaaState.passSamples(descriptor));
    }

    @Inject(method = CREATE, at = @At("RETURN"))
    private void saltsAntiAliasing$rememberSamples(RenderPassDescriptor descriptor,
            CallbackInfoReturnable<RenderPass> callback, @Share("saltsSamples") LocalIntRef samples) {
        if (callback.getReturnValue() instanceof PassSampleCount pass)
            pass.saltsAntiAliasing$setSamples(samples.get());
    }
}
