package org.betterLostItems.salts_anti_aliasing.client.smoke;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.gui.AntiAliasingConfigScreen;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss.DlssRuntime;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.xess.XessRuntime;

@EventBusSubscriber(modid = SaltsAntiAliasing.MOD_ID, value = Dist.CLIENT)
public final class ModeSweep {
    private static int ticks, index;
    private static AntiAliasingMode requested;
    private static long generation;
    private static boolean unavailable;

    @SubscribeEvent
    public static void tick(ClientTickEvent.Post event) {
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.level == null) return;
        var runtime = SaltsAntiAliasingClient.runtime();
        if (++ticks == 45) client.setScreenAndShow(new AntiAliasingConfigScreen(null));
        if (ticks == 55) client.setScreenAndShow(null);
        if (ticks < 80 || ticks % 24 != 0) return;
        if (requested != null) {
            if (requested != runtime.activeMode()) throw new AssertionError("Mode changed to " + runtime.activeMode());
            // The setup UI permits selecting DLSS and XeSS even without their SDK.
            // Exercise those selections but only count modes that actually rendered.
            var frame = RenderingHealth.lastFrame();
            if (frame.generation() <= generation) throw new AssertionError("No fresh frame for " + requested);
            if (unavailable) {
                SaltsAntiAliasing.LOGGER.warn("SALTS_UNAVAILABLE {} {}", requested, runtime.renderStatusText());
            } else {
                if (frame.requested() != requested || frame.effective() != requested
                        || !frame.success() || !frame.secondaryFailure().isEmpty())
                    throw new AssertionError("Failed to render " + requested + ": " + frame);
                SaltsAntiAliasing.LOGGER.info("SALTS_SWEEP {} {} {}", requested,
                        runtime.renderStatusText(), runtime.allocationStatusText());
            }
        }
        var modes = AntiAliasingMode.implementedModes();
        while (index < modes.size()) {
            requested = modes.get(index++);
            if (runtime.canSelectMode(requested)) {
                generation = RenderingHealth.lastFrame().generation();
                unavailable = (requested.usesDlssQualityControl() && !DlssRuntime.instance().isReady())
                        || (requested.usesXessQualityControl() && !XessRuntime.instance().isReady());
                runtime.setMode(requested);
                return;
            }
            SaltsAntiAliasing.LOGGER.warn("SALTS_UNAVAILABLE {} {}", requested, runtime.modeUnavailableReason(requested));
        }
        runtime.setMode(AntiAliasingMode.OFF);
        SaltsAntiAliasing.LOGGER.info("SALTS_SWEEP_COMPLETE");
        client.disconnectWithSavingScreen();
        client.stop();
    }
}
