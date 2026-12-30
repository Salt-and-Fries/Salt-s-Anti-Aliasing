package org.betterLostItems.salts_anti_aliasing.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.gui.AntiAliasingConfigScreen;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderRuntime;

@Mod(value = SaltsAntiAliasing.MOD_ID, dist = Dist.CLIENT)
public final class SaltsAntiAliasingClient {
    private static volatile RenderRuntime runtime;
    private KeyMapping cycle;

    public SaltsAntiAliasingClient(IEventBus bus, ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class,
                (mod, parent) -> new AntiAliasingConfigScreen(parent));
        bus.addListener(this::registerKeys);
        ClientHooks.registerHud(bus, Identifier.parse(SaltsAntiAliasing.MOD_ID + ":edge_debug_hud"));
        NeoForge.EVENT_BUS.addListener(this::tick);
        runtime = RenderRuntime.bootstrap();
        SaltsAntiAliasing.LOGGER.info("Client foundation initialized with {}", runtime.describePlan());
        MetricsDiagnostics.info("lifecycle", "client_initialized", MetricsDiagnostics.fields(
                "renderPlan", runtime.describePlan(), "backend", runtime.backendName(),
                "antiAliasingAvailable", runtime.canUseAntiAliasing(), "activeMode", runtime.activeMode()));
    }

    public static RenderRuntime runtime() {
        if (runtime == null) throw new IllegalStateException("Salt's Anti Aliasing has not initialized");
        return runtime;
    }

    public static RenderRuntime runtimeOrNull() { return runtime; }

    private void registerKeys(RegisterKeyMappingsEvent event) {
        var category = new KeyMapping.Category(Identifier.parse(SaltsAntiAliasing.MOD_ID + ":main"));
        event.registerCategory(category);
        cycle = new KeyMapping("key.salts_anti_aliasing.cycle_mode", ClientHooks.KEYBOARD,
                InputConstants.UNKNOWN.getValue(), category);
        event.register(cycle);
    }

    private void tick(ClientTickEvent.Post event) {
        Minecraft client = Minecraft.getInstance();
        while (cycle != null && cycle.consumeClick()) {
            String message = runtime.canUseAntiAliasing()
                    ? "Salt's Anti Aliasing: " + runtime.cycleMode().displayName() + " [" + runtime.backendName() + "]"
                    : "Salt's Anti Aliasing requires Minecraft's Vulkan graphics API";
            if (client.player != null) client.player.sendOverlayMessage(Component.literal(message));
        }
        ClientHooks.update(client);
    }
}
