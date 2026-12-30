package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.betterLostItems.salts_anti_aliasing.vulkanmod.AcquiredImageWait;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.function.LongConsumer;

import static org.lwjgl.vulkan.VK10.*;

/** Old VulkanMod downloads an image through a second, synchronous submission. */
public final class VulkanScreenshot {
    private VulkanScreenshot() {}

    public static void download(VulkanContext context, VkQueue queue, VkCommandBuffer commands,
                                VulkanImageResource source, Runnable suspend, Runnable fences,
                                LongConsumer download, Runnable resume) {
        boolean copy = (source.usage & VK_IMAGE_USAGE_TRANSFER_SRC_BIT) == 0;
        if (copy && (source.usage & VK_IMAGE_USAGE_SAMPLED_BIT) == 0)
            throw new IllegalStateException("This surface supports neither screenshot transfers nor sampling");
        // Allocate before interrupting VulkanMod. Most surfaces can download the acquired image directly.
        try (var target = copy ? VulkanImageResource.create(context, source.width, source.height, source.format,
                VK_IMAGE_ASPECT_COLOR_BIT, 1) : null;
             var effects = copy ? new VulkanPostEffects(context, 1) : null;
             var stack = MemoryStack.stackPush()) {
            suspend.run();
            int previous = source.layout();
            boolean submitted = false;
            var image = copy ? target : source;
            try {
                try {
                    if (copy) effects.restoreColor(commands, 0, source, target);
                    image.transition(commands, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
                } finally {
                    // Even a failed framebuffer allocation can have recorded barriers referencing
                    // the temporary target. Drain that work before it leaves this scope.
                    VulkanContext.check(vkEndCommandBuffer(commands), "End screenshot frame");
                    fences.run();
                    var submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commands));
                    VulkanContext.check(AcquiredImageWait.submit(submit, info -> vkQueueSubmit(queue, info, 0)), "Submit screenshot frame");
                    VulkanContext.check(vkQueueWaitIdle(queue), "Wait for screenshot frame");
                    submitted = true;
                }
                download.accept(image.image);
            } finally {
                if (submitted) {
                    VulkanContext.check(vkResetCommandBuffer(commands, 0), "Reset screenshot frame");
                    VulkanContext.check(vkBeginCommandBuffer(commands, VkCommandBufferBeginInfo.calloc(stack).sType$Default()), "Resume screenshot frame");
                    vkCmdSetDepthBias(commands, 0, 0, 0);
                    vkCmdSetLineWidth(commands, 1);
                    source.transition(commands, previous);
                    resume.run();
                }
            }
        }
    }
}
