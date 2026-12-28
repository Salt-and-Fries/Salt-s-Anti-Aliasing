package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SgsrSkyTest {
    @Test void translationAffectsOnlySolids() {
        var camera = new Matrix4f().perspective(1.2f, 1.7f, 512, .05f, true);
        var current = camera.get(new float[16]);
        var previous = camera.translate(2f, 0f, 0f).get(new float[16]);
        var sky = SgsrTemporalParameters.skyClipToPrevious(current, previous, new float[]{-2,0,0});
        var solid = SgsrTemporalParameters.clipToPrevious(current, previous);
        var ray = sky.transform(new Vector4f(.25f,0,1,1));
        assertEquals(.25, ray.x/ray.w, 1e-5);
        var point = solid.transform(new Vector4f(.25f,0,.5f,1));
        assertNotEquals(.25, point.x/point.w, .01);
        assertEquals(192, SgsrTemporalParameters.UNIFORM_BYTES);
    }
}
