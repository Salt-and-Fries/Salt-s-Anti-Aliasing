package org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.vulkanmod.vulkan.*;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.*;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.LegacyRenderer;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.*;
import org.spongepowered.asm.mixin.Mixin;
import static org.lwjgl.vulkan.VK10.*;
/** Submit the actual acquired image before the native independent screenshot queue reads it. */
@Mixin(value = VulkanImage.class, remap = false)
abstract class ReadbackSubmissionMixin {
    @WrapMethod(method = "downloadTexture")
    private static void salts$read(int width, int height, int bytes, java.nio.ByteBuffer pixels, long image, Operation<Void> original) {
        if (!LegacyRenderer.isRecording()) { original.call(width, height, bytes, pixels, image); return; }
        var renderer = LegacyRenderer.getInstance();
        var framebuffer = renderer.salts$boundFramebuffer();
        var commands = LegacyRenderer.getCommandBuffer();
        var chain = Vulkan.getSwapChain();
        int index = LegacyRenderer.imageIndex();
        if (chain.getImageId(index) != image) throw new IllegalArgumentException("Readback did not target the acquired swapchain image");
        var states = ((SwapchainAccessor) chain).salts$layouts();
        var context = new VulkanContext(Vulkan.getDevice(), Vulkan.getAllocator());
        var source = VulkanImageResource.borrow(context, image, chain.getImageView(index), width, height, chain.format,
                VK_IMAGE_ASPECT_COLOR_BIT, 1, () -> states[index], next -> states[index] = next, SwapchainBridge.usage(image));
        VulkanScreenshot.download(context, Vulkan.getGraphicsQueue(), commands, source,
                renderer::endRenderPass, Synchronization.INSTANCE::waitFences,
                handle -> original.call(width, height, bytes, pixels, handle),
                () -> { if (framebuffer != null) renderer.beginRendering(null, framebuffer); });
    }
}
