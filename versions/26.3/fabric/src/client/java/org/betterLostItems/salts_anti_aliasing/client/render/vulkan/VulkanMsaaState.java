package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;

import java.util.function.Supplier;

/**
 * Render-thread scoped Vulkan MSAA state read by mixins that patch Minecraft's Vulkan internals.
 */
public final class VulkanMsaaState {
    private static final ThreadLocal<Integer> TEXTURE_SAMPLE_COUNT = ThreadLocal.withInitial(() -> 1);
    private static final ThreadLocal<Boolean> SCENE_ALPHA_TO_COVERAGE =
            ThreadLocal.withInitial(() -> false);
    private static final ThreadLocal<Boolean> HAND_RENDERING = ThreadLocal.withInitial(() -> false);
    private VulkanMsaaState() {
    }

    static <T> T withTextureSampleCount(int samples, Supplier<T> action) {
        int previousSamples = TEXTURE_SAMPLE_COUNT.get();
        TEXTURE_SAMPLE_COUNT.set(Math.max(1, samples));
        try {
            return action.get();
        } finally {
            TEXTURE_SAMPLE_COUNT.set(previousSamples);
        }
    }

    public static int textureSampleCount(int originalSamples) {
        int samples = TEXTURE_SAMPLE_COUNT.get();
        return samples > 1 ? samples : originalSamples;
    }

    public static int currentTextureSampleCount() {
        return TEXTURE_SAMPLE_COUNT.get();
    }

    public static void beginScene(boolean alphaToCoverage) {
        SCENE_ALPHA_TO_COVERAGE.set(alphaToCoverage);
    }

    public static void endScene() {
        SCENE_ALPHA_TO_COVERAGE.set(false);
    }

    public static boolean currentSceneAlphaToCoverage() {
        return SCENE_ALPHA_TO_COVERAGE.get();
    }

    public static void beginHand(boolean alphaToCoverage) {
        HAND_RENDERING.set(true);
        beginScene(alphaToCoverage);
    }

    public static void endHand() {
        HAND_RENDERING.set(false);
        endScene();
    }

    public static boolean currentHandRendering() { return HAND_RENDERING.get(); }

    public static int passSamples(RenderPassDescriptor descriptor) {
        int samples = 0;
        var colors = descriptor.colorAttachments();
        for (int i = 0; i < colors.size(); i++) {
            var color = colors.get(i);
            if (color != null && color.textureView() != null)
                samples = mergeSamples(samples, sampleCount(color.textureView()));
        }
        var depth = descriptor.depthAttachment();
        if (depth != null && depth.textureView() != null)
            samples = mergeSamples(samples, sampleCount(depth.textureView()));
        return Math.max(1, samples);
    }

    static int mergeSamples(int previous, int next) {
        if (previous != 0 && previous != next)
            throw new IllegalStateException("Mixed render-pass samples: " + previous + " and " + next);
        return next;
    }

    public static int sampleCount(GpuTextureView textureView) {
        if (textureView == null) {
            return 1;
        }

        GpuTexture texture = textureView.texture();
        return texture instanceof VulkanSampledTexture sampledTexture
                ? Math.max(1, sampledTexture.saltsAntiAliasing$sampleCount())
                : 1;
    }
}
