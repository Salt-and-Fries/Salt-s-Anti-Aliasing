package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkImageBlit;
import org.lwjgl.vulkan.VkBufferImageCopy;
import java.nio.ByteBuffer;

import static org.lwjgl.vulkan.VK10.*;

/** Transfer operations outside a VulkanMod render pass; image ownership remains explicit. */
public final class VulkanImageOps {
    private VulkanImageOps() {}

    public static void upload(VulkanContext context, VkCommandBuffer commands, VulkanFrameResources frame,
                              VulkanImageResource image, ByteBuffer pixels) {
        var staging = new VulkanHostBuffer(context, pixels.remaining(), VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
        try {
            staging.write(pixels);
            // Transfer ownership before the first command can reference this resource.
            frame.keepUntilFence(staging);
        } catch (RuntimeException | Error e) { staging.close(); throw e; }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var copy = VkBufferImageCopy.calloc(1, stack).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
            copy.imageSubresource().aspectMask(image.aspect).mipLevel(0).baseArrayLayer(0).layerCount(1);
            copy.imageOffset().set(0, 0, 0); copy.imageExtent().set(image.width, image.height, 1);
            image.transition(commands, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
            vkCmdCopyBufferToImage(commands, staging.buffer, image.image, image.layout(), copy);
        }
    }

    enum Operation { COPY, BLIT, DRAW }

    static Operation select(boolean transfer, boolean depth, boolean unscaledAndUpright,
                            int sourceFormat, int targetFormat, int sourceFeatures, int targetFeatures) {
        if (!transfer || (depth && sourceFormat != targetFormat)) return Operation.DRAW;
        if (unscaledAndUpright && sourceFormat == targetFormat) return Operation.COPY;
        int required = VK_FORMAT_FEATURE_BLIT_SRC_BIT | (depth ? 0 : VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT);
        return (sourceFeatures & required) == required && (targetFeatures & VK_FORMAT_FEATURE_BLIT_DST_BIT) != 0
                ? Operation.BLIT : Operation.DRAW;
    }

    static Operation operation(VulkanImageResource source, VulkanImageResource target, boolean flipY) {
        if (source.image == target.image || source.samples != 1 || target.samples != 1)
            throw new IllegalArgumentException("Transfer requires distinct single-sample images");
        boolean depth = (source.aspect & VK_IMAGE_ASPECT_DEPTH_BIT) != 0;
        if (depth != ((target.aspect & VK_IMAGE_ASPECT_DEPTH_BIT) != 0))
            throw new IllegalArgumentException("Cannot transfer between color and depth");
        boolean transfer = (source.usage & VK_IMAGE_USAGE_TRANSFER_SRC_BIT) != 0
                && (target.usage & VK_IMAGE_USAGE_TRANSFER_DST_BIT) != 0;
        return select(transfer, depth, !flipY && source.width == target.width && source.height == target.height,
                source.format, target.format, source.formatFeatures(), target.formatFeatures());
    }

    public static void blit(VkCommandBuffer commands, VulkanImageResource source, VulkanImageResource target, boolean flipY) {
        var operation = operation(source, target, flipY);
        if (operation == Operation.DRAW)
            throw new IllegalArgumentException("Unsupported transfer, use a graphics pass");
        source.synchronize(commands, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        target.synchronize(commands, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            int aspect = (source.aspect & VK_IMAGE_ASPECT_DEPTH_BIT) != 0 ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
            if (operation == Operation.COPY) {
                var copy = org.lwjgl.vulkan.VkImageCopy.calloc(1, stack);
                copy.srcSubresource().aspectMask(aspect).layerCount(1);
                copy.dstSubresource().aspectMask(aspect).layerCount(1);
                copy.extent().set(source.width, source.height, 1);
                vkCmdCopyImage(commands, source.image, source.layout(), target.image, target.layout(), copy);
                return;
            }
            var region = VkImageBlit.calloc(1, stack);
            region.srcSubresource().aspectMask(aspect).layerCount(1);
            region.dstSubresource().aspectMask(aspect).layerCount(1);
            region.srcOffsets(0).set(0, 0, 0); region.srcOffsets(1).set(source.width, source.height, 1);
            region.dstOffsets(0).set(0, flipY ? target.height : 0, 0);
            region.dstOffsets(1).set(target.width, flipY ? 0 : target.height, 1);
            vkCmdBlitImage(commands, source.image, source.layout(), target.image, target.layout(), region,
                    source.aspect == VK_IMAGE_ASPECT_COLOR_BIT ? VK_FILTER_LINEAR : VK_FILTER_NEAREST);
        }
    }
}
