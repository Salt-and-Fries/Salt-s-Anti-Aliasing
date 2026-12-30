package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import com.mojang.renderpearl.backend.vulkan.RenderPassCache;

/** Selects a device-owned render pass cache compatible with an attachment sample count. */
public interface SampledRenderPassCache {
    RenderPassCache saltsAntiAliasing$forSamples(int samples);
    void saltsAntiAliasing$initialize(int samples);
}
