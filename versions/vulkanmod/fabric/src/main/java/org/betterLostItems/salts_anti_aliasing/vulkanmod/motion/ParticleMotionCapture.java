package org.betterLostItems.salts_anti_aliasing.vulkanmod.motion;

import net.minecraft.client.Minecraft;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.ParticleMotionQuad;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.motion.ParticleMotionGeometry.Quad;

import java.util.*;
import java.util.function.BiConsumer;

/** The extraction phase may precede world setup. Reconcile eligibility again before upload. */
public abstract class ParticleMotionCapture {
    private static final org.joml.Quaternionf ROTATION = new org.joml.Quaternionf();
    private static final ParticleMotionQuad.Stream POSITIONS = new ParticleMotionQuad.Stream();
    private static IdentityHashMap<Object, List<Quad>> current = new IdentityHashMap<>();
    private static IdentityHashMap<Object, List<Quad>> previous = new IdentityHashMap<>();
    private static Object level;
    private static boolean enabled;
    private static int count, unmatched, dropped, maxQuads;

    public static void beginExtraction() {
        if (!SaltsVulkanModClient.particleView()) return;
        var nextLevel = Minecraft.getInstance().level;
        if (!SaltsVulkanModClient.motionEligible() || nextLevel == null) {
            if (enabled) clear();
            return;
        }
        if (level != nextLevel) clear();
        var config = SaltsVulkanModClient.configSnapshot();
        maxQuads = config.tuning.motionVertexBudget.vertices() / 6;
        POSITIONS.beginFrame();
        previous.clear();
        var empty = previous;
        previous = current;
        current = empty;
        level = nextLevel;
        enabled = true;
        count = unmatched = dropped = 0;
    }

    static float[] positions(float x, float y, float z, float qx, float qy, float qz, float qw, float size) {
        if (!enabled || !SaltsVulkanModClient.particleView()) return null;
        if (count >= maxQuads) { dropped++; return null; }
        return POSITIONS.capture(x, y, z, ROTATION.set(qx, qy, qz, qw), size);
    }

    static void append(Object identity, Quad quad) {
        current.computeIfAbsent(identity, k -> new ArrayList<>(1)).add(quad);
        count++;
    }

    public static void forEach(BiConsumer<Quad, Quad> consumer) {
        unmatched = 0;
        if (!enabled) return;
        for (var entry : current.entrySet()) {
            var old = previous.get(entry.getKey());
            for (int i = 0; i < entry.getValue().size(); i++) {
                Quad now = entry.getValue().get(i);
                Quad before = old != null && i < old.size() && old.get(i).layer() == now.layer()
                        ? old.get(i) : null;
                if (before == null) { unmatched++; continue; }
                consumer.accept(now, before);
            }
        }
    }

    public static int capturedQuads() { return count; }
    public static boolean needsFallback(Object identity) {
        return enabled && SaltsVulkanModClient.particleView() && !current.containsKey(identity);
    }
    public static int unmatchedQuads() { return unmatched; }
    public static int droppedQuads() { return dropped; }

    public static void clear() {
        if (!enabled && level == null) return;
        current.clear();
        previous.clear();
        POSITIONS.clear();
        level = null;
        enabled = false;
        count = unmatched = dropped = 0;
    }
}
