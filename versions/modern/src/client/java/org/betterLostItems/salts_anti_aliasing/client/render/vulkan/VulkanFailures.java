package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.function.Predicate;

import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.NativeDrainException;

/** A fallback draw cannot use a lost device or resources whose presenter failed to drain. */
final class VulkanFailures {
    private VulkanFailures() {}

    static int checkDevice(int result) {
        if (result == org.lwjgl.vulkan.VK12.VK_ERROR_DEVICE_LOST) throw VulkanFailureTypes.deviceLost();
        return result;
    }

    static void restore(RuntimeException original, Runnable restoreScene) {
        requireRecoverable(original);
        try {
            restoreScene.run();
        } catch (RuntimeException fallback) {
            if (fallback != original) fallback.addSuppressed(original);
            throw fallback;
        }
    }

    static boolean retryWithFewerSamples(RuntimeException failure) {
        requireRecoverable(failure);
        // VulkanUtils.crashIfFailure reports VMA errors as an IllegalStateException
        // containing the Vulkan result name on both built-in backends.
        return contains(failure, cause -> {
            if (VulkanFailureTypes.isOutOfMemory(cause) || cause instanceof VulkanTargetBudget.ImageTooLarge) return true;
            String message = cause.getMessage();
            return message != null && (message.contains("VK_ERROR_OUT_OF_DEVICE_MEMORY")
                    || message.contains("VK_ERROR_OUT_OF_HOST_MEMORY")
                    || message.contains("VK_ERROR_FORMAT_NOT_SUPPORTED"));
        });
    }

    static void requireRecoverable(RuntimeException failure) {
        if (contains(failure, cause -> VulkanFailureTypes.isDeviceLoss(cause) || cause instanceof NativeDrainException
                || (cause.getMessage() != null && cause.getMessage().contains("VK_ERROR_DEVICE_LOST"))))
            throw failure;
    }

    // A failed cleanup can be suppressed by the original failure. Both branches
    // can refer to one another, and either can make further GPU work unsafe.
    private static boolean contains(Throwable failure, Predicate<Throwable> predicate) {
        var seen = new IdentityHashMap<Throwable, Boolean>();
        var pending = new ArrayDeque<Throwable>();
        pending.add(failure);
        while (!pending.isEmpty()) {
            var next = pending.remove();
            if (seen.put(next, Boolean.TRUE) != null) continue;
            if (predicate.test(next)) return true;
            if (next.getCause() != null) pending.add(next.getCause());
            for (var suppressed : next.getSuppressed()) pending.add(suppressed);
        }
        return false;
    }
}
