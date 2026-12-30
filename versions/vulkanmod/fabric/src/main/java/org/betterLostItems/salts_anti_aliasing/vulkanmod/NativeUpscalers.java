package org.betterLostItems.salts_anti_aliasing.vulkanmod;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.render.api.RenderResolution;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.*;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.*;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.xess.XessRuntime;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.*;

import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

/** Reuses the modern JNI contracts with raw VulkanMod resources and explicit SDK state transitions. */
public final class NativeUpscalers implements VendorUpscaler {
    static final class FrameGenerationFailure extends IllegalStateException {
        final int result;

        FrameGenerationFailure(int result) {
            super("FSR3 frame generation failed: " + result);
            this.result = result;
        }
    }
    private final VulkanContext context;
    private record Settings(AntiAliasingMode mode, Object preset, Object dlssModel, boolean linear, int width, int height) {
        static Settings forFrame(AntiAliasingConfig config, int width, int height) {
            var mode = config.mode;
            boolean dlss = mode.usesDlssQualityControl();
            return new Settings(mode, dlss ? config.dlssQualityPreset :
                    mode.usesXessQualityControl() ? config.xessQualityPreset : config.fsrQualityPreset,
                    dlss ? config.tuning.dlssModel : null, dlss && config.tuning.dlssColorInput.linear(false), width, height);
        }
    }
    private Settings settings;
    private RenderResolution size;
    private long previousNanos;
    private long evaluatedFrames;

    public NativeUpscalers(VulkanContext context) { this.context = context; }
    public long evaluatedFrames() { return evaluatedFrames; }

    public RenderResolution size(AntiAliasingConfig config, int width, int height) {
        var key = Settings.forFrame(config, width, height);
        if (key.equals(settings) && size != null) return size;
        deactivate();
        settings = key;
        size = query(config, width, height);
        return size;
    }

    public void deactivate() {
        if (settings == null) return;
        VulkanContext.check(VulkanContext.waitIdle(context.device()), "Retire previous native upscaler settings");
        retire();
    }

    private RenderResolution query(AntiAliasingConfig config, int width, int height) {
        if (config.mode.usesDlssQualityControl()) {
            var runtime = DlssRuntime.instance();
            if (!runtime.isReady()) throw new IllegalStateException(runtime.status().message());
            var result = runtime.queryOptimalSettings(config.dlssQualityPreset, config.tuning.dlssModel,
                    config.tuning.dlssColorInput.linear(false), width, height);
            return new RenderResolution(result.renderWidth(), result.renderHeight());
        }
        if (config.mode.usesXessQualityControl()) {
            var runtime = XessRuntime.instance();
            if (!runtime.isReady()) throw new IllegalStateException(runtime.message());
            var result = runtime.queryOptimalSettings(config.xessQualityPreset, width, height);
            return new RenderResolution(result.renderWidth(), result.renderHeight());
        }
        if (config.mode.usesFsrQualityControl()) {
            var runtime = FsrRuntime.instance();
            if (!runtime.status().upscalingReady()) throw new IllegalStateException(runtime.status().message());
            var result = runtime.queryOptimalSettings(config.fsrQualityPreset, width, height);
            return new RenderResolution(result.renderWidth(), result.renderHeight());
        }
        throw new IllegalArgumentException("No native sizing rule for " + config.mode);
    }

    @Override public void evaluate(Frame frame) {
        if (size == null || !settings.equals(Settings.forFrame(frame.config(), frame.output().width, frame.output().height))
                || size.width() != frame.color().width || size.height() != frame.color().height)
            throw new IllegalStateException("Native SDK render dimensions changed during a frame");
        if ((frame.output().usage & VK_IMAGE_USAGE_STORAGE_BIT) == 0)
            throw new IllegalStateException("Native output format cannot be used as a storage image");
        boolean dlss = frame.config().mode.usesDlssQualityControl();
        int readLayout = dlss ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        // Opaque color is consumed by the mask shader only. DLSS and XeSS have no mask descriptors.
        var inputs = frame.config().mode.usesFsrQualityControl()
                ? List.of(frame.color(), frame.depth(), frame.motion(), frame.reactive(), frame.transparency())
                : List.of(frame.color(), frame.depth(), frame.motion());
        for (var input : inputs) input.synchronize(frame.commands(), readLayout);
        frame.output().synchronize(frame.commands(), VK_IMAGE_LAYOUT_GENERAL);
        if (frame.hudless() != null) frame.hudless().synchronize(frame.commands(), VK_IMAGE_LAYOUT_GENERAL);
        int result;
        try {
            if (dlss) result = dlss(frame);
            else if (frame.config().mode.usesXessQualityControl()) result = xess(frame);
            else result = fsr(frame);
        } finally {
            for (var input : inputs) input.synchronize(frame.commands(), VK_IMAGE_LAYOUT_GENERAL);
            frame.output().synchronize(frame.commands(), VK_IMAGE_LAYOUT_GENERAL);
            if (frame.hudless() != null) frame.hudless().synchronize(frame.commands(), VK_IMAGE_LAYOUT_GENERAL);
        }
        if (result != 0 && frame.hudless() != null) throw new FrameGenerationFailure(result);
        if (result != 0) throw new IllegalStateException(frame.config().mode + " native evaluation failed: " + result);
        evaluatedFrames++;
    }

