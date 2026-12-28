package org.betterLostItems.salts_anti_aliasing.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterHudLayersEvent;
import org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugHud;
import org.betterLostItems.salts_anti_aliasing.client.compat.LoadedMods;
import org.betterLostItems.salts_anti_aliasing.client.compat.iris.IrisAaCompatibility;

final class ClientHooks {
    static final InputConstants.Type KEYBOARD = InputConstants.Type.KEYBOARD;

    static void registerHud(IEventBus bus, Identifier id) {
        bus.addListener((RegisterHudLayersEvent event) ->
                event.registerAboveAll(id, graphics -> EdgeDebugHud.render(graphics, graphics.deltaTracker())));
    }

    static void update(Minecraft client) {
        if (LoadedMods.irisAaSupported()) IrisAaCompatibility.update(client);
    }
}
