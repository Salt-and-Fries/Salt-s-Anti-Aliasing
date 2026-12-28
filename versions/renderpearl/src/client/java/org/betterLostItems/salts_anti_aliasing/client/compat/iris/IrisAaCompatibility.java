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
    private static final IrisAaSuppression POLICY = new IrisAaSuppression();
    private static final IrisReload RELOAD = new IrisReload();

    public static void requestRetry() { RELOAD.requestRetry(); }
    private IrisAaCompatibility() {}

    public static boolean shouldSuppress() {
        RenderRuntime runtime = SaltsAntiAliasingClient.runtimeOrNull();
        if (runtime == null) return false;
        AntiAliasingMode mode = runtime.activeMode();
        return POLICY.active() && mode != AntiAliasingMode.OFF
                && (!runtime.configSnapshot().usesSceneMsaa() || !IrisMsaaPasses.usesPackAaFallback());
    }

    public static void update(Minecraft minecraft) {
        var runtime = SaltsAntiAliasingClient.runtimeOrNull();
        if (runtime == null) return;
        String name = Iris.getIrisConfig().getShaderPackName().orElse(null);
        var pack = Iris.getCurrentPack().orElse(null);
        var action = RELOAD.tick(name, Iris.getIrisConfig().areShadersEnabled());
        if (action == IrisReload.Action.WAIT) return;
        boolean retry = action == IrisReload.Action.RETRY;
        POLICY.update(pack == null ? null : name, runtime.activeMode(),
                org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth.lastFrame());
        if (pack == null && !retry) return;
        boolean reloadAaOptions = pack != null
                && pack.getShaderPackOptions().getOptionValues() instanceof IrisAaOptionValues options
                && options.shouldReload(shouldSuppress());
        boolean reloadMsaaPipeline = IrisMsaaPasses.shouldReloadPipeline();
        if (!retry && !reloadAaOptions && !reloadMsaaPipeline) return;

        // Rebuilding the shaders should not apply pending edits from the Iris settings screen.
        Map<String, String> pending = Map.copyOf(Iris.getShaderPackOptionQueue());
        Iris.clearShaderPackOptionQueue();
        try {
            Iris.reload();
            RELOAD.succeeded();
        } catch (IOException | RuntimeException exception) {
            RELOAD.failed(name);
            SaltsAntiAliasing.LOGGER.warn("Could not reload the Iris shader pack after a Salt's AA mode change", exception);
        } finally {
            Iris.getShaderPackOptionQueue().putAll(pending);
        }
        if (minecraft.gui.screen() instanceof ShaderPackScreen screen) {
            screen.refreshForChangedPack();
        }
    }
}
