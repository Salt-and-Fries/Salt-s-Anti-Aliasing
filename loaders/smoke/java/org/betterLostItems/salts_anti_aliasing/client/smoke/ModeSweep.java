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

@EventBusSubscriber(modid = SaltsAntiAliasing.MOD_ID, value = Dist.CLIENT)
public final class ModeSweep {
    private static int ticks, index;
    private static AntiAliasingMode requested;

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
            SaltsAntiAliasing.LOGGER.info("SALTS_SWEEP {} {} {}", requested,
                    runtime.renderStatusText(), runtime.allocationStatusText());
        }
        var modes = AntiAliasingMode.implementedModes();
        while (index < modes.size()) {
            requested = modes.get(index++);
            if (runtime.canSelectMode(requested)) {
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
