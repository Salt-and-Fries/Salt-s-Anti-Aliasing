package org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.shaderc.Shaderc;

import static org.junit.jupiter.api.Assertions.*;

class VulkanShaderCompilerTest {
    @Test void activeIncludesDiagnoseCyclesButCompletedIncludesDeduplicate() {
        var error = assertThrows(IllegalArgumentException.class, () -> VulkanShaderCompiler.source("fixtures/root"));
        assertTrue(error.getMessage().contains("cycle"));
        assertTrue(error.getMessage().contains("fixtures/a"));
        String expanded = VulkanShaderCompiler.source("fixtures/diamond");
        assertEquals(1, expanded.lines().filter(line -> line.equals("shared")).count());
    }

    @ParameterizedTest
    @ValueSource(strings = {"dlss_motion_vectors", "edge_debug", "fsr1_upscale", "fsr_linear_to_srgb",
            "fsr_motion_vectors", "fsr_srgb_to_linear", "fsr_decode_pair", "fsr_temporal_masks", "fxaa",
            "hand_background_copy", "presentation_motion", "entity_motion", "taa_display", "temporal_debug",
            "nis_sharpen", "nis_upscale", "smaa_edge_detect", "smaa_neighborhood_blend", "smaa_weight_blend",
            "ssaa_resolve", "taa_resolve", "temporal_color_rejection", "sgsr1_standard", "sgsr1_edge",
            "sgsr2_convert", "sgsr2_upscale", "sgsr2_entity_motion", "sgsr2_particle_motion", "particle_motion"})
    void compilesProductionAlgorithmForOldestVulkanTarget(String shader) {
        var result = VulkanShaderCompiler.fragment(shader);
        assertTrue(result.spirv().length > 20);
        assertTrue(result.reflection().colorOutputs() > 0);
        assertFalse(result.reflection().descriptors().isEmpty());
    }

    @Test void preservesActualUniformPaddingAndSamplerBindings() {
        var reflection = VulkanShaderCompiler.compile("layout-test", """
                #version 450
                uniform sampler2D Source;
                layout(std140) uniform Config { float strength; vec3 color; mat4 transform; vec2 size; };
                layout(location=0) out vec4 result;
                void main() { result = texture(Source, size) * vec4(color, strength) * transform; }
                """, Shaderc.shaderc_fragment_shader).reflection();
        var block = reflection.descriptors().stream().filter(d -> d.name().equals("Config")).findFirst().orElseThrow();
        assertEquals(SpirvReflection.Kind.UNIFORM_BUFFER, block.kind());
        assertEquals(112, block.bytes());
        assertEquals(java.util.List.of(0, 16, 32, 96), block.members().stream().map(SpirvReflection.Member::offset).toList());
        assertTrue(reflection.descriptors().stream().anyMatch(d -> d.name().equals("Source")
                && d.kind() == SpirvReflection.Kind.SAMPLED_IMAGE && d.binding() != block.binding()));
    }

    @Test void fullscreenVertexDoesNotRequireMinecraftVertexFormats() {
        assertTrue(VulkanShaderCompiler.fullscreenVertex().reflection().descriptors().isEmpty());
    }

    @Test void malformedSpirvIsRejectedBeforeNativePipelineCreation() {
        assertThrows(IllegalArgumentException.class, () -> SpirvReflection.read(new byte[20]));
    }

    @Test void legacyTerrainBiasCompilesWithoutChangingUniformLayoutOrCutoutThresholds() {
        var source = """
                #version 450
                layout(binding=2) uniform sampler2D Sampler0;
                layout(binding=1) uniform UBO {
                    vec4 FogColor;
                    float FogEnvironmentalStart, FogEnvironmentalEnd;
                    float FogRenderDistanceStart, FogRenderDistanceEnd;
                    float FogSkyEnd, FogCloudsEnd;
                    float AlphaCutout;
                };
                layout(location=0) in vec2 texCoord0;
                layout(location=1) in float sphericalVertexDistance;
                layout(location=0) out vec4 fragColor;
                void main() {
                    vec4 color = texture(Sampler0, texCoord0);
                    if (color.a < AlphaCutout) discard;
                    fragColor = color;
                }
                """;
        var original = VulkanShaderCompiler.compile("terrain-original", source, Shaderc.shaderc_fragment_shader).reflection();
        String fragment = TerrainTextureDetail.patchLegacy(source);
        assertTrue(fragment.contains("layout(location=0) centroid in vec2 texCoord0;"));
        var patched = VulkanShaderCompiler.compile("terrain-biased", fragment, Shaderc.shaderc_fragment_shader).reflection();
        var before = original.descriptors().stream().filter(d -> d.kind() == SpirvReflection.Kind.UNIFORM_BUFFER).findFirst().orElseThrow();
        var after = patched.descriptors().stream().filter(d -> d.kind() == SpirvReflection.Kind.UNIFORM_BUFFER).findFirst().orElseThrow();
        assertEquals(before.bytes(), after.bytes());
        assertEquals(before.members(), after.members());
        for (int steps = -12; steps <= 4; steps++) for (float cutoff : new float[]{0, .1f, .5f, 1}) {
            float encoded = cutoff + steps * 2f;
            int decodedSteps = (int) Math.floor(encoded * .5f);
            assertEquals(steps, decodedSteps);
            assertEquals(cutoff, encoded - decodedSteps * 2f, 0.000002f);
        }
    }

