package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.junit.jupiter.api.Test;

import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class VulkanGpuProfilerTest {
    private enum Stage { ALLOCATE, START, FINISH, FENCE, POLL, READ, CLOSE_FENCE, CLOSE_POOL }

    private static final class Backend implements Function<String, VulkanGpuProfiler.Query> {
        final VulkanGpuProfiler profiler = new VulkanGpuProfiler(this);
        int attempts, pools, fences, closedPools, closedFences, reports;
        boolean ready = true;
        Stage failAt;
        RuntimeException failure = new IllegalStateException("injected profiler failure");

        Backend() { nextSample(); }

        void nextSample() {
            for (int i = 0; i < 120; ++i) profiler.advance(true);
        }

        void check(Stage stage) {
            if (stage == failAt) throw failure;
        }

        @Override public VulkanGpuProfiler.Query apply(String label) {
            attempts++;
            check(Stage.ALLOCATE);
            pools++;
            return new VulkanGpuProfiler.Query(() -> check(Stage.START), () -> {
                check(Stage.FINISH);
                check(Stage.FENCE);
                fences++;
                return new VulkanGpuProfiler.Fence(() -> {
                    check(Stage.POLL);
                    return ready;
                }, () -> {
                    closedFences++;
                    check(Stage.CLOSE_FENCE);
                });
            }, () -> {
                check(Stage.READ);
                reports++;
            }, () -> {
                closedPools++;
                check(Stage.CLOSE_POOL);
            });
        }

        void assertClosed() {
            assertEquals(pools, closedPools);
            assertEquals(fences, closedFences);
        }
    }

    @Test void failuresDrainOlderAndPartialSamplesAndDisableLaterFrames() {
        for (Stage stage : Stage.values()) {
            var backend = new Backend();
            backend.profiler.open("previous").close();
            backend.failAt = stage;
            var scope = backend.profiler.open("injected");
            scope.close();
            scope.close();
            backend.profiler.advance(true);
            backend.assertClosed();
            backend.failAt = null;
            backend.nextSample();
            backend.profiler.open("next").close();
            assertEquals(2, backend.attempts, stage.name());
        }
    }

    @Test void pendingResultsAreNonblockingAndStillRetireWhenRecordingEnds() {
        var backend = new Backend();
        backend.ready = false;
        var scope = backend.profiler.open("draw");
        scope.close();
        scope.close();
        backend.profiler.advance(false);
        assertEquals(0, backend.reports);
        assertEquals(0, backend.closedPools);
        backend.ready = true;
        backend.profiler.advance(false);
        assertEquals(1, backend.reports);
        backend.assertClosed();
    }

    @Test void failureInsideNestedScopeReleasesOuterQueryWithoutWritingAgain() {
        var backend = new Backend();
        try (var outer = backend.profiler.open("outer")) {
            backend.failAt = Stage.FINISH;
            backend.profiler.open("inner").close();
            backend.failAt = null;
        }
        assertEquals(0, backend.fences);
        backend.assertClosed();
    }

    @Test void deviceLossIsPropagatedAfterCleanupEvenDuringFenceDisposal() {
        for (Stage stage : Stage.values()) {
            var backend = new Backend();
            backend.failure = new IllegalStateException("backend", VulkanFailureTypes.deviceLost());
            backend.failAt = stage;
            assertSame(backend.failure, assertThrows(IllegalStateException.class, () -> {
                backend.profiler.open("draw").close();
                backend.profiler.advance(true);
            }));
            backend.assertClosed();
        }
    }
}
