package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkAttachmentReference2;
import org.lwjgl.vulkan.VkSubpassDescription2;

import static org.junit.jupiter.api.Assertions.assertEquals;

class SubpassPreservationTest {
    @Test
    void dropsUnusedAttachmentsAndRetainsPriorColorDepthAndInputReferences() {
        try (var stack = MemoryStack.stackPush()) {
            var passes = VkSubpassDescription2.calloc(3, stack);
            var color = VkAttachmentReference2.calloc(1, stack);
            color.get(0).attachment(2);
            var input = VkAttachmentReference2.calloc(2, stack);
            input.get(0).attachment(-1); // VK_ATTACHMENT_UNUSED does not mean slot 63.
            input.get(1).attachment(5);
            passes.get(0).colorAttachmentCount(1).pColorAttachments(color)
                    .pDepthStencilAttachment(VkAttachmentReference2.calloc(stack).attachment(1))
                    .pPreserveAttachments(stack.ints(0, 4, 5, 6));
            passes.get(1).pInputAttachments(input).pPreserveAttachments(stack.ints(0, 2, 4, 1));
            passes.get(2).pPreserveAttachments(stack.ints(63, 5, 2, 6, 1));

            SubpassPreservation.removePrematureReferences(passes);
            assertEquals(0, passes.get(0).preserveAttachmentCount());
            assertEquals(2, passes.get(1).preserveAttachmentCount());
            assertEquals(stack.ints(2, 1), passes.get(1).pPreserveAttachments());
            assertEquals(stack.ints(5, 2, 1), passes.get(2).pPreserveAttachments());
            assertEquals(2, passes.get(0).pColorAttachments().get(0).attachment());
        }
    }
}
