package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import static org.junit.jupiter.api.Assertions.*;

import org.betterLostItems.salts_anti_aliasing.client.render.common.TerrainInterpolation;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.shaderc.Shaderc;

final class TextureDetailShaderTest {
    @Test
    void recognizesTerrainSourcesInsteadOfPipelineNamespaces() {
        assertTrue(TextureDetailShaderPatch.supportsTerrainShader("sodium:blocks/block_layer_opaque"));
        assertTrue(TextureDetailShaderPatch.supportsTerrainShader("minecraft:core/terrain"));
        assertFalse(TextureDetailShaderPatch.supportsTerrainShader("minecraft:core/rendertype_entity_solid"));
        assertFalse(TextureDetailShaderPatch.supportsTerrainShader("minecraft:pipeline/oit_accumulate_sodium_terrain"));
        assertFalse(TextureDetailShaderPatch.supportsTerrainShader("sodium:unknown"));
    }

    @Test
    void patchIsIdempotentForNestedSourceWrappers() {
        String once = TextureDetailShaderPatch.patch("#version 460 core\nvoid main() {}\n");
        assertEquals(once, TextureDetailShaderPatch.patch(once));
    }

    @Test
    void onlyUnqualifiedTerrainAtlasInputsUseCentroidInterpolation() {
        String otherInputs = """
                layout(location = 2) in vec2 v_FragDistance;
                layout(location = 3) flat in vec2 texCoord0;
                sample in vec2 v_TexCoord;
                out vec2 texCoord0;
                // in vec2 texCoord0;
                """;
        assertEquals(otherInputs, TerrainInterpolation.patch(otherInputs));
        assertEquals("centroid in vec2 v_TexCoord; // atlas\n",
                TerrainInterpolation.patch("in vec2 v_TexCoord; // atlas\n"));
        String vanilla = "layout(location = 3) in vec2 texCoord0;\n";
        String patched = TerrainInterpolation.patch(vanilla);
        assertEquals("layout(location = 3) centroid in vec2 texCoord0;\n", patched);
        assertEquals(patched, TerrainInterpolation.patch(patched));
    }

    @Test
    void automaticBiasUsesTheTrueRenderRatioAndBoundsTheVariants() {
        assertEquals(-6, TextureDetailShaderPatch.quarterSteps(true, 0, .5f, 640, 1280));
        assertEquals(-2, TextureDetailShaderPatch.quarterSteps(true, 0, .5f, 640, 1280, false));
        assertEquals(-12, TextureDetailShaderPatch.quarterSteps(true, 0, 0, 1, 16384));
        assertEquals(4, TextureDetailShaderPatch.quarterSteps(false, 99, 0, 640, 1280));
    }

    @ParameterizedTest
    @ValueSource(strings = {"-3.0", "-1.5", "0.25", "1.0"})
    void biasedGradientAndExplicitLodPathsCompileToSpirv(String bias) {
        String shader =
                TextureDetailShaderPatch.patch(TerrainInterpolation.patch(
                        """
                #version 450
                uniform sampler2D Atlas;
                vec4 sampleNearest(sampler2D source, vec2 uv, vec2 du, vec2 dv) {
                    return textureGrad(source, uv, du, dv);
                }
                vec4 sampleRGSS(sampler2D source, vec2 sampleUV, float mipLevelExact) {
                    return textureLod(source, sampleUV, mipLevelExact);
                }
                layout(location=0) in vec2 texCoord0;
                layout(location=0) out vec4 color;
                void main() {
                    vec2 uv = texCoord0;
                    color=(sampleNearest(Atlas,uv,dFdx(uv),dFdy(uv))+sampleRGSS(Atlas,uv,2.0))*0.5;
                }
                """));
        assertTrue(shader.contains("centroid in vec2 texCoord0;"));
        assertTrue(shader.contains("du*exp2(SALTS_MIP_BIAS)"));
        assertTrue(shader.contains("mipLevelExact+SALTS_MIP_BIAS"));
        assertEquals(shader, TextureDetailShaderPatch.patch(shader));
        long compiler = Shaderc.shaderc_compiler_initialize(),
                options = Shaderc.shaderc_compile_options_initialize();
        try {
            Shaderc.shaderc_compile_options_set_auto_bind_uniforms(options, true);
            Shaderc.shaderc_compile_options_add_macro_definition(options, "SALTS_MIP_BIAS", bias);
            long result =
                    Shaderc.shaderc_compile_into_spv(
                            compiler,
                            shader,
                            Shaderc.shaderc_fragment_shader,
                            "texture-detail",
                            "main",
                            options);
            try {
                assertEquals(
                        Shaderc.shaderc_compilation_status_success,
                        Shaderc.shaderc_result_get_compilation_status(result),
                        () -> Shaderc.shaderc_result_get_error_message(result));
            } finally {
                Shaderc.shaderc_result_release(result);
            }
        } finally {
            Shaderc.shaderc_compile_options_release(options);
            Shaderc.shaderc_compiler_release(compiler);
        }
    }
}
