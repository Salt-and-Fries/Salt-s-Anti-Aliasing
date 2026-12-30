package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.betterLostItems.salts_anti_aliasing.client.render.common.EdgeUniforms;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.VkBufferImageCopy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.vulkan.VK10.*;

@EnabledIfSystemProperty(named = "salts.gpuValidation", matches = "true")
class ReconstructionGpuTest {
    static final int RGBA = VK_FORMAT_R8G8B8A8_UNORM;
    static final int HALF = VK_FORMAT_R16G16B16A16_SFLOAT;

    @Test void compareHighWaterUploadPaths() {
        // The padded uniform writer is also the original vertex writer. Use the same mapped
        // allocation and the same driver flush on both paths. Timing isn't a correctness gate.
        int capacity = 64 * 1024 * 1024;
        try (var gpu = new HeadlessVulkan();
             var buffer = new VulkanHostBuffer(gpu.context, capacity, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT)) {
            var quad = bytes(144);
            buffer.write(quad);
            for (int i = 0; i < 2000; ++i) buffer.writeVertices(quad);
            long[] padded = new long[11], prefix = new long[11];
            for (int i = 0; i < padded.length; ++i) {
                long start = System.nanoTime();
                buffer.write(quad);
                padded[i] = System.nanoTime() - start;
                start = System.nanoTime();
                for (int j = 0; j < 1000; j++) buffer.writeVertices(quad);
                prefix[i] = (System.nanoTime() - start) / 1000;
            }
            java.util.Arrays.sort(padded);
            java.util.Arrays.sort(prefix);
            assertEquals(144, buffer.writeVertices(quad));
            System.out.println("SALTS_UPLOAD_NS padded=" + java.util.Arrays.toString(padded)
                    + " prefix=" + java.util.Arrays.toString(prefix));
        }
    }

    private static ByteBuffer bytes(int n) { return ByteBuffer.allocate(n).order(ByteOrder.nativeOrder()); }
    private static VulkanImageResource color(HeadlessVulkan gpu, int n, int format) {
        return VulkanImageResource.create(gpu.context, n, n, format, VK_IMAGE_ASPECT_COLOR_BIT, 1);
    }

