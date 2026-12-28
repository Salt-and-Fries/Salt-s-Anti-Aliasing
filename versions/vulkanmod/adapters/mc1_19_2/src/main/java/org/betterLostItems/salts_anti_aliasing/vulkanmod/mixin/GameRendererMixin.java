package org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin;

import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;
import com.mojang.math.Matrix4f;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.LegacyMatrices;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
    @Shadow @Final private Camera mainCamera;
    @Shadow @Final private Minecraft minecraft;
    @Shadow public abstract float getDepthFar();

    @com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod(method = "renderLevel")
    private void salts$viewScope(float tick, long deadline, com.mojang.blaze3d.vertex.PoseStack pose,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        SaltsVulkanModClient.enterView();
        try { original.call(tick, deadline, pose); }
        finally { SaltsVulkanModClient.exitView(); }
    }

    // Only the main render invocation may consume the acquired frame. Panorama faces call renderLevel directly.
    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "render", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/GameRenderer;renderLevel(FJLcom/mojang/blaze3d/vertex/PoseStack;)V"))
    private void salts$mainView(GameRenderer renderer, float tick, long deadline, com.mojang.blaze3d.vertex.PoseStack pose,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        SaltsVulkanModClient.renderMainWorld(() -> original.call(renderer, tick, deadline, pose));
    }

    @Shadow public abstract void resetProjectionMatrix(Matrix4f projection);

    @com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation(method = "renderLevel", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/LevelRenderer;renderLevel(Lcom/mojang/blaze3d/vertex/PoseStack;FJZLnet/minecraft/client/Camera;Lnet/minecraft/client/renderer/GameRenderer;Lnet/minecraft/client/renderer/LightTexture;Lcom/mojang/math/Matrix4f;)V"))
    private void salts$world(net.minecraft.client.renderer.LevelRenderer renderer, com.mojang.blaze3d.vertex.PoseStack pose,
            float tick, long deadline, boolean outline, Camera camera, GameRenderer gameRenderer,
            net.minecraft.client.renderer.LightTexture light, Matrix4f projection,
            com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> original) {
        if (SaltsVulkanModClient.temporalActive()) {
            var position = camera.getPosition();
            var temporal = SaltsVulkanModClient.temporal();
            temporal.depthRange(.05f, getDepthFar());
            // Camera.setup runs after the old projection upload. Capture at the world
            // call so camera history and the rendered pose belong to the same frame.
            var view = LegacyMatrices.read(pose.last().pose());
            var nativeProjection = LegacyMatrices.read(projection);
            org.betterLostItems.salts_anti_aliasing.vulkanmod.motion.WorldViewSpace.capture(view);
            LegacyMatrices.write(projection, temporal.capture(nativeProjection, view, position.x, position.y, position.z,
                    camera.getXRot(), camera.getYRot(), 2f * (float) Math.atan(1f / Math.abs(nativeProjection.m11()))));
            resetProjectionMatrix(projection);
        }
        original.call(renderer, pose, tick, deadline, outline, camera, gameRenderer, light, projection);
        SaltsVulkanModClient.afterWorld();
    }

    @Inject(method = "renderItemInHand", at = @At("HEAD"))
    private void salts$beginHand(CallbackInfo info) { SaltsVulkanModClient.beginHand(); }
    @Inject(method = "renderItemInHand", at = @At("RETURN"))
    private void salts$resolveHand(CallbackInfo info) { SaltsVulkanModClient.endHand(); }

    @Unique private long salts$renderStart;
    @Inject(method = "render", at = @At("HEAD"))
    private void salts$frameStart(CallbackInfo info) { salts$renderStart = System.nanoTime(); }
    @Inject(method = "render", at = @At("TAIL"))
    private void salts$metrics(float tick, long frameTime, boolean world, CallbackInfo info) {
        var runtime = org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient.runtimeOrNull();
        if (runtime != null && world && minecraft.level != null) {
            var timer = minecraft.getFrameTimer();
            long duration = timer.getLog()[Math.floorMod(timer.getLogEnd() - 1, timer.getLog().length)];
            // Before the timer's first completed frame, use the measured render duration.
            if (duration <= 0) duration = Math.max(1, System.nanoTime() - salts$renderStart);
            runtime.recordRenderedFrame(duration, MinecraftMetricsAccessor.salts$fps());
        }
    }
}
