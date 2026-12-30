package org.betterLostItems.salts_anti_aliasing.validation;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.NativeVulkanSetup;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.VulkanSurfaceUsage;

import static org.lwjgl.vulkan.VK10.*;

/** Test-only capability subtraction for the two originally classic Drawer releases. */
public final class ClassicCapabilities {
    public static final int MISSING = switch (System.getenv().getOrDefault("SALTS_TEST_CLASSIC_MISSING", "")) {
        case "" -> 0;
        case "SAMPLED" -> VK_IMAGE_USAGE_SAMPLED_BIT;
        case "TRANSFER_SRC" -> VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        case "TRANSFER_DST" -> VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        default -> throw new IllegalArgumentException("Expected SAMPLED, TRANSFER_SRC or TRANSFER_DST");
    };
    private static int surfaceChecks;

    private ClassicCapabilities() {}

    public static void surface(VulkanSurfaceUsage result) {
        if (MISSING == 0) return;
        if ((result.flags() & MISSING) != 0 || result.frameGeneration())
            throw new AssertionError("Restricted surface granted unsupported usage");
        surfaceChecks++;
    }

    static void checkDevice() {
        if (MISSING != 0 && (surfaceChecks == 0 || NativeVulkanSetup.dynamicRenderingEnabled()))
            throw new AssertionError("Classic-only capability mask was not exercised");
    }

    static void checkHand(LegacyContext context) {
        if (MISSING == 0) return;
        long previous = RenderingHealth.lastFrame().generation();
        context.runOnClient(client -> SaltsVulkanModClient.configure(c -> {
            c.mode = AntiAliasingMode.FSR1_UPSCALE;
            c.tuning.upscalerHandAa = RenderTuning.HandAa.MSAA_4X;
        }));
        context.waitTicks(12);
        context.runOnClient(client -> {
            checkDevice();
            var rendered = RenderingHealth.lastFrame();
            if (rendered.generation() <= previous || !rendered.success()
                    || rendered.effective() != AntiAliasingMode.FSR1_UPSCALE
                    || !rendered.secondaryFailure().contains("Hand AA requires dynamic rendering")
                    || SaltsVulkanModClient.handMultisamplePasses() != 0)
                throw new AssertionError("Hand fallback disturbed the world render: " + rendered);
            System.out.println("SALTS_CLASSIC_VALIDATED missing=" + MISSING + " checks=" + surfaceChecks
                    + " handFallback=" + rendered.generation());
        });
    }
}
