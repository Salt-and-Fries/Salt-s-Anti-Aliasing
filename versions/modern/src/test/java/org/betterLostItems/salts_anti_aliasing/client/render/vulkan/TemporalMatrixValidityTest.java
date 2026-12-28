package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class TemporalMatrixValidityTest {
    @Test void invalidCameraCoordinatesCannotEnterHistory() {
        var origin = net.minecraft.world.phys.Vec3.ZERO;
        assertTrue(TemporalMatrixValidity.usablePose(origin, 0, 0));
        assertFalse(TemporalMatrixValidity.usablePose(null, 0, 0));
        assertFalse(TemporalMatrixValidity.usablePose(origin, Float.NaN, 0));
        assertFalse(TemporalMatrixValidity.usablePose(origin, 0, Float.POSITIVE_INFINITY));
        for (double bad : new double[]{Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY}) {
            assertFalse(TemporalMatrixValidity.usablePose(new net.minecraft.world.phys.Vec3(bad, 1, 2), 0, 0));
            assertFalse(TemporalMatrixValidity.usablePose(new net.minecraft.world.phys.Vec3(1, bad, 2), 0, 0));
            assertFalse(TemporalMatrixValidity.usablePose(new net.minecraft.world.phys.Vec3(1, 2, bad), 0, 0));
        }
    }

    @Test void rejectsZeroAndNonfiniteProjectionButAcceptsReverseZ() {
        assertFalse(TemporalMatrixValidity.usable(new Matrix4f().zero()));
        assertFalse(TemporalMatrixValidity.usable(new Matrix4f().m11(Float.NaN)));
        assertFalse(TemporalMatrixValidity.usable(new Matrix4f().m00(Float.POSITIVE_INFINITY)));
        assertTrue(TemporalMatrixValidity.usable(new Matrix4f().setPerspective(1.2f, 16f/9, 2048, .05f, true)));
    }
}
