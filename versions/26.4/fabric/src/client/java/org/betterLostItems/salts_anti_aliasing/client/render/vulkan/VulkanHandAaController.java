package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.mixin.client.GpuDeviceAccessor;

/** Native-resolution hand coverage without injecting hand pixels into world temporal history. */
public final class VulkanHandAaController {
    private static final VulkanHandAaController INSTANCE = new VulkanHandAaController();
    private TextureTarget target;
    private RenderTarget destination;
    private int samples;
    private long completedResolves;

    public long completedResolves() { return completedResolves; }
    private RenderPipeline copyPipeline;
    private String failedConfiguration;
    private String activeConfiguration;
    private VulkanGpuProfiler.Scope handTiming;

    public static VulkanHandAaController instance() { return INSTANCE; }
    public long allocatedTargetBytes() { return VulkanOwnedTargetMemory.bytes(target); }
    public int allocatedSamples() { return target == null ? 1 : samples; }
    public void retry() { failedConfiguration = null; }

    private static boolean enabled(AntiAliasingConfig config) {
        var mode = config.mode;
        return config.tuning.upscalerHandAa.samples() > 1 && ((mode.usesDlssQualityControl() || mode.usesXessQualityControl() || mode.usesSgsr2QualityControl())
                || mode.usesFsrQualityControl() || mode.usesSpatialUpscaleQualityControl());
    }

    public void maintain(AntiAliasingConfig config) {
        Minecraft mc = Minecraft.getInstance();
        if (!enabled(config) || mc.level == null || mc.player == null || mc.player.isSpectator()
                || !mc.options.getCameraType().isFirstPerson() || mc.gui.hud.isHidden()) {
            release();
            failedConfiguration = null;
        }
    }

    /** Called only when vanilla actually opens a first-person hand render pass. */
    public RenderTarget begin(GameRenderer renderer, GpuTextureView color, GpuTextureView depth, AntiAliasingConfig config) {
        destination = null;
        if (!enabled(config) || !RenderingHealth.delivered(config.mode)) return null;
        RenderTarget main = renderer.mainRenderTarget();
        // Other presentation targets (for example a 3D HUD) retain vanilla's attachment pairing.
        if (color == null || depth == null || color.texture() != main.getColorTexture()
                || depth.texture() != main.getDepthTexture()
                || color.texture().getFormat() != GpuFormat.RGBA8_UNORM
                || depth.texture().getFormat() != GpuFormat.D32_FLOAT) return null;
        String signature = config.mode + ":" + main.width + ":" + main.height + ":"
                + config.tuning.upscalerHandAa + ":" + config.tuning.upscalerHandAlphaToCoverage;
        if (signature.equals(failedConfiguration)) {
            RenderingHealth.secondaryFailure("Hand AA unavailable for this configuration");
            return null;
        }
        try {
            var device = ((GpuDeviceAccessor) RenderSystem.getDevice()).saltsAntiAliasing$backend();
            if (!(device instanceof VulkanDevice vulkan)) return null;
            // Pixel-art item faces meet alpha-tested atlas regions. Pixel-frequency shading
            // can discard covered subsamples there and reveal dotted seams through the item.
            if (!VulkanMsaaCapabilities.handSampleShadingEnabled(vulkan)) {
                failedConfiguration = signature;
                RenderingHealth.secondaryFailure("Hand AA requires sample shading");
                return null;
            }
            int wanted = VulkanMsaaCapabilities.bestSupportedSceneSamples(vulkan, GpuFormat.RGBA8_UNORM,
                    true, config.tuning.upscalerHandAa.samples());
            if (wanted <= 1) {
                failedConfiguration = signature;
                RenderingHealth.secondaryFailure("Hand MSAA unsupported for these attachments");
                return null;
            }
            if (target == null || target.width != main.width || target.height != main.height || samples != wanted) {
                release();
                target = VulkanMsaaState.withTextureSampleCount(wanted, () -> new OwnedTextureTarget(
                        "Salt's Upscaler Hand AA", main.width, main.height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT));
                samples = wanted;
            }
            try (var timing = VulkanGpuProfiler.scope("HandAA.background")) {
                copyWorld(color);
                RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(target.getDepthTexture(), 0.0);
            }
            destination = main;
            activeConfiguration = signature;
            VulkanMsaaState.beginHand(config.tuning.upscalerHandAlphaToCoverage);
            handTiming = VulkanGpuProfiler.scope("HandAA.render");
            return target;
        } catch (RuntimeException failure) {
            VulkanFailures.requireRecoverable(failure);
            org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth.secondaryFailure("Hand AA: " + failure.getMessage());
            failedConfiguration = signature;
            abort();
            SaltsAntiAliasing.LOGGER.warn("Hand anti-aliasing unavailable for {}; using native hand rendering", signature, failure);
            release();
            return null;
        }
    }

    void abort() {
        destination = null;
        end();
    }

    public void end() {
        RenderTarget output = destination;
        destination = null;
        VulkanMsaaState.endHand();
        var timingScope = handTiming;
        handTiming = null;
        if (timingScope != null) timingScope.close();
        if (output == null) return;
        try (var timing = VulkanGpuProfiler.scope("HandAA.resolve")) {
            VulkanSceneMsaaController.resolveColor(target, output, samples);
            completedResolves++;
        } catch (RuntimeException failure) {
            VulkanFailures.requireRecoverable(failure);
            org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth.secondaryFailure("Hand AA: " + failure.getMessage());
            failedConfiguration = activeConfiguration;
            SaltsAntiAliasing.LOGGER.warn("Hand AA resolve failed; using native hand rendering", failure);
            release();
        }
    }

    private void copyWorld(GpuTextureView source) {
        if (copyPipeline == null) {
            copyPipeline = RenderPipeline.builder(RenderPipelines.GLOBALS_SNIPPET)
                    .withLocation(Identifier.parse("salts_anti_aliasing:pipeline/hand_background_copy"))
                    .withVertexShader(Identifier.withDefaultNamespace("core/screentriangle"))
                    .withFragmentShader(Identifier.parse("salts_anti_aliasing:post/hand_background_copy"))
                    .withBindGroupLayout(BindGroupLayout.builder()
                            .withUniform("WorldSampler", UniformType.COMBINED_IMAGE_SAMPLER).build())
                    .withColorTargetState(0, new ColorTargetState(Optional.empty(), ColorTargetState.WRITE_ALL))
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).build();
        }
        // Draw to populate every MSAA sample; Vulkan image blits cannot copy 1x into 4x images.
        try (var pass = RenderSystem.getDevice().createCommandEncoder().createRenderPass(
                () -> "Salt's Hand AA Background", SaltPassLayouts.color(target.getColorTexture().getFormat()), target.getColorTextureView(), Optional.empty())) {
            pass.setPipeline(RenderSystem.getCompiledPipeline(copyPipeline, pass.activeSubpass()));
            RenderSystem.bindDefaultUniforms(pass);
            pass.setUniform("WorldSampler", source, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
            pass.draw(3, 1, 0, 0);
        }
    }

    void releaseAfterIdle() {
        abort();
        release();
    }

    private void release() {
        destination = null;
        if (target != null) target.destroyBuffers();
        target = null;
        samples = 1;
    }
}
