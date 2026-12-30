package org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr;

import org.betterLostItems.salts_anti_aliasing.client.config.FsrQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanNativeDeviceInfo;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.DlssVulkanDeviceInfo;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.LinuxNgxTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;

import java.nio.file.Path;
import java.util.ArrayDeque;

import static org.junit.jupiter.api.Assertions.*;
import static org.lwjgl.system.MemoryUtil.memByteBuffer;
import static org.lwjgl.vulkan.VK10.*;
import static org.lwjgl.vulkan.VK12.VK_API_VERSION_1_2;

/** Runs the packaged JNI and FidelityFX implementations on a real Vulkan device, including Mesa. */
@EnabledIfEnvironmentVariable(named = "SALTS_FSR_TEST_VULKAN", matches = "true")
final class FsrVulkanTest {
    private final ArrayDeque<Runnable> cleanup = new ArrayDeque<>();
    private final FsrNativeBridge fsr = new FsrNativeBridge();
    private VkDevice device;
    private VkPhysicalDevice physical;
    private VkQueue queue;
    private VkCommandBuffer cmd;
    private VulkanNativeDeviceInfo info;

    @Test void bothProvidersRenderAndSurviveResizeModeSwitchAndRestart() throws Exception {
        var host = FsrBundledNativeResolver.host().orElseThrow();
        var config = new FsrNativeConfiguration(resource(host, host.bridge()), resource(host, host.runtime()), "");
        try (var stack = MemoryStack.stackPush()) {
            createDevice(stack);
            if (System.getenv("SALTS_TEST_NGX_BRIDGE") != null)
                LinuxNgxTest.checkNonNvidiaDevice(new DlssVulkanDeviceInfo(info.instance(), info.physicalDevice(),
                        info.device(), info.graphicsQueue(), info.graphicsQueueFamily()));
            for (int version : new int[]{2, 3, 2}) {
                assertEquals(FsrRuntimeStatus.UPSCALING_READY, fsr.configure(config, info));
                assertFalse(fsr.isFrameGenerationSwapchainActive());
                for (var preset : FsrQualityPreset.values()) {
                    var sizing = fsr.queryOptimalSettings(preset, 1920, 1080);
                    assertEquals(1920 * preset.scaleFactor(), sizing.renderWidth(), 1);
                    assertEquals(1080 * preset.scaleFactor(), sizing.renderHeight(), 1);
                }
                render(version, 96, 144);
                render(version, 128, 256);
                if (version == 3) {
                    fsr.releaseRenderResources();
                    fsr.shutdown();
                    fsr.shutdown();
                }
            }
        } finally {
            fsr.shutdown();
            while (!cleanup.isEmpty()) cleanup.pop().run();
        }
    }

    private String resource(FsrBundledNativeResolver.Platform platform, String file) throws Exception {
        return Path.of(getClass().getResource("/" + platform.root() + file).toURI()).toRealPath().toString();
    }

