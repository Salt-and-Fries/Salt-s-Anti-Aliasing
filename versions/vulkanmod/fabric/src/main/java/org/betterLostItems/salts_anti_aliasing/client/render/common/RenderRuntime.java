package org.betterLostItems.salts_anti_aliasing.client.render.common;

import org.betterLostItems.salts_anti_aliasing.client.config.*;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanNativeDeviceRegistry;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.*;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.*;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.xess.XessRuntime;
import java.util.function.Consumer;

/** Shared Fabric configuration and UI contract; game adapters consume immutable snapshots. */
public final class RenderRuntime extends SettingsControls {
    public interface Adapter {
        void changed(AntiAliasingConfig config);
        void retry();
        String status();
        String allocations();
        String motionSummary();
        String motionDetails();
        default boolean frameGenerationConnected() { return false; }
        default org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugStats edgeStats() {
            return org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugStats.unavailable(AntiAliasingMode.OFF);
        }
    }
    private final Adapter adapter;
    private final org.betterLostItems.salts_anti_aliasing.client.metrics.PerformanceMetricsRecorder metrics;

    public RenderRuntime(Adapter adapter) {
        super(ConfigManager.createDefault());
        this.adapter = adapter;
        configManager.load();
        metrics = new org.betterLostItems.salts_anti_aliasing.client.metrics.PerformanceMetricsRecorder(
                configManager::recordMetricsEnabled, () -> previousMode, configManager::snapshot);
        org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics.recordEnvironment();
        rebuildPipeline();
    }
    private AntiAliasingMode previousMode = AntiAliasingMode.OFF;
    public void recordRenderedFrame(long nanos, int fps) {
        // Minecraft writes its timer after render returns. This interval belongs to the previous frame.
        metrics.recordFrame(nanos, fps);
        previousMode = RenderingHealth.lastFrame().effective();
    }
    public void flushMetrics() { metrics.flushSnapshot(); }
    public void shutdownMetrics() { configManager.save(); metrics.close(); }
    public AntiAliasingConfig configSnapshot() { return configManager.snapshot(); }
    public AntiAliasingMode activeMode() { return configManager.mode(); }
    public void editSettings(Consumer<AntiAliasingConfig> editor) { configManager.edit(editor); rebuildPipeline(); }
    public void editSettingsLive(Consumer<AntiAliasingConfig> editor) { configManager.editLive(editor); adapter.changed(configManager.snapshot()); }
    public void rebuildPipeline() {
        var config = configSnapshot();
        DlssRuntime.instance().configure(config);
        FsrRuntime.instance().configure(config);
        adapter.changed(config);
    }
    public void retryRendering() {
        FsrRuntime.instance().retryFrameGeneration();
        adapter.retry();
    }
    public boolean isVulkanActive() { return VulkanNativeDeviceRegistry.latest() != null; }
    public boolean canUseAntiAliasing() { return isVulkanActive(); }
    public boolean canSelectMode(AntiAliasingMode mode) {
        if (mode == AntiAliasingMode.OFF || mode == AntiAliasingMode.DLSS_SUPER_RESOLUTION || mode.usesXessQualityControl()) return true;
        if (!canUseAntiAliasing()) return false;
        if (mode.usesFsrFrameGeneration() && (!adapter.frameGenerationConnected() || !FsrRuntime.instance().status().frameGenerationReady())) return false;
        return !mode.usesFsrQualityControl() || FsrRuntime.instance().status().upscalingReady();
    }
    public boolean canConfigureMode(AntiAliasingMode mode) {
        return canUseAntiAliasing() && canSelectMode(mode)
                && (mode != AntiAliasingMode.DLSS_SUPER_RESOLUTION || DlssRuntime.instance().status().ready())
                && (!mode.usesXessQualityControl() || XessRuntime.instance().isReady());
    }
    public String modeUnavailableReason(AntiAliasingMode mode) {
        if (!canUseAntiAliasing()) return "VulkanMod's graphics device is not ready.";
        if (mode.usesFsrFrameGeneration() && !adapter.frameGenerationConnected()) return "Frame generation requires a Vulkan presentation swapchain.";
        if (mode.usesFsrQualityControl()) return FsrRuntime.instance().status().message();
        if (mode.usesXessQualityControl()) return XessRuntime.instance().message();
        if (mode == AntiAliasingMode.DLSS_SUPER_RESOLUTION) return DlssRuntime.instance().status().message();
        return "";
    }
    public AntiAliasingMode setMode(AntiAliasingMode mode) {
        var selected = AntiAliasingMode.clampImplemented(mode);
        if (canSelectMode(selected)) editSettings(c -> { c.mode = selected; c.tuning.debugView = RenderTuning.DebugView.NONE; c.debugViewsEnabled = false; });
        return activeMode();
    }
    public AntiAliasingMode cycleMode() {
        var values = AntiAliasingMode.selectableModes();
        int start = values.indexOf(activeMode().selectionMode());
        for (int i = 1; i <= values.size(); i++) {
            var next = values.get(Math.floorMod(start + i, values.size()));
            if (canSelectMode(next) && canConfigureMode(next)) return setMode(next);
        }
        return activeMode();
    }
    public String backendName() { return "VulkanMod"; }
    public String describePlan() { return backendName() + " / " + activeMode().displayName(); }
    public String renderStatusText() { return adapter.status(); }
    public java.util.List<MsaaSampleLevel> spatialSamples() {
        return RenderTuning.spatialSamples(org.betterLostItems.salts_anti_aliasing.vulkanmod.NativeVulkanSetup.spatialSampleMask());
    }
    public boolean debugViewsEnabled() { return configSnapshot().debugViewsEnabled; }
    public org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugStats edgeDebugStats() { return adapter.edgeStats(); }
    public String allocationStatusText() { return adapter.allocations(); }
    public String dlssMotionCoverageText() { return adapter.motionSummary(); }
    public String dlssMotionCoverageDetails() { return adapter.motionDetails(); }
    public String dlssMemoryStatusText() {
        long bytes = DlssRuntime.instance().estimatedVramBytes();
        return bytes < 0 ? "DLSS SDK VRAM estimate: unavailable" : String.format(java.util.Locale.ROOT, "DLSS SDK VRAM estimate: %.1f MiB", bytes / 1048576.0);
    }
    public String frameGenerationStatusText() {
        var fsr = FsrRuntime.instance();
        return "Game frames: " + fsr.renderedPresentCount() + " / accepted presents: " + fsr.frameGenerationPresentCount();
    }
    public void resetAllSettings() { configManager.resetControls(); rebuildPipeline(); retryRendering(); }
    public void resetMethodSettings() {
        editSettings(org.betterLostItems.salts_anti_aliasing.client.config.MethodSettings::reset);
        retryRendering();
    }

    public DlssRuntimeStatus dlssRuntimeStatus() {
        return DlssRuntime.instance().status();
    }

    public FsrRuntimeStatus fsrRuntimeStatus() {
        return FsrRuntime.instance().status();
    }

}
