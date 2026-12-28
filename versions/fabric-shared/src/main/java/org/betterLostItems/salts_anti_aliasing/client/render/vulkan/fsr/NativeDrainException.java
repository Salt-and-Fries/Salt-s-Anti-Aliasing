package org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr;

/** A failed completion check forbids normal fallback, retries and destruction on this device. */
public final class NativeDrainException extends IllegalStateException {
    public NativeDrainException(String message) {
        super(message);
    }
}
