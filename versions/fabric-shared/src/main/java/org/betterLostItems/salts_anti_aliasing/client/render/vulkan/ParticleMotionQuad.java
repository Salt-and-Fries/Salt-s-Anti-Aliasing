package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import java.util.ArrayList;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/** The same corner order and billboard transform used by vanilla QuadParticleRenderState. */
public final class ParticleMotionQuad {
    private ParticleMotionQuad() {}

    public static float[] positions(float x, float y, float z, Quaternionfc rotation, float scale) {
        float[] result = new float[12];
        corners(result, new Vector3f(), x, y, z, rotation, scale);
        return result;
    }

    /** Extraction owns one stream. Neither bank holds identities, layers or world references.
     * A capture can be compared through the entire next frame, then its storage can be reused. */
    public static final class Stream {
        private final Vector3f scratch = new Vector3f();
        private ArrayList<float[]> current = new ArrayList<>();
        private ArrayList<float[]> previous = new ArrayList<>();
        private int used;

        public void beginFrame() {
            if (used < current.size()) current.subList(used, current.size()).clear();
            var free = previous;
            previous = current;
            current = free;
            used = 0;
        }

        public float[] capture(float x, float y, float z, Quaternionfc rotation, float scale) {
            if (used == current.size()) current.add(new float[12]);
            float[] data = current.get(used++);
            corners(data, scratch, x, y, z, rotation, scale);
            return data;
        }

        public void clear() {
            current.clear();
            previous.clear();
            used = 0;
        }
    }

    private static void corners(float[] result, Vector3f point, float x, float y, float z, Quaternionfc rotation, float scale) {
        for (int i = 0; i < 4; i++) {
            point.set(i < 2 ? 1 : -1, i == 0 || i == 3 ? -1 : 1, 0).rotate(rotation).mul(scale).add(x, y, z);
            result[i * 3] = point.x;
            result[i * 3 + 1] = point.y;
            result[i * 3 + 2] = point.z;
        }
    }
}
