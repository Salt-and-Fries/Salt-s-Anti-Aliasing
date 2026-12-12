package org.betterLostItems.salts_anti_aliasing.client.render.common;

import java.util.regex.Pattern;

/** Keeps terrain atlas lookups inside the covered portion of a multisampled triangle. */
public final class TerrainInterpolation {
    private static final Pattern ATLAS_UV = Pattern.compile(
            "(?m)^(\\h*(?:layout\\h*\\([^()\\r\\n]*\\)\\h*)?)(in\\h+vec2\\h+(?:texCoord0|v_TexCoord)\\h*;)");

    private TerrainInterpolation() {}

    /**
     * At grazing angles a block can cover a sample without covering the pixel center.
     * Extrapolating UVs there can fetch an unrelated atlas tile. Centroid interpolation
     * still shades once per fragment and uses the center for single-sample pipelines.
     * Leave explicit interpolation qualifiers and custom shader interfaces alone.
     */
    public static String patch(String fragment) {
        return ATLAS_UV.matcher(fragment).replaceAll("$1centroid $2");
    }
}
