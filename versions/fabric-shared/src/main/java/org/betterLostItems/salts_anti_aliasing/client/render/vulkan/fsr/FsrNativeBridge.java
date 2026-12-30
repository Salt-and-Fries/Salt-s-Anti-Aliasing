package org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr;

import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.FsrQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanNativeDeviceInfo;
import org.lwjgl.vulkan.VkAllocationCallbacks;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPresentInfoKHR;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkSwapchainCreateInfoKHR;

import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Objects;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

import static org.lwjgl.system.MemoryUtil.memAddress;
import static org.lwjgl.system.MemoryUtil.memAddressSafe;

/**
 * Thin Java owner for the optional native AMD FSR bridge.
 */
final class FsrNativeBridge {
    static final int SWAPCHAIN_UNHANDLED = Integer.MIN_VALUE;

    private boolean bridgeLoaded;
    private boolean initialized;
    private boolean abiAccepted;
    private long presentationDepth;
    private long presentationMotion;
    private String lastBridgePath = "";
    private VulkanNativeDeviceInfo initializedDeviceInfo;
    private FsrNativeConfiguration initializedConfiguration;
    private boolean surfaceReconfigurationRequested;
    private FsrQualityPreset optimalSettingsPreset;
    private FsrOptimalSettings optimalSettings;

    FsrRuntimeStatus configure(FsrNativeConfiguration configuration, VulkanNativeDeviceInfo deviceInfo) {
        FsrRuntimeStatus validationStatus = configuration.validate();
        if (!validationStatus.upscalingReady()) {
            return validationStatus;
        }

        boolean requiresReinitialization = initialized
                && (!Objects.equals(deviceInfo, initializedDeviceInfo)
                || !configuration.equals(initializedConfiguration));
        if (requiresReinitialization) {
            if (isFrameGenerationSwapchainOwnedNative()) {
                // VulkanGpuSurface still stores the proxy handle. Keep the old native device
                // routing alive until that surface has destroyed the proxy through FidelityFX.
                disableFrameGenerationNative();
                surfaceReconfigurationRequested = true;
                MetricsDiagnostics.info(
                        "fsr.native",
                        "reinitialization_deferred_for_owned_swapchain",
                        "previousConfiguration", initializedConfiguration,
                        "newConfiguration", configuration,
                        "previousDevice", initializedDeviceInfo,
                        "newDevice", deviceInfo
                );
                return initializedStatus();
            }
        }

        if (deviceInfo == null || !deviceInfo.complete()) {
            return FsrRuntimeStatus.VULKAN_DEVICE_MISSING;
        }

        if (requiresReinitialization) {
            MetricsDiagnostics.info(
                    "fsr.native",
                    "reinitializing",
                    "previousConfiguration", initializedConfiguration,
                    "newConfiguration", configuration,
                    "previousDevice", initializedDeviceInfo,
                    "newDevice", deviceInfo
            );
            shutdownNative();
            optimalSettings = null;
            initialized = false;
            initializedDeviceInfo = null;
            initializedConfiguration = null;
        }

        if (!initialized) {
            final Path runtime;
            try {
                FsrBundledNativeResolver.verifyBeforeLoad(configuration);
                String bridgePath = Path.of(configuration.bridgePath()).toRealPath().toString();
                runtime = resolveRuntime(Path.of(configuration.runtimePath()));
                if (bridgeLoaded && !bridgePath.equals(lastBridgePath)) return FsrRuntimeStatus.RESTART_REQUIRED;
                if (!loadBridge(bridgePath)) return FsrRuntimeStatus.BRIDGE_LOAD_FAILED;
            } catch (IOException | RuntimeException failure) {
                SaltsAntiAliasing.LOGGER.warn("Cannot resolve the configured FSR installation", failure);
                return FsrRuntimeStatus.BRIDGE_LOAD_FAILED;
            }
            int result = initializeNative(
                    runtime.toString(),
                    deviceInfo.instance(),
                    deviceInfo.physicalDevice(),
                    deviceInfo.device(),
                    deviceInfo.graphicsQueue(),
                    deviceInfo.graphicsQueueFamily(),
                    deviceInfo.frameGenerationAsyncComputeQueue(),
                    deviceInfo.frameGenerationAsyncComputeQueueFamily(),
                    deviceInfo.frameGenerationPresentQueue(),
                    deviceInfo.frameGenerationPresentQueueFamily(),
                    deviceInfo.frameGenerationImageAcquireQueue(),
                    deviceInfo.frameGenerationImageAcquireQueueFamily()
            );
            recordLoad(configuration.logPath(), runtime, result);
            if (result != 0) {
                SaltsAntiAliasing.LOGGER.warn("AMD FSR native initialization failed with result {}", result);
                MetricsDiagnostics.warn(
                        "fsr.native",
                        "initialization_failed",
                        "result", result,
                        "configuration", configuration,
                        "deviceInfo", deviceInfo
                );
                return FsrRuntimeStatus.INITIALIZATION_FAILED;
            }
            initialized = true;
            initializedDeviceInfo = deviceInfo;
            initializedConfiguration = configuration;
            MetricsDiagnostics.info(
                    "fsr.native",
                    "initialized",
                    "configuration", configuration,
                    "deviceInfo", deviceInfo
            );
        }

        return initializedStatus();
    }

