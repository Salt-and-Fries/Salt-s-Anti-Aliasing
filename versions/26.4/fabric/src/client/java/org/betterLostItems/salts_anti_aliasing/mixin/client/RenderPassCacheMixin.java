package org.betterLostItems.salts_anti_aliasing.mixin.client;

import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.RenderPassLayout;
import com.mojang.renderpearl.backend.vulkan.RenderPassCache;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.SampledRenderPassCache;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanMsaaState;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.SubpassPreservation;
import org.lwjgl.vulkan.VkSubpassDescription2;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The vanilla cache key covers layout and load/store behavior but assumes single sampling.
 * Keep each sample count in a separate vanilla cache so both framebuffer and pipeline creation
 * use compatible VkRenderPass objects, including asynchronous pipeline compilation. */
@Mixin(RenderPassCache.class)
public abstract class RenderPassCacheMixin implements SampledRenderPassCache {
    @Shadow @Final private VulkanDevice device;
    @Unique private final Map<Integer, RenderPassCache> saltsAntiAliasing$children = new HashMap<>();
    @Unique private int saltsAntiAliasing$samples = 1;

    @Override
    public void saltsAntiAliasing$initialize(int samples) {
        saltsAntiAliasing$samples = samples;
    }

    @Override
    public synchronized RenderPassCache saltsAntiAliasing$forSamples(int samples) {
        if (samples == saltsAntiAliasing$samples) return (RenderPassCache) (Object) this;
        var cache = saltsAntiAliasing$children.get(samples);
        if (cache == null) {
            cache = new RenderPassCache(device);
            ((SampledRenderPassCache) (Object) cache).saltsAntiAliasing$initialize(samples);
            saltsAntiAliasing$children.put(samples, cache);
        }
        return cache;
    }

    @Inject(method = "getRenderPass(Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;Ljava/util/List;)J",
            at = @At("HEAD"), cancellable = true)
    private void saltsAntiAliasing$select(RenderPassLayout layout, List<RenderPassDescriptor.Attachment> attachments,
                                         CallbackInfoReturnable<Long> result) {
        if (saltsAntiAliasing$samples != 1 || attachments.isEmpty()) return;
        // The frontend already checked that all attachments agree before opening the pass.
        int samples = VulkanMsaaState.sampleCount(attachments.getFirst().textureView());
        if (samples > 1)
            result.setReturnValue(saltsAntiAliasing$forSamples(samples).getRenderPass(layout, attachments));
    }

    @ModifyArg(method = "getRenderPass(Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;Lcom/mojang/renderpearl/backend/vulkan/RenderPassCache$PermutationKey;)J",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/VkAttachmentDescription2;samples(I)Lorg/lwjgl/vulkan/VkAttachmentDescription2;"), index = 0)
    private int saltsAntiAliasing$attachmentSamples(int original) {
        return saltsAntiAliasing$samples == 1 ? original : saltsAntiAliasing$samples;
    }

    @ModifyArg(method = "getRenderPass(Lcom/mojang/renderpearl/api/pipeline/RenderPassLayout;Lcom/mojang/renderpearl/backend/vulkan/RenderPassCache$PermutationKey;)J",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/VkRenderPassCreateInfo2;pSubpasses(Lorg/lwjgl/vulkan/VkSubpassDescription2$Buffer;)Lorg/lwjgl/vulkan/VkRenderPassCreateInfo2;"), index = 0)
    private VkSubpassDescription2.Buffer saltsAntiAliasing$preserveAfterFirstUse(VkSubpassDescription2.Buffer passes) {
        SubpassPreservation.removePrematureReferences(passes);
        return passes;
    }

    @Inject(method = "destroy", at = @At("HEAD"))
    private synchronized void saltsAntiAliasing$destroyChildren(CallbackInfo ci) {
        for (var child : saltsAntiAliasing$children.values()) child.destroy();
        saltsAntiAliasing$children.clear();
    }
}
