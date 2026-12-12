package org.betterLostItems.salts_anti_aliasing.client.compat.iris;

import java.io.IOException;
import java.util.Map;
import net.irisshaders.iris.Iris;
import net.irisshaders.iris.gui.screen.ShaderPackScreen;
import net.minecraft.client.Minecraft;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderRuntime;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.IrisMsaaPasses;

public final class IrisAaCompatibility {
    private IrisAaCompatibility() {}

    public static boolean shouldSuppress() {
        RenderRuntime runtime = SaltsAntiAliasingClient.runtimeOrNull();
        if (runtime == null) return false;
        AntiAliasingMode mode = runtime.activeMode();
        return mode != AntiAliasingMode.OFF && runtime.canConfigureMode(mode)
                && (!runtime.configSnapshot().usesSceneMsaa() || !IrisMsaaPasses.usesPackAaFallback());
    }

    public static void update(Minecraft minecraft) {
        var pack = Iris.getCurrentPack().orElse(null);
        if (pack == null) return;
        boolean reloadAaOptions = pack.getShaderPackOptions().getOptionValues() instanceof IrisAaOptionValues options
                && options.shouldReload(shouldSuppress());
        boolean reloadMsaaPipeline = IrisMsaaPasses.shouldReloadPipeline();
        if (!reloadAaOptions && !reloadMsaaPipeline) return;

        // Rebuilding the shaders should not apply pending edits from the Iris settings screen.
        Map<String, String> pending = Map.copyOf(Iris.getShaderPackOptionQueue());
        Iris.clearShaderPackOptionQueue();
        try {
            Iris.reload();
        } catch (IOException | RuntimeException exception) {
            SaltsAntiAliasing.LOGGER.warn("Could not reload the Iris shader pack after a Salt's AA mode change", exception);
        } finally {
            Iris.getShaderPackOptionQueue().putAll(pending);
        }
        if (minecraft.gui.screen() instanceof ShaderPackScreen screen) {
            screen.refreshForChangedPack();
        }
    }
}
