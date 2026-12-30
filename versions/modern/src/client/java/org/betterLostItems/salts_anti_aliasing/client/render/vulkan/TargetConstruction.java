package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

/** Also runs inside TextureTarget's constructor, before the caller can own the target. */
final class TargetConstruction {
    private TargetConstruction() {}

    static void allocate(Runnable create, Runnable rollback) {
        try {
            create.run();
        } catch (RuntimeException | Error failure) {
            try {
                rollback.run();
            } catch (RuntimeException | Error cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }
}
