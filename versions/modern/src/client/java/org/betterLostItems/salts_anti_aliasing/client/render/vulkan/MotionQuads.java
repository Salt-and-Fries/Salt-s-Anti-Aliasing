package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import java.nio.ByteBuffer;
import java.util.function.Function;
import org.lwjgl.system.MemoryUtil;

/** Offset draws into one tightly packed stream. Never grow Minecraft's global
 * sequential buffer from an optional motion pass. */
final class MotionQuads {
    static final int WINDOW = 4 * 8192;
    private static final int[] CORNERS = {0, 1, 2, 3};
    private static final int[] EXPANDED = {0, 1, 2, 2, 3, 0};
    private static final int[] TRIANGLE = {0, 1, 2};

    private MotionQuads() {}

    static <T> T upload(Function<ByteBuffer, T> create) {
        var data = MemoryUtil.memAlloc(indices(WINDOW) * Short.BYTES);
        try {
            for (int first = 0; first < WINDOW; first += 4)
                for (int corner : EXPANDED) data.putShort((short) (first + corner));
            return create.apply(data.flip());
        } finally {
            MemoryUtil.memFree(data);
        }
    }

    static int indices(int vertices) {
        if ((vertices & 3) != 0 || vertices < 0) throw new IllegalArgumentException("Incomplete quad stream");
        return Math.min(WINDOW, vertices) / 4 * 6;
    }

    static int[] order(int primitive, boolean indexed) {
        return primitive == 3 ? TRIANGLE : indexed ? CORNERS : EXPANDED;
    }
}
