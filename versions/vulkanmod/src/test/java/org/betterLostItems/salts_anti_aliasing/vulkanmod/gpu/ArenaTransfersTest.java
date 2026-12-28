package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.ByteBuffer;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

class ArenaTransfersTest {
    private static final int READ = VK_ACCESS_TRANSFER_READ_BIT;
    private static final int WRITE = VK_ACCESS_TRANSFER_WRITE_BIT;
    private static final int OFFSET = 1_228_800;
    private static final int BYTES = 40_960;

    @Test void aBarrierNeverForgetsTheWriteItPrecedes() {
        var transfers = new ArenaTransfers();
        transfers.begin(1);
        assertEquals(0, transfers.prior(1, 7, OFFSET, BYTES, WRITE));
        assertEquals(0, transfers.prior(1, 7, OFFSET + BYTES, BYTES, WRITE));
        assertEquals(WRITE, transfers.prior(1, 7, OFFSET, BYTES, WRITE));
        assertEquals(WRITE, transfers.prior(1, 7, OFFSET, BYTES, WRITE));
        assertEquals(WRITE, transfers.prior(1, 7, OFFSET - 4, 8, READ));
        assertEquals(READ | WRITE, transfers.prior(1, 7, OFFSET, 4, WRITE));
        transfers.begin(1);
        assertEquals(0, transfers.prior(1, 7, OFFSET, BYTES, READ));
        assertEquals(0, transfers.prior(1, 7, OFFSET, BYTES, READ));
        assertEquals(READ, transfers.prior(1, 7, OFFSET, BYTES, WRITE));
    }

    @Test void aliasPressureAndAnInterleavedCommandBufferNeverErasePendingWrites() {
        var transfers = new ArenaTransfers();
        transfers.begin(1);
        for (long id = 1; id < 1024; id++) transfers.prior(1, id, 0, 64, WRITE);
        for (long id = 1; id < 1024; id++)
            assertEquals(WRITE, transfers.prior(1, id, 0, 64, READ));
        transfers.begin(2);
        assertEquals(WRITE, transfers.prior(1, 42, 0, 64, READ));
        assertEquals(0, transfers.prior(2, 42, 0, 64, READ));
    }

    @Test
    @EnabledIfSystemProperty(named = "salts.gpuValidation", matches = "true")
    void repeatedChunkWritesAndGrowthCopyPreserveTheLastSubmittedBytes() {
        int usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        try (var gpu = new HeadlessVulkan();
             var staging = new VulkanHostBuffer(gpu.context, BYTES * 4, VK_BUFFER_USAGE_TRANSFER_SRC_BIT);
             var arena = new VulkanHostBuffer(gpu.context, OFFSET + BYTES, usage);
             var grown = new VulkanHostBuffer(gpu.context, BYTES, usage)) {
            byte[] inputs = new byte[BYTES * 4];
            for (int i = 0; i < inputs.length; i++) inputs[i] = (byte) (17 * i + i / BYTES);
            staging.write(ByteBuffer.wrap(inputs));
            var transfers = new ArenaTransfers();
            gpu.begin();
            transfers.begin(gpu.commands.address());
            for (int i = 0; i < 3; i++)
                copy(transfers, gpu.commands, staging.buffer, i * BYTES, arena.buffer, OFFSET);
            copy(transfers, gpu.commands, staging.buffer, 0, grown.buffer, 0);
            copy(transfers, gpu.commands, arena.buffer, OFFSET, grown.buffer, 0);
            copy(transfers, gpu.commands, staging.buffer, 3 * BYTES, arena.buffer, OFFSET);
            arena.prepareHostRead(gpu.commands);
            grown.prepareHostRead(gpu.commands);
            gpu.submit();
            byte[] actual = new byte[BYTES];
            grown.read().get(actual);
            assertArrayEquals(Arrays.copyOfRange(inputs, 2 * BYTES, 3 * BYTES), actual);
            arena.read().position(OFFSET).get(actual);
            assertArrayEquals(Arrays.copyOfRange(inputs, 3 * BYTES, 4 * BYTES), actual);
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "salts.gpuValidation", matches = "true")
    void immediateGrowthOrdersPreviouslySubmittedTransfersAndWaitsForItsFence() {
        int usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        try (var gpu = new HeadlessVulkan();
             var source = new VulkanHostBuffer(gpu.context, OFFSET + BYTES, usage);
             var grown = new VulkanHostBuffer(gpu.context, OFFSET + 2 * BYTES, usage);
             var stack = MemoryStack.stackPush()) {
            var info = VkFenceCreateInfo.calloc(stack).sType$Default().flags(VK_FENCE_CREATE_SIGNALED_BIT);
            var fence = stack.mallocLong(1);
            VulkanContext.check(vkCreateFence(gpu.device, info, null, fence), "Create relocation test fence");
            try {
                gpu.begin();
                vkCmdFillBuffer(gpu.commands, source.buffer, OFFSET, BYTES, 0x12345678);
                gpu.submit();
                gpu.begin();
                ArenaTransfers.relocate(gpu.queue, gpu.commands, fence.get(0),
                        source.buffer, OFFSET, grown.buffer, OFFSET + BYTES, BYTES);
                assertEquals(VK_SUCCESS, vkGetFenceStatus(gpu.device, fence.get(0)));
                gpu.begin();
                grown.prepareHostRead(gpu.commands);
                gpu.submit();
                ByteBuffer actual = grown.read();
                for (int offset = OFFSET + BYTES; offset < actual.capacity(); offset += Integer.BYTES)
                    assertEquals(0x12345678, actual.getInt(offset));
            } finally {
                vkDestroyFence(gpu.device, fence.get(0), null);
            }
        }
    }

    private static void copy(ArenaTransfers transfers, VkCommandBuffer commands,
                             long source, long src, long destination, long dst) {
        try (var stack = MemoryStack.stackPush()) {
            transfers.beforeCopy(commands, source, src, destination, dst, BYTES);
            var region = VkBufferCopy.calloc(1, stack).srcOffset(src).dstOffset(dst).size(BYTES);
            vkCmdCopyBuffer(commands, source, destination, region);
        }
    }
}
