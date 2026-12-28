package org.betterLostItems.salts_anti_aliasing.validation;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.ParticleMotionGeometry;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntime;

final class WorldChecks {
    private WorldChecks() {}

    private static BufferedImage screenshot(ClientGameTestContext context, String label) {
        String id = System.getenv("SALTS_VULKANMOD_RUN_ID");
        String name = "salts-" + label + "-" + (id == null ? java.util.UUID.randomUUID() : id);
        context.takeScreenshot(name);
        context.waitTicks(5);
        try (var files = Files.list(Path.of("screenshots"))) {
            Path file = files.filter(p -> p.toString().endsWith(name + ".png")).findFirst().orElseThrow();
            var image = ImageIO.read(file.toFile());
            if (image == null) throw new AssertionError("Unreadable screenshot " + file);
            return image;
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }

    /** Check the wall after the edge pass, outside the hand, overlay and HUD.
     * The readback used by the HUD itself runs before this pass. */
    static void verifyEdges(ClientGameTestContext context) {
        var image = screenshot(context, "edges");
        int black = 0, white = 0, colored = 0, total = 0;
        for (int y = image.getHeight() / 6; y < image.getHeight() * 2 / 5; y++) {
            for (int x = image.getWidth() / 6; x < image.getWidth() * 2 / 5; x++) {
                int pixel = image.getRGB(x, y);
                int r = (pixel >> 16) & 255, g = (pixel >> 8) & 255, b = pixel & 255;
                if (Math.abs(r - g) > 2 || Math.abs(r - b) > 2) colored++;
                if (r < 16) black++;
                if (r > 224) white++;
                total++;
            }
        }
        System.out.println("SALTS_EDGES black=" + black + " white=" + white + " colored=" + colored + " total=" + total);
        if (black < total / 10 || white < total / 100 || colored > total / 100 || total == 0)
            throw new AssertionError("Missing monochrome edge output on the stone wall");
    }

    /** Low and Medium explicitly disable diagonal search while retaining horizontal and vertical AA. */
    static void verifyZeroStepSmaa(ClientGameTestContext context) {
        var original = context.computeOnClient(client ->
                SaltsAntiAliasingClient.runtime().configSnapshot().tuning.smaaQuality);
        try {
            for (var quality : new RenderTuning.SmaaQuality[]{RenderTuning.SmaaQuality.LOW, RenderTuning.SmaaQuality.MEDIUM}) {
                long before = context.computeOnClient(client -> {
                    long generation = RenderingHealth.lastFrame().generation();
                    SaltsAntiAliasingClient.runtime().editSettings(config -> config.tuning.smaaQuality = quality);
                    return generation;
                });
                context.waitTicks(12);
                context.runOnClient(client -> {
                    var frame = RenderingHealth.lastFrame();
                    if (frame.generation() <= before || frame.requested() != AntiAliasingMode.SMAA
                            || frame.effective() != AntiAliasingMode.SMAA || !frame.success()
                            || !frame.secondaryFailure().isEmpty()
                            || SaltsAntiAliasingClient.runtime().configSnapshot().tuning.smaaQuality != quality)
                        throw new AssertionError("Missing SMAA " + quality + " frame " + frame);
                });
                var image = screenshot(context, "smaa-" + quality);
                // Check that the textured wall is still visible away from the HUD.
                int x = image.getWidth() / 5, y = image.getHeight() / 5;
                int[] wall = image.getRGB(x, y, x, y, null, 0, x);
                for (int i = 0; i < wall.length; i++) wall[i] = (wall[i] >>> 8) & 255;
                java.util.Arrays.sort(wall);
                int range = wall[wall.length * 95 / 100] - wall[wall.length * 5 / 100];
                if (range < 16) throw new AssertionError("Blank SMAA wall at " + quality);
                System.out.println("SALTS_SMAA " + quality + " wallRange=" + range);
            }
        } finally {
            context.runOnClient(client -> SaltsAntiAliasingClient.runtime()
                    .editSettings(config -> config.tuning.smaaQuality = original));
        }
        context.waitTicks(12);
    }

    private static void verifyFallbackPixels(ClientGameTestContext context, boolean red) {
        var image = screenshot(context, red ? "fallback-red" : "fallback-blue");
        int matches = 0, total = 0;
        // The patch is above the ground and to the left of the armor stand and hand.
        for (int y = image.getHeight() / 5; y < image.getHeight() * 2 / 5; y++) {
            for (int x = image.getWidth() / 5; x < image.getWidth() * 2 / 5; x++) {
                int rgb = image.getRGB(x, y);
                int difference = ((rgb >> 16) & 255) - (rgb & 255);
                if (red ? difference > 24 : difference < -24) matches++;
                total++;
            }
        }
        System.out.println("SALTS_FG_PIXELS red=" + red + " matching=" + matches + " total=" + total);
        if (total == 0 || matches * 4 < total * 3)
            throw new AssertionError("Stale or missing wall after frame-generation rejection");
    }

    static void verifyPanorama(ClientGameTestContext context) {
        verifyPanorama(context, AntiAliasingMode.TAA);
        long initial = context.computeOnClient(client -> ParticleMotionGeometry.generation());
        context.runOnClient(client -> SaltsAntiAliasingClient.runtime().editSettings(config -> {
            config.mode = AntiAliasingMode.SGSR2_SUPER_RESOLUTION;
            config.tuning.entityMotion = true;
        }));
        context.waitTicks(20);
        if (context.computeOnClient(client -> ParticleMotionGeometry.generation()) <= initial)
            throw new AssertionError("SGSR2 particle extraction was never active");
        verifyPanorama(context, AntiAliasingMode.SGSR2_SUPER_RESOLUTION);
    }

    private static void verifyPanorama(ClientGameTestContext context, AntiAliasingMode mode) {
        var directory = Path.of("panorama-" + mode + "-" + System.getenv("SALTS_VULKANMOD_RUN_ID"));
        try {
            Files.createDirectories(directory.resolve("screenshots"));
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
        long before = context.computeOnClient(client -> {
            var original = RenderingHealth.lastFrame();
            long particles = ParticleMotionGeometry.generation();
            int quads = ParticleMotionGeometry.capturedQuads();
            var result = client.grabPanoramixScreenshot(directory.toFile());
            if (particles != ParticleMotionGeometry.generation() || quads != ParticleMotionGeometry.capturedQuads())
                throw new AssertionError("A panorama changed main-view particle history");
            if (!original.equals(RenderingHealth.lastFrame()) || original.effective() != mode)
                throw new AssertionError("A panorama face advanced main-view history " + result);
            return original.generation();
        });
        context.waitTicks(60);
        var restored = RenderingHealth.lastFrame();
        if (!restored.success() || restored.effective() != mode || restored.generation() <= before)
            throw new AssertionError("Normal play did not resume after panorama " + restored);
        for (int i = 0; i < 6; ++i) {
            var face = directory.resolve("screenshots/panorama_" + i + ".png");
            try {
                var pixels = ImageIO.read(face.toFile());
                if (pixels == null || pixels.getWidth() != 1024 || pixels.getHeight() != 1024)
                    throw new AssertionError("Incomplete panorama " + face);
            } catch (IOException failure) {
                throw new UncheckedIOException(failure);
            }
        }
        System.out.println("SALTS_PANORAMA six faces and normal rendering restored " + mode);
    }

    static void verifyRejectedProxyRecovery(ClientGameTestContext context, TestServerContext server) {
        // Inject at a client tick boundary, after submission. Exercise real proxy teardown and recreation.
        context.runOnClient(client -> FsrRuntime.instance().onFrameGenerationEvaluationFailure(-2));
        // The leaves cast a deep, blue-tinted shadow across the color reference with
        // shader packs. Illuminate the test patch without changing either color threshold.
        boolean illuminate = Boolean.getBoolean("salts.validateIris");
        if (illuminate) server.runCommand("fill -8 -60 4 8 -57 4 minecraft:light[level=13] replace minecraft:air");
        for (int i = 0; i < 2; i++) {
            long before = context.computeOnClient(client -> {
                long generation = RenderingHealth.lastFrame().generation();
                SaltsAntiAliasingClient.runtime().rebuildPipeline();
                return generation;
            });
            server.runCommand("fill -8 -60 5 8 -57 5 minecraft:" + (i == 0 ? "red_concrete" : "blue_concrete"));
            context.waitTicks(35);
            verifyFallbackPixels(context, i == 0);
            context.runOnClient(client -> {
                var runtime = SaltsAntiAliasingClient.runtime();
                var frame = RenderingHealth.lastFrame();
                var fsr = FsrRuntime.instance();
                if (!runtime.activeMode().usesFsrFrameGeneration() || !fsr.isFrameGenerationSwapchainRequested()
                        || fsr.isFrameGenerationReady() || fsr.isFrameGenerationSwapchainActive()
                        || frame.generation() <= before || !frame.requested().usesFsrFrameGeneration()
                        || frame.success() || frame.effective() != AntiAliasingMode.FSR3_SUPER_RESOLUTION)
                    throw new AssertionError("Rejected proxy did not retain ordinary FSR3 fallback " + frame);
            });
        }
        if (illuminate) server.runCommand("fill -8 -60 4 8 -57 4 minecraft:air replace minecraft:light");
        server.runCommand("fill -8 -60 5 8 -57 5 minecraft:stone_bricks");
        long rejected = context.computeOnClient(client -> {
            long generation = RenderingHealth.lastFrame().generation();
            var runtime = SaltsAntiAliasingClient.runtime();
            runtime.retryRendering();
            if (!FsrRuntime.instance().isFrameGenerationSwapchainActive()
                    && runtime.effectiveConfigSnapshot().mode != AntiAliasingMode.FSR3_SUPER_RESOLUTION)
                throw new AssertionError("Missing ordinary FSR3 while waiting for the replacement proxy");
            return generation;
        });
        context.waitTicks(60);
        context.runOnClient(client -> {
            var frame = RenderingHealth.lastFrame();
            if (frame.generation() <= rejected || !frame.success() || !frame.effective().usesFsrFrameGeneration()
                    || !FsrRuntime.instance().isFrameGenerationOutputConfirmed())
                throw new AssertionError("Explicit retry did not restore frame generation " + frame);
            System.out.println("SALTS_FG_RECOVERY successful");
        });
    }
}
