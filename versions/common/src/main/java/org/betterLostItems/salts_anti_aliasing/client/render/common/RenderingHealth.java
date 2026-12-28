package org.betterLostItems.salts_anti_aliasing.client.render.common;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import static org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode.OFF;

/** Render-thread writes. Observers see only immutable, completed world frames. */
public final class RenderingHealth {
    public record Outcome(long generation, AntiAliasingMode requested, AntiAliasingMode effective,
                          int width, int height, int outputWidth, int outputHeight, int samples,
                          boolean success, String reason, String secondaryFailure) {}

    private static final Outcome EMPTY = new Outcome(0, OFF, OFF, 0, 0, 0, 0, 1, false, "preparing", "");
    private static volatile Outcome completed = EMPTY;
    private static long sequence;
    private static FrameDecision frame;
    private static int width, height, samples;
    private static boolean resolved;
    private static String failure, secondary, presentationFailure;

    private RenderingHealth() {}

    public static void begin(AntiAliasingMode requested, AntiAliasingMode effective, int width, int height) {
        begin(new FrameDecision(requested, effective, width, height, effective.usesHistoryBuffers(),
                effective == AntiAliasingMode.MSAA));
    }

    public static void begin(FrameDecision decision) {
        frame = decision;
        width = decision.outputWidth();
        height = decision.outputHeight();
        samples = 1;
        resolved = decision.effective() == OFF;
        failure = secondary = presentationFailure = "";
    }

    public static void samples(int count) { samples = Math.max(1, count); }

    /** A latched setup failure can skip the failing operation on subsequent frames. */
    public static void unavailable(AntiAliasingMode mode) {
        var previous = completed;
        boolean sameFailure = previous.requested() == mode && previous.effective() == OFF
                && !previous.reason().isEmpty();
        failure(mode, sameFailure ? previous.reason() : "scene target unavailable");
    }

    public static boolean delivered(AntiAliasingMode mode) {
        return frame != null && frame.effective() == mode && resolved && failure.isEmpty();
    }

    public static void success(AntiAliasingMode mode, int inputWidth, int inputHeight) {
        if (frame == null || mode != frame.effective() || resolved) return;
        width = inputWidth;
        height = inputHeight;
        resolved = true;
    }

    public static void failure(AntiAliasingMode mode, String message) {
        if (frame == null) return;
        if (mode != frame.effective()) secondaryFailure(message);
        else if (failure.isEmpty()) failure = reason(message);
    }

    /** Reconstruction can complete even if interpolation cannot consume the result. */
    public static void frameGenerationSkipped(String message) {
        if (frame != null && frame.effective().usesFsrFrameGeneration() && presentationFailure.isEmpty())
            presentationFailure = reason(message);
    }

    public static void secondaryFailure(String message) {
        if (frame != null && secondary.isEmpty()) secondary = reason(message);
    }

    private static String reason(String value) {
        return value == null || value.isBlank() ? "rendering failed" : value;
    }

    /** A world render can be cancelled after the scene resolve but before its hand or HUD. */
    public static void cancel() {
        if (frame != null && failure.isEmpty()) failure = "world rendering cancelled";
    }

    public static Outcome finish() {
        if (frame == null) return completed;
        boolean rendered = resolved && failure.isEmpty();
        var actual = rendered ? frame.effective() : OFF;
        if (!rendered && failure.isEmpty()) failure = "no completed resolve";
        if (rendered && !presentationFailure.isEmpty()) {
            actual = AntiAliasingMode.FSR3_SUPER_RESOLUTION;
            failure = presentationFailure;
        } else if (rendered && frame.requested() != actual) {
            failure = "requested feature unavailable";
        }
        completed = new Outcome(++sequence, frame.requested(), actual, width, height,
                frame.outputWidth(), frame.outputHeight(), samples, rendered && frame.requested() == actual,
                failure, secondary);
        frame = null;
        return completed;
    }

    public static Outcome lastFrame() { return completed; }

    public static void clear() {
        frame = null;
        completed = EMPTY;
    }

    public static String describe(AntiAliasingMode mode) {
        Outcome result = completed;
        if (mode == OFF && (result.requested() != OFF || result.generation() == 0
                || (result.success() && result.secondaryFailure().isEmpty()))) return "Off - native scene";
        if (result.generation() == 0 || result.requested() != mode) return mode.displayName() + " - preparing";
        String status = result.success() ? result.width() + " x " + result.height()
                : "fallback: " + result.effective().displayName() + " (" + result.reason() + ")";
        if (!result.secondaryFailure().isEmpty()) status += " / " + result.secondaryFailure();
        return mode.displayName() + " - " + status;
    }
}
