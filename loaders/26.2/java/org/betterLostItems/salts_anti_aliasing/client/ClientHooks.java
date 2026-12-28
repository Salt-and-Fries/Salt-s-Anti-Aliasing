package org.betterLostItems.salts_anti_aliasing.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;
import org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugHud;

final class ClientHooks {
    static final InputConstants.Type KEYBOARD = InputConstants.Type.KEYSYM;

    static void registerHud(IEventBus bus, Identifier id) {
        bus.addListener((RegisterGuiLayersEvent event) ->
                event.registerAboveAll(id, EdgeDebugHud::render));
    }

    static void update(Minecraft client) {
    }
}
