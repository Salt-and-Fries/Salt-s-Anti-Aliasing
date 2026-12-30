package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.resources.Identifier;

/** Main-target textures and swapchain images have opposite vertical orientations. */
final class VulkanPresentationInputRenderer {
    private static RenderPipeline pipeline;

    static void render(RenderTarget scene, RenderTarget motion, RenderTarget output) {
        if (pipeline == null)
            pipeline =
                    RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                            .withLocation(
                                    Identifier.parse(
                                            "salts_anti_aliasing:pipeline/presentation_motion"))
                            .withVertexShader(Identifier.withDefaultNamespace("core/screentriangle"))
                            .withFragmentShader(
                                    Identifier.parse(
                                            "salts_anti_aliasing:post/presentation_motion"))
                            .withBindGroupLayout(
                                    BindGroupLayout.builder()
                                            .withUniform(
                                                    "DepthSampler",
                                                    UniformType.COMBINED_IMAGE_SAMPLER)
                                            .withUniform(
                                                    "MotionSampler",
                                                    UniformType.COMBINED_IMAGE_SAMPLER)
                                            .build())
                            .withColorTargetState(
                                    new ColorTargetState(Optional.empty(), ColorTargetState.WRITE_RED
                                                    | ColorTargetState.WRITE_GREEN))
                            .withDepthStencilState(
                                    new DepthStencilState(CompareOp.ALWAYS_PASS, true))
                            .withPrimitiveTopology(PrimitiveTopology.TRIANGLES)
                            .build();
        try (var pass =
                RenderSystem.getDevice()
                        .createCommandEncoder()
                        .createRenderPass(
                                () -> "Salt's Frame Generation Presentation Inputs",
                                SaltPassLayouts.pair(output.getColorTexture().getFormat(), output.getDepthTexture().getFormat()), output.getColorTextureView(),
                                Optional.empty(),
                                output.getDepthTextureView(),
                                OptionalDouble.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(pipeline, pass.activeSubpass()));
            RenderSystem.bindDefaultUniforms(pass);
            var nearest = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
            pass.setUniform("DepthSampler", scene.getDepthTextureView(), nearest);
            pass.setUniform("MotionSampler", motion.getColorTextureView(), nearest);
            pass.draw(3, 1, 0, 0);
        }
    }
}
