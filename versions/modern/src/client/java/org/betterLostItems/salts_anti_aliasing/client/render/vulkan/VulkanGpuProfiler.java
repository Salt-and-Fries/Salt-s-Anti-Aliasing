package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.systems.RenderSystem;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;

/** Sparse, nonblocking GPU measurements. Optional diagnostics must never cancel a draw. */
public final class VulkanGpuProfiler {
    private static final VulkanGpuProfiler INSTANCE = new VulkanGpuProfiler(VulkanGpuProfiler::allocate);

    // Capture the backend's typed handles only on sampled frames. Blaze3D and RenderPearl
    // expose the same operations under different package names.
    record Fence(BooleanSupplier ready, Runnable close) {}
    record Query(Runnable start, Supplier<Fence> finish, Runnable report, Runnable close) {}

    private final Function<String, Query> allocate;
    private final ArrayDeque<Scope> pending = new ArrayDeque<>();
    private long frame;
    private boolean sample;
    private boolean disabled;

    VulkanGpuProfiler(Function<String, Query> allocate) {
        this.allocate = allocate;
    }

    private static Query allocate(String label) {
        var device = RenderSystem.getDevice();
        double period = device.getDeviceInfo().timestampPeriod();
        if (!(period > 0)) return null;
        var pool = device.createTimestampQueryPool(2);
        return new Query(() -> device.createCommandEncoder().writeTimestamp(pool, 0), () -> {
            var encoder = device.createCommandEncoder();
            encoder.writeTimestamp(pool, 1);
            var fence = encoder.createFence();
            return new Fence(() -> fence.awaitCompletion(0), fence::close);
        }, () -> {
            var values = pool.getValues(0, 2);
            if (values[0].isPresent() && values[1].isPresent()) {
                double ms = (values[1].getAsLong() - values[0].getAsLong()) * period / 1_000_000.0;
                MetricsDiagnostics.info("gpu.profile", "pass_duration", "pass", label, "gpuMilliseconds", ms);
            }
        }, pool::close);
    }

    static void release() {
        INSTANCE.drain(null, null);
    }

    public static void beginFrame() {
        INSTANCE.advance(MetricsDiagnostics.enabled());
    }

    public static Scope scope(String label) {
        return INSTANCE.open(label);
    }

    void advance(boolean enabled) {
        sample = !disabled && enabled && ++frame % 120 == 0;
        while (!pending.isEmpty()) {
            Scope scope = pending.peek();
            try {
                if (!scope.fence.ready().getAsBoolean()) return;
                scope.query.report().run();
                pending.remove();
            } catch (RuntimeException failure) {
                drain(null, failure); // The current sample still belongs to the queue.
                return;
            }
            scope.dispose();
        }
    }

    Scope open(String label) {
        if (!sample || pending.size() >= 32) return Scope.INACTIVE;
        Scope scope = null;
        try {
            Query query = allocate.apply(label);
            if (query == null) return Scope.INACTIVE;
            scope = new Scope(this, query);
            query.start().run();
            return scope;
        } catch (RuntimeException failure) {
            drain(scope, failure);
            return Scope.INACTIVE;
        }
    }

    // Also drain unready samples on failure. Pool.close schedules deferred destruction
    // through the backend, including when a timestamp has already been recorded.
    private void drain(Scope partial, RuntimeException cause) {
        sample = false;
        var failures = new ArrayList<RuntimeException>();
        if (cause != null) failures.add(cause);
        if (partial != null) partial.dispose(failures);
        while (!pending.isEmpty()) pending.remove().dispose(failures);
        disabled = !failures.isEmpty();
        for (var failure : failures) VulkanFailures.requireRecoverable(failure);
        if (disabled) SaltsAntiAliasing.LOGGER.warn("GPU timing unavailable, disabling timestamp sampling", failures.getFirst());
    }

    public static final class Scope implements AutoCloseable {
        private static final Scope INACTIVE = new Scope(null, null);
        private final VulkanGpuProfiler owner;
        private Query query;
        private Fence fence;

        private Scope(VulkanGpuProfiler owner, Query query) {
            this.owner = owner;
            this.query = query;
        }

        @Override public void close() {
            if (query == null || fence != null) return;
            if (owner.disabled) {
                dispose();
                return;
            }
            try {
                fence = query.finish().get();
                owner.pending.add(this);
            } catch (RuntimeException failure) {
                owner.drain(this, failure);
            }
        }

        private void dispose() {
            try {
                if (fence != null) {
                    var current = fence;
                    fence = null;
                    current.close().run();
                }
                var current = query;
                query = null;
                current.close().run();
            } catch (RuntimeException failure) {
                owner.drain(this, failure);
            }
        }

        private void dispose(List<RuntimeException> failures) {
            var signal = fence;
            var pool = query;
            fence = null;
            query = null;
            try {
                if (signal != null) signal.close().run();
            } catch (RuntimeException failure) {
                failures.add(failure);
            }
            try {
                if (pool != null) pool.close().run();
            } catch (RuntimeException failure) {
                failures.add(failure);
            }
        }
    }
}
