package org.betterLostItems.salts_anti_aliasing.vulkanmod.mixin;

import net.vulkanmod.render.chunk.AreaBuffer;
import net.vulkanmod.vulkan.Vulkan;
import net.vulkanmod.vulkan.queue.GraphicsQueue;
import net.vulkanmod.vulkan.queue.TransferQueue;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.ArenaTransfers;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Keep synchronous arena growth on the same queue family as uploads and draws. */
@Mixin(value = AreaBuffer.class, remap = false)
abstract class AreaRelocationMixin {
    @Redirect(method = "reallocate", at = @At(value = "INVOKE", target =
            "Lnet/vulkanmod/vulkan/queue/TransferQueue;uploadBufferImmediate(JJJJJ)V"), require = 1)
    private void salts$relocate(TransferQueue ignored, long source, long sourceOffset,
                                long destination, long destinationOffset, long bytes) {
        var graphics = GraphicsQueue.getInstance();
        synchronized (graphics) {
            var slot = graphics.beginCommands();
            ArenaTransfers.relocate(Vulkan.getGraphicsQueue(), slot.getHandle(), slot.getFence(),
                    source, sourceOffset, destination, destinationOffset, bytes);
            slot.reset();
        }
    }
}
