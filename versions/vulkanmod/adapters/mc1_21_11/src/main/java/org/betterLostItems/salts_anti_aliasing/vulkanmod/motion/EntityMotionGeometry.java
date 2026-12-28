package org.betterLostItems.salts_anti_aliasing.vulkanmod.motion;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;

public final class EntityMotionGeometry extends EntityMotionCapture {
    static TaggedSubmit identity(Object submit) {
        TaggedSubmit tagged = SUBMISSIONS.get(submit);
        if (tagged == null
                && submit instanceof net.minecraft.client.renderer.SubmitNodeStorage.MovingBlockSubmit block
                && block.movingBlockRenderState() instanceof EntityTemporalState state
                && state.saltsAntiAliasing$entityId() >= 0) {
            tagged = new TaggedSubmit(state.saltsAntiAliasing$entityId(), 0);
        }
        return tagged;
    }

    static int primitive(Object type) {
        if (type instanceof net.minecraft.client.renderer.rendertype.RenderType layer) {
            return switch (layer.mode()) {
                case QUADS -> 4;
                case TRIANGLES -> 3;
                default -> 0;
            };
        }
        return 4;
    }

    public static VertexConsumer capture(
            net.minecraft.client.renderer.SubmitNodeStorage.ModelSubmit<?> submit, Object renderType, VertexConsumer delegate) {
        if (!accepting) return delegate;
        Object identity = null;
        if (submit.state() instanceof EntityRenderState state
                && state instanceof EntityTemporalState temporal
                && temporal.saltsAntiAliasing$entityId() >= 0)
            identity = Integer.valueOf(temporal.saltsAntiAliasing$entityId());
        else if (SUBMISSIONS.containsKey(submit)) identity = SUBMISSIONS.get(submit).identity();
        return captureModel(identity, submit.model(), renderType, delegate);
    }
}
