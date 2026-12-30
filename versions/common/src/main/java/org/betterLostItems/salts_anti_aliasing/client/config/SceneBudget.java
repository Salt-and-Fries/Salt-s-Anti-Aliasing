package org.betterLostItems.salts_anti_aliasing.client.config;

/**
 * Logical RGBA8 + D32 payload of requested auxiliary targets. Excludes existing game targets,
 * provider-private history, tiling and alignment. A warning estimate, never a device limit.
 */
public record SceneBudget(long pixels, long bytes) {
    public static SceneBudget estimate(AntiAliasingConfig config, int width, int height) {
        long output = (long) width * height;
        long scene = config.usesInternalResolutionPath()
                ? (long) config.sceneDimension(width) * config.sceneDimension(height) : output;
        long samples = config.usesSceneMsaa() ? config.sceneSamples().samples() : 1;
        long auxiliary = config.usesInternalResolutionPath() ? scene : 0;
        if (samples > 1) auxiliary += scene * samples;
        int hand = config.tuning.upscalerHandAa.samples();
        if (config.mode.usesDedicatedUpscalePass() && hand > 1) auxiliary += output * hand;
        return new SceneBudget(scene * samples, 8L * auxiliary);
    }

    public String describe() {
        return String.format(java.util.Locale.ROOT, "%.2f M scene samples, ~%.1f MiB extra color/depth",
                pixels / 1e6, bytes / 1048576.0);
    }
}