    boolean isFrameGenerationSwapchainActive() {
        return initialized && isFrameGenerationSwapchainActiveNative();
    }

    boolean isFrameGenerationSwapchainOwned() {
        return initialized && isFrameGenerationSwapchainOwnedNative();
    }

    void discardPreparedFrame() {
        presentationDepth = presentationMotion = 0;
        if (initialized) discardPreparedFrameNative();
    }
    private static native void discardPreparedFrameNative();

    void waitForPresents() {
        if (initialized) waitForPresentsNative();
    }
    private static native void waitForPresentsNative();

    void disableFrameGeneration() {
        if (initialized) {
            disableFrameGenerationNative();
        }
    }

    void setPresentationInputs(long depth, long motion) {
        presentationDepth = depth;
        presentationMotion = motion;
    }

    void flushDiagnosticCapture() {
        if (initialized) flushDiagnosticCaptureNative();
    }

    boolean readPresentStatistics(long[] destination) {
        return initialized && readPresentStatisticsNative(destination);
    }

    boolean consumeSurfaceReconfigurationRequested() {
        boolean requested = surfaceReconfigurationRequested;
        surfaceReconfigurationRequested = false;
        return requested;
    }

    FsrOptimalSettings queryOptimalSettings(FsrQualityPreset preset, int outputWidth, int outputHeight) {
        if (!initialized || outputWidth <= 0 || outputHeight <= 0) {
            return FsrOptimalSettings.fallback(preset, outputWidth, outputHeight);
        }
        if (optimalSettings != null && optimalSettingsPreset == preset
                && optimalSettings.outputWidth() == outputWidth && optimalSettings.outputHeight() == outputHeight) {
            return optimalSettings;
        }

        int[] values = new int[3];
        int result = queryOptimalSettingsNative(preset.ordinal(), outputWidth, outputHeight, values);
        if (result != 0) {
            MetricsDiagnostics.warnOnce(
                    "fsr.native.optimal-settings." + preset + "." + outputWidth + "x" + outputHeight + "." + result,
                    "fsr.native",
                    "optimal_settings_query_failed",
                    "result", result,
                    "preset", preset,
                    "outputWidth", outputWidth,
                    "outputHeight", outputHeight,
                    "fallbackUsed", true
            );
            return FsrOptimalSettings.fallback(preset, outputWidth, outputHeight);
        }

        optimalSettingsPreset = preset;
        optimalSettings = new FsrOptimalSettings(
                Math.max(1, values[0]),
                Math.max(1, values[1]),
                Math.max(1, outputWidth),
                Math.max(1, outputHeight),
                values[2] > 0 ? values[2] : preset.jitterPhaseCount()
        );
        return optimalSettings;
    }

    int evaluate(FsrEvaluateParameters parameters) {
        if (!initialized) {
            return -1;
        }

        long depth = presentationDepth;
        long motion = presentationMotion;
        presentationDepth = presentationMotion = 0;
        return evaluateFrameNative(parameters, depth, motion);
    }

