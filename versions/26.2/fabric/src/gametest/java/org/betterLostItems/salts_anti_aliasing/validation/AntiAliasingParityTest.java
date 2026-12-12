package org.betterLostItems.salts_anti_aliasing.validation;

import com.mojang.blaze3d.textures.GpuTextureView;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.MsaaSampleLevel;
import org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanHandAaController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanMsaaState;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneFsrController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanSceneMsaaController;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntime;
import org.betterLostItems.salts_anti_aliasing.client.gui.AntiAliasingConfigScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.input.MouseButtonInfo;
import net.minecraft.network.chat.Component;

/** Runs only in Loom's separate gametest mod, never in the distributable jar. */
public final class AntiAliasingParityTest implements FabricClientGameTest {
    private static boolean sampledSceneColor;
    private static boolean sampledSceneDepth;

    @Override
    public void runTest(ClientGameTestContext context) {
        context.runOnClient(client -> {
            SaltsAntiAliasingClient.runtime().editSettings(config -> {
                config.mode = AntiAliasingMode.OFF;
                config.recordMetrics = true;
            });
            if (!SaltsAntiAliasingClient.runtime().isVulkanActive()) throw new AssertionError("Vulkan backend required");
        });
        try (var world = context.worldBuilder().create()) {
            world.getServer().runCommand("gamemode creative @a");
            world.getServer().runCommand("time set noon");
            world.getServer().runCommand("fill -8 -60 5 8 -57 6 minecraft:stone_bricks");
            world.getServer().runCommand("fill -5 -56 5 5 -56 5 minecraft:oak_leaves");
            world.getServer().runCommand("summon minecraft:armor_stand 0 -56 3");
            world.getServer().runCommand("tp @a 0 -56 -3 0 12");
            world.getServer().runCommand("give @a minecraft:diamond_sword");
            context.waitTicks(80);
            for (AntiAliasingMode mode : AntiAliasingMode.implementedModes()) {
                context.runOnClient(client -> {
                    SaltsAntiAliasingClient.runtime().editSettings(config -> {
                        config.mode = mode;
                        config.tuning.upscalerHandAa = RenderTuning.HandAa.MSAA_4X;
                        config.tuning.mipBiasMode = RenderTuning.MipBiasMode.AUTOMATIC;
                    });
                    SaltsAntiAliasingClient.runtime().retryRendering();
                });
                context.waitTicks(30);
                // An incorrect depth flag used to recreate every color-only FSR target every frame.
                var motionImage = mode.usesFsrQualityControl() ? context.computeOnClient(client -> {
                    var target = VulkanSceneFsrController.instance().motionTarget();
                    if (target == null || target.getDepthTexture() != null || target.getColorTexture() == null) {
                        throw new AssertionError(mode + " requires a color-only motion target");
                    }
                    return target.getColorTexture();
                }) : null;
                world.getServer().runCommand("particle minecraft:flame 1 -54 3 0.1 0.1 0.1 0.01 40 force");
                context.runOnClient(client -> client.player.setYRot(3.0f));
                context.waitTicks(30);
                context.runOnClient(client -> {
                    var runtime = SaltsAntiAliasingClient.runtime();
                    String health = RenderingHealth.describe(mode);
                    System.out.println("SALTS_GPU_VALIDATION " + mode + " | " + health);
                    if (runtime.activeMode() != mode || health.contains("fallback:") || health.endsWith("preparing")) {
                        throw new AssertionError(mode + " did not render: " + health);
                    }
                    if (mode.usesDedicatedUpscalePass() && VulkanHandAaController.instance().allocatedSamples() < 2) {
                        throw new AssertionError(mode + " did not allocate the requested hand AA target");
                    }
                    if (motionImage != null && VulkanSceneFsrController.instance().motionTarget().getColorTexture() != motionImage) {
                        throw new AssertionError(mode + " replaced a reusable FSR motion image at a fixed resolution");
                    }
                    if (mode.usesFsrFrameGeneration()) {
                        var fsr = FsrRuntime.instance();
                        System.out.println("SALTS_GPU_FG game=" + fsr.renderedPresentCount()
                                + " display=" + fsr.frameGenerationPresentCount()
                                + " confirmed=" + fsr.isFrameGenerationOutputConfirmed());
                        if (!fsr.isFrameGenerationOutputConfirmed()) throw new AssertionError("No generated frames confirmed");
                    }
                });
                context.takeScreenshot("salts-26.2-" + mode.name().toLowerCase(java.util.Locale.ROOT));
                if (mode == AntiAliasingMode.MSAA) {
                    verifyImprovedTransparency(context);
                    verifyMsaaVideoSettings(context);
                }
            }
            context.setScreen(() -> new VideoSettingsScreen(null, Minecraft.getInstance(), Minecraft.getInstance().options));
            // Fabric's button helper visits layouts but not entries nested inside OptionsList.
            context.runOnClient(client -> {
                if (!openSettings(client.gui.screen())) throw new AssertionError("AA settings entry missing from video options");
            });
            context.waitForScreen(AntiAliasingConfigScreen.class);
            context.takeScreenshot("salts-26.2-settings");
            context.setScreen(() -> null);
            context.waitTicks(10);
        }
        try {
            java.nio.file.Files.writeString(java.nio.file.Path.of("salts-validation-result.json"),
                    "{\"status\":\"PASS\",\"minecraft\":\"26.2\"}\n");
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static void verifyImprovedTransparency(ClientGameTestContext context) {
        boolean previous = context.computeOnClient(client -> {
            sampledSceneColor = sampledSceneDepth = false;
            boolean enabled = client.options.improvedTransparency().get();
            client.options.improvedTransparency().set(true);
            return enabled;
        });
        try {
            context.waitTicks(20);
            context.runOnClient(client -> {
                if (!client.gameRenderer.gameRenderState().useShaderTransparency()
                        || !sampledSceneColor || !sampledSceneDepth) {
                    throw new AssertionError("Improved Transparency must sample resolved MSAA color and depth");
                }
            });
        } finally {
            context.runOnClient(client -> client.options.improvedTransparency().set(previous));
        }
    }

    public static void checkSceneSampler(String name, GpuTextureView view) {
        var scene = VulkanSceneMsaaController.instance().overrideMainTarget();
        if (scene == null) return;
        if (VulkanMsaaState.sampleCount(scene.getColorTextureView()) <= 1
                || view == null || VulkanMsaaState.sampleCount(view) != 1) {
            throw new AssertionError(name + " requires a single-sample view of the multisampled scene");
        }
        if ("MainSampler".equals(name)) sampledSceneColor = true;
        if ("MainDepthSampler".equals(name)) sampledSceneDepth = true;
    }

    private static void verifyMsaaVideoSettings(ClientGameTestContext context) {
        var previous = context.computeOnClient(client -> SaltsAntiAliasingClient.runtime().configSnapshot());
        try {
            context.runOnClient(client -> SaltsAntiAliasingClient.runtime().editSettings(config -> {
                config.msaaSampleLevel = MsaaSampleLevel.X16;
                config.sharpenStrength = 0.25f;
            }));
            context.waitTicks(5);
            // Sodium replaces the Options button's destination. Constructing the vanilla screen bypasses it.
            context.setScreen(() -> new OptionsScreen(null, Minecraft.getInstance().options, true));
            context.clickScreenButton("options.video");
            context.waitTicks(10);
            context.runOnClient(client -> {
                String expected = FabricLoader.getInstance().isModLoaded("sodium")
                        ? "net.caffeinemc.mods.sodium.client.gui.VideoSettingsScreen"
                        : VideoSettingsScreen.class.getName();
                var screen = client.gui.screen();
                if (screen == null || !expected.equals(screen.getClass().getName()))
                    throw new AssertionError("Expected " + expected + ", got " + screen);
                var msaa = VulkanSceneMsaaController.instance();
                if (msaa.resolvedSamples() <= 1 || msaa.overrideMainTarget() != null)
                    throw new AssertionError("World MSAA must resolve before Video Settings renders");
                System.out.println("SALTS_GPU_MSAA_MENU " + expected + " 16x requested, " + msaa.resolvedSamples() + "x resolved");
            });
        } finally {
            context.setScreen(() -> null);
            context.runOnClient(client -> SaltsAntiAliasingClient.runtime().editSettings(config -> {
                config.msaaSampleLevel = previous.msaaSampleLevel;
                config.sharpenStrength = previous.sharpenStrength;
            }));
        }
    }

    private static boolean openSettings(GuiEventListener listener) {
        if (listener instanceof Button button && button.getMessage().getString().equals(
                Component.translatable("screen.salts_anti_aliasing.config").getString())) {
            if (!button.active) throw new AssertionError("AA settings disabled on Vulkan");
            button.onPress(new MouseButtonInfo(0, 0));
            return true;
        }
        if (listener instanceof ContainerEventHandler container) {
            for (GuiEventListener child : container.children()) if (openSettings(child)) return true;
        }
        return false;
    }
}
