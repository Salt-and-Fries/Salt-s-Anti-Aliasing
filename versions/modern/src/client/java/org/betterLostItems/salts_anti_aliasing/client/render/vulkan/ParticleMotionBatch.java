package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import net.minecraft.resources.Identifier;

import java.nio.ByteBuffer;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Count first, then stream into atlas-specific slices of one reusable upload.
 * Both passes visit the same immutable snapshot in particle order. */
final class ParticleMotionBatch {
    private static final int VERTEX_BYTES = 10 * Float.BYTES;
    static final int QUAD_BYTES = 4 * VERTEX_BYTES;
    private static final Map<Identifier, Range> GROUPS = new LinkedHashMap<>();
    static final class Range {
        int vertices;
        int cursor;
    }

    private ParticleMotionBatch() {}

    static void clear() { GROUPS.clear(); }
    static Set<Map.Entry<Identifier, Range>> groups() { return GROUPS.entrySet(); }

    static int reserve() {
        clear();
        ParticleMotionGeometry.forEach((now, old) ->
                GROUPS.computeIfAbsent(now.layer().textureAtlasLocation(), k -> new Range()).vertices += 4);
        int bytes = 0;
        for (Range range : GROUPS.values()) {
            range.cursor = bytes;
            bytes = Math.addExact(bytes, Math.multiplyExact(range.vertices, VERTEX_BYTES));
        }
        return bytes;
    }

    static void pack(ByteBuffer staging, float alphaThreshold) {
        ParticleMotionGeometry.forEach((now, old) -> {
            Range range = GROUPS.get(now.layer().textureAtlasLocation());
            staging.position(range.cursor);
            float threshold = now.layer().translucent() ? alphaThreshold : .1f;
            for (int i = 0; i < 4; i++) {
                for (int c = 0; c < 3; c++) staging.putFloat(now.positions()[i * 3 + c]);
                for (int c = 0; c < 3; c++) staging.putFloat(old.positions()[i * 3 + c]);
                staging.putFloat(i <= 1 ? now.u1() : now.u0());
                staging.putFloat(i == 0 || i == 3 ? now.v1() : now.v0());
                staging.putFloat(now.alpha()).putFloat(threshold);
            }
            range.cursor = staging.position();
        });
        // The final visited particle need not be in the final atlas.
        Range last = null;
        for (Range group : GROUPS.values()) last = group;
        staging.position(last == null ? 0 : last.cursor).flip();
    }
}
