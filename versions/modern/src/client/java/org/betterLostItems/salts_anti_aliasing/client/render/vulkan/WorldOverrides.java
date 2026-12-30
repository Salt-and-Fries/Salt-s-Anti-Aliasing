package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

/** Cancel redirections without destroying targets referenced by the current recording. */
public final class WorldOverrides {
    private WorldOverrides() {}

    /** Device close can follow a world draw directly. No future menu frame or fence poll is required. */
    static void releaseAfterIdle() {
        var runtime = org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient.runtimeOrNull();
        if (runtime != null) runtime.releasePostEffects();
        VulkanHandAaController.instance().releaseAfterIdle();
        VulkanSceneMsaaController.instance().releaseAfterIdle();
        VulkanSceneScaleController.instance().releaseAfterIdle();
        VulkanSceneTemporalController.instance().resetForInactiveMode();
        VulkanSceneSgsrController.instance().release();
        VulkanSceneDlssController.instance().releaseAfterIdle();
        VulkanSceneXessController.instance().releaseAfterIdle();
        VulkanSceneFsrController.instance().releaseAfterIdle();
        EntityMotionGeometry.beginFrame(new org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig(), false);
    }

    public static void abort() {
        VulkanTextureDetail.endScene();
        EntityMotionGeometry.endWorldCapture();
        ParticleMotionGeometry.clear();
        VulkanSceneMsaaController.instance().clearFrameState();
        VulkanHandAaController.instance().abort();
        VulkanSceneDlssController.instance().clearFrameState();
        VulkanSceneXessController.instance().clearFrameState();
        VulkanSceneSgsrController.instance().clearFrameState();
        VulkanSceneScaleController.instance().clearFrameState();
        VulkanSceneTemporalController.instance().requestHistoryReset("aborted_world");
        VulkanSceneFsrController.instance().abort();
    }
}
