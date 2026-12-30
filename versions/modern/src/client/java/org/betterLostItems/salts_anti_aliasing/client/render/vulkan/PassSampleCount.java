package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

/** Attached to the frontend pass at creation, before its descriptor can be reused. */
public interface PassSampleCount {
    void saltsAntiAliasing$setSamples(int samples);
}
