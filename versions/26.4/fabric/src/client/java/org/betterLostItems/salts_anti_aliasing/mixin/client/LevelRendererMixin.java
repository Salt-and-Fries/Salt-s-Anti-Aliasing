package org.betterLostItems.salts_anti_aliasing.mixin.client;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.util.Optional;
import java.util.OptionalDouble;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LevelTargetBundle;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender.ImprovedFogTextures;
import net.minecraft.client.renderer.chunk.ChunkSectionsToRender;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.betterLostItems.salts_anti_aliasing.client.platform.modern.ModernMinecraftHooks;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneFsrController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneMsaaController;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Captures opaque FSR color between solid and translucent rendering, outside a render pass.
 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void saltsAntiAliasing$captureRenderedView(GraphicsResourceAllocator allocator, boolean renderOutline,
            CameraRenderState camera, GpuBufferSlice fog,
            boolean consistentDepthRequired, CallbackInfo callbackInfo) {
        ModernMinecraftHooks.captureTemporalView(camera);
    }

    @Shadow @Final private LevelTargetBundle targets;

    @Shadow
    private void executeClassicTransparency(
            ChunkSectionsToRender sections, ImprovedFogTextures fog, FeatureRenderDispatcher.PreparedFrame frame, RenderPass pass, boolean hasWaterMask
    ) {
        throw new AssertionError();
    }

    @Redirect(method = "lambda$addMainPass$0", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/LevelRenderer;executeClassicTransparency(Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender$ImprovedFogTextures;Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;Lcom/mojang/renderpearl/api/commands/RenderPass;Z)V"))
    private void saltsAntiAliasing$captureBeforeClassicTransparency(
            LevelRenderer renderer, ChunkSectionsToRender sections,
            ImprovedFogTextures fog, FeatureRenderDispatcher.PreparedFrame frame, RenderPass solidPass, boolean hasWaterMask
    ) {
        VulkanSceneFsrController controller = VulkanSceneFsrController.instance();
        RenderTarget scene = controller.overrideMainTarget();
        if (scene == null) {
            executeClassicTransparency(sections, fog, frame, solidPass, hasWaterMask);
            return;
        }

        // 26.4 combines solid and classic transparency in one pass. End it before copying;
        // the outer try-with-resources can safely close this already closed frontend pass.
        solidPass.close();
        controller.captureOpaqueScene();
        try (RenderPass translucentPass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Salt's FSR Classic Transparency", RenderPassLayouts.COLOR_DEPTH, scene.getColorTextureView(), Optional.empty(),
                scene.getDepthTextureView(), OptionalDouble.empty()
        )) {
            RenderSystem.bindDefaultUniforms(translucentPass);
            translucentPass.setUniform("WaterMaskSampler", targets.waterMask.get().getColorTextureView(),
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            executeClassicTransparency(sections, fog, frame, translucentPass, hasWaterMask);
        }
    }

    @Inject(method = "executeOit", at = @At("HEAD"))
    private void saltsAntiAliasing$captureBeforeImprovedTransparency(CallbackInfo callbackInfo) {
        // 26.4 composites transparency using single-sample input attachments in one native
        // render pass. Resolve the opaque color and depth before its framebuffer is built.
        var scene = VulkanSceneMsaaController.instance();
        if (scene.overrideMainTarget() != null) {
            scene.prepareTransparencyDepth();
            var runtime = org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient.runtime();
            scene.endSceneRendering(net.minecraft.client.Minecraft.getInstance().gameRenderer,
                    runtime.configForRenderFrame());
        }
        VulkanSceneFsrController.instance().captureOpaqueScene();
    }
}
