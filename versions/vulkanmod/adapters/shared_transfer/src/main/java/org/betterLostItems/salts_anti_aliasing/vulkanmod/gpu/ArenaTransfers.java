package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.util.Arrays;

import static org.lwjgl.vulkan.VK10.*;

/** Tracks both sides of copies within a single recording of a VulkanMod chunk upload batch. */
public final class ArenaTransfers {
    // Keep a conservative byte envelope per buffer. A hash collision never evicts a live
    // envelope. It only costs a range barrier for the colliding buffer until the next batch.
    private static final int SLOTS = 256;
    private final long[] handles = new long[SLOTS], low = new long[SLOTS], high = new long[SLOTS];
    private final int[] accesses = new int[SLOTS];
    private long recording;

    public void begin(long commands) {
        recording = commands;
        Arrays.fill(handles, 0L);
    }

    /** Returns prior access types which could conflict, before merging the new interval. */
    int prior(long commands, long buffer, long offset, long bytes, int access) {
        int conflicts = access == VK_ACCESS_TRANSFER_READ_BIT ? VK_ACCESS_TRANSFER_WRITE_BIT
                : VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT;
        if (commands != recording) return conflicts;
        int slot = (int) ((buffer * 0x9E3779B97F4A7C15L) >>> 56);
        long end = offset + bytes;
        if (handles[slot] == 0) {
            handles[slot] = buffer;
            low[slot] = offset;
            high[slot] = end;
            accesses[slot] = access;
            return 0;
        }
        if (handles[slot] != buffer) return conflicts;
        int prior = offset < high[slot] && end > low[slot] ? accesses[slot] & conflicts : 0;
        low[slot] = Math.min(low[slot], offset);
        high[slot] = Math.max(high[slot], end);
        accesses[slot] |= access;
        return prior;
    }

    public void beforeCopy(VkCommandBuffer commands, long source, long sourceOffset,
                           long destination, long destinationOffset, long bytes) {
        int read = prior(commands.address(), source, sourceOffset, bytes, VK_ACCESS_TRANSFER_READ_BIT);
        int write = prior(commands.address(), destination, destinationOffset, bytes, VK_ACCESS_TRANSFER_WRITE_BIT);
        if ((read | write) == 0) return;
        try (var stack = MemoryStack.stackPush()) {
            var barriers = VkBufferMemoryBarrier.calloc(read != 0 && write != 0 ? 2 : 1, stack);
            if (read != 0) range(barriers.get(0), source, sourceOffset, bytes, read, VK_ACCESS_TRANSFER_READ_BIT);
            if (write != 0) range(barriers.get(read != 0 ? 1 : 0), destination, destinationOffset,
                    bytes, write, VK_ACCESS_TRANSFER_WRITE_BIT);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                    0, null, barriers, null);
        }
    }

    /**
     * The early AreaBuffer implementations wait for pending uploads and then grow an exclusive
     * vertex/index buffer synchronously. The caller owns the graphics queue lock and a fresh
     * recording from its pool. Return the slot only after a successful fence wait.
     */
    public static void relocate(VkQueue graphics, VkCommandBuffer commands, long fence,
                                long source, long sourceOffset, long destination, long destinationOffset, long bytes) {
        var device = commands.getDevice();
        try (var stack = MemoryStack.stackPush()) {
            int arenaStages = VK_PIPELINE_STAGE_TRANSFER_BIT | VK_PIPELINE_STAGE_VERTEX_INPUT_BIT;
            int arenaAccess = VK_ACCESS_TRANSFER_READ_BIT | VK_ACCESS_TRANSFER_WRITE_BIT
                    | VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT | VK_ACCESS_INDEX_READ_BIT;
            var barrier = VkBufferMemoryBarrier.calloc(1, stack);
            range(barrier.get(0), source, sourceOffset, bytes, arenaAccess, VK_ACCESS_TRANSFER_READ_BIT);
            vkCmdPipelineBarrier(commands, arenaStages, VK_PIPELINE_STAGE_TRANSFER_BIT, 0, null, barrier, null);
            var region = VkBufferCopy.calloc(1, stack).srcOffset(sourceOffset).dstOffset(destinationOffset).size(bytes);
            vkCmdCopyBuffer(commands, source, destination, region);
            range(barrier.get(0), destination, destinationOffset, bytes, VK_ACCESS_TRANSFER_WRITE_BIT, arenaAccess);
            vkCmdPipelineBarrier(commands, VK_PIPELINE_STAGE_TRANSFER_BIT, arenaStages, 0, null, barrier, null);

            // These releases' CommandPool.submitCommands discards VkResult, which can
            // otherwise leave a synchronous copy waiting forever on a failed submission.
            var submit = VkSubmitInfo.calloc(stack).sType$Default().pCommandBuffers(stack.pointers(commands.address()));
            VulkanContext.check(vkEndCommandBuffer(commands), "End arena relocation");
            VulkanContext.check(vkResetFences(device, fence), "Reset arena relocation fence");
            VulkanContext.check(vkQueueSubmit(graphics, submit, fence), "Submit arena relocation");
            VulkanContext.check(vkWaitForFences(device, fence, true, -1L), "Complete arena relocation");
        }
    }

    private static void range(VkBufferMemoryBarrier barrier, long buffer, long offset, long bytes, int prior, int next) {
        barrier.sType$Default().buffer(buffer).offset(offset).size(bytes)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .srcAccessMask(prior).dstAccessMask(next);
    }
}
