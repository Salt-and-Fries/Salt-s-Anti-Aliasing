package org.betterLostItems.salts_anti_aliasing.vulkanmod;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.*;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.motion.EntityMotionGeometry;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.motion.ParticleMotionGeometry;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

/** CPU streams are reused after the draw has copied their active prefixes to fenced upload slots. */
final class MotionStreams {
    private static final int[] QUAD = {0, 1, 2, 2, 3, 0}, TRIANGLE = {0, 1, 2};
    private static final int ENTITY_BYTES = 6 * Float.BYTES;
    private static final int PARTICLE_BYTES = 10 * Float.BYTES;
    private ByteBuffer geometry;
    private int particleQuads;
    private final LinkedHashMap<Object, Group> groups = new LinkedHashMap<>();

    private static final class Group {
        ByteBuffer vertices;
        VulkanImageResource atlas;
    }

    private static ByteBuffer reserve(ByteBuffer data, int bytes) {
        if (data != null && data.remaining() >= bytes) return data;
        int size = Math.addExact(data == null ? 0 : data.position(), bytes);
        int capacity = Integer.highestOneBit(size - 1) << 1;
        var next = ByteBuffer.allocate(capacity <= 0 ? size : capacity).order(ByteOrder.nativeOrder());
        if (data != null) next.put(data.flip());
        return next;
    }

    ByteBuffer geometry(AntiAliasingConfig config, TemporalView temporal) {
        if (!config.usesHistoryBuffers() || temporal.resetHistory() || !config.tuning.entityMotion) return null;
        if (geometry != null) geometry.clear();
        int count = EntityMotionGeometry.forEachMatched((now, old, primitive) -> {
            int[] order = primitive == 4 ? QUAD : TRIANGLE;
            int vertices = now.size() / (primitive * 3) * order.length;
            geometry = reserve(geometry, Math.multiplyExact(vertices, ENTITY_BYTES));
            for (int q = 0; q < now.size(); q += primitive * 3) for (int vertex : order) {
                int offset = q + vertex * 3;
                for (int i = 0; i < 3; i++) geometry.putFloat(now.getFloat(offset + i));
                for (int i = 0; i < 3; i++) geometry.putFloat(old.getFloat(offset + i));
            }
        });
        return count == 0 ? null : geometry.flip();
    }

    int particleQuads() { return particleQuads; }

    List<VulkanPostEffects.ParticleBatch> particles(AntiAliasingConfig config, TemporalView temporal) {
        particleQuads = 0;
        if (!config.usesHistoryBuffers() || temporal.resetHistory() || !config.tuning.entityMotion) return List.of();
        for (var group : groups.values()) {
            group.atlas = null;
            if (group.vertices != null) group.vertices.clear();
        }
        ParticleMotionGeometry.forEach((now, old) -> {
            var atlas = now.layer().textureAtlasLocation();
            var group = groups.computeIfAbsent(atlas, key -> new Group());
            if (group.atlas == null) group.atlas = SaltsVulkanModClient.atlas(atlas);
            // An atlas can be replaced before the first upload of a resource reload.
            // Its contents cannot be sampled or transitioned back to UNDEFINED.
            if (group.atlas.layout() == org.lwjgl.vulkan.VK10.VK_IMAGE_LAYOUT_UNDEFINED) {
                RenderingHealth.secondaryFailure("Particle atlas awaiting upload");
                return;
            }
            var data = group.vertices = reserve(group.vertices, QUAD.length * PARTICLE_BYTES);
            for (int vertex : QUAD) {
                for (int i = 0; i < 3; i++) data.putFloat(now.positions()[vertex * 3 + i]);
                for (int i = 0; i < 3; i++) data.putFloat(old.positions()[vertex * 3 + i]);
                data.putFloat(vertex < 2 ? now.u1() : now.u0());
                data.putFloat(vertex == 0 || vertex == 3 ? now.v1() : now.v0());
                data.putFloat(now.alpha());
                data.putFloat(now.layer().translucent() ? config.tuning.dlssParticleAlphaThreshold : .1f);
            }
            particleQuads++;
        });
        groups.values().removeIf(group -> group.atlas == null || group.vertices == null || group.vertices.position() == 0);
        if (groups.isEmpty()) return List.of();
        var batches = new ArrayList<VulkanPostEffects.ParticleBatch>(groups.size());
        for (var group : groups.values()) batches.add(new VulkanPostEffects.ParticleBatch(group.atlas, group.vertices.flip()));
        return batches;
    }

    void clear() {
        geometry = null;
        groups.clear();
        particleQuads = 0;
    }
}
