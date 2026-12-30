package org.betterLostItems.salts_anti_aliasing.validation;

/** Render-thread only, in the validation mod. A window resize can invalidate consecutive swapchains. */
public final class AcquisitionProbe {
    private static int failures;
    private AcquisitionProbe() {}

    static void arm() { failures = 2; }

    public static boolean rejectNext() {
        if (failures == 0) return false;
        failures--;
        return true;
    }

    static void verify() {
        if (failures != 0) throw new AssertionError("Did not exercise out-of-date swapchain recovery");
        System.out.println("SALTS_VULKANMOD_ACQUIRE consecutive invalidations recovered");
    }
}
