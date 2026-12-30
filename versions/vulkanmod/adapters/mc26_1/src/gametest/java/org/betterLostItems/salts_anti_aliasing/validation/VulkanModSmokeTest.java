package org.betterLostItems.salts_anti_aliasing.validation;

import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.state.level.ParticlesRenderState;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.motion.ParticleMotionGeometry;
import org.joml.Matrix4f;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;

/** Development smoke test; this does not yet certify the full feature-parity matrix. */
public final class VulkanModSmokeTest implements FabricClientGameTest {
    @Override public void runTest(ClientGameTestContext context) {
        var run = new ValidationRun();
        context.runOnClient(client -> run.begin(AntiAliasingMode.OFF));
        context.runOnClient(client -> SaltsVulkanModClient.configure(c -> c.recordMetrics = true));
        try (var world = context.worldBuilder().create()) {
            world.getServer().runCommand("gamemode creative @a");
            world.getServer().runCommand("time set noon");
            world.getServer().runCommand("fill -8 -60 5 8 -57 6 minecraft:stone_bricks");
            world.getServer().runCommand("fill -2 -60 3 0 -57 3 minecraft:blue_stained_glass");
            world.getServer().runCommand("summon minecraft:cow 2 -60 1 {NoAI:1b,Silent:1b,PersistenceRequired:1b,Tags:[\"salts_motion\"]}");
            world.getServer().runCommand("summon minecraft:item -3 -59 2 {Item:{id:\"minecraft:diamond_sword\",count:1},NoGravity:1b,Tags:[\"salts_motion\"]}");
            world.getServer().runCommand("summon minecraft:falling_block 4 -59 2 {BlockState:{Name:\"minecraft:gravel\"},NoGravity:1b,Time:-10000,Tags:[\"salts_motion\"]}");
            world.getServer().runCommand("tp @a 0 -56 -3 0 12");
            context.waitTicks(80);
            context.runOnClient(client -> AcquisitionProbe.arm());
            context.waitTicks(4);
            context.runOnClient(client -> AcquisitionProbe.verify());
            var scenario = new ValidationScenario(action -> context.runOnClient(action::accept), context::waitTicks,
                    predicate -> context.waitFor(predicate::test), (predicate, ticks) -> context.waitFor(predicate::test, ticks),
                    command -> world.getServer().runCommand(command), name -> screenshot(context, name));
            if (scenario.exercise(run)) {
                context.runOnClient(VulkanModSmokeTest::checkPanoramaExtraction);
                context.runOnClient(client -> SaltsVulkanModClient.configure(AntiAliasingMode.OFF));
                context.runOnClient(client -> org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient.runtime()
                        .setMode(AntiAliasingMode.FSR3_SUPER_RESOLUTION));
                context.setScreen(() -> new net.minecraft.client.gui.screens.options.VideoSettingsScreen(null,
                        net.minecraft.client.Minecraft.getInstance(), net.minecraft.client.Minecraft.getInstance().options));
                context.runOnClient(client -> {
                    if (!press(client.screen, net.minecraft.network.chat.Component.translatable("screen.salts_anti_aliasing.config").getString()))
                        throw new AssertionError("Anti-aliasing entry is missing from Video Settings");
                });
                context.waitForScreen(org.betterLostItems.salts_anti_aliasing.client.gui.AntiAliasingConfigScreen.class);
                context.takeScreenshot("salts-vulkanmod-settings");
                context.runOnClient(client -> {
                    String advanced = net.minecraft.network.chat.Component.translatable("options.salts_anti_aliasing.advanced",
                            net.minecraft.network.chat.Component.translatable("options.off")).getString();
                    if (!press(client.screen, advanced)) throw new AssertionError("Advanced controls button is missing");
                });
                context.waitTicks(2);
                context.takeScreenshot("salts-vulkanmod-settings-advanced");
                context.setScreen(() -> new org.betterLostItems.salts_anti_aliasing.client.gui.CreditsAndLicensesScreen(null));
                context.waitTicks(2);
                context.runOnClient(client -> {
                    client.screen.mouseScrolled(client.screen.width / 2d, client.screen.height / 2d, 0, -8);
                });
                context.takeScreenshot("salts-vulkanmod-credits-scrolled");
                context.setScreen(() -> new org.betterLostItems.salts_anti_aliasing.client.gui.DlssSetupScreen(null));
                context.waitTicks(2);
                context.takeScreenshot("salts-vulkanmod-dlss-setup");
                context.setScreen(() -> null);
                context.waitTicks(5);
                context.runOnClient(client -> org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient.runtime().flushMetrics());
                var metrics = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir().resolve("logs/salts_anti_aliasing_metrics_latest.json");
                try (var reader = java.nio.file.Files.newBufferedReader(metrics)) {
                    var report = com.google.gson.JsonParser.parseReader(reader).getAsJsonObject();
                    if (report.getAsJsonObject("overall").get("framesSampled").getAsLong() < 100)
                        throw new AssertionError("Metrics did not record rendered frames");
                    if (run.full() && report.getAsJsonObject("session").get("modesObserved").getAsInt() < 15)
                        throw new AssertionError("Metrics did not observe every rendering mode");
                } catch (java.io.IOException e) { throw new AssertionError("Cannot read the metrics report", e); }
            }
        }
        context.waitFor(client -> client.level == null && SaltsVulkanModClient.graphicsReleased(), 600);
        context.runOnClient(client -> run.verifyDisconnected());
        run.finish();
    }

