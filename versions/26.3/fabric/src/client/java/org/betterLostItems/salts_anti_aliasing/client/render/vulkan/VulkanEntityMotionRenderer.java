package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.vertex.VertexFormat;

import net.minecraft.resources.Identifier;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.util.Optional;
import java.util.Map;
import java.util.HashMap;

/** Depth-validated geometry velocities overlay the camera motion field. */
final class VulkanEntityMotionRenderer {
    private static RenderPipeline pipeline;
    private static final Map<Boolean,RenderPipeline> PIPELINES=new HashMap<>();
    private static GpuBuffer configBuffer;
    private static final MotionBuffer<ByteBuffer> STAGING = new MotionBuffer<>(MemoryUtil::memAlloc, MemoryUtil::memFree);
    private static final MotionBuffer<GpuBuffer> VERTICES = new MotionBuffer<>(capacity ->
            RenderSystem.getDevice().createBuffer(() -> "Salt's Entity Motion Geometry",
                    GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, capacity), GpuBuffer::close);
    private static GpuBuffer indexBuffer;
    private static int lastVertexCount;

    static GpuBuffer quadIndices() {
        if (indexBuffer == null)
            indexBuffer = MotionQuads.upload(data -> RenderSystem.getDevice().createBuffer(
                    () -> "Salt's Motion Quad Indices", GpuBuffer.USAGE_INDEX | GpuBuffer.USAGE_COPY_DST, data));
        return indexBuffer;
    }

    private VulkanEntityMotionRenderer() {}

    static int lastVertexCount() {
        return lastVertexCount;
    }

    static void release() {
        GpuBuffer indices = indexBuffer;
        indexBuffer = null;
        if (indices != null) indices.close();
        VERTICES.close();
        STAGING.close();
        lastVertexCount = 0;
        GpuBuffer old = configBuffer;
        configBuffer = null;
        if (old != null) old.close();
    }

    static void render(
            RenderTarget scene, RenderTarget motion, VulkanSceneTemporalController temporal) {
        lastVertexCount = 0;
        if (!temporal.tuning().entityMotion || temporal.resetHistoryThisFrame()) return;
        int drawVertices = EntityMotionGeometry.uploadVertices();
        if (drawVertices == 0) return;
        boolean indexed = EntityMotionGeometry.indexed();
        var indices = indexed ? quadIndices() : null;
        int bytes = Math.multiplyExact(drawVertices, 24);
        ByteBuffer staging = STAGING.ensure(bytes).clear();
        EntityMotionGeometry.forEachMatched(
                (now, old, primitive) -> {
                    int[] order = MotionQuads.order(primitive, indexed);
                    for (int q = 0; q < now.size(); q += primitive * 3)
                        for (int index : order) {
                            int p = q + index * 3;
                            staging.putFloat(now.getFloat(p))
                                    .putFloat(now.getFloat(p + 1))
                                    .putFloat(now.getFloat(p + 2));
                            staging.putFloat(old.getFloat(p))
                                    .putFloat(old.getFloat(p + 1))
                                    .putFloat(old.getFloat(p + 2));
                        }
                });
        staging.flip();
        lastVertexCount = staging.remaining() / 24;
        GpuBuffer vertexBuffer = VERTICES.ensure(bytes);
        RenderSystem.getDevice()
                .createCommandEncoder()
                .writeToBuffer(vertexBuffer.slice(0, staging.remaining()), staging);
        boolean sgsr=motion.getColorTexture().getFormat()==GpuFormat.RGBA16_FLOAT;
        pipeline=PIPELINES.get(sgsr);
        if (pipeline == null) {
            pipeline =
                    RenderPipeline.builder()
                            .withLocation(
                                    Identifier.parse("salts_anti_aliasing:pipeline/entity_motion"+(sgsr?"_sgsr":"")))
                            .withVertexShader(
                                    Identifier.parse("salts_anti_aliasing:post/entity_motion"))
                            .withFragmentShader(
                                    Identifier.parse("salts_anti_aliasing:post/"+(sgsr?"sgsr2_entity_motion":"entity_motion")))
                            .withVertexBinding(
                                    0,
                                    VertexFormat.builder(0)
                                            .addAttribute("Position", GpuFormat.RGB32_FLOAT)
                                            .addAttribute("PreviousPosition", GpuFormat.RGB32_FLOAT)
                                            .build())
                            .withBindGroupLayout(
                                    BindGroupLayout.builder()
                                            .withUniform(
                                                    "EntityMotionConfig",
                                                    UniformType.UNIFORM_BUFFER)
                                            .withUniform(
                                                    "SceneDepthSampler",
                                                    UniformType.COMBINED_IMAGE_SAMPLER)
                                            .build())
                            .withColorTargetState(
                                    new ColorTargetState(
                                            Optional.empty(),
                                            sgsr?GpuFormat.RGBA16_FLOAT:GpuFormat.RG16_FLOAT,
                                            sgsr ? ColorTargetState.WRITE_ALL : ColorTargetState.WRITE_RED | ColorTargetState.WRITE_GREEN))
                            .withCull(false)
                            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                            .build();
        }
        PIPELINES.put(sgsr,pipeline);
        try (var stack = MemoryStack.stackPush()) {
            var data = stack.malloc(160);
            for (float v : temporal.currentViewProjectionArray()) data.putFloat(v);
            for (float v : temporal.previousViewProjectionArray()) data.putFloat(v);
            data.putFloat(temporal.currentJitterTexelX() * 2 / scene.width)
                    .putFloat(-temporal.currentJitterTexelY() * 2 / scene.height)
                    .putFloat(scene.width)
                    .putFloat(scene.height);
            for (float v : temporal.cameraTranslationToPreviousArray()) data.putFloat(v);
            data.putFloat(0).flip();
            if (configBuffer == null || configBuffer.isClosed())
                configBuffer =
                        RenderSystem.getDevice()
                                .createBuffer(
                                        () -> "Salt's Entity Motion Config",
                                        GpuBuffer.USAGE_UNIFORM | GpuBuffer.USAGE_COPY_DST,
                                        data);
            else
                RenderSystem.getDevice()
                        .createCommandEncoder()
                        .writeToBuffer(configBuffer.slice(), data);
        }
        try (var pass =
                RenderSystem.getDevice()
                        .createCommandEncoder()
                        .createRenderPass(
                                () -> "Salt's Entity Motion",
                                motion.getColorTextureView(),
                                Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline));
            pass.setUniform("EntityMotionConfig", configBuffer);
            pass.setUniform(
                    "SceneDepthSampler",
                    scene.getDepthTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.setVertexBuffer(0, vertexBuffer.slice());
            if (indexed) {
                pass.setIndexBuffer(indices, IndexType.SHORT);
                for (int first = 0; first < lastVertexCount; first += MotionQuads.WINDOW) {
                    pass.drawIndexed(MotionQuads.indices(lastVertexCount - first), 1, 0, first, 0);
                }
            } else {
                pass.draw(lastVertexCount, 1, 0, 0);
            }
        }
    }
}
