package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.GpuTexture;

/**
 * Render target whose color texture may be used as a Vulkan storage image.
 */
final class VulkanStorageColorTarget extends RenderTarget {
    private static final int COLOR_USAGE = GpuTexture.USAGE_TEXTURE_BINDING
            | GpuTexture.USAGE_RENDER_ATTACHMENT
            | GpuTexture.USAGE_COPY_SRC
            | GpuTexture.USAGE_COPY_DST
            | VulkanStorageTextureUsage.USAGE_STORAGE;

    VulkanStorageColorTarget(String label, int width, int height, GpuFormat format) {
        super(label, format, null);
        RenderSystem.assertOnRenderThread();
        resize(width, height);
    }

    @Override
    public void createBuffers(int width, int height) {
        TargetConstruction.allocate(() -> allocateStorage(width, height), this::destroyBuffers);
    }

    @Override public void destroyBuffers() {
        super.destroyBuffers();
        width = height = 0;
    }

    private void allocateStorage(int width, int height) {
        RenderSystem.assertOnRenderThread();
        GpuDevice device = RenderSystem.getDevice();
        int maxTextureSize = device.getDeviceInfo().limits().maxTextureSize();
        if (width <= 0 || width > maxTextureSize || height <= 0 || height > maxTextureSize) {
            throw new IllegalArgumentException(
                    "Window " + width + "x" + height + " size out of bounds (max. size: " + maxTextureSize + ")"
            );
        }

        this.width = width;
        this.height = height;
        this.colorTexture = device.createTexture(
                () -> this.label + " / Color",
                COLOR_USAGE,
                this.colorFormat,
                width,
                height,
                1,
                1
        );
        this.colorTextureView = device.createTextureView(this.colorTexture);
    }
}