    @Test void edgeResponseSeparatesColorAndDepthDiscontinuitiesFromFlatFields() {
        try (var gpu = new HeadlessVulkan();
             var source = color(gpu, 16, RGBA);
             var depth = VulkanImageResource.create(gpu.context, 16, 16, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var out = color(gpu, 16, RGBA);
             var pass = new VulkanGraphicsPass(gpu.context, "edge_debug", RGBA);
             var frame = new VulkanFrameResources();
             var read = new VulkanHostBuffer(gpu.context, 1024, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            for (int kind = 0; kind < 3; kind++) {
                var colors = bytes(1024);
                var depths = bytes(1024);
                for (int i = 0; i < 256; i++) {
                    colors.putInt(kind == 1 && i % 16 >= 8 ? -1 : 0);
                    depths.putFloat(kind == 2 && i % 16 >= 8 ? .9f : .1f);
                }
                gpu.begin();
                frame.beginAfterFence();
                VulkanImageOps.upload(gpu.context, gpu.commands, frame, source, colors.flip());
                VulkanImageOps.upload(gpu.context, gpu.commands, frame, depth, depths.flip());
                pass.draw(gpu.commands, frame, List.of(out), Map.of(
                        "InSampler", new VulkanGraphicsPass.Sample(source, true),
                        "DepthSampler", new VulkanGraphicsPass.Sample(depth, false)), Map.of(
                        "SamplerInfo", bytes(16).putFloat(16).putFloat(16).putFloat(16).putFloat(16).flip(),
                        "FxaaConfig", EdgeUniforms.write(bytes(32), .5f, .125f, .03f).flip()));
                copy(gpu, out, read);
                gpu.submit();
                var pixels = read.read();
                assertEquals(0, pixels.get((8 * 16 + 2) * 4));
                assertEquals(kind == 0 ? 0 : 255, Byte.toUnsignedInt(pixels.get((8 * 16 + 7) * 4)));
            }
        }
    }

    private static ByteBuffer params(float jitterX, float jitterY) {
        var data = bytes(192);
        for (float v : new Matrix4f().get(new float[16])) data.putFloat(v);
        data.putFloat(8).putFloat(8).putFloat(16).putFloat(16);
        data.putFloat(.125f).putFloat(.125f).putFloat(.0625f).putFloat(.0625f);
        data.putFloat(jitterX).putFloat(jitterY).putFloat(2).putFloat(20);
        data.putFloat(1).putFloat(0).putFloat(1).putInt(0);
        for (float v : new Matrix4f().get(new float[16])) data.putFloat(v);
        return data.flip();
    }

    private static float halton(int index, int base) {
        float result = 0, weight = 1;
        while (index > 0) {
            weight /= base;
            result += (index % base) * weight;
            index /= base;
        }
        return result;
    }

    @Test void resetRejectsPoisonedHistoryAcrossThirtyTwoHaltonPhases() {
        try (var gpu = new HeadlessVulkan();
             var source = color(gpu, 8, RGBA);
             var history = color(gpu, 16, HALF);
             var motion = color(gpu, 8, HALF);
             var out = color(gpu, 16, RGBA);
             var pass = new VulkanGraphicsPass(gpu.context, "sgsr2_upscale", RGBA);
             var frame = new VulkanFrameResources();
             var read = new VulkanHostBuffer(gpu.context, 1024, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            var inputs = Map.of("InputColor", new VulkanGraphicsPass.Sample(source, true),
                    "PrevOutput", new VulkanGraphicsPass.Sample(history, true),
                    "MotionDepthClipAlphaBuffer", new VulkanGraphicsPass.Sample(motion, false));
            for (int phase = 1; phase <= 32; phase++) {
                byte[] first = new byte[1024];
                for (int old = 0; old < 2; old++) {
                    gpu.begin();
                    frame.beginAfterFence();
                    var pixels = bytes(256);
                    for (int i = 0; i < 64; i++) pixels.putInt(((i + i / 8) & 1) == 0 ? 0xff303030 : 0xffd0d0d0);
                    VulkanImageOps.upload(gpu.context, gpu.commands, frame, source, pixels.flip());
                    history.clear(gpu.commands, old, old, old, 1);
                    motion.clear(gpu.commands, phase % 2 == 0 ? 2 : 0, 0, 0, 0);
                    pass.draw(gpu.commands, frame, List.of(out), inputs,
                            Map.of("Params", params(halton(phase, 2) - .5f, .5f - halton(phase, 3))));
                    copy(gpu, out, read);
                    gpu.submit();
                    var result = read.read();
                    if (old == 0) result.get(first);
                    else {
                        byte[] second = new byte[1024];
                        result.get(second);
                        assertArrayEquals(first, second, "history leaked on phase " + phase);
                        for (int i = 0; i < 256; i++) {
                            assertTrue(Byte.toUnsignedInt(first[i * 4]) >= 26 && Byte.toUnsignedInt(first[i * 4]) <= 230);
                            assertEquals(255, Byte.toUnsignedInt(first[i * 4 + 3]));
                        }
                    }
                }
            }
        }
    }

    @Test void skyIgnoresTranslationOnlyWhenTheEntireCenteredNeighborhoodIsClear() {
        try (var gpu = new HeadlessVulkan();
             var depth = VulkanImageResource.create(gpu.context, 8, 8, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var motion = color(gpu, 8, HALF);
             var out = color(gpu, 8, VK_FORMAT_R32G32B32A32_SFLOAT);
             var pass = new VulkanGraphicsPass(gpu.context, "sgsr2_convert", out.format);
             var frame = new VulkanFrameResources();
             var read = new VulkanHostBuffer(gpu.context, 1024, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            var block = params(0, 0);
            block.putFloat(12 * 4, .25f);
            for (int dy = -2; dy <= 2; dy++) for (int dx = -2; dx <= 2; dx++) {
                var depths = bytes(8 * 8 * 4);
                depths.putFloat(((3 + dy) * 8 + 3 + dx) * 4, .9f);
                gpu.begin();
                frame.beginAfterFence();
                VulkanImageOps.upload(gpu.context, gpu.commands, frame, depth, depths);
                motion.clear(gpu.commands, 0, 0, 0, 0);
                pass.draw(gpu.commands, frame, List.of(out), Map.of(
                        "InputDepth", new VulkanGraphicsPass.Sample(depth, false),
                        "InputVelocity", new VulkanGraphicsPass.Sample(motion, false)), Map.of("Params", block));
                copy(gpu, out, read);
                gpu.submit();
                float expected = Math.abs(dx) <= 1 && Math.abs(dy) <= 1 ? -.25f : 0;
                assertEquals(expected, read.read().getFloat((3 * 8 + 3) * 16), .001f, dx + "," + dy);
            }
        }
    }

    @Test void signedHalfMotionPreservesQuarterPixelsAndValidZero() {
        try (var gpu = new HeadlessVulkan();
             var depth = VulkanImageResource.create(gpu.context, 8, 8, VK_FORMAT_D32_SFLOAT, VK_IMAGE_ASPECT_DEPTH_BIT, 1);
             var motion = color(gpu, 8, HALF);
             var out = color(gpu, 8, VK_FORMAT_R32G32B32A32_SFLOAT);
             var pass = new VulkanGraphicsPass(gpu.context, "sgsr2_convert", out.format);
             var frame = new VulkanFrameResources();
             var read = new VulkanHostBuffer(gpu.context, 1024, VK_BUFFER_USAGE_TRANSFER_DST_BIT)) {
            for (int width : new int[]{1920,3840}) for (float shift : new float[]{-4,-1,-.25f,0,.25f,1,4}) {
                gpu.begin();
                frame.beginAfterFence();
                depth.clearDepth(gpu.commands, 0);
                motion.clear(gpu.commands, 2 * shift / width, -2 * shift / width, 1, 1);
                var block = params(0, 0);
                block.putFloat(128 + 12 * 4, .4f);
                pass.draw(gpu.commands, frame, List.of(out), Map.of(
                        "InputDepth", new VulkanGraphicsPass.Sample(depth, false),
                        "InputVelocity", new VulkanGraphicsPass.Sample(motion, false)), Map.of("Params", block));
                copy(gpu, out, read);
                gpu.submit();
                var result = read.read();
                assertEquals(shift, result.getFloat(0) * width / 2, .005f);
                assertEquals(-shift, result.getFloat(4) * width / 2, .005f);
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

}