    private static boolean press(net.minecraft.client.gui.components.events.GuiEventListener listener, String label) {
        if (listener instanceof net.minecraft.client.gui.components.Button button && button.getMessage().getString().equals(label)) {
            if (!button.active) throw new AssertionError("Disabled settings button: " + label);
            button.onPress(new net.minecraft.client.input.MouseButtonInfo(0, 0));
            return true;
        }
        if (listener instanceof net.minecraft.client.gui.components.events.ContainerEventHandler container)
            for (var child : container.children()) if (press(child, label)) return true;
        return false;
    }

    /** The lifecycle scenario ends with TAA active. An auxiliary extract must preserve its current bank. */
    private static void checkPanoramaExtraction(Minecraft client) {
        var marker = new Object();
        if (!ParticleMotionGeometry.needsFallback(marker))
            throw new AssertionError("No active main particle history for the panorama test");
        ParticleMotionGeometry.capture(marker, SingleQuadParticle.Layer.OPAQUE,
                0, 0, 0, 0, 0, 0, 1, 1, 0, 1, 0, 1, -1);
        int count = ParticleMotionGeometry.capturedQuads();
        if (ParticleMotionGeometry.needsFallback(marker)) throw new AssertionError("Failed to record particle marker");
        var camera = client.gameRenderer.getMainCamera();
        var state = new ParticlesRenderState();
        camera.enablePanoramicMode();
        try {
            client.particleEngine.extract(state, new Frustum(new Matrix4f(), new Matrix4f()), camera, 0.5f);
        } finally {
            camera.disablePanoramicMode();
            state.reset();
        }
        if (!SaltsVulkanModClient.particleView() || ParticleMotionGeometry.needsFallback(marker)
                || ParticleMotionGeometry.capturedQuads() != count)
            throw new AssertionError("Panorama extraction advanced or appended to the main particle bank");
        System.out.println("SALTS_VULKANMOD_PANORAMA particle bank preserved");
    }

    private static java.awt.image.BufferedImage screenshot(ClientGameTestContext context, String name) {
        var path = context.takeScreenshot(name);
        try { return javax.imageio.ImageIO.read(path.toFile()); }
        catch (java.io.IOException e) { throw new AssertionError("Cannot read screenshot " + path, e); }
    }
}
