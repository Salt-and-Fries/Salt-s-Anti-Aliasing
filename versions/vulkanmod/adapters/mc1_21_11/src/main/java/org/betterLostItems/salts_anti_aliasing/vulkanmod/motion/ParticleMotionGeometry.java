package org.betterLostItems.salts_anti_aliasing.vulkanmod.motion;

import net.minecraft.client.particle.SingleQuadParticle;

public final class ParticleMotionGeometry extends ParticleMotionCapture {
    public record Quad(SingleQuadParticle.Layer layer, float[] positions,
                       float u0, float u1, float v0, float v1, float alpha) {}
    public static void capture(Object identity, SingleQuadParticle.Layer layer,
                               float x, float y, float z, float qx, float qy, float qz, float qw,
                               float size, float u0, float u1, float v0, float v1, int color) {
        var data = positions(x, y, z, qx, qy, qz, qw, size);
        if (data != null) append(identity, new Quad(layer, data, u0, u1, v0, v1, ((color >>> 24) & 255) / 255.0f));
    }
}
