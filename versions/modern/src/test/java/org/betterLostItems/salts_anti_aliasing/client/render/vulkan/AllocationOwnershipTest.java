package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class AllocationOwnershipTest {
    @Test
    void failedStagingAndDeviceGrowthPermitSmallerDrawAndRepeatedClose() {
        for (boolean nativeAllocation : new boolean[]{false, true}) {
            List<Integer> releases = new ArrayList<>();
            AtomicInteger allocations = new AtomicInteger();
            var buffer = new MotionBuffer<>(capacity -> {
                int id = allocations.incrementAndGet();
                if (id == 2) {
                    if (nativeAllocation) throw new OutOfMemoryError("staging");
                    throw new IllegalStateException("GPU");
                }
                return id;
            }, releases::add);
            assertEquals(1, buffer.ensure(144));
            assertEquals(1, buffer.ensure(4096));
            assertEquals(4096, buffer.capacity());
            if (nativeAllocation) assertThrows(OutOfMemoryError.class, () -> buffer.ensure(8192));
            else assertThrows(IllegalStateException.class, () -> buffer.ensure(8192));
            assertEquals(0, buffer.capacity());
            assertEquals(3, buffer.ensure(144));
            buffer.close();
            buffer.close();
            assertEquals(List.of(1, 3), releases);
        }
    }

    @Test
    void attachmentRollbackCoversTextureAndViewFailures() {
        for (int stage = 0; stage < 4; stage++) {
            int failAt = stage;
            List<Integer> owned = new ArrayList<>(), released = new ArrayList<>();
            Runnable release = () -> {
                released.addAll(owned);
                owned.clear();
            };
            assertThrows(IllegalStateException.class, () -> TargetConstruction.allocate(() -> {
                for (int i = 0; i < 4; i++) {
                    if (i == failAt) throw new IllegalStateException("injected");
                    owned.add(i);
                }
            }, release));
            release.run();
            assertTrue(owned.isEmpty());
            assertEquals(List.of(0, 1, 2, 3).subList(0, stage), released);
        }
    }
}
