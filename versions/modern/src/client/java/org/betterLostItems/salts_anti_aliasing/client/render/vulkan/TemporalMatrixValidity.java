package org.betterLostItems.salts_anti_aliasing.client.render.vulkan;

import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;

/** Reject startup/transition camera matrices before inverse projection or native evaluation. */
final class TemporalMatrixValidity {
    private TemporalMatrixValidity() {}
    static boolean usableCamera(CameraRenderState camera) {
        return camera != null && usablePose(camera.pos, camera.xRot, camera.yRot)
                && Float.isFinite(camera.depthFar)
                && camera.projectionMatrix != null && Float.isFinite(camera.projectionMatrix.m11())
                && usable(camera.viewRotationMatrix);
    }

    static boolean usablePose(Vec3 position, float pitch, float yaw) {
        return position != null && Double.isFinite(position.x) && Double.isFinite(position.y)
                && Double.isFinite(position.z) && Float.isFinite(pitch) && Float.isFinite(yaw);
    }

    static boolean usable(Matrix4fc matrix) {
        if (matrix == null || !matrix.isFinite()) return false;
        float determinant = matrix.determinant();
        return Float.isFinite(determinant) && Math.abs(determinant) > 1.0e-12f;
    }
}