    private int dlss(Frame frame) {
        var color = frame.color(); var output = frame.output(); var depth = frame.depth(); var motion = frame.motion(); var camera = frame.camera();
        return DlssRuntime.instance().evaluate(new DlssEvaluateParameters(frame.commands().address(),
                color.image, color.view, output.image, output.view, depth.image, depth.view, motion.image, motion.view,
                color.width, color.height, output.width, output.height, camera.jitterX(), camera.jitterY(),
                camera.resetHistory(), camera.frameIndex(), 1f / color.width, 1f / color.height,
                camera.currentArray(), camera.previousArray(), camera.projectionArray(), camera.cameraParameters(),
                new int[]{color.format, output.format, depth.format, motion.format},
                new int[]{color.usage, output.usage, depth.usage, motion.usage}));
    }

    private int xess(Frame frame) {
        var color = frame.color(); var output = frame.output(); var depth = frame.depth(); var motion = frame.motion();
        return XessRuntime.instance().evaluate(frame.commands().address(),
                new long[]{color.image, color.view, output.image, output.view, depth.image, depth.view, motion.image, motion.view},
                new int[]{color.format, output.format, depth.format, motion.format}, color.width, color.height,
                frame.camera().jitterX(), frame.camera().jitterY(), frame.camera().resetHistory());
    }

    private int fsr(Frame frame) {
        var color = frame.color(); var output = frame.output(); var depth = frame.depth(); var motion = frame.motion();
        var opaque = frame.opaque(); var reactive = frame.reactive(); var transparency = frame.transparency(); var hudless = frame.hudless();
        var camera = frame.camera(); var parameters = camera.cameraParameters();
        long now = System.nanoTime();
        float delta = previousNanos == 0 ? 16.6667f : Math.max(.01f, Math.min(250, (now - previousNanos) / 1_000_000f));
        previousNanos = now;
        boolean generate = hudless != null && FsrRuntime.instance().isFrameGenerationSwapchainOwned();
        if (generate) FsrRuntime.instance().setPresentationInputs(frame.presentationDepth().image, frame.presentationMotion().image);
        return FsrRuntime.instance().evaluate(new FsrEvaluateParameters(frame.commands().address(),
                frame.config().mode == AntiAliasingMode.FSR2_SUPER_RESOLUTION ? 2 : 3,
                generate,
                color.image, color.view, output.image, output.view, depth.image, depth.view, motion.image, motion.view,
                opaque.image, opaque.view, reactive.image, reactive.view, transparency.image, transparency.view, hudless == null ? 0 : hudless.image, hudless == null ? 0 : hudless.view,
                color.width, color.height, output.width, output.height, camera.jitterX(), camera.jitterY(),
                camera.resetHistory(), camera.frameIndex(), 1, 1, frame.config().sharpenStrength, delta,
                parameters[0], parameters[1], parameters[2], 1, parameters[4], parameters[5], parameters[6],
                parameters[7], parameters[8], parameters[9], parameters[10], parameters[11], parameters[12], parameters[13], parameters[14], parameters[15]));
    }

    @Override public void retire() {
        if (settings == null) return;
        if (settings.mode().usesDlssQualityControl()) DlssRuntime.instance().releaseRenderResources();
        else if (settings.mode().usesXessQualityControl()) XessRuntime.instance().releaseRenderResources();
        else FsrRuntime.instance().releaseRenderResources();
        size = null;
        settings = null;
        previousNanos = 0;
    }
}
