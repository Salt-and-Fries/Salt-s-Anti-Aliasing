package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.HashMap;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Single-sample world pass for Drawer devices without KHR_dynamic_rendering. The same
 * attachment contract is used by pipeline creation, the window and offscreen targets.
 * The owning target releases this cache on resize after its submissions finish.
 */
public final class VulkanClassicPass implements AutoCloseable {
    private record Views(long color, long depth) {}
    private final VkDevice device;
    private final int colorFormat, depthFormat;
    private final Map<Views, Long> framebuffers = new HashMap<>();
    private long clearPass, loadPass;

    public VulkanClassicPass(VkDevice device, int colorFormat, int depthFormat) {
        this.device = device;
        this.colorFormat = colorFormat;
        this.depthFormat = depthFormat;
        loadPass = createPass(VK_ATTACHMENT_LOAD_OP_LOAD);
    }

    public long handle() { return loadPass; }

    private long createPass(int load) {
        try (var stack = MemoryStack.stackPush()) {
            var descriptions = VkAttachmentDescription.calloc(2, stack);
            int colorLayout = VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
            int depthLayout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;
            for (int i = 0; i < 2; i++) {
                int layout = i == 0 ? colorLayout : depthLayout;
                descriptions.get(i).format(i == 0 ? colorFormat : depthFormat).samples(1)
                        .loadOp(load).storeOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .stencilLoadOp(load).stencilStoreOp(VK_ATTACHMENT_STORE_OP_STORE)
                        .initialLayout(layout).finalLayout(layout);
            }
            var color = VkAttachmentReference.calloc(1, stack).attachment(0).layout(colorLayout);
            var depth = VkAttachmentReference.calloc(stack).attachment(1).layout(depthLayout);
            var subpass = VkSubpassDescription.calloc(1, stack).pipelineBindPoint(VK_PIPELINE_BIND_POINT_GRAPHICS)
                    .colorAttachmentCount(1).pColorAttachments(color).pDepthStencilAttachment(depth);
            var info = VkRenderPassCreateInfo.calloc(stack).sType$Default().pAttachments(descriptions).pSubpasses(subpass);
            var result = stack.mallocLong(1);
            VulkanContext.check(vkCreateRenderPass(device, info, null, result), "Create classic world pass");
            return result.get(0);
        }
    }

    public void begin(VkCommandBuffer commands, MemoryStack stack, VulkanImageResource color,
                      VulkanImageResource depth, boolean clear) {
        if (color.format != colorFormat || depth.format != depthFormat || color.width != depth.width
                || color.height != depth.height || color.samples != 1 || depth.samples != 1)
            throw new IllegalArgumentException("Incompatible classic world attachments");
        if (clear && clearPass == 0) clearPass = createPass(VK_ATTACHMENT_LOAD_OP_CLEAR);
        long framebuffer = framebuffers.computeIfAbsent(new Views(color.view, depth.view), key -> {
            var info = VkFramebufferCreateInfo.calloc(stack).sType$Default().renderPass(loadPass)
                    .pAttachments(stack.longs(key.color, key.depth)).width(color.width).height(color.height).layers(1);
            var result = stack.mallocLong(1);
            VulkanContext.check(vkCreateFramebuffer(device, info, null, result), "Create classic framebuffer");
            return result.get(0);
        });
        var info = VkRenderPassBeginInfo.calloc(stack).sType$Default().framebuffer(framebuffer)
                .renderPass(clear ? clearPass : loadPass);
        info.renderArea().extent().set(color.width, color.height);
        if (clear) {
            var values = VkClearValue.calloc(2, stack);
            values.get(0).color().float32(3, 1f);
            values.get(1).depthStencil().set(1f, 0);
            info.pClearValues(values);
        }
        color.synchronize(commands, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        depth.synchronize(commands, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        vkCmdBeginRenderPass(commands, info, VK_SUBPASS_CONTENTS_INLINE);
    }

    @Override public void close() {
        for (long framebuffer : framebuffers.values()) vkDestroyFramebuffer(device, framebuffer, null);
        framebuffers.clear();
        if (clearPass != 0) vkDestroyRenderPass(device, clearPass, null);
        if (loadPass != 0) vkDestroyRenderPass(device, loadPass, null);
        clearPass = loadPass = 0;
    }
}
