package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

class VulkanMultisampleTargetTest {
    @Test void minimumSettingStillMultisamplesOnFourOnlyDrivers() {
        assertEquals(4, VulkanMultisampleTarget.<Integer>allocateSupported(1 | 4, 2, count -> count));
        assertEquals(2, VulkanMultisampleTarget.<Integer>allocateSupported(1 | 2 | 4, 2, count -> count));
        assertThrows(IllegalStateException.class, () ->
                VulkanMultisampleTarget.allocateSupported(1, 2, count -> fail("Unsupported " + count)));
    }

    @Test void retriesOnlyLowerSupportedCountsAfterAnAllocationFailure() {
        for (int result : List.of(VK_ERROR_OUT_OF_DEVICE_MEMORY, VK_ERROR_FORMAT_NOT_SUPPORTED)) {
            var attempts = new ArrayList<Integer>();
            int selected = VulkanMultisampleTarget.allocateSupported(16 | 8 | 2 | 1, 8, count -> {
                attempts.add(count);
                if (count == 8) VulkanContext.check(result, "Create image");
                return count;
            });
            assertEquals(2, selected);
            assertEquals(List.of(8, 2), attempts);
        }
    }

    @Test void neverRetriesDeviceLossOrTreatsSingleSampleAsMsaa() {
        var attempts = new ArrayList<Integer>();
        var lost = assertThrows(VulkanContext.VulkanFailure.class, () ->
                VulkanMultisampleTarget.allocateSupported(8 | 4 | 2, 16, count -> {
                    attempts.add(count);
                    VulkanContext.check(VK_ERROR_DEVICE_LOST, "Create image");
                    return count;
                }));
        assertEquals(VK_ERROR_DEVICE_LOST, lost.result);
        assertEquals(List.of(8), attempts);
        assertThrows(IllegalStateException.class, () ->
                VulkanMultisampleTarget.allocateSupported(8 | 1, 4, count -> fail("Unsupported " + count)));
        var exhausted = assertThrows(VulkanContext.VulkanFailure.class, () ->
                VulkanMultisampleTarget.allocateSupported(4 | 2 | 1, 4, count -> {
                    attempts.add(count);
                    VulkanContext.check(VK_ERROR_OUT_OF_DEVICE_MEMORY, "Create image");
                    return count;
                }));
        assertEquals(VK_ERROR_OUT_OF_DEVICE_MEMORY, exhausted.result);
        assertEquals(List.of(8, 4, 2), attempts);
    }
}
