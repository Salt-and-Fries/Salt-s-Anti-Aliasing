package org.betterLostItems.salts_anti_aliasing.validation;

import net.minecraft.client.Minecraft;
import org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient;
import org.betterLostItems.salts_anti_aliasing.client.config.*;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntime;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.DlssRuntime;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.xess.XessRuntime;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.MultisampleWorld;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.motion.EntityMotionGeometry;

import java.awt.image.BufferedImage;
import java.util.Locale;
import java.util.function.*;

/** Identical behavior assertions across both the legacy driver and Fabric client game tests. */
record ValidationScenario(Consumer<Consumer<Minecraft>> onClient, IntConsumer waitTicks,
                          Consumer<Predicate<Minecraft>> waitFor, BiConsumer<Predicate<Minecraft>, Integer> waitForTicks,
                          Consumer<String> command, Function<String, BufferedImage> capture) {
    /** Returns false when the caller requested only the Off reference frame. */
    boolean exercise(ValidationRun run) {
        var baseline = capture.apply("salts-vulkanmod-off");
        onClient.accept(client -> run.verify(AntiAliasingMode.OFF));
        if (run.onlyOff()) {
            return false;
        }
        for (var mode : new AntiAliasingMode[]{AntiAliasingMode.MSAA, AntiAliasingMode.FXAA, AntiAliasingMode.SMAA, AntiAliasingMode.SSAA,
                AntiAliasingMode.NIS_UPSCALE, AntiAliasingMode.SGSR1_UPSCALE, AntiAliasingMode.SGSR2_SUPER_RESOLUTION,
                AntiAliasingMode.DLSS_SUPER_RESOLUTION, AntiAliasingMode.XESS_SUPER_RESOLUTION,
                AntiAliasingMode.FSR2_SUPER_RESOLUTION, AntiAliasingMode.FSR3_SUPER_RESOLUTION,
                AntiAliasingMode.FSR3_SUPER_RESOLUTION_FRAME_GENERATION,
                AntiAliasingMode.FSR1_UPSCALE, AntiAliasingMode.TAA}) {
            if (!run.wants(mode)) continue;
            onClient.accept(client -> run.begin(mode));
            if (mode.usesDedicatedUpscalePass()) onClient.accept(client -> SaltsVulkanModClient.configure(
                    c -> c.tuning.mipBiasMode = RenderTuning.MipBiasMode.AUTOMATIC));
            if (mode.usesHistoryBuffers()) command.accept("particle minecraft:campfire_cosy_smoke 1 -58 1 0.3 0.3 0.3 0.01 16 force");
            if (mode == AntiAliasingMode.MSAA) {
                for (var samples : MsaaSampleLevel.values()) {
                    for (boolean coverage : new boolean[]{false, true}) {
                        long before = RenderingHealth.lastFrame().generation();
                        onClient.accept(client -> ValidationRun.setMsaa(samples, coverage));
                        waitTicks.accept(12);
                        onClient.accept(client -> ValidationRun.verifyMsaa(before, samples, coverage));
                    }
                }
                onClient.accept(client -> ValidationRun.setMsaa(
                        MsaaSampleLevel.X4, false));
                for (float strength : new float[]{0f, .2f, .7f, 0f}) {
                    long before = RenderingHealth.lastFrame().generation();
                    onClient.accept(client -> SaltsAntiAliasingClient.runtime()
                            .setSharpenStrength(strength));
                    waitTicks.accept(5);
                    onClient.accept(client -> {
                        ValidationRun.assertFrame(mode, before);
                        if (Math.abs(SaltsVulkanModClient.configSnapshot().sharpenStrength - strength) > .001f
                                || Math.abs(SaltsVulkanModClient.uploadedSharpenStrength() - strength) > .001f)
                            throw new AssertionError("Live sharpening was not uploaded: " + strength);
                    });
                }
                exerciseMsaaRetirement();
            }
            if (mode.usesFsrFrameGeneration()) {
                waitTicks.accept(30);
                for (int step = 1; step <= 12; step++) {
                    float yaw = step * .5f;
                    onClient.accept(client -> client.player.setYRot(yaw));
                    waitTicks.accept(3);
                }
                onClient.accept(client -> client.player.setYRot(0));
                waitTicks.accept(30);
            } else waitTicks.accept(60);
            if (mode.usesHistoryBuffers()) {
                var moving = new java.util.concurrent.atomic.AtomicBoolean();
                var particles = new java.util.concurrent.atomic.AtomicBoolean();
                for (int step = 0; step < 4; step++) {
                    command.accept("execute as @e[tag=salts_motion] at @s run tp @s " + (step % 2 == 0 ? "~0.125" : "~-0.125") + " ~ ~");
                    waitTicks.accept(2);
                    onClient.accept(client -> {
                        var coverage = EntityMotionGeometry.coverage();
                        if (coverage.movingVertices() > 0) moving.set(true);
                        if (SaltsVulkanModClient.particleQuads() > 0) particles.set(true);
                    });
                }
                if (!moving.get()) throw new AssertionError(mode + " did not capture moving entity geometry");
                if (!particles.get()) throw new AssertionError(mode + " did not render particle motion");
                waitTicks.accept(4);
            }
            onClient.accept(client -> {
                run.verify(mode);
                if (mode.usesFsrFrameGeneration()) {
                    var fsr = FsrRuntime.instance();
                    System.out.println("SALTS_VULKANMOD_FG game=" + fsr.renderedPresentCount()
                            + " display=" + fsr.frameGenerationPresentCount() + " generated=" + fsr.generatedPresentCount());
                    if (!fsr.isFrameGenerationOutputConfirmed() || fsr.generatedPresentCount() <= 0)
                        throw new AssertionError("No successful generated presents confirmed");
                }
                if (mode == AntiAliasingMode.SSAA && SaltsVulkanModClient.inputWidth() <= client.getWindow().getWidth())
                    throw new AssertionError("SSAA did not increase scene resolution");
                if (mode.usesDedicatedUpscalePass() && SaltsVulkanModClient.inputWidth() > client.getWindow().getWidth())
                    throw new AssertionError("Upscaler did not reduce scene resolution");
                System.out.println("SALTS_VULKANMOD_MODE " + mode + " input=" + SaltsVulkanModClient.inputWidth() + "x" + SaltsVulkanModClient.inputHeight());
            });
            var image = capture.apply("salts-vulkanmod-" + mode.name().toLowerCase(Locale.ROOT));
            double error = 0; int samples = 0;
            for (int y = 32; y < image.getHeight() * 2 / 3; y += 4)
                for (int x = 16; x < image.getWidth() - 16; x += 4) {
                    int actual = image.getRGB(x, y), expected = baseline.getRGB(x, y);
                    for (int channel = 0; channel < 3; channel++) {
                        error += Math.abs((actual >> (channel * 8) & 255) - (expected >> (channel * 8) & 255)); samples++;
                    }
                }
            if (error / samples > 35) throw new AssertionError(mode + " changed the world image unexpectedly: mean channel error=" + error / samples);
            if (mode.usesHistoryBuffers()) {
                onClient.accept(client -> SaltsVulkanModClient.configure(c ->
                        c.tuning.debugView = RenderTuning.DebugView.MOTION_VECTORS));
                waitTicks.accept(4);
                var motionImage = capture.apply("salts-vulkanmod-motion-" + mode.name().toLowerCase(Locale.ROOT));
                int blue = motionImage.getRGB(motionImage.getWidth() / 2, motionImage.getHeight() / 4) & 255;
                if (Math.abs(blue - 128) > 3) throw new AssertionError(mode + " did not display its actual motion buffer");
            }
            onClient.accept(client -> SaltsVulkanModClient.configure(c -> {
                c.tuning.debugView = RenderTuning.DebugView.EDGES;
                c.debugViewsEnabled = true;
            }));
            waitTicks.accept(16);
            onClient.accept(client -> {
                if (!SaltsAntiAliasingClient.runtime().edgeDebugStats().available())
                    throw new AssertionError(mode + " did not complete edge-analysis readback");
            });
            capture.apply("salts-vulkanmod-edges-" + mode.name().toLowerCase(Locale.ROOT));
            exerciseQualities(mode);
            if (mode == AntiAliasingMode.NIS_UPSCALE) exerciseHandCoverage();
            if (mode.usesFsrFrameGeneration()) exerciseFrameGenerationLifecycle();
        }
        exerciseLifecycle();
        return true;
    }

    private record QualityChange(String name, Consumer<AntiAliasingConfig> edit) {}

    private void exerciseMsaaRetirement() {
        int cached = MultisampleWorld.cachedPasses();
        for (int repeat = 0; repeat < 2; repeat++) {
            onClient.accept(client -> SaltsVulkanModClient.configure(AntiAliasingMode.OFF));
            waitTicks.accept(5);
            onClient.accept(client -> {
                if (!SaltsVulkanModClient.graphicsReleased()) throw new AssertionError("Off retained world targets");
                SaltsVulkanModClient.configure(AntiAliasingMode.MSAA);
            });
            waitTicks.accept(5);
            onClient.accept(client -> {
                if (SaltsVulkanModClient.samples() < 2 || MultisampleWorld.cachedPasses() != cached)
                    throw new AssertionError("MSAA toggle lost the original pass signatures");
            });
        }
    }

    private void assertFreshGeneratedPresent() {
        var fsr = FsrRuntime.instance();
        long generated = fsr.generatedPresentCount();
        waitTicks.accept(12);
        onClient.accept(client -> {
            if (fsr.generatedPresentCount() <= generated || !fsr.isFrameGenerationOutputConfirmed())
                throw new AssertionError("No fresh generated present after recovery");
        });
    }

    private void exerciseFrameGenerationLifecycle() {
        for (int[] size : new int[][]{{960, 540}, {1280, 720}}) {
            onClient.accept(client -> client.getWindow().setWindowed(size[0], size[1]));
            waitFor.accept(client -> client.getMainRenderTarget().width == size[0] && client.getMainRenderTarget().height == size[1]);
            waitTicks.accept(24);
            onClient.accept(client -> {
                if (SaltsVulkanModClient.failure() != null) throw SaltsVulkanModClient.failure();
                var fsr = FsrRuntime.instance();
                if (!fsr.isFrameGenerationSwapchainOwned() || !fsr.isFrameGenerationOutputConfirmed() || fsr.generatedPresentCount() <= 0)
                    throw new AssertionError("Frame generation did not recover after resize to " + size[0] + "x" + size[1]);
            });
            assertFreshGeneratedPresent();
        }
        var reload = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Void>>();
        onClient.accept(client -> reload.set(client.reloadResourcePacks()));
        waitForTicks.accept(client -> reload.get().isDone() && client.getOverlay() == null, 600);
        reload.get().join();
        waitTicks.accept(24);
        onClient.accept(client -> {
            if (SaltsVulkanModClient.failure() != null) throw SaltsVulkanModClient.failure();
            if (!FsrRuntime.instance().isFrameGenerationOutputConfirmed() || FsrRuntime.instance().generatedPresentCount() <= 0)
                throw new AssertionError("Frame generation did not recover after resource reload");
        });
        assertFreshGeneratedPresent();
        capture.apply("salts-vulkanmod-frame-generation-reloaded");
    }

    private void exerciseHandCoverage() {
        var saved = SaltsVulkanModClient.configSnapshot();
        for (var hand : RenderTuning.HandAa.values()) {
            for (boolean coverage : new boolean[]{false, true}) {
                var before = new java.util.concurrent.atomic.AtomicLong();
                onClient.accept(client -> {
                    before.set(SaltsVulkanModClient.handMultisamplePasses());
                    SaltsVulkanModClient.configure(c -> {
                        c.tuning.upscalerHandAa = hand;
                        c.tuning.upscalerHandAlphaToCoverage = coverage;
                    });
                });
                waitTicks.accept(12);
                onClient.accept(client -> {
                    if (SaltsVulkanModClient.failure() != null) throw SaltsVulkanModClient.failure();
                    if (hand.samples() == 1) {
                        if (SaltsVulkanModClient.handMultisamplePasses() != before.get())
                            throw new AssertionError("Hand multisampling still executes when disabled");
                    } else if (SaltsVulkanModClient.handSamples() != ValidationRun.expectedSamples(SaltsVulkanModClient.handSampleMask(), hand.samples())
                            || SaltsVulkanModClient.handCoverage() != coverage
                            || SaltsVulkanModClient.handMultisamplePasses() - before.get() < 10)
                        throw new AssertionError("Hand coverage did not execute for " + hand + "/" + coverage);
                });
                capture.apply("salts-hand-" + hand.name().toLowerCase(Locale.ROOT) + "-" + coverage);
            }
        }
        onClient.accept(client -> SaltsVulkanModClient.configure(c -> {
            c.tuning.upscalerHandAa = saved.tuning.upscalerHandAa;
            c.tuning.upscalerHandAlphaToCoverage = saved.tuning.upscalerHandAlphaToCoverage;
        }));
        waitTicks.accept(4);
    }

    private void exerciseQualities(AntiAliasingMode mode) {
        var changes = new java.util.ArrayList<QualityChange>();
        if (mode.usesDlssQualityControl()) for (var value : DlssQualityPreset.values())
            changes.add(new QualityChange(value.name(), c -> c.dlssQualityPreset = value));
        if (mode.usesXessQualityControl()) for (var value : XessQualityPreset.values())
            changes.add(new QualityChange(value.name(), c -> c.xessQualityPreset = value));
        if (mode.usesFsrQualityControl()) for (var value : FsrQualityPreset.values())
            changes.add(new QualityChange(value.name(), c -> c.fsrQualityPreset = value));
        if (mode.usesSgsr()) for (var value : SgsrQualityPreset.values())
            changes.add(new QualityChange(value.name(), c -> { c.sgsr1QualityPreset = value; c.sgsr2QualityPreset = value; }));
        if (mode == AntiAliasingMode.NIS_UPSCALE || mode == AntiAliasingMode.FSR1_UPSCALE)
            for (var value : NisUpscaleQualityPreset.values())
                changes.add(new QualityChange(value.name(), c -> c.nisUpscaleQualityPreset = value));
        if (mode == AntiAliasingMode.SSAA) for (var value : SsaaScaleLevel.values())
            changes.add(new QualityChange(value.name(), c -> c.ssaaScaleLevel = value));
        if (changes.isEmpty()) return;
        var saved = SaltsVulkanModClient.configSnapshot();
        onClient.accept(client -> SaltsVulkanModClient.configure(c -> {
            c.debugViewsEnabled = false;
            c.tuning.debugView = RenderTuning.DebugView.NONE;
        }));
        for (var change : changes) {
            long generation = RenderingHealth.lastFrame().generation();
            long before = SaltsVulkanModClient.resolvedFrames();
            onClient.accept(client -> SaltsVulkanModClient.configure(change.edit()));
            waitTicks.accept(8);
            onClient.accept(client -> {
                if (SaltsVulkanModClient.failure() != null) throw SaltsVulkanModClient.failure();
                ValidationRun.assertFrame(mode, generation);
                if (SaltsVulkanModClient.resolvedFrames() <= before) throw new AssertionError(mode + "/" + change.name() + " did not render");
                validateDimensions(mode, change);
            });
            System.out.println("SALTS_VULKANMOD_QUALITY " + mode + "/" + change.name());
        }
        onClient.accept(client -> SaltsVulkanModClient.configure(c -> {
            c.dlssQualityPreset = saved.dlssQualityPreset; c.xessQualityPreset = saved.xessQualityPreset;
            c.fsrQualityPreset = saved.fsrQualityPreset; c.sgsr1QualityPreset = saved.sgsr1QualityPreset; c.sgsr2QualityPreset = saved.sgsr2QualityPreset;
            c.ssaaScaleLevel = saved.ssaaScaleLevel; c.nisUpscaleQualityPreset = saved.nisUpscaleQualityPreset;
        }));
        waitTicks.accept(4);
    }

    private static void validateDimensions(AntiAliasingMode mode, QualityChange change) {
        var c = SaltsVulkanModClient.configSnapshot();
        var outcome = RenderingHealth.lastFrame();
        int w = outcome.outputWidth(), h = outcome.outputHeight();
        int width = c.sceneDimension(w), height = c.sceneDimension(h);
        String selected;
        if (mode.usesDlssQualityControl()) {
            selected = c.dlssQualityPreset.name();
            var resolution = DlssRuntime.instance().queryOptimalSettings(c.dlssQualityPreset,
                    c.tuning.dlssModel, c.tuning.dlssColorInput.linear(false), w, h);
            width = resolution.renderWidth();
            height = resolution.renderHeight();
        } else if (mode.usesXessQualityControl()) {
            selected = c.xessQualityPreset.name();
            var resolution = XessRuntime.instance().queryOptimalSettings(c.xessQualityPreset, w, h);
            width = resolution.renderWidth();
            height = resolution.renderHeight();
        } else if (mode.usesFsrQualityControl()) {
            selected = c.fsrQualityPreset.name();
            var resolution = FsrRuntime.instance().queryOptimalSettings(c.fsrQualityPreset, w, h);
            width = resolution.renderWidth();
            height = resolution.renderHeight();
        } else if (mode.usesSgsr()) {
            selected = (mode.usesSgsr2QualityControl() ? c.sgsr2QualityPreset : c.sgsr1QualityPreset).name();
        } else if (mode == AntiAliasingMode.SSAA) selected = c.ssaaScaleLevel.name();
        else selected = c.nisUpscaleQualityPreset.name();
        if (!selected.equals(change.name()) || width <= 0 || height <= 0
                || SaltsVulkanModClient.inputWidth() != width || SaltsVulkanModClient.inputHeight() != height
                || outcome.width() != width || outcome.height() != height)
            throw new AssertionError(mode + "/" + change.name() + " expected " + width + "x" + height + ", got " + outcome);
    }

    private void exerciseLifecycle() {
        onClient.accept(client -> SaltsVulkanModClient.configure(AntiAliasingMode.TAA));
        awaitTaa(1280, 720);
        onClient.accept(client -> client.getWindow().setWindowed(960, 540));
        waitFor.accept(client -> client.getMainRenderTarget().width == 960 && client.getMainRenderTarget().height == 540);
        awaitTaa(960, 540);

        var reloaded = new java.util.concurrent.atomic.AtomicReference<java.util.concurrent.CompletableFuture<Void>>();
        onClient.accept(client -> reloaded.set(client.reloadResourcePacks()));
        waitForTicks.accept(client -> reloaded.get().isDone() && client.getOverlay() == null, 600);
        reloaded.get().join();
        awaitTaa(960, 540);
        onClient.accept(client -> SaltsAntiAliasingClient.runtime().retryRendering());
        awaitTaa(960, 540);
        onClient.accept(client -> client.getWindow().setWindowed(1280, 720));
        waitFor.accept(client -> client.getMainRenderTarget().width == 1280 && client.getMainRenderTarget().height == 720);
        awaitTaa(1280, 720);
        capture.apply("salts-vulkanmod-after-reload-resize-retry");
        System.out.println("SALTS_VULKANMOD_LIFECYCLE resize/reload/retry passed");
    }

    private void awaitTaa(int width, int height) {
        // Start after the transition, including resource reload or the window resize itself.
        long generation = RenderingHealth.lastFrame().generation();
        waitTicks.accept(16);
        onClient.accept(client -> {
            ValidationRun.assertFrame(AntiAliasingMode.TAA, generation);
            var frame = RenderingHealth.lastFrame();
            if (frame.outputWidth() != width || frame.outputHeight() != height
                    || SaltsVulkanModClient.inputWidth() != width || SaltsVulkanModClient.inputHeight() != height)
                throw new AssertionError("TAA scene size did not follow " + width + "x" + height + ": " + frame);
        });
    }
}
