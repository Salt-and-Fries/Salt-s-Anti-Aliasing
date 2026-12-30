package org.betterLostItems.salts_anti_aliasing.client.render.api;

import java.util.Set;

/** Capabilities and availability of the active renderer. Targets belong to its executing passes. */
public interface RenderBackend {
    /**
     * Identifies the family of renderer this backend drives.
     */
    RenderBackendType type();

    /**
     * Reports whether the backend can run on the current client.
     */
    boolean isAvailable();

    /**
     * Declares optional features available to the frame resolver.
     */
    Set<RenderCapability> capabilities();

    default boolean supportsAll(Set<RenderCapability> requiredCapabilities) {
        return capabilities().containsAll(requiredCapabilities);
    }
}