    int createFrameGenerationSwapchain(
            VkDevice device,
            VkSwapchainCreateInfoKHR createInfo,
            VkAllocationCallbacks allocator,
            LongBuffer outSwapchain
    ) {
        if (!initialized || device == null || createInfo == null || outSwapchain == null) {
            return SWAPCHAIN_UNHANDLED;
        }
        return createFrameGenerationSwapchainNative(
                device.address(),
                createInfo.address(),
                allocator == null ? 0L : allocator.address(),
                memAddress(outSwapchain)
        );
    }

    boolean destroyFrameGenerationSwapchain(VkDevice device, long swapchain, VkAllocationCallbacks allocator) {
        return initialized
                && device != null
                && swapchain != 0L
                && destroyFrameGenerationSwapchainNative(
                        device.address(),
                        swapchain,
                        allocator == null ? 0L : allocator.address()
                );
    }

    int getFrameGenerationSwapchainImages(VkDevice device, long swapchain, IntBuffer imageCount, LongBuffer images) {
        if (!initialized || device == null || swapchain == 0L || imageCount == null) {
            return SWAPCHAIN_UNHANDLED;
        }
        return getFrameGenerationSwapchainImagesNative(
                device.address(),
                swapchain,
                memAddress(imageCount),
                memAddressSafe(images)
        );
    }

    int acquireNextFrameGenerationImage(
            VkDevice device,
            long swapchain,
            long timeout,
            long semaphore,
            long fence,
            IntBuffer imageIndex
    ) {
        if (!initialized || device == null || swapchain == 0L || imageIndex == null) {
            return SWAPCHAIN_UNHANDLED;
        }
        return acquireNextFrameGenerationImageNative(
                device.address(),
                swapchain,
                timeout,
                semaphore,
                fence,
                memAddress(imageIndex)
        );
    }

    int presentFrameGenerationSwapchain(VkQueue queue, VkPresentInfoKHR presentInfo) {
        if (!initialized || queue == null || presentInfo == null) {
            return SWAPCHAIN_UNHANDLED;
        }
        return presentFrameGenerationSwapchainNative(queue.address(), presentInfo.address());
    }

    void releaseRenderResources() {
        if (initialized) releaseRenderResourcesNative();
        presentationDepth = presentationMotion = 0;
    }

    void shutdown() {
        optimalSettings = null;
        if (bridgeLoaded && initialized) {
            shutdownNative();
            initialized = false;
            initializedDeviceInfo = null;
            initializedConfiguration = null;
            surfaceReconfigurationRequested = false;
        }
    }

    private FsrRuntimeStatus initializedStatus() {
        boolean upscalingSupported = isUpscalingSupportedNative();
        boolean frameGenerationQueuesComplete = initializedDeviceInfo != null
                && initializedDeviceInfo.frameGenerationQueuesComplete();
        boolean frameGenerationSupported = frameGenerationQueuesComplete && isFrameGenerationSupportedNative();
        MetricsDiagnostics.infoOnce(
                "fsr.native.support." + upscalingSupported + "." + frameGenerationQueuesComplete + "."
                        + frameGenerationSupported,
                "fsr.native",
                "support_queried",
                "upscalingSupported", upscalingSupported,
                "frameGenerationQueuesComplete", frameGenerationQueuesComplete,
                "frameGenerationSupported", frameGenerationSupported,
                "deviceInfo", initializedDeviceInfo
        );
        if (!upscalingSupported) {
            return FsrRuntimeStatus.UNSUPPORTED;
        }

        return frameGenerationSupported
                ? FsrRuntimeStatus.FRAME_GENERATION_READY
                : FsrRuntimeStatus.UPSCALING_READY;
    }

    // Called by the POSIX JNI bridge. Resolving via LWJGL avoids mixing two Vulkan loaders
    // when a game ships its own MoltenVK or a launcher selects an explicit loader.
    private static long vulkanLoader() {
        return org.lwjgl.vulkan.VK.getFunctionProvider().getFunctionAddress("vkGetInstanceProcAddr");
    }