    private void createDevice(MemoryStack s) {
        var out = s.mallocPointer(1);
        var app = VkApplicationInfo.calloc(s).sType$Default().apiVersion(VK_API_VERSION_1_2);
        var create = VkInstanceCreateInfo.calloc(s).sType$Default().pApplicationInfo(app)
                .ppEnabledExtensionNames(s.pointers(s.UTF8(EXTDebugUtils.VK_EXT_DEBUG_UTILS_EXTENSION_NAME)));
        check(vkCreateInstance(create, null, out));
        var instance = new VkInstance(out.get(0), create);
        cleanup.push(() -> vkDestroyInstance(instance, null));
        var count = s.mallocInt(1);
        check(vkEnumeratePhysicalDevices(instance, count, null));
        assertTrue(count.get(0) > 0);
        var devices = s.mallocPointer(count.get(0));
        check(vkEnumeratePhysicalDevices(instance, count, devices));
        physical = new VkPhysicalDevice(devices.get(0), instance);
        vkGetPhysicalDeviceQueueFamilyProperties(physical, count, null);
        var families = VkQueueFamilyProperties.calloc(count.get(0), s);
        vkGetPhysicalDeviceQueueFamilyProperties(physical, count, families);
        int family = 0;
        int required = VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT;
        while (family < families.capacity() && (families.get(family).queueFlags() & required) != required) ++family;
        assertTrue(family < families.capacity());
        var queues = VkDeviceQueueCreateInfo.calloc(1, s).sType$Default().queueFamilyIndex(family).pQueuePriorities(s.floats(1));
        var vk12 = VkPhysicalDeviceVulkan12Features.calloc(s).sType$Default();
        var features = VkPhysicalDeviceFeatures2.calloc(s).sType$Default().pNext(vk12);
        VK11.vkGetPhysicalDeviceFeatures2(physical, features);
        var deviceInfo = VkDeviceCreateInfo.calloc(s).sType$Default().pQueueCreateInfos(queues)
                .pEnabledFeatures(VkPhysicalDeviceFeatures.calloc(s)
                        .shaderInt16(features.features().shaderInt16())
                        .shaderStorageImageWriteWithoutFormat(features.features().shaderStorageImageWriteWithoutFormat())
                        .shaderStorageImageExtendedFormats(features.features().shaderStorageImageExtendedFormats()))
                .pNext(VkPhysicalDeviceVulkan12Features.calloc(s).sType$Default().shaderFloat16(vk12.shaderFloat16()));
        check(vkCreateDevice(physical, deviceInfo, null, out));
        device = new VkDevice(out.get(0), physical, deviceInfo);
        cleanup.push(() -> vkDestroyDevice(device, null));
        vkGetDeviceQueue(device, family, 0, out);
        queue = new VkQueue(out.get(0), device);
        info = new VulkanNativeDeviceInfo(instance.address(), physical.address(), device.address(), queue.address(),
                family, 0, -1, 0, -1, 0, -1);
        var handle = s.mallocLong(1);
        check(vkCreateCommandPool(device, VkCommandPoolCreateInfo.calloc(s).sType$Default()
                .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT).queueFamilyIndex(family), null, handle));
        long pool = handle.get(0);
        cleanup.push(() -> vkDestroyCommandPool(device, pool, null));
        check(vkAllocateCommandBuffers(device, VkCommandBufferAllocateInfo.calloc(s).sType$Default()
                .commandPool(pool).commandBufferCount(1).level(VK_COMMAND_BUFFER_LEVEL_PRIMARY), out));
        cmd = new VkCommandBuffer(out.get(0), device);
    }

    private long allocate(MemoryStack s, VkMemoryRequirements requirements, int flags) {
        var props = VkPhysicalDeviceMemoryProperties.calloc(s);
        vkGetPhysicalDeviceMemoryProperties(physical, props);
        for (int i = 0; i < props.memoryTypeCount(); i++) {
            if ((requirements.memoryTypeBits() & (1 << i)) == 0 ||
                    (props.memoryTypes(i).propertyFlags() & flags) != flags) continue;
            var handle = s.mallocLong(1);
            check(vkAllocateMemory(device, VkMemoryAllocateInfo.calloc(s).sType$Default()
                    .allocationSize(requirements.size()).memoryTypeIndex(i), null, handle));
            long memory = handle.get(0);
            cleanup.push(() -> vkFreeMemory(device, memory, null));
            return memory;
        }
        throw new AssertionError("No compatible Vulkan heap");
    }

    private void transition(MemoryStack s, long image, int aspect, int before, int after) {
        var barrier = VkImageMemoryBarrier.calloc(1, s).sType$Default().image(image)
                .srcQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED).dstQueueFamilyIndex(VK_QUEUE_FAMILY_IGNORED)
                .oldLayout(before).newLayout(after)
                .srcAccessMask(before == VK_IMAGE_LAYOUT_UNDEFINED ? 0 : VK_ACCESS_MEMORY_WRITE_BIT)
                .dstAccessMask(VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT);
        barrier.subresourceRange().set(aspect, 0, 1, 0, 1);
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT, 0,
                null, null, barrier);
    }

    private long image(MemoryStack s, int side, int format, boolean output, float r, float g, float b) {
        var create = VkImageCreateInfo.calloc(s).sType$Default().imageType(VK_IMAGE_TYPE_2D).format(format)
                .mipLevels(1).arrayLayers(1).samples(VK_SAMPLE_COUNT_1_BIT)
                .usage(VK_IMAGE_USAGE_SAMPLED_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT |
                        (output ? VK_IMAGE_USAGE_STORAGE_BIT | VK_IMAGE_USAGE_TRANSFER_SRC_BIT : 0));
        create.extent().set(side, side, 1);
        var handle = s.mallocLong(1);
        check(vkCreateImage(device, create, null, handle));
        long image = handle.get(0);
        var req = VkMemoryRequirements.calloc(s);
        vkGetImageMemoryRequirements(device, image, req);
        long memory = allocate(s, req, 0);
        cleanup.push(() -> vkDestroyImage(device, image, null));
        check(vkBindImageMemory(device, image, memory, 0));
        boolean depth = format == VK_FORMAT_D32_SFLOAT;
        int aspect = depth ? VK_IMAGE_ASPECT_DEPTH_BIT : VK_IMAGE_ASPECT_COLOR_BIT;
        transition(s, image, aspect, VK_IMAGE_LAYOUT_UNDEFINED, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL);
        var range = VkImageSubresourceRange.calloc(1, s).aspectMask(aspect).levelCount(1).layerCount(1);
        if (depth) {
            vkCmdClearDepthStencilImage(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearDepthStencilValue.calloc(s).depth(r), range);
        } else {
            vkCmdClearColorImage(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                    VkClearColorValue.calloc(s).float32(s.floats(r, g, b, 1)), range);
        }
        transition(s, image, aspect, VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL,
                output ? VK_IMAGE_LAYOUT_GENERAL : VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL);
        return image;
    }

    private void render(int version, int width, int target) {
        try (var s = MemoryStack.stackPush()) {
            check(vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(s).sType$Default()));
            long color = image(s, width, VK_FORMAT_R16G16B16A16_SFLOAT, false, .25f, .5f, .75f);
            long depth = image(s, width, VK_FORMAT_D32_SFLOAT, false, .5f, 0, 0);
            long motion = image(s, width, VK_FORMAT_R16G16_SFLOAT, false, 0, 0, 0);
            long output = image(s, target, VK_FORMAT_R16G16B16A16_SFLOAT, true, 0, 0, 0);
            for (int frame = 0; frame < 2; ++frame) {
                if (frame != 0) check(vkBeginCommandBuffer(cmd, VkCommandBufferBeginInfo.calloc(s).sType$Default()));
                var params = new FsrEvaluateParameters(cmd.address(), version, false, color, 0, output, 0,
                        depth, 0, motion, 0, 0, 0, 0, 0, 0, 0, 0, 0, width, width, target, target,
                        frame * .25f, -.125f, frame == 0, frame, width, width, .2f, 16, .05f, 512, 1, 1,
                        0, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0, -1);
                assertEquals(0, fsr.evaluate(params), "FSR " + version + " dispatch");
                if (frame == 1) readback(s, output, target, version);
                else submit(s);
            }
        }
    }

    private void submit(MemoryStack s) {
        check(vkEndCommandBuffer(cmd));
        check(vkQueueSubmit(queue, VkSubmitInfo.calloc(s).sType$Default()
                .pCommandBuffers(s.pointers(cmd.address())), VK_NULL_HANDLE));
        check(vkQueueWaitIdle(queue));
    }

    private void readback(MemoryStack s, long image, int side, int version) {
        var handle = s.mallocLong(1);
        check(vkCreateBuffer(device, VkBufferCreateInfo.calloc(s).sType$Default().size(8)
                .usage(VK_BUFFER_USAGE_TRANSFER_DST_BIT), null, handle));
        long buffer = handle.get(0);
        var req = VkMemoryRequirements.calloc(s);
        vkGetBufferMemoryRequirements(device, buffer, req);
        long memory = allocate(s, req, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
        cleanup.push(() -> vkDestroyBuffer(device, buffer, null));
        check(vkBindBufferMemory(device, buffer, memory, 0));
        transition(s, image, VK_IMAGE_ASPECT_COLOR_BIT, VK_IMAGE_LAYOUT_GENERAL, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL);
        var copy = VkBufferImageCopy.calloc(1, s);
        copy.imageSubresource().set(VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1);
        copy.imageOffset().set(side / 2, side / 2, 0);
        copy.imageExtent().set(1, 1, 1);
        vkCmdCopyImageToBuffer(cmd, image, VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL, buffer, copy);
        submit(s);
        var out = s.mallocPointer(1);
        check(vkMapMemory(device, memory, 0, 8, 0, out));
        try {
            var pixels = memByteBuffer(out.get(0), 8);
            for (int channel = 0; channel < 3; ++channel)
                assertEquals((channel + 1) * .25f, Float.float16ToFloat(pixels.getShort(2 * channel)), .035f,
                        "FSR " + version + " channel " + channel);
        } finally {
            vkUnmapMemory(device, memory);
        }
    }

    private static void check(int result) { assertEquals(VK_SUCCESS, result, "Vulkan result"); }
}
