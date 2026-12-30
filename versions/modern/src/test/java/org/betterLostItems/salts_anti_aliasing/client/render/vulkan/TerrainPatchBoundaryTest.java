package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainPatchBoundaryTest {
    @Test void rejectsAdditionalAndUnknownSamplers() {
        String shader = "#version 460\nuniform sampler2D Sampler0;\n#include <minecraft:texture_sampling.glsl>\n";
        String other = shader + "uniform sampler2D Lightmap;\n";
        assertEquals(other, TextureDetailShaderPatch.patch(other));
        String unknown = shader.replace("Sampler0", "Custom");
        assertEquals(unknown, TextureDetailShaderPatch.patch(unknown));
        String patched = TextureDetailShaderPatch.patch(shader);
        assertTrue(patched.indexOf("#undef textureGrad") > patched.indexOf("#include"));
        assertEquals(patched, TextureDetailShaderPatch.patch(patched));
    }

    @Test void preservesOverloadsAndUnknownArguments() {
        String shader = "#version 460\nuniform sampler2D u_BlockTex;\ntextureLod(source, sampleUV, customLod);\n";
        assertEquals(shader, TextureDetailShaderPatch.patch(shader));
    }
}
