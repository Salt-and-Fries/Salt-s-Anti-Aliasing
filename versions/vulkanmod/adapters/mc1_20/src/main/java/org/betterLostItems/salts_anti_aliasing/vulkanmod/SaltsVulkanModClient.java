package org.betterLostItems.salts_anti_aliasing.vulkanmod;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import net.minecraft.client.Minecraft;
import net.vulkanmod.gl.GlTexture;
import net.vulkanmod.vulkan.Renderer;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.framebuffer.Framebuffer;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.*;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin.RendererAccessor;

import static org.lwjgl.vulkan.VK10.*;

/** Typed renderer hooks for this Minecraft/VulkanMod family. */
public final class SaltsVulkanModClient extends VulkanModRendering {
    public static MultisampleWorld multisample(Framebuffer framebuffer) {
        if (nestedView()) return null;
        if ((!renderingWorld || !config.usesSceneMsaa() || msaa == null) && !renderingHand) return null;
        var target = renderingHand || redirectedScene == null ? output : redirectedScene;
        return framebuffer.getColorAttachment() != null && framebuffer.getColorAttachment().getId() == attachment(target, false).getId()
                ? renderingHand ? hand : msaa : null;
    }
    public static boolean internalFramebuffer(Framebuffer framebuffer) {
        return renderingWorld && redirectedScene != null
                && net.vulkanmod.gl.GlFramebuffer.getFramebuffer(redirectedScene.frameBufferId).getFramebuffer() == framebuffer;
    }
    private static void resetPipelineCache(Renderer renderer) {
        var access = (RendererAccessor) renderer;
        access.salts$boundPipeline(null); access.salts$boundPipelineHandle(0);
    }
    private static Framebuffer mainFramebuffer() {
        return ((org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin.MainPassAccessor) Renderer.getInstance().getMainPass()).salts$framebuffer();
    }

    private static void rebindMainTarget() { Renderer.getInstance().getMainPass().rebindMainTarget(); }
    static void closeCursors() { org.betterLostItems.salts_anti_aliasing.client.gui.LegacyCursors.close(); }
    static VulkanContext createContext() { return new VulkanContext(Vulkan.getVkDevice(), Vulkan.getAllocator()); }
    static TextureTarget createScene(int width, int height) {
        return new TextureTarget(width, height, true, Minecraft.ON_OSX) {
            @Override public void createBuffers(int width, int height, boolean osx) {
                try {
                    super.createBuffers(width, height, osx);
                } catch (RuntimeException | Error failure) {
                    // The constructor can fail after allocating only some of the attachments.
                    try { destroyBuffers(); }
                    catch (RuntimeException | Error cleanup) { failure.addSuppressed(cleanup); }
                    throw failure;
                }
            }
        };
    }
    static int framesInFlight() { return Renderer.getFramesNum(); }
    static int frameIndex() { return Renderer.getCurrentFrame(); }
    static boolean recording() { return Renderer.isRecording(); }
    static org.lwjgl.vulkan.VkCommandBuffer commands() { return Renderer.getCommandBuffer(); }
    static void scheduleSwapChainUpdate() { Renderer.scheduleSwapChainUpdate(); }

    static MultisampleWorld worldTarget(RenderTarget target, VulkanImageResource color, VulkanImageResource depth) {
        return new MultisampleWorld(context, attachment(target, false), attachment(target, true), color, depth,
                        config.sceneSamples().samples(), config.sceneAlphaToCoverage(), false);
    }

    static MultisampleWorld handTarget(VulkanImageResource color, VulkanImageResource depth) {
        return new MultisampleWorld(context, mainFramebuffer(), color, depth,
                    config.tuning.upscalerHandAa.samples(), config.tuning.upscalerHandAlphaToCoverage, true);
    }

    static void bindWorld() {
        if (config.usesSceneMsaa() || redirectedScene != null)
            Renderer.getInstance().getMainPass().rebindMainTarget();
    }

    static void endPass() { Renderer.getInstance().endRenderPass(); }

    static void bindHand() {
        resetPipelineCache(Renderer.getInstance());
        rebindMainTarget();
    }

    static void restoreMain() {
        resetPipelineCache(Renderer.getInstance());
        rebindMainTarget();
        resetBounds();
    }

    private static void resetBounds() {
        Renderer.resetViewport();
        Renderer.resetScissor();
    }

    static Runnable suspendPass(boolean resolveWorld) {
        var renderer = Renderer.getInstance();
        var framebuffer = ((RendererAccessor) renderer).salts$boundFramebuffer();
        var pass = renderer.getBoundRenderPass();
        boolean restoreMain = resolveWorld;
        renderer.endRenderPass();
        return () -> {
            resetPipelineCache(renderer);
            if (restoreMain) rebindMainTarget();
            else if (framebuffer != null && pass != null) renderer.beginRendering(pass, framebuffer);
            resetBounds();
        };
    }

    static VulkanImageResource atlas(net.minecraft.resources.ResourceLocation key) {
        var texture = Minecraft.getInstance().getTextureManager().getTexture(key);
        var nativeTexture = GlTexture.getTexture(texture.getId());
        var image = nativeTexture.getVulkanImage();
        return VulkanImageResource.borrow(context, image.getId(), image.getImageView(), image.width, image.height,
                image.format, image.aspect, 1, image.getCurrentLayout(), image::setCurrentLayout, ((org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin.VulkanImageAccessor) image).salts$usage(), image.mipLevels);
    }

    private static VulkanImage attachment(RenderTarget target, boolean depth) {
        // MainTarget's GL ids are aliases and its depth id is never allocated by VulkanMod.
        return target == output
                ? depth ? mainFramebuffer().getDepthAttachment() : mainFramebuffer().getColorAttachment()
                : GlTexture.getTexture(depth ? target.getDepthTextureId() : target.getColorTextureId()).getVulkanImage();
    }

    static VulkanImageResource borrow(RenderTarget target, boolean depth) {
        VulkanImage image = attachment(target, depth);
        context.debugName(VK_OBJECT_TYPE_IMAGE, image.getId(),
                "VulkanMod " + (target == scene ? "AA scene" : "main target") + (depth ? " depth" : " color"));
        return VulkanImageResource.borrow(context, image.getId(), image.getImageView(), image.width, image.height,
                image.format, image.aspect, 1,
                image::getCurrentLayout, image::setCurrentLayout, ((org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin.VulkanImageAccessor) image).salts$usage() == 0 ? SwapchainBridge.usage(image.getId()) : ((org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin.VulkanImageAccessor) image).salts$usage());
    }
}
