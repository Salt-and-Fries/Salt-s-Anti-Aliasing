package org.betterLostItems.salts_anti_aliasing.vulkanmod.motion;

public final class ParticleMotionGeometry extends ParticleMotionCapture {
    public record Layer(net.minecraft.resources.ResourceLocation textureAtlasLocation, boolean translucent) {}
    public static final Layer TERRAIN = new Layer(net.minecraft.resources.ResourceLocation.withDefaultNamespace("textures/atlas/blocks.png"), false);
    public static final Layer OPAQUE = new Layer(net.minecraft.resources.ResourceLocation.withDefaultNamespace("textures/atlas/particles.png"), false);
    public static final Layer TRANSLUCENT = new Layer(OPAQUE.textureAtlasLocation(), true);
    public record Quad(Layer layer, float[] positions,
                       float u0, float u1, float v0, float v1, float alpha) {}
    public static void capture(Object identity, Layer layer,
                               float x, float y, float z, float qx, float qy, float qz, float qw,
                               float size, float u0, float u1, float v0, float v1, int color) {
        var data = positions(x, y, z, qx, qy, qz, qw, size);
        if (data != null) append(identity, new Quad(layer, data, u0, u1, v0, v1, ((color >>> 24) & 255) / 255.0f));
    }
}
