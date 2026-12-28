package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

/** Optional terrain texture LOD adjustment, applied without replacing resource-pack shaders. */
public final class TextureDetailShaderPatch {
    private static final String PATCH_MARKER = "// Salt's terrain MIP adjustment";

    private TextureDetailShaderPatch() {}

    /** Classify by fragment source, since Sodium's OIT pipeline names use minecraft's namespace. */
    public static boolean supportsTerrainShader(String shader) {
        return "minecraft:core/terrain".equals(shader)
                || "sodium:blocks/block_layer_opaque".equals(shader);
    }

    private static final java.util.regex.Pattern SAMPLER = java.util.regex.Pattern.compile(
            "\\buniform\\s+(?:[iu]?sampler\\w+)\\s+([^;]+);");
    private static final String SAMPLING_INCLUDE = "#include <minecraft:texture_sampling.glsl>";

    public static String patch(String source) {
        if (source.contains(PATCH_MARKER) || !source.startsWith("#version")) return source;
        var sampler = SAMPLER.matcher(source);
        if (!sampler.find()) return source;
        String atlas = sampler.group(1).strip();
        if (!(atlas.equals("Sampler0") || atlas.equals("u_BlockTex") || atlas.equals("Atlas"))
                || sampler.find()) return source;

        // RenderPearl imports the vanilla sampling helpers. Keep the macro lifetime
        // confined to that include, so unrelated overloads elsewhere stay untouched.
        if (source.contains(SAMPLING_INCLUDE)) {
            String scoped = """
                    // Salt's terrain MIP adjustment
                    #define textureGrad(s,u,dx,dy) textureGrad(s,u,(dx)*exp2(SALTS_MIP_BIAS),(dy)*exp2(SALTS_MIP_BIAS))
                    #define textureLod(s,u,l) textureLod(s,u,max(0.0,(l)+SALTS_MIP_BIAS))
                    #include <minecraft:texture_sampling.glsl>
                    #undef textureLod
                    #undef textureGrad
                    """;
            return source.replace(SAMPLING_INCLUDE, scoped);
        }

        // Blaze3D and Sodium provide these helpers inline. Only transform the known
        // argument lists. A new sampler type, extra argument or custom function is kept.
        String patched = source.replace("textureGrad(source, uv, du, dv)",
                "textureGrad(source, uv, du*exp2(SALTS_MIP_BIAS), dv*exp2(SALTS_MIP_BIAS))");
        for (String level : java.util.List.of("mipLevelLow", "mipLevelHigh", "mipLevelExact"))
            patched = patched.replace("textureLod(source, sampleUV, " + level + ")",
                    "textureLod(source, sampleUV, max(0.0, " + level + "+SALTS_MIP_BIAS))");
        if (patched.equals(source)) return source;
        return patched + "\n" + PATCH_MARKER + "\n";
    }

    public static int quarterSteps(
            boolean automatic, float custom, float offset, int renderWidth, int displayWidth) {
        return quarterSteps(automatic, custom, offset, renderWidth, displayWidth, true);
    }

    public static int quarterSteps(
            boolean automatic,
            float custom,
            float offset,
            int renderWidth,
            int displayWidth,
            boolean temporal) {
        double bias =
                automatic
                        ? Math.log(Math.max(1, renderWidth) / (double) Math.max(1, displayWidth))
                                        / Math.log(2)
                                - (temporal ? 1 : 0)
                                + offset
                        : custom;
        return (int) Math.round(Math.max(-3, Math.min(1, bias)) * 4);
    }
}
