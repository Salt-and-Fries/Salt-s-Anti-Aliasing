package org.betterLostItems.salts_anti_aliasing.client.config;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

final class ConfigPersistenceTest {
    @TempDir Path directory;

    @Test
    void livePreviewCommitsOnSaveAndResetKeepsNativeOverrides() throws Exception {
        Path path = directory.resolve("config.json");
        Files.writeString(
                path,
                """
                {"configVersion":2,"mode":"FXAA","dlssBridgePath":"custom/bridge.dll",
                "dlssApplicationId":42,"fsrRuntimePath":"custom/amd_fidelityfx_vk.dll"}
                """);
        var constructor = ConfigManager.class.getDeclaredConstructor(Path.class);
        constructor.setAccessible(true);
        var manager = constructor.newInstance(path);
        manager.load();
        String migrated = Files.readString(path);
        manager.editLive(
                c -> {
                    c.mode = AntiAliasingMode.SMAA;
                    c.tuning.smaaQuality = RenderTuning.SmaaQuality.HIGH;
                });
        assertEquals(AntiAliasingMode.SMAA, manager.snapshot().mode);
        assertEquals(migrated, Files.readString(path));
        manager.save();
        assertTrue(Files.readString(path).contains("HIGH"));
        manager.resetControls();
        var reset = manager.snapshot();
        assertEquals(AntiAliasingMode.OFF, reset.mode);
        assertEquals("custom/bridge.dll", reset.dlssBridgePath);
        assertEquals(42, reset.dlssApplicationId);
        assertEquals("custom/amd_fidelityfx_vk.dll", reset.fsrRuntimePath);
    }

    @Test
    void unresolvedInputSurvivesEditsAndShutdown() throws Exception {
        var path = directory.resolve("settings.json");
        var manager = new ConfigManager(path);
        for (String json : new String[]{"{", "null", "", "{mode:'FXAA',custom:42}", "{'mode':'FXAA'}",
                "{\"mode\":\"TAA\"} {}", "/* invalid */ {}", "{\"configVersion\":999,\"unknown\":true}"}) {
            Files.writeString(path, json);
            assertEquals(json.contains("999") ? ConfigManager.LoadState.FUTURE : ConfigManager.LoadState.MALFORMED,
                    manager.load());
            assertFalse(manager.edit(c -> c.mode = AntiAliasingMode.TAA));
            assertFalse(manager.save());
            assertEquals(json, Files.readString(path));
        }
        Files.delete(path);
        Files.createDirectory(path);
        assertEquals(ConfigManager.LoadState.INACCESSIBLE, manager.load());
        Files.delete(path);
        Files.writeString(path, "{}");
        manager.editLive(c -> c.mode = AntiAliasingMode.TAA);
        assertFalse(manager.save());
        assertEquals("{}", Files.readString(path));
        assertEquals(ConfigManager.LoadState.LOADED, manager.load());
        assertTrue(manager.save());
    }

    @Test
    void ambiguousSchemaAndLegacyGsonExtensionsNeverTriggerMigration() throws Exception {
        var path = directory.resolve("settings.json");
        var manager = new ConfigManager(path);
        for (String input : new String[]{
                "\"configVersion\":999,\"configVersion\":2", "\"configVersion\":2.00000000000000001",
                "\"configVersion\":null", "\"configVersion\":[2]", "\"configVersion\":\"2\"",
                "\"configVersion\":2,\"custom\":truE", "\"custom\":TRUE", "\"custom\":Null",
                "\"custom\":\"a\nb\"", "\"custom\":\"a\\'b\"", "\"custom\":" + "[".repeat(512)}) {
            String json = "{" + input + "}";
            Files.writeString(path, json);
            assertEquals(ConfigManager.LoadState.MALFORMED, manager.load(), input);
            assertFalse(manager.resetControls());
            assertEquals(json, Files.readString(path));
        }
        Files.writeString(path, "{\"configVersion\":2,\"sharpenStrength\":2.5E-1,\"mode\":\"TAA\"}");
        assertEquals(ConfigManager.LoadState.LOADED, manager.load());
        assertEquals(AntiAliasingMode.TAA, manager.mode());
    }

    @Test
    void deviceDiscoverySeesTheSameRecoveredProviderWithoutRepairingOnDisk() throws Exception {
        var path = directory.resolve("settings.json");
        var backup = directory.resolve("settings.json.bak");
        String json = "{\"dlssBridgePath\":\"custom/bridge.dll\"}";
        Files.writeString(backup, json);
        var manager = new ConfigManager(path);
        var early = manager.startupSnapshot();
        assertFalse(Files.exists(path));
        assertEquals(json, Files.readString(backup));
        assertEquals("custom/bridge.dll", early.dlssBridgePath);
        assertEquals(ConfigManager.LoadState.LOADED, manager.load());
        assertEquals(early.dlssBridgePath, manager.snapshot().dlssBridgePath);
    }

    @Test
    void writerAndInterruptedReplacementLeaveLastGoodSettings() throws Exception {
        var path = directory.resolve("settings.json");
        String old = "{\"configVersion\":3,\"sharpenStrength\":0.25}";
        Files.writeString(path, old);
        var writerFailure = new ConfigManager(path, (value, out) -> {
            out.write("{");
            throw new com.google.gson.JsonIOException("disk full");
        }, Files::move);
        writerFailure.load();
        assertFalse(writerFailure.edit(c -> c.sharpenStrength = .8f));
        assertEquals(old, Files.readString(path));
        var interrupted = new ConfigManager(path, new com.google.gson.Gson()::toJson, (temp, dest, options) -> {
            if (options.length == 2) throw new java.nio.file.AtomicMoveNotSupportedException("", "", "");
            Files.delete(dest);
            throw new java.io.IOException("lost destination");
        });
        interrupted.load();
        assertFalse(interrupted.edit(c -> c.sharpenStrength = .7f));
        assertEquals(old, Files.readString(path));
        Files.delete(path);
        var restarted = new ConfigManager(path);
        assertEquals(ConfigManager.LoadState.LOADED, restarted.load());
        assertEquals(.25f, restarted.snapshot().sharpenStrength);
        assertEquals(old, Files.readString(path));
    }

    @Test
    void previewCoalescesLongDragAndDoesNotSaveUnchangedSettings() throws Exception {
        var path = directory.resolve("settings.json");
        int[] writes = {0};
        var manager = new ConfigManager(path, (value, out) -> {
            writes[0]++;
            new com.google.gson.Gson().toJson(value, out);
        }, Files::move);
        assertEquals(ConfigManager.LoadState.MISSING, manager.load());
        for (int i = 0; i < 200; i++) {
            float value = i / 200f;
            manager.editLive(c -> c.sharpenStrength = value);
            assertEquals(value, manager.snapshot().sharpenStrength);
        }
        assertEquals(1, writes[0]);
        assertTrue(manager.save());
        assertTrue(manager.save());
        assertEquals(2, writes[0]);
    }
}
