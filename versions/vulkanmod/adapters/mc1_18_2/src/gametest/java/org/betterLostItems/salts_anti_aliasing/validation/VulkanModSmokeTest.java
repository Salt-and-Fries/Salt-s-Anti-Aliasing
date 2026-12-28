package org.betterLostItems.salts_anti_aliasing.validation;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;

/** Development smoke test; this does not yet certify the full feature-parity matrix. */
public final class VulkanModSmokeTest {
    public void runTest(LegacyContext context) {
        context.runOnClient(client -> ClassicCapabilities.checkDevice());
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
            context.runOnClient(client -> client.gui.getChat().clearMessages(true));
            var scenario = new ValidationScenario(action -> context.runOnClient(action::accept), context::waitTicks,
                    predicate -> context.waitFor(predicate::test), (predicate, ticks) -> context.waitFor(predicate::test, ticks),
                    command -> world.getServer().runCommand(command), name -> screenshot(context, name));
            if (scenario.exercise(run)) {
                ClassicCapabilities.checkHand(context);
                context.runOnClient(client -> SaltsVulkanModClient.configure(AntiAliasingMode.OFF));
                context.runOnClient(client -> org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient.runtime()
                        .setMode(AntiAliasingMode.FSR3_SUPER_RESOLUTION));
                context.setScreen(() -> new net.vulkanmod.config.OptionScreenV(
                        org.betterLostItems.salts_anti_aliasing.client.gui.legacy.LegacyComponents.literal("Video Settings"), null));
                context.waitTicks(2);
                ValidationScreenshots.capture(context, "salts-vulkanmod-native-settings-entry");
                context.runOnClient(client -> {
                    var entry = (org.betterLostItems.salts_anti_aliasing.vulkanmod.VulkanSettingsAccess) client.screen;
                    client.screen.mouseClicked(entry.salts$settingsX() + 1, entry.salts$settingsY() + 1, 0);
                    if (!(client.screen instanceof org.betterLostItems.salts_anti_aliasing.client.gui.AntiAliasingConfigScreen))
                        throw new AssertionError("VulkanMod settings entry did not open the complete controls");
                });
                context.setScreen(() -> new net.minecraft.client.gui.screens.VideoSettingsScreen(net.minecraft.client.Minecraft.getInstance().screen,
                        net.minecraft.client.Minecraft.getInstance().options));
                context.runOnClient(client -> {
                    if (!press(client.screen, org.betterLostItems.salts_anti_aliasing.client.gui.legacy.LegacyComponents.translatable("screen.salts_anti_aliasing.config").getString()))
                        throw new AssertionError("Anti-aliasing entry is missing from Video Settings");
                });
                context.waitForScreen(org.betterLostItems.salts_anti_aliasing.client.gui.AntiAliasingConfigScreen.class);
                ValidationScreenshots.capture(context, "salts-vulkanmod-settings");
                context.runOnClient(client -> {
                    String advanced = org.betterLostItems.salts_anti_aliasing.client.gui.legacy.LegacyComponents.translatable("options.salts_anti_aliasing.advanced",
                            org.betterLostItems.salts_anti_aliasing.client.gui.legacy.LegacyComponents.translatable("options.off")).getString();
                    if (!press(client.screen, advanced)) throw new AssertionError("Advanced controls button is missing");
                });
                context.waitTicks(2);
                ValidationScreenshots.capture(context, "salts-vulkanmod-settings-advanced");
                context.setScreen(() -> new org.betterLostItems.salts_anti_aliasing.client.gui.CreditsAndLicensesScreen(null));
                context.waitTicks(2);
                context.runOnClient(client -> {
                    client.screen.mouseScrolled(client.screen.width / 2d, client.screen.height / 2d, -8);
                });
                ValidationScreenshots.capture(context, "salts-vulkanmod-credits-scrolled");
                context.setScreen(() -> new org.betterLostItems.salts_anti_aliasing.client.gui.DlssSetupScreen(null));
                context.waitTicks(2);
                ValidationScreenshots.capture(context, "salts-vulkanmod-dlss-setup");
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
            button.onPress();
            return true;
        }
        if (listener instanceof net.minecraft.client.gui.components.events.ContainerEventHandler container)
            for (var child : container.children()) if (press(child, label)) return true;
        return false;
    }

    private static java.awt.image.BufferedImage screenshot(LegacyContext context, String name) {
        return ValidationScreenshots.capture(context, name);
    }
}
