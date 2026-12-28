package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.NativeDrainException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RendererBoundaryTest {
    @Test void suppressedDeviceLossTakesPrecedenceEvenWithCyclicCleanupFailures() {
        var draw = new IllegalStateException("VK_ERROR_OUT_OF_DEVICE_MEMORY");
        var cleanup = new IllegalStateException("cleanup", draw);
        draw.addSuppressed(cleanup);
        assertTrue(VulkanFailures.retryWithFewerSamples(draw));
        cleanup.addSuppressed(VulkanFailureTypes.deviceLost());
        assertSame(draw, assertThrows(IllegalStateException.class, () -> VulkanFailures.retryWithFewerSamples(draw)));
    }

    @Test void indexedQuadsMatchTheExpandedDrawAcrossWindowBoundaries() {
        assertArrayEquals(new int[]{0, 1, 2}, MotionQuads.order(3, false));
        int[] corners = MotionQuads.order(4, true);
        int[] expanded = MotionQuads.order(4, false);
        int[] pattern = {0, 1, 2, 2, 3, 0};
        for (int i = 0; i < pattern.length; i++) assertEquals(expanded[i], corners[pattern[i]]);
        int total = MotionQuads.WINDOW * 2 + 4;
        int emitted = 0;
        for (int offset = 0; offset < total; offset += MotionQuads.WINDOW)
            emitted += MotionQuads.indices(total - offset);
        assertEquals(total / 4 * 6, emitted);
        assertThrows(IllegalArgumentException.class, () -> MotionQuads.indices(5));
        assertEquals(160, ParticleMotionBatch.QUAD_BYTES);
    }

    @Test void privateQuadIndexUploadRecoversAfterFailureAndCoversTheLastWindow() {
        assertThrows(IllegalStateException.class, () -> MotionQuads.upload(data -> {
            throw new IllegalStateException("injected allocation failure");
        }));
        int[] order = {0, 1, 2, 2, 3, 0};
        MotionQuads.upload(data -> {
            assertEquals(MotionQuads.indices(MotionQuads.WINDOW) * 2, data.remaining());
            for (int base = 0; base < MotionQuads.WINDOW; base += 4)
                for (int index : order) assertEquals(base + index, Short.toUnsignedInt(data.getShort()));
            return true;
        });
    }

    @Test void depthOnlyAndMixedAttachmentSamples() {
        assertEquals(4, VulkanMsaaState.mergeSamples(0, 4));
        assertEquals(8, VulkanMsaaState.mergeSamples(8, 8));
        assertThrows(IllegalStateException.class, () -> VulkanMsaaState.mergeSamples(2, 4));
    }

    @Test void abortsOnWrappedNativeDrainFailure() {
        var lost = new IllegalStateException("provider", new NativeDrainException("failed"));
        assertSame(lost, assertThrows(IllegalStateException.class, () -> VulkanFailures.requireRecoverable(lost)));
        VulkanFailures.requireRecoverable(new IllegalStateException("ordinary setup failure"));
    }

    @Test void onlyKnownVulkanAllocationFailuresCanRetry() {
        assertTrue(VulkanFailures.retryWithFewerSamples(new IllegalStateException("VK_ERROR_OUT_OF_DEVICE_MEMORY")));
        assertTrue(VulkanFailures.retryWithFewerSamples(new IllegalStateException("VK_ERROR_FORMAT_NOT_SUPPORTED")));
        assertThrows(IllegalStateException.class, () ->
                VulkanFailures.retryWithFewerSamples(new IllegalStateException("VK_ERROR_DEVICE_LOST")));
        assertFalse(VulkanFailures.retryWithFewerSamples(new IllegalArgumentException("bad usage")));
    }

    @Test void neverAttemptASecondDrawOnALostDeviceOrSwallowFailedRestoration() {
        var original = new IllegalStateException("upscale failed");
        var lost = assertThrows(RuntimeException.class,
                () -> VulkanFailures.checkDevice(org.lwjgl.vulkan.VK12.VK_ERROR_DEVICE_LOST));
        assertTrue(VulkanFailureTypes.isDeviceLoss(lost));
        assertSame(lost, assertThrows(RuntimeException.class,
                () -> VulkanFailures.restore(lost, () -> fail("blit after device loss"))));
        assertSame(lost, assertThrows(RuntimeException.class,
                () -> VulkanFailures.restore(original, () -> { throw lost; })));
        assertArrayEquals(new Throwable[]{original}, lost.getSuppressed());
        assertEquals(0, VulkanFailures.checkDevice(0));
    }

    @Test void allocationExceptionRestoresNestedTextureState() {
        assertThrows(OutOfMemoryError.class, () -> VulkanMsaaState.withTextureSampleCount(8, () -> {
            assertEquals(8, VulkanMsaaState.currentTextureSampleCount());
            assertEquals(4, VulkanMsaaState.withTextureSampleCount(4, VulkanMsaaState::currentTextureSampleCount));
            assertEquals(8, VulkanMsaaState.currentTextureSampleCount());
            throw new OutOfMemoryError("injected");
        }));
        assertEquals(1, VulkanMsaaState.currentTextureSampleCount());
    }
}
