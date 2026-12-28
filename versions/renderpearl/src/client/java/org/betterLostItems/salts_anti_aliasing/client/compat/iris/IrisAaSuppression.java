package org.betterLostItems.salts_anti_aliasing.client.compat.iris;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;

/** Observe completed frames at most once per tick. A transient bad camera must not
 * trigger a pack recompile. After a persistent failure wait for sustained recovery. */
final class IrisAaSuppression {
    private long generation;
    private AntiAliasingMode mode;
    private String pack;
    private int streak;
    private boolean degraded;
    private volatile boolean suppressed;

    boolean active() { return suppressed; }

    void update(String packName, AntiAliasingMode requested, RenderingHealth.Outcome frame) {
        boolean newPack = !java.util.Objects.equals(packName, pack);
        if (newPack || requested != mode) {
            // An AA-to-AA transition on the same pack is provisional until the new
            // mode delivers a frame. Do not reload once to unlock and again to relock.
            if (newPack || requested == AntiAliasingMode.OFF) suppressed = false;
            mode = requested;
            pack = packName;
            streak = 0;
            degraded = false;
        }
        if (requested == AntiAliasingMode.OFF || packName == null) {
            suppressed = false;
            return;
        }
        if (frame.generation() == 0 || frame.generation() == generation || frame.requested() != requested) return;
        generation = frame.generation();
        // A temporary FG downgrade can still provide actual FSR anti-aliasing.
        boolean resolved = frame.effective() != AntiAliasingMode.OFF;
        if (resolved == suppressed) {
            streak = 0;
            return;
        }
        if (++streak >= (resolved && !degraded ? 1 : 3)) {
            suppressed = resolved;
            degraded = !resolved;
            streak = 0;
        }
    }
}
