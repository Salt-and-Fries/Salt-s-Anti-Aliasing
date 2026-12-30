package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTexture;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuTextureView;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import org.betterLostItems.salts_anti_aliasing.mixin.client.CommandEncoderAccessor;

/** Typed boundary between the shared FSR lifecycle and Blaze3D / RenderPearl. */
abstract class FsrPlatform {
    abstract RenderTarget mappedTarget(RenderTarget target);

    public GpuTexture overrideColorTexture(RenderTarget target) {
        RenderTarget redirectedTarget = mappedTarget(target);
        return redirectedTarget == null ? null : redirectedTarget.getColorTexture();
    }

    public GpuTextureView overrideColorTextureView(RenderTarget target) {
        RenderTarget redirectedTarget = mappedTarget(target);
        return redirectedTarget == null ? null : redirectedTarget.getColorTextureView();
    }

    public GpuTexture overrideDepthTexture(RenderTarget target) {
        RenderTarget redirectedTarget = mappedTarget(target);
        return redirectedTarget == null ? null : redirectedTarget.getDepthTexture();
    }

    public GpuTextureView overrideDepthTextureView(RenderTarget target) {
        RenderTarget redirectedTarget = mappedTarget(target);
        return redirectedTarget == null ? null : redirectedTarget.getDepthTextureView();
    }

    enum Format {
        RGBA8_UNORM(GpuFormat.RGBA8_UNORM),
        RGBA16_FLOAT(GpuFormat.RGBA16_FLOAT),
        RG16_FLOAT(GpuFormat.RG16_FLOAT),
        R8_UNORM(GpuFormat.R8_UNORM);

        final GpuFormat gpu;

        Format(GpuFormat gpu) {
            this.gpu = gpu;
        }
    }

    static boolean hasDepth(RenderTarget target) {
        return target.hasDepth();
    }

    static TextureTarget createTarget(String label, int width, int height, boolean useDepth, Format format) {
        return new OwnedTextureTarget(label, width, height, format.gpu, useDepth ? GpuFormat.D32_FLOAT : null);
    }

    static VulkanCommandEncoder commandEncoder() {
        CommandEncoder commandEncoder = RenderSystem.getDevice().createCommandEncoder();
        CommandEncoderBackend backend = ((CommandEncoderAccessor) commandEncoder).saltsAntiAliasing$backend();
        if (!(backend instanceof VulkanCommandEncoder vulkanCommandEncoder)) {
            MetricsDiagnostics.warnOnce(
                    "fsr-command-encoder-not-vulkan-" + backend.getClass().getName(),
                    "fsr_scene",
                    "unsupported_command_encoder",
                    MetricsDiagnostics.fields("backendClass", backend.getClass().getName())
            );
            return null;
        }
        return vulkanCommandEncoder;
    }

    static long image(GpuTexture texture) {
        return texture instanceof VulkanGpuTexture vulkanTexture ? vulkanTexture.vkImage() : 0L;
    }

    static long vulkanImage(GpuTexture texture) {
        if (texture instanceof VulkanGpuTexture vulkanTexture) {
            return vulkanTexture.vkImage();
        }

        throw new IllegalStateException("AMD FSR evaluate requires Vulkan texture objects");
    }

    static long view(GpuTextureView textureView) {
        return textureView instanceof VulkanGpuTextureView vulkanTextureView ? vulkanTextureView.vkImageView() : 0L;
    }
}
