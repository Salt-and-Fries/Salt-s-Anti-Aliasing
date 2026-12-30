package org.betterLostItems.salts_anti_aliasing.client.render.common;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning;
import java.util.function.Predicate;

/** A request is persistent. Capability and surface fallback apply to one view only. */
public record FrameDecision(AntiAliasingMode requested, AntiAliasingMode effective,
                            int outputWidth, int outputHeight, boolean temporal, boolean multisample) {
    public static FrameDecision resolve(AntiAliasingConfig snapshot, int width, int height,
                                        Predicate<AntiAliasingMode> available) {
        var requested = snapshot.mode;
        var selected = requested;
        if (requested != AntiAliasingMode.OFF && !available.test(requested)) {
            selected = requested.usesFsrFrameGeneration() && available.test(AntiAliasingMode.FSR3_SUPER_RESOLUTION)
                    ? AntiAliasingMode.FSR3_SUPER_RESOLUTION : AntiAliasingMode.OFF;
        }
        return new FrameDecision(requested, selected, width, height,
                selected.usesHistoryBuffers() || (selected == requested && snapshot.usesTaa()),
                selected == requested && snapshot.usesSceneMsaa());
    }

    /** Apply to a private frame copy, never to the preferences. */
    public void applyTo(AntiAliasingConfig snapshot) {
        snapshot.mode = effective;
        if (effective == AntiAliasingMode.OFF && requested != effective) {
            snapshot.sharpenStrength = 0;
            snapshot.debugViewsEnabled = false;
            snapshot.tuning.debugView = RenderTuning.DebugView.NONE;
        }
    }
}
