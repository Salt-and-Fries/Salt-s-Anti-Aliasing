package org.betterLostItems.salts_anti_aliasing.client.debug;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import java.nio.ByteBuffer;

/** Analyzes a completed GPU readback without opening another command buffer or waiting mid-frame. */
public final class EdgeDebugAnalyzer {
    private EdgeDebugStats latestStats = EdgeDebugStats.unavailable(AntiAliasingMode.OFF);
    public EdgeDebugStats latestStats() { return latestStats; }
    public void reset(AntiAliasingMode mode) { latestStats = EdgeDebugStats.unavailable(mode); }
    public void acceptRgba(ByteBuffer rgba, int width, int height, AntiAliasingMode mode) {
        if (rgba.remaining() < Math.multiplyExact(Math.multiplyExact(width, height), 4))
            throw new IllegalArgumentException("Edge-analysis readback is too short");
        int base = rgba.position();
        latestStats = EdgeStatistics.analyze((x, y) -> {
            int offset = base + (y * width + x) * 4;
            return (rgba.get(offset + 3) & 255) << 24 | (rgba.get(offset) & 255) << 16
                    | (rgba.get(offset + 1) & 255) << 8 | rgba.get(offset + 2) & 255;
        }, width, height, mode);
        MetricsDiagnostics.info("edge_debug", "frame_analyzed", "mode", mode, "sampleWidth", width,
                "sampleHeight", height, "qualityScore", latestStats.qualityScore(), "edgeCoverage", latestStats.edgeCoverage());
    }
}
