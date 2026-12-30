package org.betterLostItems.salts_anti_aliasing.mixin.client.iris;

import org.lwjgl.vulkan.VkPhysicalDeviceProperties2;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/** Iris 1.12.4's library probe allocates a zeroed properties struct without setting sType.
 * Keep its device/vendor decision intact and supply the required Vulkan structure tag. */
@Mixin(targets = "net.irisshaders.iris.vulkan.VulkanPipelineLibraries$1", remap = false)
abstract class IrisPipelineLibraryPropertiesMixin {
    @ModifyArg(method = "test", at = @At(value = "INVOKE", target =
            "Lorg/lwjgl/vulkan/VK13;vkGetPhysicalDeviceProperties2(Lorg/lwjgl/vulkan/VkPhysicalDevice;Lorg/lwjgl/vulkan/VkPhysicalDeviceProperties2;)V"), index = 1)
    private VkPhysicalDeviceProperties2 saltsAntiAliasing$initializeProperties(VkPhysicalDeviceProperties2 properties) {
        return properties.sType$Default();
    }
}
