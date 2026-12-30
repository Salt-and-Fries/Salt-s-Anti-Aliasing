package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import java.util.function.Consumer;

/** One outstanding scene capture. Never publish a partial native frame, even on a late encode failure. */
final class FsrResolution {
    private FsrResolution() {}

    static void checkResult(int result) {
        if (result != 0) throw new IllegalStateException("AMD FSR evaluate returned " + result);
    }

    static void finish(boolean validTransform, Runnable reconstruct, Runnable invalidate,
                       Runnable restoreScene, Consumer<RuntimeException> latchFailure) {
        if (!validTransform) {
            invalidate.run();
            restoreScene.run();
            return; // No valid camera this frame. Try again on the next frame.
        }
        try {
            reconstruct.run();
        } catch (RuntimeException failure) {
            VulkanFailures.requireRecoverable(failure);
            invalidate.run();
            VulkanFailures.restore(failure, restoreScene);
            latchFailure.accept(failure);
        }
    }
}
