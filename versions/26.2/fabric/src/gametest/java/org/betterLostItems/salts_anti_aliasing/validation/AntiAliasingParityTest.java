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
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import org.betterLostItems.salts_anti_aliasing.mixin.client.GpuDeviceAccessor;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanOwnedTargetMemory;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanPassResources;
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
        var completed = new com.google.gson.JsonArray();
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
                record Start(long generation, long handResolves) {}
                var before = context.computeOnClient(client -> {
                    var start = new Start(RenderingHealth.lastFrame().generation(),
                            VulkanHandAaController.instance().completedResolves());
                    SaltsAntiAliasingClient.runtime().editSettings(config -> {
                        config.mode = mode;
                        config.tuning.upscalerHandAa = RenderTuning.HandAa.MSAA_4X;
                        config.tuning.mipBiasMode = RenderTuning.MipBiasMode.AUTOMATIC;
                    });
                    SaltsAntiAliasingClient.runtime().retryRendering();
                    return start;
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
                    var outcome = RenderingHealth.lastFrame();
                    if (outcome.generation() <= before.generation() || outcome.requested() != mode
                            || outcome.effective() != mode || !outcome.success() || !outcome.secondaryFailure().isEmpty())
                        throw new AssertionError("Expected a new completed " + mode + " frame, got " + outcome);
                    if (mode.usesDedicatedUpscalePass() && VulkanHandAaController.instance().completedResolves() <= before.handResolves())
                        throw new AssertionError("No hand resolve during " + mode);
                    var entry = new com.google.gson.JsonObject();
                    entry.addProperty("mode", mode.name());
                    entry.addProperty("generation", outcome.generation());
                    entry.addProperty("samples", outcome.samples());
                    entry.addProperty("inputWidth", outcome.width());
                    entry.addProperty("inputHeight", outcome.height());
                    entry.addProperty("outputWidth", outcome.outputWidth());
                    entry.addProperty("outputHeight", outcome.outputHeight());
                    completed.add(entry);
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
                if (mode == AntiAliasingMode.SMAA) WorldChecks.verifyZeroStepSmaa(context);
                if (mode == AntiAliasingMode.MSAA) {
                    verifyImprovedTransparency(context);
                    verifyMsaaVideoSettings(context);
                }
                if (mode.usesFsrFrameGeneration()) WorldChecks.verifyRejectedProxyRecovery(context, world.getServer());
                if (Boolean.getBoolean("salts.validateRetirement")) {
                    boolean ownsTargets = mode.usesDedicatedUpscalePass() || mode == AntiAliasingMode.MSAA
                            || mode == AntiAliasingMode.TAA || mode == AntiAliasingMode.SSAA;
                    long retired = context.computeOnClient(client -> {
                        var backend = ((GpuDeviceAccessor) RenderSystem.getDevice()).saltsAntiAliasing$backend();
                        long bytes = VulkanOwnedTargetMemory.totalBytes();
                        if (bytes == 0 && ownsTargets)
                            throw new AssertionError("No scene to retire for " + mode);
                        // No menu or intervening inactive frame. Exercise the actual device-close owner.
                        VulkanPassResources.release((VulkanDevice) backend);
                        if (VulkanOwnedTargetMemory.totalBytes() != 0)
                            throw new AssertionError("Leaked scene resources in " + mode);
                        System.out.println("SALTS_RETIRED " + mode + " bytes=" + bytes);
                        return RenderingHealth.lastFrame().generation();
                    });
                    context.waitTicks(12);
                    context.runOnClient(client -> {
                        var resumed = RenderingHealth.lastFrame();
                        if (resumed.generation() <= retired || !resumed.success() || resumed.effective() != mode
                                || !resumed.secondaryFailure().isEmpty()
                                || (ownsTargets && VulkanOwnedTargetMemory.totalBytes() == 0))
                            throw new AssertionError("Failed to resume after retirement " + resumed);
                    });
                }
            }
            context.runOnClient(client -> SaltsAntiAliasingClient.runtime().toggleDebugViews());
            context.waitTicks(40);
            context.runOnClient(client -> {
                var runtime = SaltsAntiAliasingClient.runtime();
                if (runtime.edgeDebugStats().edgeCoverage() <= 0)
                    throw new AssertionError("No edge analysis of the high-contrast world");
            });
            WorldChecks.verifyEdges(context);
            context.runOnClient(client -> SaltsAntiAliasingClient.runtime().toggleDebugViews());
            if (Boolean.getBoolean("salts.validatePanorama")) {
                context.waitTicks(10);
                WorldChecks.verifyPanorama(context);
            }
            context.setScreen(() -> new VideoSettingsScreen(null, Minecraft.getInstance(), Minecraft.getInstance().options));
            // Fabric's button helper visits layouts but not entries nested inside OptionsList.
            context.runOnClient(client -> {
                if (!openSettings(client.gui.screen())) throw new AssertionError("AA settings entry missing from video options");
            });
            context.waitForScreen(AntiAliasingConfigScreen.class);
            MenuChecks.verify(context);
            context.takeScreenshot("salts-26.2-settings");
            context.setScreen(() -> null);
            context.waitTicks(10);
        }
        try {
            var result = new com.google.gson.JsonObject();
            result.addProperty("status", "PASS");
            result.addProperty("minecraft", "26.2");
            result.addProperty("runId", System.getenv("SALTS_VULKANMOD_RUN_ID"));
            result.addProperty("deviceValidated", true);
            result.add("skipped", new com.google.gson.JsonArray());
            result.add("completed", completed);
            java.nio.file.Files.writeString(java.nio.file.Path.of("salts-validation-result.json"), result.toString());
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
            context.runOnClient(client -> {
                var runtime = SaltsAntiAliasingClient.runtime();
                runtime.setMsaaSampleLevel(MsaaSampleLevel.X16);
                runtime.setSharpenStrength(.2f);
                runtime.setSharpenStrength(.25f);
                if (runtime.sharpenStrength() != .25f || runtime.msaaSampleLevel() != MsaaSampleLevel.X16)
                    throw new AssertionError("Slider previews did not reach the runtime");
            });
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
                int wanted = Integer.highestOneBit(VulkanSceneMsaaController.spatialSampleMask() & 31);
                if (wanted <= 1 || msaa.resolvedSamples() != wanted || msaa.overrideMainTarget() != null)
                    throw new AssertionError("Expected " + wanted + "x world MSAA before Video Settings, got " + msaa.resolvedSamples());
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
