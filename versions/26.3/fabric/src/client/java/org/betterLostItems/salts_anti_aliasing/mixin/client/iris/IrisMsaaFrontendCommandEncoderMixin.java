package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(value = FrontendCommandEncoder.class, remap = false)
abstract class IrisMsaaFrontendCommandEncoderMixin {
    // Iris also opens its own passes for shader-pack composites. Restrict MSAA to the world passes
    // that Iris opens in response to Minecraft asking the frontend to render the scene.
    @WrapMethod(method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;")
    private RenderPass saltsAntiAliasing$openWorldPass(RenderPassDescriptor descriptor, Operation<RenderPass> original) {
        if (!IrisMsaaPasses.usesMultisamplePipelines()) return original.call(descriptor);
        return IrisMsaaPasses.openWorldPass(() -> original.call(descriptor));
    }
}
