package org.betterLostItems.salts_anti_aliasing.vulkanmod;

import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.*;
import java.util.function.ToIntFunction;
import static org.lwjgl.vulkan.VK10.*;

/** A screenshot can flush a frame early; its acquire semaphore must be consumed exactly once. */
public final class AcquiredImageWait {
    private static long acquired;
    private static boolean consumed, mainViewAvailable;
    private AcquiredImageWait() {}
    public static void acquired(int result, long semaphore) {
        mainViewAvailable = result == VK_SUCCESS || result == KHRSwapchain.VK_SUBOPTIMAL_KHR;
        acquired = mainViewAvailable ? semaphore : 0;
        consumed = false;
    }
    /** Only VulkanMod versions that fall through after a failed acquisition need this unwind. */
    public static final class OutOfDate extends RuntimeException {
        private OutOfDate() { super("Swapchain out of date", null, false, false); }
    }

    public static void requireAcquired(int result, long semaphore) {
        acquired(result, semaphore);
        // Only SUCCESS and SUBOPTIMAL define the image index or signal the acquire semaphore.
        if (result == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR) throw new OutOfDate();
        if (!mainViewAvailable) throw new IllegalStateException("Swapchain acquisition failed: " + result);
    }

    /** A second world in the same recording cannot recycle descriptors or retire unsent resources. */
    public static boolean claimMainView() {
        if (!mainViewAvailable) return false;
        mainViewAvailable = false;
        return true;
    }

    public static int submit(VkSubmitInfo info, ToIntFunction<VkSubmitInfo> submit) {
        if (acquired == 0) return submit.applyAsInt(info);
        try (var stack = MemoryStack.stackPush()) {
            int count = info.waitSemaphoreCount();
            var waits = stack.mallocLong(count + 1);
            var stages = stack.mallocInt(count + 1);
            var oldWaits = info.pWaitSemaphores();
            var oldStages = info.pWaitDstStageMask();
            boolean included = false;
            for (int i = 0; i < count; i++) {
                long semaphore = oldWaits.get(i);
                if (semaphore == acquired) {
                    if (consumed || included) continue;
                    included = true;
                }
                waits.put(semaphore);
                stages.put(semaphore == acquired ? VK_PIPELINE_STAGE_ALL_COMMANDS_BIT : oldStages.get(i));
            }
            if (!consumed && !included) {
                waits.put(acquired);
                stages.put(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);
            }
            var copy = VkSubmitInfo.malloc(stack).set(info).waitSemaphoreCount(waits.position())
                    .pWaitSemaphores(waits.flip()).pWaitDstStageMask(stages.flip());
            int result = submit.applyAsInt(copy);
            if (result == VK_SUCCESS) consumed = true;
            return result;
        }
    }
}
