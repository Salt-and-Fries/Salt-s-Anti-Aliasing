package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import java.util.function.Consumer;
import java.util.function.IntFunction;

/** One reusable motion buffer. Release before growth to avoid a second peak-size allocation. */
final class MotionBuffer<T> implements AutoCloseable {
    private final IntFunction<T> allocate;
    private final Consumer<T> release;
    private int capacity;
    private T resource;

    MotionBuffer(IntFunction<T> allocate, Consumer<T> release) {
        this.allocate = allocate;
        this.release = release;
    }

    int capacity() { return capacity; }

    T ensure(int bytes) {
        if (bytes <= 0) throw new IllegalArgumentException("Invalid motion buffer size " + bytes);
        if (bytes > capacity) {
            close();
            int rounded = bytes > (1 << 30) ? bytes : Math.max(4096, Integer.highestOneBit(bytes - 1) << 1);
            resource = allocate.apply(rounded);
            capacity = rounded;
        }
        return resource;
    }

    @Override public void close() {
        T old = resource;
        resource = null;
        capacity = 0;
        if (old != null) release.accept(old);
    }
}
