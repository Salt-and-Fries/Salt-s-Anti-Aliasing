package org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss;

import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.DlssQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.config.DlssModelPreset;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Thin Java owner for the optional native DLSS bridge. This class deliberately degrades to a
 * disabled status when files are absent so normal mod startup never depends on NVIDIA binaries.
 */
final class DlssNativeBridge {
    private boolean bridgeLoaded;
    private boolean clearLayerRequested;
    private boolean clearLayerActive;
    private String resolvedPluginPath;
    private DlssNativeConfiguration loadedConfiguration;
    private boolean interposerLoaded;
    private boolean initialized;
    private boolean preInitialized;
    private String[] requirements = new String[0];
    private DlssQualityPreset settingsPreset;
    private DlssModelPreset settingsModel;
    private boolean settingsHdr;
    private int settingsWidth;
    private int settingsHeight;
    private DlssOptimalSettings cachedSettings;
    private String lastBridgePath = "";
    private String lastInterposerPath = "";
    private String runtimeDescription = "DLSS runtime: not loaded";

    String runtimeDescription() {
        if (!bridgeLoaded || LinuxNgx.HOST) return runtimeDescription;
        String status = !clearLayerRequested ? "disabled by user" : clearLayerActive ? "active" : "inactive";
        return runtimeDescription + " / Vulkan clear layer " + status;
    }

    DlssRuntimeStatus configure(DlssNativeConfiguration configuration, DlssVulkanDeviceInfo deviceInfo) {
        DlssRuntimeStatus validationStatus = configuration.validate();
        if (!validationStatus.ready()) {
            return validationStatus;
        }

        if (loadedConfiguration != null && !configuration.equals(loadedConfiguration))
            return DlssRuntimeStatus.RESTART_REQUIRED;

        // Verify the complete supported set before System.load can execute any NVIDIA code.
        if (!preInitialized) {
            try {
                if (LinuxNgx.HOST) {
                    resolvedPluginPath = LinuxNgx.validate(Path.of(configuration.pluginPath())).toString();
                    runtimeDescription = "DLSS 310.9.16 / Linux NGX";
                } else {
                    var runtime = DlssRuntimeFiles.validate(Path.of(configuration.pluginPath()));
                    resolvedPluginPath = runtime.directory().toRealPath().toString();
                    runtimeDescription = runtime.release().description();
                }
            } catch (java.io.IOException | RuntimeException exception) {
                MetricsDiagnostics.warnOnce("dlss.invalid-runtime." + configuration.pluginPath() + exception.getMessage(),
                        "dlss.native", "runtime_files_invalid", "reason", exception.getMessage());
                SaltsAntiAliasing.LOGGER.warn("DLSS runtime validation failed: {}", exception.getMessage());
                return DlssRuntimeStatus.RUNTIME_FILES_INVALID;
            }
        }

        if (!loadBridge(configuration.bridgePath(), resolvedPluginPath)) {
            return !lastBridgePath.isEmpty() && clearLayerRequested ? DlssRuntimeStatus.CLEAR_LAYER_UNAVAILABLE
                                                       : DlssRuntimeStatus.BRIDGE_LOAD_FAILED;
        }
        loadedConfiguration = configuration;

        if (!preInitialized) {
            int result = preInitializeNative(resolvedPluginPath, configuration.logPath(), configuration.applicationId());
            if (result != 0) {
                SaltsAntiAliasing.LOGGER.warn("DLSS preinitialization failed with result {}", result);
                return DlssRuntimeStatus.INITIALIZATION_FAILED;
            }
            preInitialized = true;
            requirements = requirementsNative();
            MetricsDiagnostics.info("dlss.native", "requirements_queried", "requirements", java.util.List.of(requirements));
        }

        if (deviceInfo == null || !deviceInfo.complete()) {
            return DlssRuntimeStatus.VULKAN_DEVICE_MISSING;
        }

        if (!initialized) {
            clearLayerActive = clearLayerRequested && clearCompatibilityActiveNative(deviceInfo.device());
            if (clearLayerRequested && !clearLayerActive) {
                SaltsAntiAliasing.LOGGER.warn("DLSS Vulkan clear layer did not attach to the selected device");
                return DlssRuntimeStatus.CLEAR_LAYER_UNAVAILABLE;
            }
            int result = initializeDeviceNative(
                    deviceInfo.instance(),
                    deviceInfo.physicalDevice(),
                    deviceInfo.device(),
                    deviceInfo.graphicsQueue(),
                    deviceInfo.graphicsQueueFamily()
            );
            if (result != 0) {
                // Streamline may have shut down after rejecting this device. Match its
                // state on both sides and require fresh pre-initialization on retry.
                shutdown();
                SaltsAntiAliasing.LOGGER.warn("DLSS native initialization failed with result {}", result);
                MetricsDiagnostics.warn(
                        "dlss.native",
                        "initialization_failed",
                        "result", result,
                        "configuration", configuration,
                        "deviceInfo", deviceInfo
                );
                return DlssRuntimeStatus.INITIALIZATION_FAILED;
            }
            initialized = true;
            MetricsDiagnostics.info(
                    "dlss.native",
                    "initialized",
                    "configuration", configuration,
                    "deviceInfo", deviceInfo
            );
        }

        boolean supported = isSupportedNative();
        MetricsDiagnostics.infoOnce(
                "dlss.native.supported",
                "dlss.native",
                "support_queried",
                "supported", supported,
                "initialized", initialized
        );
        return supported ? DlssRuntimeStatus.READY : DlssRuntimeStatus.UNSUPPORTED;
    }

