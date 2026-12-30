package org.betterLostItems.salts_anti_aliasing.client.debug;

import com.mojang.blaze3d.pipeline.RenderTarget;
import net.minecraft.client.Screenshot;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.EdgeThumbnail;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;

/**
 * Samples rendered frames to estimate edge strength and aliasing behavior for the optional edge-
 * debug HUD.
 */
public final class EdgeDebugAnalyzer {
    private static final int ANALYSIS_INTERVAL_FRAMES = 12;

    private EdgeDebugStats latestStats = EdgeDebugStats.unavailable(AntiAliasingMode.OFF);
    private boolean debugActive;
    private boolean capturePending;
    private int framesUntilCapture;
    private int analysisGeneration;

    /**
     * Handles latest stats as part of the anti-aliasing render, configuration, or compatibility
     * flow.
     * @return latest edge-debug statistics snapshot
     */
    public EdgeDebugStats latestStats() {
        return latestStats;
    }

    /**
     * Handles reset as part of the anti-aliasing render, configuration, or compatibility flow.
     * @param mode anti-aliasing mode requested by UI, hotkey, or loaded config
     */
    public void reset(AntiAliasingMode mode) {
        analysisGeneration++;
        capturePending = false;
        framesUntilCapture = 0;
        latestStats = EdgeDebugStats.unavailable(mode);
    }

    /**
     * Coordinates capture if needed within the anti-aliasing render, configuration, or compatibility flow.
     * @param mainTarget main target value supplied by the caller or Minecraft callback
     * @param config configuration object being normalized, copied, or committed
     */
    public void captureIfNeeded(RenderTarget mainTarget, AntiAliasingConfig config) {
        if (!config.debugViewsEnabled) {
            if (debugActive) {
                debugActive = false;
                reset(config.mode);
            }
            return;
        }

        debugActive = true;
        if (latestStats.mode() != config.mode) {
            reset(config.mode);
        }

        if (capturePending || mainTarget.getColorTexture() == null || mainTarget.width <= 2 || mainTarget.height <= 2) {
            return;
        }

        framesUntilCapture++;
        if (framesUntilCapture < ANALYSIS_INTERVAL_FRAMES) {
            return;
        }

        framesUntilCapture = 0;
        capturePending = true;
        int generation = analysisGeneration;
        int downscaleFactor = EdgeStatistics.stride(mainTarget.width, mainTarget.height);
        AntiAliasingMode mode = config.mode;

        long start = System.nanoTime();
        try {
            var thumbnail = EdgeThumbnail.capture(mainTarget, downscaleFactor);
            try {
                Screenshot.takeScreenshot(thumbnail, 1, image -> {
                    try (image) {
                        if (generation == analysisGeneration) {
                            latestStats = EdgeStatistics.analyze(image::getPixel, image.getWidth(), image.getHeight(), mode);
                            if (MetricsDiagnostics.enabled()) MetricsDiagnostics.info("edge_debug", "frame_analyzed", MetricsDiagnostics.fields(
                                    "captureAndAnalysisNanos", System.nanoTime() - start,
                                    "mode", mode,
                                    "sourceWidth", mainTarget.width,
                                    "sourceHeight", mainTarget.height,
                                    "sampleWidth", image.getWidth(),
                                    "sampleHeight", image.getHeight(),
                                    "downscaleFactor", downscaleFactor,
                                    "edgeCoverage", latestStats.edgeCoverage(),
                                    "harshEdgeRatio", latestStats.harshEdgeRatio(),
                                    "smoothTransitionRatio", latestStats.smoothTransitionRatio(),
                                    "qualityScore", latestStats.qualityScore()
                            ));
                        }
                    } catch (RuntimeException exception) {
                        SaltsAntiAliasing.LOGGER.warn("Failed to analyze Salt's Anti Aliasing edge debug frame", exception);
                        MetricsDiagnostics.warn("edge_debug", "frame_analysis_failed", MetricsDiagnostics.fields(
                                "mode", mode,
                                "sourceWidth", mainTarget.width,
                                "sourceHeight", mainTarget.height,
                                "downscaleFactor", downscaleFactor,
                                "generation", generation
                        ), exception);
                    } finally {
                        if (generation == analysisGeneration) {
                            capturePending = false;
                        }
                    }
                });
            } finally {
                // Screenshot records its copy before returning. The backend retires the texture
                // after submission, while the callback reads its independent staging buffer.
                if (thumbnail != mainTarget) thumbnail.destroyBuffers();
            }
        } catch (RuntimeException | Error error) {
            capturePending = false;
            throw error;
        }
    }
}
