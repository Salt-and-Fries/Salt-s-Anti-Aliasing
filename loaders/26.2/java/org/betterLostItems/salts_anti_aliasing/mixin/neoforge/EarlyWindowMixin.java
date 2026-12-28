package org.betterLostItems.salts_anti_aliasing.mixin.neoforge;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.GpuBackend;
import com.mojang.blaze3d.vulkan.VulkanBackend;
import net.neoforged.fml.loading.EarlyLoadingScreenController;
import org.lwjgl.glfw.GLFW;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(Window.class)
abstract class EarlyWindowMixin {
    // NeoForge 26.2 hands Minecraft an existing OpenGL window even when the user
    // selected Vulkan. GLFW requires GLFW_NO_API at creation for Vulkan surfaces.
    @Redirect(method = "createGlfwWindow", at = @At(value = "INVOKE", target =
            "Lnet/neoforged/fml/loading/EarlyLoadingScreenController;takeOverGlfwWindow()J"), require = 0)
    private static long salts$takeWindow(EarlyLoadingScreenController controller, int width, int height,
                                          String title, long monitor, GpuBackend backend) {
        long window = controller.takeOverGlfwWindow();
        if (!(backend instanceof VulkanBackend) || window == 0 ||
                GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_CLIENT_API) == GLFW.GLFW_NO_API) return window;
        // The loader still schedules periodic GL redraws after takeover. Dispose
        // their renderer while its original context is current, before releasing it.
        if (controller instanceof net.neoforged.fml.earlydisplay.DisplayWindow display) {
            org.lwjgl.opengl.GL.createCapabilities();
            try { display.close(); }
            finally { org.lwjgl.opengl.GL.setCapabilities(null); }
        }
        if (GLFW.glfwGetCurrentContext() == window) GLFW.glfwMakeContextCurrent(0);
        GLFW.glfwDestroyWindow(window);
        backend.setWindowHints();
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        return GLFW.glfwCreateWindow(width, height, title, monitor, 0);
    }
}
