package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.junit.jupiter.api.Test;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.AcquiredImageWait;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

class VulkanTransferTest {
    @Test void oneMainViewCanRecycleAnAcquiredFrameEvenAfterSixAuxiliaryViews() {
        AcquiredImageWait.acquired(VK_SUCCESS, 1);
        assertTrue(AcquiredImageWait.claimMainView());
        for (int i = 0; i < 6; i++) assertFalse(AcquiredImageWait.claimMainView());
        AcquiredImageWait.acquired(org.lwjgl.vulkan.KHRSwapchain.VK_SUBOPTIMAL_KHR, 1);
        assertTrue(AcquiredImageWait.claimMainView());
        AcquiredImageWait.acquired(org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR, 1);
        assertFalse(AcquiredImageWait.claimMainView());
    }

    @Test void earlyScreenshotWaitSurvivesRetryAndKeepsUnrelatedSemaphores() {
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var original = org.lwjgl.vulkan.VkSubmitInfo.calloc(stack).sType$Default().waitSemaphoreCount(2)
                    .pWaitSemaphores(stack.longs(11, 22)).pWaitDstStageMask(stack.ints(
                            VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT));
            AcquiredImageWait.acquired(VK_SUCCESS, 11);
            var early = org.lwjgl.vulkan.VkSubmitInfo.calloc(stack).sType$Default();
            assertEquals(VK_ERROR_OUT_OF_HOST_MEMORY, AcquiredImageWait.submit(early, copy -> {
                assertEquals(1, copy.waitSemaphoreCount());
                assertEquals(11, copy.pWaitSemaphores().get(0));
                return VK_ERROR_OUT_OF_HOST_MEMORY;
            }));
            assertEquals(VK_SUCCESS, AcquiredImageWait.submit(original, copy -> {
                assertEquals(2, copy.waitSemaphoreCount());
                assertEquals(11, copy.pWaitSemaphores().get(0));
                assertEquals(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, copy.pWaitDstStageMask().get(0));
                return VK_SUCCESS;
            }));
            assertEquals(VK_SUCCESS, AcquiredImageWait.submit(original, copy -> {
                assertEquals(1, copy.waitSemaphoreCount());
                assertEquals(22, copy.pWaitSemaphores().get(0));
                assertEquals(VK_PIPELINE_STAGE_TRANSFER_BIT, copy.pWaitDstStageMask().get(0));
                return VK_SUCCESS;
            }));
            assertEquals(2, original.waitSemaphoreCount());
            assertEquals(VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT, original.pWaitDstStageMask().get(0));
        } finally {
            AcquiredImageWait.acquired(org.lwjgl.vulkan.KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR, 0);
        }
    }

    @Test void unsupportedOptionalSurfaceBitsNeverRejectTheOriginalSwapchain() {
        int base = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        int all = base | VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        for (int missing : new int[]{VK_IMAGE_USAGE_SAMPLED_BIT, VK_IMAGE_USAGE_TRANSFER_SRC_BIT, VK_IMAGE_USAGE_TRANSFER_DST_BIT}) {
            int available = all & ~missing;
            var selected = VulkanSurfaceUsage.negotiate(base, available);
            assertFalse(selected.frameGeneration());
            assertEquals(available, selected.flags(), "Keep screenshot and sampling support independent of FG");
            assertEquals(available, VulkanSurfaceUsage.negotiate(available, available).flags());
        }
        assertEquals(all, VulkanSurfaceUsage.negotiate(base, all).flags());
        assertEquals(base, VulkanSurfaceUsage.negotiate(base, base).flags());
        assertTrue(VulkanSurfaceUsage.negotiate(base, all).frameGeneration());
        assertThrows(IllegalArgumentException.class, () -> VulkanSurfaceUsage.negotiate(all, base));
    }

    @Test void sameFormatDepthCanBeCopiedWithoutBlitSupportButNotRescaledOrFlipped() {
        int depth = VK_FORMAT_D32_SFLOAT;
        assertEquals(VulkanImageOps.Operation.COPY, VulkanImageOps.select(true, true, true, depth, depth, 0, 0));
        assertEquals(VulkanImageOps.Operation.DRAW, VulkanImageOps.select(true, true, false, depth, depth, 0, 0));
        assertEquals(VulkanImageOps.Operation.DRAW, VulkanImageOps.select(true, true, false, depth, VK_FORMAT_D16_UNORM,
                VK_FORMAT_FEATURE_BLIT_SRC_BIT, VK_FORMAT_FEATURE_BLIT_DST_BIT));
        assertEquals(VulkanImageOps.Operation.BLIT, VulkanImageOps.select(true, true, false, depth, depth,
                VK_FORMAT_FEATURE_BLIT_SRC_BIT, VK_FORMAT_FEATURE_BLIT_DST_BIT));
    }

    @Test void colorRescalingUsesOnlySupportedLinearTransfers() {
        int src = VK_FORMAT_FEATURE_BLIT_SRC_BIT;
        int dst = VK_FORMAT_FEATURE_BLIT_DST_BIT;
        int linear = VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
        int rgba = VK_FORMAT_R8G8B8A8_UNORM;
        assertEquals(VulkanImageOps.Operation.DRAW, VulkanImageOps.select(true, false, false, rgba, rgba, src, dst));
        assertEquals(VulkanImageOps.Operation.DRAW, VulkanImageOps.select(false, false, false, rgba, rgba, src | linear, dst));
        assertEquals(VulkanImageOps.Operation.BLIT, VulkanImageOps.select(true, false, false, rgba, rgba, src | linear, dst));
    }
}
