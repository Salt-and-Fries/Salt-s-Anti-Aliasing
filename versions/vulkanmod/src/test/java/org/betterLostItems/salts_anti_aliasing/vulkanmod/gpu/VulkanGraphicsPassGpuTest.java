package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.NisUpscaleQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.config.SgsrQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.config.SsaaScaleLevel;
import org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.shaderc.Shaderc;
import org.lwjgl.vulkan.VkBufferImageCopy;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

@EnabledIfSystemProperty(named = "salts.gpuValidation", matches = "true")
class VulkanGraphicsPassGpuTest {
    // First-use software shader compilation can exceed the one-second pause threshold.
    // Drive the simulated scene at 60 Hz independently of the test machine's speed.
    private static TemporalView simulatedCamera() {
        var clock = new java.util.concurrent.atomic.AtomicLong();
        return new TemporalView(() -> clock.addAndGet(16_666_667L));
    }

    @Test void classicPassCanClearThenResumeWithoutDynamicRendering() {
        try (var gpu = new HeadlessVulkan();
             var color = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var depth = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var pixels = new VulkanHostBuffer(gpu.context, 16 * 16 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             var pass = new VulkanClassicPass(gpu.context.device(), color.format, depth.format);
             var stack = MemoryStack.stackPush()) {
            gpu.begin();
            pass.begin(gpu.commands, stack, color, depth, true);
            vkCmdEndRenderPass(gpu.commands);
            color.clear(gpu.commands, .25f, .5f, .75f, 1);
            pass.begin(gpu.commands, stack, color, depth, false);
            vkCmdEndRenderPass(gpu.commands);
            copy(gpu, color, pixels);
            gpu.submit();
            assertEquals(128, Byte.toUnsignedInt(pixels.read().get(1)), 1);
        }
    }

    @Test void vertexPrefixNeverTouchesTheHighWaterTailAndUniformPaddingRemainsDeterministic() {
        try (var gpu = new HeadlessVulkan();
             var stream = new VulkanHostBuffer(gpu.context, 1 << 20, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT)) {
            var large = ByteBuffer.allocate(1 << 20);
            large.put(144, (byte) 99);
            large.put(large.capacity() - 1, (byte) 88);
            stream.write(large);
            assertEquals(144, stream.writeVertices(ByteBuffer.allocate(144)));
            var data = stream.read();
            assertEquals(99, data.get(144));
            assertEquals(88, data.get(data.capacity() - 1));
            stream.write(ByteBuffer.allocate(144));
            assertEquals(0, stream.read().get(144));
        }
    }

    @Test void switchingEqualSizeEffectsRetiresTheirImagesAndPreservesHistoryAcrossSharpenEdits() {
        var config = new AntiAliasingConfig();
        var camera = simulatedCamera();
        float fov = (float) Math.toRadians(70);
        var projection = new Matrix4f().setPerspective(fov, 1, .05f, 256, true);
        long base = VulkanImageResource.ownedBytes();
        try (var gpu = new HeadlessVulkan();
             var scene = VulkanImageResource.create(gpu.context, 32, 32, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var depth = VulkanImageResource.create(gpu.context, 32, 32, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var pixels = new VulkanHostBuffer(gpu.context, 32 * 32 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             var effects = new VulkanPostEffects(gpu.context, 2)) {
            long before = VulkanImageResource.ownedBytes();
            for (int run = 0; run < 3; run++) {
                config.mode = AntiAliasingMode.TAA;
                config.tuning.debugView = RenderTuning.DebugView.HISTORY_WEIGHT;
                for (int i = 0; i < 3; ++i) {
                    config.sharpenStrength = .25f * i;
                    camera.prepare(this, this, this, config, 32, 32, 32);
                    camera.capture(projection, new Matrix4f(), 0, 0, 0, 0, 0, fov);
                    gpu.begin();
                    scene.clear(gpu.commands, .25f, .5f, .75f, 1);
                    depth.clearDepth(gpu.commands, 1);
                    effects.apply(gpu.commands, i % 2, config, scene, depth, scene, camera);
                    copy(gpu, scene, pixels);
                    gpu.submit();
                    if (i > 0) assertTrue(Byte.toUnsignedInt(pixels.read().get((16 * 32 + 16) * 4)) > 180);
                }
                long taa = VulkanImageResource.ownedBytes();
                config.sharpenStrength = 0;
                config.tuning.debugView = RenderTuning.DebugView.NONE;
                for (var mode : List.of(AntiAliasingMode.FXAA, AntiAliasingMode.OFF)) {
                    config.mode = mode;
                    camera.disconnect();
                    gpu.begin();
                    scene.clear(gpu.commands, .25f, .5f, .75f, 1);
                    effects.apply(gpu.commands, 1, config, scene, depth, scene, camera);
                    gpu.submit();
                    assertTrue(VulkanImageResource.ownedBytes() < taa);
                }
                assertEquals(before, VulkanImageResource.ownedBytes());
            }
        }
        assertEquals(base, VulkanImageResource.ownedBytes());
    }

    @Test void screenshotPreflightsMissingUsageAndResumesRecordingOnDownloadFailure() {
        try (var gpu = new HeadlessVulkan();
             var scene = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1)) {
            org.betterLostItems.salts_anti_aliasing.vulkanmod.AcquiredImageWait.acquired(VK_SUCCESS, 0);
            for (int usage : new int[]{0, VK_IMAGE_USAGE_SAMPLED_BIT, VK_IMAGE_USAGE_TRANSFER_SRC_BIT}) {
                gpu.begin();
                scene.clear(gpu.commands, .25f, .5f, .75f, 1);
                scene.transition(gpu.commands, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                var calls = new java.util.ArrayList<String>();
                try (var image = VulkanImageResource.borrow(gpu.context, scene.image, scene.view, 16, 16, scene.format,
                        scene.aspect, 1, scene.layout(), null, usage | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)) {
                    var error = assertThrows(IllegalStateException.class, () -> VulkanScreenshot.download(
                            gpu.context, gpu.queue, gpu.commands, image, () -> calls.add("end"), () -> calls.add("fences"),
                            handle -> {
                                assertEquals(usage == VK_IMAGE_USAGE_TRANSFER_SRC_BIT, handle == scene.image);
                                throw new IllegalStateException("download failed");
                            }, () -> calls.add("resume")));
                    assertEquals(usage == 0 ? List.of() : List.of("end", "fences", "resume"), calls);
                    if (usage != 0) assertEquals("download failed", error.getMessage());
                    assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, image.layout());
                }
                gpu.submit();
            }
        }
    }

    @Test void opaqueCaptureWithoutTransferUsageSurvivesTheFollowingEffectChange() {
        try (var gpu = new HeadlessVulkan();
             var scene = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var opaque = VulkanImageResource.create(gpu.context, 16, 16, scene.format, scene.aspect, 1);
             var pixels = new VulkanHostBuffer(gpu.context, 16 * 16 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             var effects = new VulkanPostEffects(gpu.context, 1)) {
            var config = new AntiAliasingConfig();
            for (var mode : List.of(AntiAliasingMode.OFF, AntiAliasingMode.FXAA)) {
                gpu.begin();
                scene.clear(gpu.commands, .25f, .5f, .75f, 1);
                scene.transition(gpu.commands, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
                try (var image = VulkanImageResource.borrow(gpu.context, scene.image, scene.view, 16, 16, scene.format,
                        scene.aspect, 1, scene.layout(), null, VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT)) {
                    effects.opaque(null);
                    assertTrue(effects.captureOpaque(gpu.commands, 0, image, opaque));
                    assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, image.layout());
                    assertFalse(effects.captureOpaque(gpu.commands, 0, image, opaque));
                }
                config.mode = mode;
                // Switching modes can retire the post-process arenas before these commands submit.
                effects.apply(gpu.commands, 0, config, scene, null, scene, null);
                copy(gpu, opaque, pixels);
                gpu.submit();
                var data = pixels.read();
                assertEquals(64, Byte.toUnsignedInt(data.get(0)), 1);
                assertEquals(191, Byte.toUnsignedInt(data.get(data.capacity() - 2)), 1);
            }
        }
    }

    @Test void graphicsOnlyDestinationRendersFxaaAndCanRecoverAfterProviderRejection() {
        var config = new AntiAliasingConfig();
        var camera = simulatedCamera();
        float fov = (float) Math.toRadians(70);
        try (var gpu = new HeadlessVulkan();
             var scene = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var depth = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var actual = VulkanImageResource.create(gpu.context, 32, 32, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var output = VulkanImageResource.borrow(gpu.context, actual.image, actual.view, 32, 32, actual.format,
                     actual.aspect, 1, VK_IMAGE_LAYOUT_UNDEFINED, null, VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT);
             var pixels = new VulkanHostBuffer(gpu.context, 32 * 32 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             var effects = new VulkanPostEffects(gpu.context, 1)) {
            effects.vendor(new VendorUpscaler() {
                @Override public void evaluate(Frame frame) {
                    assertNull(frame.reactive());
                    assertNull(frame.transparency());
                    assertNull(frame.opaque());
                    assertNull(frame.hudless());
                    throw new IllegalStateException("Test dispatch rejection");
                }
                @Override public void retire() {}
            });
            for (var mode : List.of(AntiAliasingMode.FXAA, AntiAliasingMode.XESS_SUPER_RESOLUTION,
                    AntiAliasingMode.DLSS_SUPER_RESOLUTION, AntiAliasingMode.FXAA)) {
                config.mode = mode;
                camera.prepare(this, this, this, config, 16, 16, 32);
                camera.capture(new Matrix4f().setPerspective(fov, 1, .05f, 256, true), new Matrix4f(), 0, 0, 0, 0, 0, fov);
                gpu.begin();
                scene.clear(gpu.commands, .25f, .5f, .75f, 1);
                depth.clearDepth(gpu.commands, 1);
                if (mode == AntiAliasingMode.FXAA) {
                    effects.apply(gpu.commands, 0, config, scene, depth, output, camera);
                } else {
                    var failed = assertThrows(IllegalStateException.class, () ->
                            effects.apply(gpu.commands, 0, config, scene, depth, output, camera));
                    assertEquals("Test dispatch rejection", failed.getMessage());
                    effects.restoreColor(gpu.commands, 0, scene, output);
                }
                copy(gpu, output, pixels);
                gpu.submit();
                var data = pixels.read();
                assertEquals(64, Byte.toUnsignedInt(data.get(0)), 1);
                assertEquals(191, Byte.toUnsignedInt(data.get(data.capacity() - 2)), 1);
            }
        }
    }

    @Test void multisampleResolveFollowsTheFinalLayoutOfTheOwnersPass() {
        try (var gpu = new HeadlessVulkan(true);
             var color = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var depth = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var pixels = new VulkanHostBuffer(gpu.context, 16 * 16 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             var stack = MemoryStack.stackPush()) {
            gpu.begin();
            color.transition(gpu.commands, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            var ownerLayout = new java.util.concurrent.atomic.AtomicInteger(color.layout());
            try (var resolve = VulkanImageResource.borrow(gpu.context, color.image, color.view,
                         16, 16, color.format, color.aspect, 1, ownerLayout::get, ownerLayout::set, color.usage);
                 var target = new VulkanMultisampleTarget(gpu.context, resolve, depth, 4)) {
                // VulkanMod finishes its GL framebuffer pass while binding the new MSAA framebuffer.
                color.transition(gpu.commands, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
                ownerLayout.set(color.layout());
                assertEquals(VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL, resolve.layout());
                target.newFrame(.25f, .5f, .75f, 1);
                target.begin(gpu.commands, stack);
                target.end(gpu.commands);
                assertEquals(VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL, ownerLayout.get());
                copy(gpu, resolve, pixels);
                gpu.submit();
                assertEquals(VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, ownerLayout.get());
                assertEquals(128, Byte.toUnsignedInt(pixels.read().get(1)), 1);
            }
        }
    }

    @Test void fsrRotatesLinearInputsAndRejectsStaleMaskHistory() {
        int rgba = VK_FORMAT_R8G8B8A8_UNORM;
        var config = new AntiAliasingConfig();
        var camera = simulatedCamera();
        float fov = (float) Math.toRadians(70);
        var projection = new Matrix4f().setPerspective(fov, 1, .05f, 256, true);
        try (var gpu = new HeadlessVulkan();
             var scene = VulkanImageResource.create(gpu.context, 16, 16, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var opaque = VulkanImageResource.create(gpu.context, 16, 16, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var depth = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var output = VulkanImageResource.create(gpu.context, 32, 32, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var mask = new VulkanHostBuffer(gpu.context, 16 * 16, VK_BUFFER_USAGE_TRANSFER_DST_BIT);
             var effects = new VulkanPostEffects(gpu.context, 1)) {
            var colors = new java.util.ArrayList<Long>();
            var opaques = new java.util.ArrayList<Long>();
            effects.opaque(opaque);
            effects.vendor(new VendorUpscaler() {
                @Override public void evaluate(Frame frame) {
                    assertEquals(frame.config().mode.usesFsrFrameGeneration()
                            && frame.config().tuning.debugView == RenderTuning.DebugView.NONE, frame.hudless() != null);
                    colors.add(frame.color().image);
                    opaques.add(frame.opaque().image);
                    copy(gpu, frame.reactive(), mask);
                    frame.output().clear(gpu.commands, 0, 0, 0, 1);
                }
                @Override public void retire() {}
            });
            for (var mode : List.of(AntiAliasingMode.FSR2_SUPER_RESOLUTION, AntiAliasingMode.FSR3_SUPER_RESOLUTION,
                    AntiAliasingMode.FSR3_SUPER_RESOLUTION_FRAME_GENERATION)) {
                config.mode = mode;
                colors.clear();
                opaques.clear();
                for (int i = 0; i < 4; i++) {
                    // Black, white, white and then a camera cut back to black.
                    if (i == 3) camera.invalidate();
                    camera.prepare(this, this, this, config, 16, 16, 32);
                    camera.capture(projection, new Matrix4f(), 0, 0, 0, 0, 0, fov);
                    gpu.begin();
                    float value = i == 1 || i == 2 ? 1 : 0;
                    scene.clear(gpu.commands, value, value, value, 1);
                    opaque.clear(gpu.commands, value, value, value, 1);
                    depth.clearDepth(gpu.commands, 1);
                    effects.apply(gpu.commands, 0, config, scene, depth, output, camera);
                    gpu.submit();
                    int reactive = Byte.toUnsignedInt(mask.read().get(8 * 16 + 8));
                    if (i == 1) assertTrue(reactive > 180, mode + " lost the previous frame");
                    else assertEquals(0, reactive, 1, mode + " sampled stale history at frame " + i);
                }
                for (var images : List.of(colors, opaques)) {
                    assertNotEquals(images.get(0), images.get(1), mode + " overwrote the previous linear input");
                    assertEquals(images.get(0), images.get(2));
                    assertEquals(images.get(1), images.get(3));
                }
                if (mode.usesFsrFrameGeneration()) {
                    config.tuning.debugView = RenderTuning.DebugView.MOTION_VECTORS;
                    camera.prepare(this, this, this, config, 16, 16, 32);
                    camera.capture(projection, new Matrix4f(), 0, 0, 0, 0, 0, fov);
                    assertFalse(camera.resetHistory());
                    gpu.begin();
                    effects.apply(gpu.commands, 0, config, scene, depth, output, camera);
                    gpu.submit();
                    assertTrue(camera.resetHistory(), "Fresh targets must not use discarded history");
                    assertTrue(camera.captured(), "A memory reset must retain the current camera");
                }
            }
        }
    }

    @Test void accumulatesStationarySkyEdgesButRejectsDisocclusionAndTracksObjectMotion() {
        var config = new AntiAliasingConfig();
        config.mode = AntiAliasingMode.TAA;
        config.tuning.taaJitterPhases = 16;
        var camera = simulatedCamera();
        float fov = (float) Math.toRadians(70);
        var projection = new Matrix4f().setPerspective(fov, 1, .05f, 256, true);
        int rgba = VK_FORMAT_R8G8B8A8_UNORM;
        try (var gpu = new HeadlessVulkan();
             var current = VulkanImageResource.create(gpu.context, 8, 8, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var motion = VulkanImageResource.create(gpu.context, 8, 8, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var history = VulkanImageResource.create(gpu.context, 8, 8, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var depth = VulkanImageResource.create(gpu.context, 8, 8, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var previousDepth = VulkanImageResource.create(gpu.context, 8, 8, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var output = VulkanImageResource.create(gpu.context, 8, 8, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var pass = new VulkanGraphicsPass(gpu.context, "taa_resolve", rgba);
             var frame = new VulkanFrameResources();
             var readback = new VulkanHostBuffer(gpu.context, 8 * 8 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            var inputs = Map.of("CurrentSampler", new VulkanGraphicsPass.Sample(current, true),
                    "CurrentDepthSampler", new VulkanGraphicsPass.Sample(depth, false),
                    "HistorySampler", new VulkanGraphicsPass.Sample(history, true),
                    "HistoryDepthSampler", new VulkanGraphicsPass.Sample(previousDepth, false),
                    "MotionSampler", new VulkanGraphicsPass.Sample(motion, false));
            int min = 255, max = 0, sum = 0;
            int phases = config.tuning.taaJitterPhases;
            int change = 9 * phases;
            for (int i = 0; i <= change + 2; ++i) {
                camera.prepare(this, this, this, config, 8, 8, 8);
                camera.capture(projection, new Matrix4f(), 0, 0, 0, 0, 0, fov);
                if (i > change) config.tuning.taaHistoryWeight = 0;
                // A vertical silhouette crosses the center of column four. A jitter
                // phase sees either white sky or a black foreground there.
                var colors = ByteBuffer.allocate(8 * 8 * 4);
                var depths = ByteBuffer.allocate(8 * 8 * 4).order(ByteOrder.nativeOrder());
                var velocities = ByteBuffer.allocate(8 * 8 * 4);
                for (int y = 0; y < 8; ++y) for (int x = 0; x < 8; ++x) {
                    boolean sky = x - 4 >= camera.jitterX();
                    colors.putInt(sky ? 0xffffffff : 0x000000ff);
                    depths.putFloat(i == change && y < 4 ? .25f : sky ? 0 : .5f);
                    velocities.putInt(i == change && y >= 4 ? 0xff000000 : 0);
                }
                gpu.begin();
                frame.beginAfterFence();
                if (i == 0) {
                    history.clear(gpu.commands, 0, 0, 0, 0);
                    previousDepth.clearDepth(gpu.commands, 0);
                }
                VulkanImageOps.upload(gpu.context, gpu.commands, frame, current, colors.flip());
                VulkanImageOps.upload(gpu.context, gpu.commands, frame, depth, depths.flip());
                VulkanImageOps.upload(gpu.context, gpu.commands, frame, motion, velocities.flip());
                pass.draw(gpu.commands, frame, List.of(output), inputs, Map.of(
                        "SamplerInfo", floats(8, 8, 8, 8), "TaaConfig", camera.taaUniforms(config)));
                VulkanImageOps.blit(gpu.commands, output, history, false);
                VulkanImageOps.blit(gpu.commands, depth, previousDepth, false);
                copy(gpu, output, readback);
                gpu.submit();
                camera.resolved();
                var pixels = readback.read();
                int edge = Byte.toUnsignedInt(pixels.get((2 * 8 + 4) * 4));
                if (i >= change - phases && i < change) {
                    min = Math.min(min, edge);
                    max = Math.max(max, edge);
                    sum += edge;
                } else if (i == change) {
                    // This phase has zero horizontal offset and samples white sky.
                    assertEquals(255, edge, 1, "No prior surface remains in the depth footprint");
                    assertTrue(Byte.toUnsignedInt(pixels.get((6 * 8 + 4) * 4)) > 230,
                            "One-pixel object motion must sample the adjacent white history");
                } else if (i == change + 2) {
                    assertEquals(64, edge, 1, "With history off, the +0.25 phase contributes directly");
                }
            }
            assertEquals(136, (double) sum / phases, 10, "Expected the mean coverage of the 16 filtered samples");
            assertTrue(max - min <= 16, "Stable edge varied by " + (max - min) + "/255");
            assertTrue(max > min, "New subpixel samples must continue contributing");
        }
    }

    @Test void spatialFiltersConsumeTheHardwareResolveOfAlternatingSamples() {
        var config = new AntiAliasingConfig();
        config.nisUpscaleQualityPreset = NisUpscaleQualityPreset.ULTRA_PERFORMANCE;
        config.sgsr1QualityPreset = SgsrQualityPreset.PERFORMANCE;
        config.tuning.spatialAa = RenderTuning.SpatialAa.MSAA;
        int rgba = VK_FORMAT_R8G8B8A8_UNORM;
        try (var gpu = new HeadlessVulkan(true);
             var scene = VulkanImageResource.create(gpu.context, 16, 16, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var depth = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var output = VulkanImageResource.create(gpu.context, 32, 32, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var world = new VulkanMultisampleTarget(gpu.context, scene, depth, config.sceneSamples().samples());
             var pattern = VulkanGraphicsPass.multisample(gpu.context, "sample_pattern", rgba, world.samples);
             var effects = new VulkanPostEffects(gpu.context, 1);
             var frame = new VulkanFrameResources();
             var readback = new VulkanHostBuffer(gpu.context, 32 * 32 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            assertTrue(world.samples > 1);
            for (var mode : List.of(AntiAliasingMode.FSR1_UPSCALE, AntiAliasingMode.NIS_UPSCALE, AntiAliasingMode.SGSR1_UPSCALE)) {
                config.mode = mode;
                gpu.begin();
                frame.beginAfterFence();
                world.newFrame(0, 0, 0, 0);
                try (var stack = MemoryStack.stackPush()) {
                    world.begin(gpu.commands, stack);
                    world.end(gpu.commands);
                    pattern.draw(gpu.commands, frame, List.of(world.color), Map.of(), Map.of());
                    // The next world pass loads those samples and resolves them into the preset-sized image.
                    world.begin(gpu.commands, stack);
                    world.end(gpu.commands);
                }
                effects.apply(gpu.commands, 0, config, scene, depth, output, null);
                copy(gpu, output, readback);
                gpu.submit();
                assertEquals(128, Byte.toUnsignedInt(readback.read().get((16 * 32 + 16) * 4)), 2, mode + " MSAA input");
            }
        }
    }

    @Test void spatialFiltersConsumeRealHistoryAndLinearLightSupersamplesAtThePresetSize() {
        var config = new AntiAliasingConfig();
        config.nisUpscaleQualityPreset = NisUpscaleQualityPreset.ULTRA_PERFORMANCE;
        config.sgsr1QualityPreset = SgsrQualityPreset.PERFORMANCE;
        config.tuning.spatialSsaaScale = SsaaScaleLevel.X200;
        var camera = simulatedCamera();
        float fov = (float) Math.toRadians(70);
        var projection = new Matrix4f().setPerspective(fov, 1, .05f, 256, true);
        var stripes = ByteBuffer.allocate(32 * 32 * 4);
        for (int i = 0; i < 32 * 32; ++i) stripes.putInt((i & 1) == 0 ? 0xffffffff : 0x000000ff);
        stripes.flip();
        int rgba = VK_FORMAT_R8G8B8A8_UNORM;
        try (var gpu = new HeadlessVulkan();
             var scene = VulkanImageResource.create(gpu.context, 16, 16, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var depth = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var large = VulkanImageResource.create(gpu.context, 32, 32, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var largeDepth = VulkanImageResource.create(gpu.context, 32, 32, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var output = VulkanImageResource.create(gpu.context, 32, 32, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var effects = new VulkanPostEffects(gpu.context, 1);
             var frame = new VulkanFrameResources();
             var readback = new VulkanHostBuffer(gpu.context, 32 * 32 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            for (var mode : List.of(AntiAliasingMode.FSR1_UPSCALE, AntiAliasingMode.NIS_UPSCALE, AntiAliasingMode.SGSR1_UPSCALE)) {
                config.mode = mode;
                config.tuning.spatialAa = RenderTuning.SpatialAa.TAA;
                config.tuning.debugView = RenderTuning.DebugView.HISTORY_WEIGHT;
                for (int i = 0; i < 3; ++i) {
                    camera.prepare(this, this, this, config, 16, 16, 32);
                    camera.capture(projection, new Matrix4f(), i == 2 ? 20 : 0, 0, 0, 0, 0, fov);
                    gpu.begin();
                    scene.clear(gpu.commands, .25f, .5f, .75f, 1);
                    depth.clearDepth(gpu.commands, 1);
                    effects.apply(gpu.commands, 0, config, scene, depth, output, camera);
                    copy(gpu, output, readback);
                    gpu.submit();
                    int weight = Byte.toUnsignedInt(readback.read().get((16 * 32 + 16) * 4));
                    if (i == 1) assertTrue(weight > 180, mode + " lost TAA history");
                    else assertEquals(0, weight, 2, mode + " reused history on a reset");
                }
                config.tuning.spatialAa = RenderTuning.SpatialAa.SSAA;
                config.tuning.debugView = RenderTuning.DebugView.NONE;
                camera.invalidate();
                gpu.begin();
                frame.beginAfterFence();
                VulkanImageOps.upload(gpu.context, gpu.commands, frame, large, stripes.duplicate());
                largeDepth.clearDepth(gpu.commands, 1);
                effects.apply(gpu.commands, 0, config, large, largeDepth, output, camera);
                copy(gpu, output, readback);
                gpu.submit();
                var pixels = readback.read();
                // Every 2x2 footprint is half white and half black, or 188 in sRGB.
                for (int x = 8; x < 24; ++x)
                    assertEquals(188, Byte.toUnsignedInt(pixels.get((16 * 32 + x) * 4)), 3, mode + " SSAA input");
            }
        }
    }

    @Test void drawsProductionFxaaAndReusesFrameResourcesWithoutReadWriteAliasing() {
        try (var gpu = new HeadlessVulkan();
             var source = VulkanImageResource.create(gpu.context, 32, 24, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var output = VulkanImageResource.create(gpu.context, 32, 24, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var pass = new VulkanGraphicsPass(gpu.context, "fxaa", VK_FORMAT_R8G8B8A8_UNORM);
             var frame = new VulkanFrameResources();
             var readback = new VulkanHostBuffer(gpu.context, 32 * 24 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            Map<String, ByteBuffer> uniforms = Map.of("SamplerInfo", floats(32, 24, 32, 24),
                    "FxaaConfig", floats(0.75f, 0.166f, 0.0833f, 0));
            for (int iteration = 0; iteration < 3; iteration++) {
                gpu.begin(); frame.beginAfterFence();
                source.clear(gpu.commands, 0.25f, 0.5f, 0.75f, 1);
                pass.draw(gpu.commands, frame, List.of(output), Map.of("InSampler", new VulkanGraphicsPass.Sample(source, false)), uniforms);
                copy(gpu, output, readback);
                gpu.submit();
                var pixels = readback.read();
                for (int pixel = 0; pixel < 32 * 24; pixel++) {
                    assertEquals(64, Byte.toUnsignedInt(pixels.get()), 1);
                    assertEquals(128, Byte.toUnsignedInt(pixels.get()), 1);
                    assertEquals(191, Byte.toUnsignedInt(pixels.get()), 1);
                    assertEquals(255, Byte.toUnsignedInt(pixels.get()));
                }
            }
            gpu.begin(); frame.beginAfterFence();
            assertThrows(IllegalArgumentException.class, () -> pass.draw(gpu.commands, frame, List.of(source),
                    Map.of("InSampler", new VulkanGraphicsPass.Sample(source, false)), uniforms));
            gpu.submit();
        }
    }

    @Test void nvSharpenMatchesNvidiaSdrReferenceAndPreservesAlpha() {
        // Green channel at 50% from SDK 1.0.3 NVSharpenUpdateConfig, GetDirUSM
        // and GetEdgeMap on the clamped 5x5 neighborhood of each pixel below.
        int[] expected = {
                 33,  70, 100, 144, 230,  25,  57, 104,
                 32,  92, 138, 236,  31, 106, 152, 246,
                 44, 114, 218,  28, 109, 221,  25,  95,
                 57, 136, 247,  94, 158,  27, 116, 233,
                 78, 216,  31, 134,  19, 110, 183,  44,
                 98, 180,  48, 229,  73, 224,  41, 162,
                111, 202, 123,  44, 172,  29, 206,  68,
                135,  28, 154,  45, 236, 114,  23, 144
        };
        var colors = ByteBuffer.allocate(8 * 8 * 4);
        for (int y = 0; y < 8; ++y) for (int x = 0; x < 8; ++x) {
            int v = (37 * x + 13 * y + 9 * x * y) % 170 + 32;
            colors.put((byte) (v - 7)).put((byte) (v + 1)).put((byte) (v + 10)).put((byte) (11 * x + 17 * y));
        }
        int rgba = VK_FORMAT_R8G8B8A8_UNORM;
        try (var gpu = new HeadlessVulkan();
             var source = VulkanImageResource.create(gpu.context, 8, 8, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var output = VulkanImageResource.create(gpu.context, 8, 8, rgba, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var pass = new VulkanGraphicsPass(gpu.context, "nis_sharpen", rgba);
             var frame = new VulkanFrameResources();
             var readback = new VulkanHostBuffer(gpu.context, 8 * 8 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            for (float strength : new float[]{0f, .25f, .5f, 1f}) {
                gpu.begin();
                frame.beginAfterFence();
                if (strength == 0) VulkanImageOps.upload(gpu.context, gpu.commands, frame, source, colors.flip());
                pass.draw(gpu.commands, frame, List.of(output),
                        Map.of("InSampler", new VulkanGraphicsPass.Sample(source, true)),
                        Map.of("SamplerInfo", floats(8, 8, 8, 8),
                                "NisSharpenConfig", floats(strength, RenderTuning.Sharpener.NIS.shaderId(), 0, 0)));
                copy(gpu, output, readback);
                gpu.submit();
                var pixels = readback.read();
                if (strength == 0) assertEquals(colors.rewind(), pixels);
                for (int i = 0; i < expected.length; ++i) {
                    assertEquals(colors.get(4 * i + 3), pixels.get(4 * i + 3));
                    if (strength == .5f) {
                        assertEquals(expected[i] - 8, Byte.toUnsignedInt(pixels.get(4 * i)), 1);
                        assertEquals(expected[i], Byte.toUnsignedInt(pixels.get(4 * i + 1)), 1);
                        assertEquals(Math.min(255, expected[i] + 9), Byte.toUnsignedInt(pixels.get(4 * i + 2)), 1);
                    }
                }
                int green = Byte.toUnsignedInt(pixels.get(4 * (6 * 8 + 6) + 1));
                if (strength == .25f) assertEquals(188, green, 1);
                if (strength == 1f) assertEquals(253, green, 1);
            }
        }
    }

    @Test void writesBothMrtOutputsWithAnExplicitRenderArea() {
        var shader = VulkanShaderCompiler.compile("mrt-test", """
                #version 450
                layout(location=0) out vec4 first;
                layout(location=1) out vec4 second;
                void main() { first=vec4(1,0,0,1); second=vec4(0,1,0,1); }
                """, Shaderc.shaderc_fragment_shader);
        try (var gpu = new HeadlessVulkan();
             var first = VulkanImageResource.create(gpu.context, 8, 8, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var second = VulkanImageResource.create(gpu.context, 8, 8, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var pass = new VulkanGraphicsPass(gpu.context, shader, VK_FORMAT_R8G8B8A8_UNORM, VK_FORMAT_R8G8B8A8_UNORM);
             var frame = new VulkanFrameResources();
             var readback = new VulkanHostBuffer(gpu.context, 8 * 8 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            gpu.begin(); frame.beginAfterFence();
            pass.draw(gpu.commands, frame, List.of(first, second), Map.of(), Map.of());
            copy(gpu, second, readback); gpu.submit();
            var pixels = readback.read();
            for (int pixel = 0; pixel < 64; pixel++) {
                assertEquals(0, pixels.get()); assertEquals(255, Byte.toUnsignedInt(pixels.get()));
                assertEquals(0, pixels.get()); assertEquals(255, Byte.toUnsignedInt(pixels.get()));
            }
        }
    }

    @Test void normalizesForwardDepthIntoARealReverseDepthAttachment() {
        try (var gpu = new HeadlessVulkan();
             var input = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_R32_SFLOAT, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var depth = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var pass = VulkanGraphicsPass.depth(gpu.context, "vulkanmod_reverse_depth", VK_FORMAT_D32_SFLOAT);
             var frame = new VulkanFrameResources();
             var readback = new VulkanHostBuffer(gpu.context, 16 * 16 * 4, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            gpu.begin(); frame.beginAfterFence();
            input.clear(gpu.commands, 0.25f, 0, 0, 1);
            pass.draw(gpu.commands, frame, List.of(depth), Map.of("InputSampler", new VulkanGraphicsPass.Sample(input, false)),
                    Map.of("DepthNormalization", floats(1, 0, 0, 0)));
            copy(gpu, depth, readback); gpu.submit();
            var data = readback.read();
            for (int pixel = 0; pixel < 256; pixel++) assertEquals(0.75f, data.getFloat(), 0.000001f);
        }
    }

    @ParameterizedTest
    @CsvSource({"false, 0.25", "true, 0.25", "true, 0"})
    void overlaysObjectVelocityOnlyAtMatchingDepthAndPreservesCameraFlowElsewhere(boolean sgsr, float shift) {
        try (var gpu = new HeadlessVulkan();
             var depth = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var motion = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_R32G32B32A32_SFLOAT, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var pass = VulkanGraphicsPass.motion(gpu.context, motion.format, sgsr);
             var frame = new VulkanFrameResources();
             var readback = new VulkanHostBuffer(gpu.context, 16 * 16 * 16, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            var vertices = ByteBuffer.allocate(72).order(ByteOrder.nativeOrder());
            for (var position : new float[][]{{-.75f, -.75f}, {.75f, -.75f}, {0, .75f}})
                vertices.putFloat(position[0]).putFloat(position[1]).putFloat(.5f)
                        .putFloat(position[0] + shift).putFloat(position[1]).putFloat(.5f);
            vertices.flip();
            var config = ByteBuffer.allocate(160).order(ByteOrder.nativeOrder());
            for (int matrix = 0; matrix < 2; matrix++) for (float value : new org.joml.Matrix4f().get(new float[16])) config.putFloat(value);
            config.putFloat(0).putFloat(0).putFloat(16).putFloat(16);
            config.putFloat(0).putFloat(0).putFloat(0).putFloat(0).flip();
            for (float sceneDepth : new float[]{.5f, .25f}) {
                gpu.begin(); frame.beginAfterFence();
                depth.clearDepth(gpu.commands, sceneDepth);
                motion.clear(gpu.commands, .125f, .25f, 0, 1);
                pass.draw(gpu.commands, frame, List.of(motion),
                        Map.of("SceneDepthSampler", new VulkanGraphicsPass.Sample(depth, false)),
                        Map.of("EntityMotionConfig", config), vertices);
                copy(gpu, motion, readback); gpu.submit();
                var pixels = readback.read();
                int center = (8 * 16 + 8) * 16;
                assertEquals(sceneDepth == .5f ? (sgsr ? -shift : 2f) : .125f, pixels.getFloat(center), .00001f);
                if (sgsr) {
                    assertEquals(sceneDepth == .5f ? 1f : 0f, pixels.getFloat(center + 8));
                    assertEquals(0f, pixels.getFloat(8), "Untouched pixels need invalid motion");
                }
                assertEquals(sceneDepth == .5f ? 0f : .25f, pixels.getFloat(center + 4), .00001f);
                assertEquals(.125f, pixels.getFloat(0), .00001f);
                assertEquals(.25f, pixels.getFloat(4), .00001f);
            }
        }
    }

    private static void copy(HeadlessVulkan gpu, VulkanImageResource image, VulkanHostBuffer buffer) {
        image.transition(gpu.commands, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var copy = VkBufferImageCopy.calloc(1, stack).bufferOffset(0).bufferRowLength(0).bufferImageHeight(0);
            copy.imageSubresource().aspectMask((image.aspect & VK_IMAGE_ASPECT_DEPTH_BIT) != 0 ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT)
                    .mipLevel(0).baseArrayLayer(0).layerCount(1);
            copy.imageOffset().set(0, 0, 0); copy.imageExtent().set(image.width, image.height, 1);
            vkCmdCopyImageToBuffer(gpu.commands, image.image, image.layout(), buffer.buffer, copy);
            buffer.prepareHostRead(gpu.commands);
        }
    }

    @ParameterizedTest
    @CsvSource({"false, 0.25", "true, 0.25", "true, 0"})
    void particleVelocityRespectsAlphaOpaqueOcclusionAndNearestParticleDepth(boolean sgsr, float shift) {
        try (var gpu = new HeadlessVulkan();
             var opaque = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var nearest = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var atlas = VulkanImageResource.create(gpu.context, 1, 1, VK_FORMAT_R8G8B8A8_UNORM, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var motion = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_R32G32B32A32_SFLOAT, VK_IMAGE_ASPECT_COLOR_BIT, 1);
             var pass = VulkanGraphicsPass.particles(gpu.context, motion.format, sgsr);
             var frame = new VulkanFrameResources();
             var readback = new VulkanHostBuffer(gpu.context, 16 * 16 * 16, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            var vertices = ByteBuffer.allocate(240).order(ByteOrder.nativeOrder());
            for (float depth : new float[]{.8f, .6f})
                for (var position : new float[][]{{-.75f, -.75f}, {.75f, -.75f}, {0, .75f}})
                    vertices.putFloat(position[0]).putFloat(position[1]).putFloat(depth)
                            .putFloat(position[0] + (depth == .8f ? shift : .5f)).putFloat(position[1]).putFloat(depth)
                            .putFloat(.5f).putFloat(.5f).putFloat(1).putFloat(.5f);
            vertices.flip();
            var config = ByteBuffer.allocate(160).order(ByteOrder.nativeOrder());
            for (int matrix = 0; matrix < 2; matrix++) for (float value : new org.joml.Matrix4f().get(new float[16])) config.putFloat(value);
            config.putFloat(0).putFloat(0).putFloat(16).putFloat(16);
            config.putFloat(0).putFloat(0).putFloat(0).putFloat(0).flip();
            for (var scenario : new float[][]{{1, .5f, 2}, {0, .5f, .125f}, {1, .9f, .125f}}) {
                gpu.begin(); frame.beginAfterFence();
                atlas.clear(gpu.commands, 1, 1, 1, scenario[0]);
                opaque.clearDepth(gpu.commands, scenario[1]); nearest.clearDepth(gpu.commands, 0);
                motion.clear(gpu.commands, .125f, .25f, 0, 1);
                pass.draw(gpu.commands, frame, List.of(motion, nearest), Map.of(
                                "SceneDepthSampler", new VulkanGraphicsPass.Sample(opaque, false),
                                "ParticleAtlas", new VulkanGraphicsPass.Sample(atlas, false)),
                        Map.of("ParticleMotionConfig", config), vertices);
                copy(gpu, motion, readback); gpu.submit();
                var pixels = readback.read();
                int center = (8 * 16 + 8) * 16;
                boolean visible = scenario[2] == 2f;
                assertEquals(sgsr && visible ? -shift : scenario[2], pixels.getFloat(center), .00001f);
                if (sgsr) {
                    assertEquals(visible ? 1f : 0f, pixels.getFloat(center + 8));
                    assertEquals(0f, pixels.getFloat(8), "Untouched pixels need invalid motion");
                }
                assertEquals(.125f, pixels.getFloat(0), .00001f);
                assertEquals(.25f, pixels.getFloat(4), .00001f);
            }
        }
    }

    private static ByteBuffer floats(float... values) {
        var bytes = ByteBuffer.allocate(values.length * 4).order(ByteOrder.nativeOrder());
        for (float value : values) bytes.putFloat(value);
        return bytes.flip();
    }
}