    DlssOptimalSettings queryOptimalSettings(DlssQualityPreset preset, DlssModelPreset model, boolean hdr, int outputWidth, int outputHeight) {
        if (!initialized || outputWidth <= 0 || outputHeight <= 0) {
            return DlssOptimalSettings.fallback(outputWidth, outputHeight);
        }
        if (cachedSettings != null && settingsPreset == preset && settingsModel == model && settingsHdr == hdr && settingsWidth == outputWidth && settingsHeight == outputHeight) {
            return cachedSettings;
        }

        int[] values = new int[6];
        float[] sharpness = new float[1];
        int result = queryOptimalSettingsNative(preset.nativeId(), model.nativeId(), hdr, outputWidth, outputHeight, values, sharpness);
        if (result != 0) {
            MetricsDiagnostics.warnOnce(
                    "dlss.native.optimal-settings." + preset + "." + model + "." + outputWidth + "x" + outputHeight + "." + result,
                    "dlss.native",
                    "optimal_settings_query_failed",
                    "result", result,
                    "preset", preset,
                    "requestedModel", model,
                    "outputWidth", outputWidth,
                    "outputHeight", outputHeight,
                    "fallbackUsed", false
            );
            throw new IllegalStateException("DLSS settings rejected: " + preset + "/" + model + " (" + result + ")");
        }

        if (values[0] <= 0 || values[1] <= 0
                || (preset == DlssQualityPreset.DLAA && (values[0] != outputWidth || values[1] != outputHeight))) {
            throw new IllegalStateException("Invalid DLSS render size for " + preset + ": " + values[0] + "x" + values[1]);
        }

        cachedSettings = new DlssOptimalSettings(
                Math.max(1, values[0]),
                Math.max(1, values[1]),
                Math.max(1, values[2]),
                Math.max(1, values[3]),
                Math.max(1, values[4]),
                Math.max(1, values[5]),
                sharpness[0]
        );
        settingsPreset = preset;
        settingsModel = model;
        settingsHdr = hdr;
        settingsWidth = outputWidth;
        settingsHeight = outputHeight;
        return cachedSettings;
    }

    int evaluate(DlssEvaluateParameters parameters) {
        if (!initialized) {
            return -1;
        }

        return evaluateNativeV3(
                parameters.commandBuffer(),
                parameters.inputColorImage(),
                parameters.inputColorView(),
                parameters.outputColorImage(),
                parameters.outputColorView(),
                parameters.depthImage(),
                parameters.depthView(),
                parameters.motionVectorImage(),
                parameters.motionVectorView(),
                parameters.renderWidth(),
                parameters.renderHeight(),
                parameters.outputWidth(),
                parameters.outputHeight(),
                parameters.jitterX(),
                parameters.jitterY(),
                parameters.resetHistory(),
                parameters.frameIndex(),
                parameters.motionVectorScaleX(),
                parameters.motionVectorScaleY(),
                parameters.currentViewProjection(),
                parameters.previousViewProjection(),
                parameters.projection(),
                parameters.cameraParameters(),
                parameters.resourceFormats(),
                parameters.resourceUsages()
        );
    }

    void releaseRenderResources() {
        cachedSettings = null;
        if(initialized) {
            try { releaseRenderResourcesNative(); }
            catch(UnsatisfiedLinkError oldOverride) { MetricsDiagnostics.warnOnce("old-native-retirement-Dlss","lifecycle","native_retirement_unavailable","reason","The custom bridge predates resource retirement"); }
        }
    }

    long estimatedVramBytes() { return initialized ? estimatedVramBytesNative() : -1; }

    void shutdown() {
        if (bridgeLoaded && preInitialized) {
            shutdownNative();
            initialized = false;
            preInitialized = false;
            clearLayerActive = false;
            requirements = new String[0];
            cachedSettings = null;
        }
    }