    static Path resolveRuntime(Path selection) throws IOException {
        Path runtime = selection.toRealPath();
        if (Files.isDirectory(runtime)) {
            var host = FsrBundledNativeResolver.host();
            String filename = host.map(FsrBundledNativeResolver.Platform::runtime).orElseGet(() ->
                    System.mapLibraryName("amd_fidelityfx_vk"));
            runtime = runtime.resolve(filename).toRealPath();
        }
        if (!Files.isRegularFile(runtime)) throw new IOException("Invalid FidelityFX runtime " + runtime);
        return runtime;
    }

    private static void recordLoad(String logPath, Path runtime, int result) {
        SaltsAntiAliasing.LOGGER.info("AMD FidelityFX runtime {} initialization result {}", runtime, result);
        if (logPath.isBlank()) return;
        try {
            Path file = Path.of(logPath);
            if (Files.isDirectory(file)) file = file.resolve("salts-fsr.log");
            Files.writeString(file, "AMD FidelityFX runtime " + runtime + " initialization result " + result
                    + System.lineSeparator(), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException | RuntimeException error) {
            SaltsAntiAliasing.LOGGER.warn("Cannot write FSR initialization log", error);
        }
    }

    private static native int negotiateNative(Class<FsrEvaluateParameters> frameType);

    private boolean loadBridge(String bridgePath) {
        if (bridgeLoaded) return abiAccepted && bridgePath.equals(lastBridgePath);

        try {
            System.load(bridgePath);
            bridgeLoaded = true;
            lastBridgePath = bridgePath;
            if (negotiateNative(FsrEvaluateParameters.class) != 1)
                throw new UnsatisfiedLinkError("FSR bridge ABI 1 with all required exports is required");
            abiAccepted = true;
            MetricsDiagnostics.info(
                    "fsr.native",
                    "jni_bridge_loaded",
                    "bridgePath", bridgePath
            );
            return true;
        } catch (LinkageError | SecurityException exception) {
            SaltsAntiAliasing.LOGGER.warn("Unable to load AMD FSR JNI bridge from {}", bridgePath, exception);
            MetricsDiagnostics.error(
                    "fsr.native",
                    "jni_bridge_load_failed",
                    exception,
                    "bridgePath", bridgePath
            );
            // A library accepted by System.load cannot be unloaded or replaced in this class loader.
            abiAccepted = false;
            initialized = false;
            initializedDeviceInfo = null;
            initializedConfiguration = null;
            surfaceReconfigurationRequested = false;
            return false;
        }
    }

    private static native int initializeNative(
            String runtimePath,
            long vkInstance,
            long vkPhysicalDevice,
            long vkDevice,
            long vkGraphicsQueue,
            int graphicsQueueFamily,
            long vkAsyncComputeQueue,
            int asyncComputeQueueFamily,
            long vkPresentQueue,
            int presentQueueFamily,
            long vkImageAcquireQueue,
            int imageAcquireQueueFamily
    );

    private static native boolean isUpscalingSupportedNative();

    private static native boolean isFrameGenerationSupportedNative();

    private static native boolean isFrameGenerationSwapchainActiveNative();

    private static native boolean isFrameGenerationSwapchainOwnedNative();

    private static native void disableFrameGenerationNative();

    private static native boolean readPresentStatisticsNative(long[] destination);
    private static native void flushDiagnosticCaptureNative();

    private static native int queryOptimalSettingsNative(
            int qualityPreset,
            int outputWidth,
            int outputHeight,
            int[] outRenderSize
    );

    private static native int evaluateFrameNative(FsrEvaluateParameters frame, long depth, long motion);

    private static native int createFrameGenerationSwapchainNative(
            long vkDevice,
            long createInfoAddress,
            long allocatorAddress,
            long outSwapchainAddress
    );

    private static native boolean destroyFrameGenerationSwapchainNative(
            long vkDevice,
            long swapchain,
            long allocatorAddress
    );

    private static native int getFrameGenerationSwapchainImagesNative(
            long vkDevice,
            long swapchain,
            long imageCountAddress,
            long imagesAddress
    );

    private static native int acquireNextFrameGenerationImageNative(
            long vkDevice,
            long swapchain,
            long timeout,
            long semaphore,
            long fence,
            long imageIndexAddress
    );

    private static native int presentFrameGenerationSwapchainNative(long vkQueue, long presentInfoAddress);

    private static native void releaseRenderResourcesNative();
    private static native void shutdownNative();
}
