package org.betterLostItems.salts_anti_aliasing.vulkanmod.motion;

public final class EntityMotionGeometry extends EntityMotionCapture {
    static TaggedSubmit identity(Object submit) {
        TaggedSubmit tagged = SUBMISSIONS.get(submit);
        return tagged;
    }

    static int primitive(Object type) {
        if (type instanceof net.minecraft.client.renderer.RenderType layer) {
            return switch (layer.mode()) {
                case QUADS -> 4;
                case TRIANGLES -> 3;
                default -> 0;
            };
        }
        return 4;
    }
}
