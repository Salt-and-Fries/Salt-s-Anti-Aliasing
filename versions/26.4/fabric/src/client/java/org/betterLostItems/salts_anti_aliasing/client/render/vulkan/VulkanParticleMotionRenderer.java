package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.nio.ByteBuffer;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

/** Alpha-tested, nearest-visible particle velocity over the normal world/geometry field. */
public final class VulkanParticleMotionRenderer {
    private static RenderPipeline pipeline;
    private static final Map<Boolean,RenderPipeline> PIPELINES=new HashMap<>();
    private static GpuBuffer config;
    private static final MotionBuffer<ByteBuffer> STAGING = new MotionBuffer<>(MemoryUtil::memAlloc, MemoryUtil::memFree);
    private static final MotionBuffer<GpuBuffer> VERTICES = new MotionBuffer<>(capacity ->
            RenderSystem.getDevice().createBuffer(() -> "Salt's Particle Motion Vertices",
                    GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, capacity), GpuBuffer::close);
    private static int lastQuads;

    private VulkanParticleMotionRenderer() {}
    public static int lastRenderedQuads() { return lastQuads; }

    static void render(RenderTarget scene, RenderTarget motion, VulkanSceneTemporalController temporal) {
        lastQuads = 0;
        if (!temporal.tuning().entityMotion || temporal.resetHistoryThisFrame()
                || motion.getDepthTextureView() == null) return;
        int bytes = ParticleMotionBatch.reserve();
        if (bytes == 0) return;
        var vertices = VERTICES.ensure(bytes);
        var staging = STAGING.ensure(bytes).clear();
        ParticleMotionBatch.pack(staging, temporal.tuning().dlssParticleAlphaThreshold);
        lastQuads = bytes / ParticleMotionBatch.QUAD_BYTES;
        var indices = VulkanEntityMotionRenderer.quadIndices();
        ensurePipeline(motion.getColorTexture().getFormat()==GpuFormat.RGBA16_FLOAT);
        var encoder = RenderSystem.getDevice().createCommandEncoder();
        encoder.clearDepthTexture(motion.getDepthTexture(), 0.0);
        try (var stack = MemoryStack.stackPush()) {
            var data = stack.malloc(160);
            for (float f : temporal.currentViewProjectionArray()) data.putFloat(f);
            for (float f : temporal.previousViewProjectionArray()) data.putFloat(f);
            data.putFloat(temporal.currentJitterTexelX() * 2 / scene.width)
                    .putFloat(-temporal.currentJitterTexelY() * 2 / scene.height)
                    .putFloat(scene.width).putFloat(scene.height);
            for (float f : temporal.cameraTranslationToPreviousArray()) data.putFloat(f);
            data.putFloat(0).flip();
            if (config == null) config = RenderSystem.getDevice().createBuffer(() -> "Salt's Particle Motion Config",
                    GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST, data);
            else encoder.writeToBuffer(config.slice(), data);
        }
        encoder.writeToBuffer(vertices.slice(0, bytes), staging);
        try (var pass = encoder.createRenderPass(() -> "Salt's Particle Motion", SaltPassLayouts.pair(motion.getColorTexture().getFormat(), motion.getDepthTexture().getFormat()), motion.getColorTextureView(),
                Optional.empty(), motion.getDepthTextureView(), OptionalDouble.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
            pass.setUniform("ParticleMotionConfig", config);
            pass.setUniform("SceneDepthSampler", scene.getDepthTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setVertexBuffer(0, vertices.slice());
            pass.setIndexBuffer(indices, IndexType.SHORT);
            int first = 0;
            for (var group : ParticleMotionBatch.groups()) {
                var atlas = Minecraft.getInstance().getTextureManager().getTexture(group.getKey());
                pass.setUniform("ParticleAtlas", atlas.textureView(), atlas.sampler());
                int count = group.getValue().vertices;
                for (int offset = 0; offset < count; offset += MotionQuads.WINDOW) {
                    pass.drawIndexed(MotionQuads.indices(count - offset), 1, 0, first + offset, 0);
                }
                first += count;
            }
        }
    }

    private static void ensurePipeline(boolean sgsr) {
        pipeline=PIPELINES.get(sgsr);
        if (pipeline != null) return;
        pipeline = RenderPipeline.builder()
                .withLocation(Identifier.parse("salts_anti_aliasing:pipeline/particle_motion"+(sgsr?"_sgsr":"")))
                .withVertexShader(Identifier.parse("salts_anti_aliasing:post/particle_motion"))
                .withFragmentShader(Identifier.parse("salts_anti_aliasing:post/"+(sgsr?"sgsr2_particle_motion":"particle_motion")))
                .withVertexBinding(0, VertexFormat.builder(0)
                        .addAttribute("Position", GpuFormat.RGB32_FLOAT)
                        .addAttribute("PreviousPosition", GpuFormat.RGB32_FLOAT)
                        .addAttribute("UV", GpuFormat.RG32_FLOAT)
                        .addAttribute("Alpha", GpuFormat.R32_FLOAT)
                        .addAttribute("AlphaThreshold", GpuFormat.R32_FLOAT).build())
                .withBindGroupLayout(BindGroupLayout.builder()
                        .withUniform("ParticleMotionConfig", UniformType.UNIFORM_BUFFER)
                        .withUniform("SceneDepthSampler", UniformType.COMBINED_IMAGE_SAMPLER)
                        .withUniform("ParticleAtlas", UniformType.COMBINED_IMAGE_SAMPLER).build())
                .withColorTargetState(new ColorTargetState(Optional.empty(), sgsr ? ColorTargetState.WRITE_ALL : ColorTargetState.WRITE_RED | ColorTargetState.WRITE_GREEN))
                .withDepthStencilState(new DepthStencilState(CompareOp.GREATER_THAN, true))
                .withCull(false).withPrimitiveTopology(PrimitiveTopology.TRIANGLES).build();
        PIPELINES.put(sgsr,pipeline);
    }

    static void release() {
        VERTICES.close();
        STAGING.close();
        ParticleMotionBatch.clear();
        lastQuads = 0;
        GpuBuffer old = config;
        config = null;
        if (old != null) old.close();
    }
}
