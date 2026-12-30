package org.betterLostItems.salts_anti_aliasing.mixin.client;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalIntRef;
import com.mojang.blaze3d.systems.CommandEncoder;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderPassDescriptor;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.PassSampleCount;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanMsaaState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Capture the effective color/depth sample count once, before opening the backend pass. */
@Mixin(CommandEncoder.class)
public abstract class HandRenderPassMixin {
    private static final String CREATE = "createRenderPass(Lcom/mojang/blaze3d/systems/RenderPassDescriptor;)Lcom/mojang/blaze3d/systems/RenderPass;";

    @Inject(method = CREATE, at = @At("HEAD"))
    private void saltsAntiAliasing$inspectAttachments(RenderPassDescriptor descriptor,
            CallbackInfoReturnable<RenderPass> callback, @Share("saltsSamples") LocalIntRef samples) {
        org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanHandAaController.instance().redirectHandPass(descriptor);
        samples.set(VulkanMsaaState.passSamples(descriptor));
    }

    @Inject(method = CREATE, at = @At("RETURN"))
    private void saltsAntiAliasing$rememberSamples(RenderPassDescriptor descriptor,
            CallbackInfoReturnable<RenderPass> callback, @Share("saltsSamples") LocalIntRef samples) {
        if (callback.getReturnValue() instanceof PassSampleCount pass)
            pass.saltsAntiAliasing$setSamples(samples.get());
    }
}
