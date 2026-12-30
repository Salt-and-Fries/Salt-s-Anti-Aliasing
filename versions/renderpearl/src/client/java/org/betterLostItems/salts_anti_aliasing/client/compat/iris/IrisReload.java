package org.betterLostItems.salts_anti_aliasing.client.compat.iris;

/** Tick-thread backoff. Keep the exhausted pack identity for manual recovery even
 * when Iris failed before installing new option values or tore the old pack down. */
final class IrisReload {
    enum Action { NORMAL, WAIT, RETRY }
    private String failedPack;
    private int ticks, failures;
    private volatile boolean manual;

    void requestRetry() { manual = true; }

    Action tick(String pack, boolean enabled) {
        boolean force = manual;
        manual = false;
        if (!enabled || pack == null || !pack.equals(failedPack)) {
            succeeded();
            return Action.NORMAL;
        }
        if (force) {
            failures = ticks = 0;
            return Action.RETRY;
        }
        if (failures > 3) return Action.NORMAL;
        return ticks-- > 0 ? Action.WAIT : Action.RETRY;
    }

    void failed(String pack) {
        failedPack = pack;
        failures = Math.min(4, failures + 1);
        if (failures <= 3) ticks = 20 << (failures - 1);
    }

    void succeeded() {
        failedPack = null;
        ticks = failures = 0;
    }
}
