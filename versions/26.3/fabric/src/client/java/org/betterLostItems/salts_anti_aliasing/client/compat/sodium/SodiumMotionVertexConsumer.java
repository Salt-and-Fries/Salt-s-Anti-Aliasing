package org.betterLostItems.salts_anti_aliasing.client.compat.sodium;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import net.caffeinemc.mods.sodium.api.vertex.buffer.VertexBufferWriter;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.MotionCapturingVertexConsumer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/** Loaded only when Sodium is installed. Keep its bulk writer rather than forcing scalar emission. */
public final class SodiumMotionVertexConsumer extends MotionCapturingVertexConsumer implements VertexBufferWriter {
    private static final MethodHandle PUSH = writerMethod("push",
            MethodType.methodType(void.class, MemoryStack.class, long.class, int.class, VertexFormat.class));
    private static final MethodHandle CAN_USE_INTRINSICS = writerMethod("canUseIntrinsics", MethodType.methodType(boolean.class));
    private final VertexBufferWriter writer;

    public SodiumMotionVertexConsumer(VertexConsumer delegate, Positions positions) {
        super(delegate, positions);
        writer = delegate instanceof VertexBufferWriter bulk ? bulk : null;
    }

    @Override
    public boolean canUseIntrinsics() {
        return sodium$canUseIntrinsics();
    }

    public boolean sodium$canUseIntrinsics() {
        if (writer == null) return false;
        try {
            return (boolean) CAN_USE_INTRINSICS.invokeExact(writer);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new AssertionError("Unexpected checked exception from Sodium's vertex writer", failure);
        }
    }

    @Override
    public void push(MemoryStack stack, long ptr, int count, VertexFormat format) {
        sodium$push(stack, ptr, count, format);
    }

    public void sodium$push(MemoryStack stack, long ptr, int count, VertexFormat format) {
        if (!canUseIntrinsics()) throw new IllegalStateException("The nested consumer cannot accept bulk vertices");
        var position = format.getElement("Position");
        int stride = format.getVertexSize();
        // Entity formats use float3 positions. An unfamiliar encoding must never be read as floats,
        // nor may partial geometry be matched against a previous frame. Rendering still proceeds.
        if (position == null || position.format() != GpuFormat.RGB32_FLOAT
                || stride < 12 || position.offset() < 0 || position.offset() > stride - 12
                || count < 0 || (count > 0 && ptr == 0)) {
            positions.invalidate();
        } else {
            // Sodium explicitly allows the delegate to overwrite ptr. Consume it before forwarding;
            // retain only copied positions, never a pointer into the caller's MemoryStack.
            long vertex = ptr + position.offset();
            int capturing = Math.max(0, Math.min(count, positions.bulkLimit(count)));
            for (int i = 0; i < capturing; i++, vertex += stride) {
                positions.vertex(MemoryUtil.memGetFloat(vertex), MemoryUtil.memGetFloat(vertex + 4),
                        MemoryUtil.memGetFloat(vertex + 8));
            }
        }
        try {
            PUSH.invokeExact(writer, stack, ptr, count, format);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new AssertionError("Unexpected checked exception from Sodium's vertex writer", failure);
        }
    }

    // Sodium 0.9.3 renamed the bulk writer methods. Keep support for the earlier API in the same jar.
    private static MethodHandle writerMethod(String name, MethodType type) {
        var lookup = MethodHandles.publicLookup();
        try {
            try {
                return lookup.findVirtual(VertexBufferWriter.class, "sodium$" + name, type);
            } catch (NoSuchMethodException previousApi) {
                return lookup.findVirtual(VertexBufferWriter.class, name, type);
            }
        } catch (ReflectiveOperationException failure) {
            throw new ExceptionInInitializerError(failure);
        }
    }
}