    private boolean loadBridge(String bridgePath, String pluginPath) {
        if (bridgeLoaded) return bridgePath.equals(lastBridgePath);
        if (!lastBridgePath.isEmpty()) return false;

        if (!LinuxNgx.HOST && !loadStreamlineInterposer(pluginPath)) {
            return false;
        }

        try {
            System.load(bridgePath);
            lastBridgePath = bridgePath;
            if (abiVersionNative() != 6) {
                throw new UnsatisfiedLinkError("DLSS bridge ABI 6 required. Rebuild the bridge and restart Minecraft.");
            }
            clearLayerRequested = !LinuxNgx.HOST && !Boolean.getBoolean("salts.dlss.disableClearCompatibility");
            if (clearLayerRequested) {
                try {
                    if (!enableClearCompatibilityNative(DlssClearCompatibility.prepare(bridgePath).toString()))
                        throw new java.io.IOException("Unable to register the process-local Vulkan layer");
                } catch (java.io.IOException | RuntimeException exception) {
                    SaltsAntiAliasing.LOGGER.warn("DLSS clear synchronization compatibility could not be enabled", exception);
                    return false;
                }
            } else if (!LinuxNgx.HOST) {
                SaltsAntiAliasing.LOGGER.warn("DLSS clear synchronization layer explicitly disabled");
            }
            bridgeLoaded = true;
            MetricsDiagnostics.info(
                    "dlss.native",
                    "jni_bridge_loaded",
                    "bridgePath", bridgePath,
                    "pluginPath", pluginPath
            );
            return true;
        } catch (UnsatisfiedLinkError | SecurityException exception) {
            SaltsAntiAliasing.LOGGER.warn("Unable to load DLSS JNI bridge from {}", bridgePath, exception);
            MetricsDiagnostics.error(
                    "dlss.native",
                    "jni_bridge_load_failed",
                    exception,
                    "bridgePath", bridgePath,
                    "pluginPath", pluginPath
            );
            bridgeLoaded = false;
            initialized = false;
            return false;
        }
    }

    private boolean loadStreamlineInterposer(String pluginPath) {
        if (pluginPath == null || pluginPath.isBlank()) return false;

        Path interposer = Path.of(pluginPath, "sl.interposer.dll").toAbsolutePath();
        String interposerPath = interposer.toString();
        if (interposerLoaded) return interposerPath.equals(lastInterposerPath);
        if (!Files.isRegularFile(interposer)) {
            MetricsDiagnostics.warnOnce(
                    "dlss.native.interposer-missing." + interposerPath,
                    "dlss.native",
                    "streamline_interposer_missing",
                    "interposerPath", interposerPath,
                    "continuingWithoutExplicitPreload", false
            );
            return false;
        }

        try {
            System.load(interposerPath);
            interposerLoaded = true;
            lastInterposerPath = interposerPath;
            MetricsDiagnostics.info(
                    "dlss.native",
                    "streamline_interposer_loaded",
                    "interposerPath", interposerPath
            );
            return true;
        } catch (UnsatisfiedLinkError | SecurityException exception) {
            SaltsAntiAliasing.LOGGER.warn("Unable to load NVIDIA Streamline interposer from {}", interposerPath, exception);
            MetricsDiagnostics.error(
                    "dlss.native",
                    "streamline_interposer_load_failed",
                    exception,
                    "interposerPath", interposerPath
            );
            interposerLoaded = false;
            return false;
        }
    }

    String[] requirements() {
        return requirements.clone();
    }

    void present(long queue, long presentInfo, boolean after) {
        if (initialized && !LinuxNgx.HOST) {
            int result = presentNative(queue, presentInfo, after);
            if (result != 0) MetricsDiagnostics.warnOnce("dlss.present." + result,
                    "dlss.native", "present_bookkeeping_failed", "result", result);
        }
    }

    private static native int abiVersionNative();
    private static native boolean enableClearCompatibilityNative(String directory);
    private static native boolean clearCompatibilityActiveNative(long device);
    private static native long[] clearCompatibilityStatisticsNative();

    long[] clearCompatibilityStatistics() {
        return bridgeLoaded && !LinuxNgx.HOST ? clearCompatibilityStatisticsNative() : new long[2];
    }
    private static native int presentNative(long queue, long presentInfo, boolean after);

    private static native int preInitializeNative(
            String pluginPath,
            String logPath,
            int applicationId
    );

    private static native String[] requirementsNative();

    private static native int initializeDeviceNative(
            long vkInstance,
            long vkPhysicalDevice,
            long vkDevice,
            long vkGraphicsQueue,
            int graphicsQueueFamily
    );

    private static native boolean isSupportedNative();

    private static native int queryOptimalSettingsNative(
            int qualityPreset,
            int modelPreset,
            boolean hdr,
            int outputWidth,
            int outputHeight,
            int[] outSettings,
            float[] outSharpness
    );

    private static native int evaluateNativeV3(
            long commandBuffer,
            long inputColorImage,
            long inputColorView,
            long outputColorImage,
            long outputColorView,
            long depthImage,
            long depthView,
            long motionVectorImage,
            long motionVectorView,
            int renderWidth,
            int renderHeight,
            int outputWidth,
            int outputHeight,
            float jitterX,
            float jitterY,
            boolean resetHistory,
            long frameIndex,
            float motionVectorScaleX,
            float motionVectorScaleY,
            float[] currentViewProjection,
            float[] previousViewProjection,
            float[] projection,
            float[] cameraParameters,
            int[] resourceFormats,
            int[] resourceUsages
    );

    private static native void releaseRenderResourcesNative();
    private static native long estimatedVramBytesNative();
    private static native void shutdownNative();
}
