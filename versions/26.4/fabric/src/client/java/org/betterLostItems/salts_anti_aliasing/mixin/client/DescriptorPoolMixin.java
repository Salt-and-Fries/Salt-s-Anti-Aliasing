package org.betterLostItems.salts_anti_aliasing.mixin.client;

import com.mojang.renderpearl.backend.vulkan.DescriptorPool;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** RenderPearl 26.4 binds input attachments for improved transparency, but its pool
 * only reserves uniform buffers, combined samplers and texel buffers. On a strict
 * driver even a fresh pool could never satisfy the first input attachment request. */
@Mixin(DescriptorPool.class)
public abstract class DescriptorPoolMixin {
    @ModifyArg(method = "<init>", index = 0, at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/VkDescriptorPoolCreateInfo;pPoolSizes(Lorg/lwjgl/vulkan/VkDescriptorPoolSize$Buffer;)Lorg/lwjgl/vulkan/VkDescriptorPoolCreateInfo;"))
    private VkDescriptorPoolSize.Buffer saltsAntiAliasing$reserveInputs(VkDescriptorPoolSize.Buffer sizes) {
        int count = sizes.remaining();
        for (int i = sizes.position(); i < sizes.limit(); i++) {
            if (sizes.get(i).type() == VK12.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT) return sizes;
        }
        // Use the constructor's active stack frame, which encloses vkCreateDescriptorPool.
        var result = VkDescriptorPoolSize.calloc(count + 1, MemoryStack.stackGet());
        for (int i = 0; i < count; i++) result.get(i).set(sizes.get(sizes.position() + i));
        // Up to four inputs per OIT set. Keep the same small allocation tier as texel
        // buffers and let RenderPearl acquire another pool if this one fills up.
        result.get(count).type(VK12.VK_DESCRIPTOR_TYPE_INPUT_ATTACHMENT).descriptorCount(128);
        return result;
    }
}
