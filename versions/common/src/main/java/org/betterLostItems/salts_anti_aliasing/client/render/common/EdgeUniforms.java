package org.betterLostItems.salts_anti_aliasing.client.render.common;

import java.nio.ByteBuffer;

/** The edge pass extends the three FXAA controls with a fixed search and response block. */
public final class EdgeUniforms {
    private EdgeUniforms() {}

    public static ByteBuffer write(ByteBuffer data, float subpixel, float threshold, float minContrast) {
        return data.putFloat(subpixel).putFloat(threshold).putFloat(minContrast)
                .putFloat(6f)    // search radius
                .putFloat(1.25f) // color weight
                .putFloat(3.25f) // depth weight
                .putFloat(.26f)  // variance guard
                .putFloat(1.85f); // confidence scale
    }
}
