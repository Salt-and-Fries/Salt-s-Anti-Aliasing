package org.betterLostItems.salts_anti_aliasing.client.compat;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.io.IOException;
import java.net.JarURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import org.betterLostItems.salts_anti_aliasing.client.compat.iris.IrisMixinPlugin;
import org.junit.jupiter.api.Test;

class IrisCompatibilityTest {
    @Test
    void pinnedIrisJarActuallyEnablesHooksOnThisLoader() throws IOException {
        // Read the actual dependency without starting the Iris or Minecraft client.
        var resource = getClass().getResource("/net/irisshaders/iris/Iris.class");
        var connection = (JarURLConnection) resource.openConnection();
        connection.setUseCaches(false);
        boolean fabric = "fabric".equals(System.getProperty("salts.test.loader"));
        String file = fabric ? "fabric.mod.json" : "META-INF/neoforge.mods.toml";
        String version;
        try (var jar = connection.getJarFile(); var stream = jar.getInputStream(jar.getJarEntry(file))) {
            String metadata = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            if (fabric) {
                version = JsonParser.parseString(metadata).getAsJsonObject().get("version").getAsString();
            } else {
                var field = Pattern.compile("(?m)^version\\s*=\\s*\"([^\"]+)\"").matcher(metadata);
                assertTrue(field.find(), "Missing NeoForge Iris version");
                version = field.group(1);
            }
        }
        String game = System.getProperty("salts.test.minecraft");
        assertTrue(IrisCompatibility.supports(game, version), () -> "Inactive Iris " + version + " on " + game);
    }

    @Test
    void selectsPipelineHooksForSupportedIrisBuilds() {
        assertTrue(IrisCompatibility.supports("26.3", "1.12.3"));
        assertTrue(IrisCompatibility.supports("26.3", "1.12.3+mc26.3"));
        assertTrue(IrisCompatibility.supports("26.4", "1.12.4+mc26.4"));
        assertTrue(IrisCompatibility.supports("26.4", "1.12.5+mc26.4.1"));
        assertTrue(IrisCompatibility.supports("26.4.1", "1.12.5+mc26.4.1"));
        assertTrue(IrisMixinPlugin.mixinsFor(true).contains("IrisMixin"));
    }

    @Test
    void rejectsUnknownOrMismatchedPipelines() {
        assertFalse(IrisCompatibility.supports("26.3", "1.12.5+mc26.4.1"));
        assertFalse(IrisCompatibility.supports("26.4.1", "1.12.4+mc26.4"));
        assertFalse(IrisCompatibility.supports("26.4.1", "1.12.5+mc26.3"));
        assertFalse(IrisCompatibility.supports("26.4.1", "1.12.6+mc26.4.1"));
        assertFalse(IrisCompatibility.supports("", "1.12.5+mc26.4.1"));
        assertTrue(IrisMixinPlugin.mixinsFor(false).isEmpty());
    }
}