    @Test void legacyOpaqueTerrainUsesCentroidWithoutAddingACutoffOrMipBias() {
        String source = """
                #version 450
                layout(early_fragment_tests) in;
                layout(binding=2) uniform sampler2D Sampler0;
                layout(location=0) in vec4 vertexColor;
                layout(location=1) in vec2 texCoord0;
                layout(location=0) out vec4 color;
                void main() { color = texture(Sampler0, texCoord0) * vertexColor; }
                """;
        String patched = TerrainTextureDetail.patchLegacy(source);
        assertEquals(source.replace("in vec2 texCoord0;", "centroid in vec2 texCoord0;"), patched);
        assertEquals(patched, TerrainTextureDetail.patchLegacy(patched));
        VulkanShaderCompiler.compile("terrain-early-z", patched, Shaderc.shaderc_fragment_shader);
        String unrelated = source.replace("layout(early_fragment_tests) in;", "");
        assertEquals(unrelated, TerrainTextureDetail.patchLegacy(unrelated));
    }

    @Test void terrainCentroidPreservesRgssAndGradientSampling() {
        String source = """
                #version 450
                layout(binding=3) uniform sampler2D Sampler0;
                layout(binding=1) uniform UBO { vec2 TexelSize; int UseRgss; };
                layout (location = 1) in vec2 texCoord0;
                layout(location=0) out vec4 color;
                void main() {
                    color = UseRgss == 1 ? textureLod(Sampler0, texCoord0 + 0.25 * TexelSize, 0.0)
                        : textureGrad(Sampler0, texCoord0, dFdx(texCoord0), dFdy(texCoord0));
                }
                """;
        String patched = TerrainTextureDetail.patch(source);
        assertTrue(patched.contains("layout (location = 1) centroid in vec2 texCoord0;"));
        assertTrue(patched.contains("(UseRgss & 1) == 1"));
        assertEquals(patched, TerrainTextureDetail.patch(patched));
        VulkanShaderCompiler.compile("terrain-rgss", patched, Shaderc.shaderc_fragment_shader);
    }

    @Test void classicTerrainAddsBiasAfterTheOriginalFogFieldsAndPreservesCutout() {
        var source = """
                #version 450
                layout(binding=2) uniform sampler2D Sampler0;
                layout(binding=1) uniform UBO {
                    vec4 ColorModulator;
                    vec4 FogColor;
                    float FogStart;
                    float FogEnd;
                };
                layout(location=0) in vec2 texCoord0;
                layout(location=0) out vec4 fragColor;
                void main() {
                    vec4 color = texture(Sampler0, texCoord0) * ColorModulator;
                    if (color.a < 0.5) discard;
                    fragColor = color;
                }
                """;
        var patched = TerrainTextureDetail.patchClassic(source);
        assertTrue(patched.contains("layout(location=0) centroid in vec2 texCoord0;"));
        var reflection = VulkanShaderCompiler.compile("classic-terrain-biased", patched,
                Shaderc.shaderc_fragment_shader).reflection();
        var block = reflection.descriptors().stream()
                .filter(d -> d.kind() == SpirvReflection.Kind.UNIFORM_BUFFER).findFirst().orElseThrow();
        assertEquals(java.util.List.of(0, 16, 32, 36, 40),
                block.members().stream().map(SpirvReflection.Member::offset).toList());
        assertTrue(patched.contains("if (color.a < 0.5) discard;"));
        assertEquals(patched, TerrainTextureDetail.patchClassic(patched));
    }
}
