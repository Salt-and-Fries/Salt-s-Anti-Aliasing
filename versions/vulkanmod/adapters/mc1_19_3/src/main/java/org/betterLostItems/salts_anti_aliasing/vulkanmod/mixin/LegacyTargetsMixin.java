package org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin;
import com.mojang.blaze3d.pipeline.RenderTarget;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.VulkanContext;
import net.vulkanmod.vulkan.Vulkan;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.legacy.*;
/** Supply real attachments for the texture-target path omitted by this VulkanMod release. */
@Mixin(value = RenderTarget.class, priority = 1100)
abstract class LegacyTargetsMixin implements LegacyTargetAccess {
    @Shadow public int width, height, viewWidth, viewHeight;
    @Unique private LegacyFramebuffer salts$target;
    public LegacyFramebuffer salts$framebuffer() { return salts$target; }
    @Inject(method = {"createBuffers", "resize"}, at = @At("HEAD"), cancellable = true)
    private void salts$create(int width, int height, boolean osx, CallbackInfo ci) {
        if ((Object) this instanceof com.mojang.blaze3d.pipeline.MainTarget) {
            this.width = this.viewWidth = width; this.height = this.viewHeight = height;
            ci.cancel();
            return;
        }
        // Leave other mods' targets under their own framebuffer integration.
        if (!SaltsVulkanModClient.creatingScene() && salts$target == null) return;
        if (salts$target != null) salts$release();
        salts$target = new LegacyFramebuffer(new VulkanContext(Vulkan.getDevice(), Vulkan.getAllocator()),
                width, height, org.lwjgl.vulkan.VK10.VK_FORMAT_R8G8B8A8_UNORM, VulkanWindowAccessor.salts$depthFormat());
        this.width = this.viewWidth = width;
        this.height = this.viewHeight = height;
        ci.cancel();
    }

    @Unique private void salts$release() {
        VulkanContext.check(VulkanContext.waitIdle(Vulkan.getDevice()), "Wait for legacy target");
        var retire = salts$target;
        salts$target = null;
        retire.close();
    }

    @Inject(method = "destroyBuffers", at = @At("HEAD"), cancellable = true)
    private void salts$destroy(CallbackInfo ci) {
        if (salts$target == null) return;
        salts$release();
        ci.cancel();
    }

    @Inject(method = "bindWrite", at = @At("HEAD"), cancellable = true)
    private void salts$bind(boolean viewport, CallbackInfo ci) {
        if (salts$target == null) return;
        LegacyRenderer.getInstance().beginRendering(null, salts$target);
        if (viewport) {
            LegacyRenderer.setViewport(0, 0, width, height);
            LegacyRenderer.setScissor(0, 0, width, height);
        }
        ci.cancel();
    }
}
