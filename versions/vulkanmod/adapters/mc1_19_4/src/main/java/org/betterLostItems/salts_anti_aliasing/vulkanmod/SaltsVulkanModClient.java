package org.betterLostItems.salts_anti_aliasing.vulkanmod;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import net.minecraft.client.Minecraft;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.LegacyTextures;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.LegacyRenderTargets;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin.VulkanImageAccessor;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.LegacyRenderer;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.Framebuffer;
import net.vulkanmod.vulkan.texture.VulkanImage;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.*;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.LegacyRendererAccessor;

import static org.lwjgl.vulkan.VK10.*;

/** Typed renderer hooks for this Minecraft/VulkanMod family. */
public final class SaltsVulkanModClient extends VulkanModRendering {
    public static MultisampleWorld multisample(Framebuffer framebuffer) {
        if (nestedView()) return null;
        if ((!renderingWorld || !config.usesSceneMsaa() || msaa == null) && !renderingHand) return null;
        if (renderingHand) return framebuffer == mainFramebuffer() ? hand : null;
        var target = redirectedScene == null ? output : redirectedScene;
        return framebuffer == LegacyRenderTargets.framebuffer(target) ? msaa : null;
    }
    private static void resetPipelineCache(LegacyRenderer renderer) {
        // This release does not cache pipeline handles.
    }
    private static Framebuffer mainFramebuffer() { return LegacyRenderTargets.framebuffer(output); }
    private static void rebindMainTarget() {
        var target = redirectedScene != null && renderingWorld ? redirectedScene : output;
        if (target == null) target = Minecraft.getInstance().getMainRenderTarget();
        LegacyRenderer.getInstance().beginRendering(null, LegacyRenderTargets.framebuffer(target));
        LegacyRenderer.setViewport(0, 0, target.width, target.height);
        LegacyRenderer.setScissor(0, 0, target.width, target.height);
    }

    static void closeCursors() { org.betterLostItems.salts_anti_aliasing.client.gui.LegacyCursors.close(); }
    static VulkanContext createContext() { return new VulkanContext(Vulkan.getDevice(), Vulkan.getAllocator()); }
    static TextureTarget createScene(int width, int height) {
        return new TextureTarget(width, height, true, Minecraft.ON_OSX);
    }
    static int framesInFlight() { return LegacyRenderer.getFramesNum(); }
    static int frameIndex() { return LegacyRenderer.getCurrentFrame(); }
    static boolean recording() { return LegacyRenderer.isRecording(); }
    static org.lwjgl.vulkan.VkCommandBuffer commands() { return LegacyRenderer.getCommandBuffer(); }
    static void scheduleSwapChainUpdate() { LegacyRenderer.scheduleSwapChainUpdate(); }

    static MultisampleWorld worldTarget(RenderTarget target, VulkanImageResource color, VulkanImageResource depth) {
        return new MultisampleWorld(context, LegacyRenderTargets.framebuffer(target), color, depth,
                        config.sceneSamples().samples(), config.sceneAlphaToCoverage(), false);
    }

    static MultisampleWorld handTarget(VulkanImageResource color, VulkanImageResource depth) {
        return new MultisampleWorld(context, mainFramebuffer(), color, depth,
                    config.tuning.upscalerHandAa.samples(), config.tuning.upscalerHandAlphaToCoverage, true);
    }

    static void bindWorld() {
        if (config.usesSceneMsaa() || redirectedScene != null)
            rebindMainTarget();
        if (redirectedScene != null) net.vulkanmod.vulkan.Drawer.clearAttachments(16640);
    }

    static void endPass() { LegacyRenderer.getInstance().endRenderPass(); }

    static void bindHand() {
        resetPipelineCache(LegacyRenderer.getInstance());
        rebindMainTarget();
    }

    static void restoreMain() {
        resetPipelineCache(LegacyRenderer.getInstance());
        rebindMainTarget();
        resetBounds();
    }

    private static void resetBounds() {
        LegacyRenderer.resetViewport();
        LegacyRenderer.resetScissor();
    }

    static Runnable suspendPass(boolean resolveWorld) {
        var renderer = LegacyRenderer.getInstance();
        var framebuffer = ((LegacyRendererAccessor) renderer).salts$boundFramebuffer();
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
        var image = ((net.vulkanmod.interfaces.VAbstractTextureI) texture).getVulkanImage();
        return VulkanImageResource.borrow(context, image.getId(), image.getImageView(), image.width, image.height,
                image.format, LegacyTextures.aspect(image.format), 1, ((VulkanImageAccessor) image).salts$layout(), ((VulkanImageAccessor) image)::salts$layout, ((org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.LegacyImageUsage) image).salts$usage(), image.mipLevels);
    }

    static VulkanImageResource borrow(RenderTarget target, boolean depth) {
        var framebuffer = LegacyRenderTargets.framebuffer(target);
        if (!depth && framebuffer instanceof net.vulkanmod.vulkan.SwapChain chain) {
            int index = LegacyRenderer.imageIndex();
            var state = (org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin.SwapchainAccessor) chain;
            return VulkanImageResource.borrow(context, chain.getImageId(index), chain.getImageView(index), chain.width, chain.height,
                    chain.format, VK_IMAGE_ASPECT_COLOR_BIT, 1, state.salts$layouts()[index],
                    layout -> state.salts$layouts()[index] = layout, SwapchainBridge.usage(chain.getImageId(index)));
        }
        VulkanImage image = depth ? framebuffer.getDepthAttachment() : framebuffer.getColorAttachment();
        context.debugName(VK_OBJECT_TYPE_IMAGE, image.getId(),
                "VulkanMod " + (target == scene ? "AA scene" : "main target") + (depth ? " depth" : " color"));
        return VulkanImageResource.borrow(context, image.getId(), image.getImageView(), image.width, image.height,
                image.format, LegacyTextures.aspect(image.format), 1,
                ((VulkanImageAccessor) image)::salts$layout, ((VulkanImageAccessor) image)::salts$layout, ((org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.LegacyImageUsage) image).salts$usage() == 0 ? SwapchainBridge.usage(image.getId()) : ((org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.LegacyImageUsage) image).salts$usage());
    }
}
