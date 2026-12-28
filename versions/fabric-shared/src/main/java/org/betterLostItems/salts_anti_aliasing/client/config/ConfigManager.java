package org.betterLostItems.salts_anti_aliasing.client.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.StringReader;
import org.betterLostItems.salts_anti_aliasing.client.platform.LoaderAccess;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;

import java.io.IOException;
import java.io.Writer;
import java.nio.file.*;
import java.util.function.Consumer;

import static java.nio.file.StandardCopyOption.*;

/** One Fabric persistence boundary. Unresolved inputs remain read-only until a successful reload. */
public final class ConfigManager {
    enum LoadState { MISSING, LOADED, MALFORMED, FUTURE, INACCESSIBLE }
    @FunctionalInterface interface Serialize { void write(AntiAliasingConfig value, Writer out) throws IOException; }
    @FunctionalInterface interface Replace { void move(Path source, Path target, CopyOption... options) throws IOException; }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private final Path path;
    private final Path backup;
    private final Serialize serialize;
    private final Replace replace;
    private AntiAliasingConfig config = new AntiAliasingConfig();
    private LoadState state = LoadState.INACCESSIBLE;
    private boolean dirty;
    private long revision;

    ConfigManager(Path path) {
        this(path, GSON::toJson, Files::move);
    }

    ConfigManager(Path path, Serialize serialize, Replace replace) {
        this.path = path.toAbsolutePath();
        backup = this.path.resolveSibling(path.getFileName() + ".bak");
        this.serialize = serialize;
        this.replace = replace;
        config.sanitize();
    }

    public static ConfigManager createDefault() {
        return new ConfigManager(LoaderAccess.configDir().resolve(SaltsAntiAliasing.MOD_ID + ".json"));
    }

    /** Device discovery can precede Fabric client bootstrap. It must never migrate or repair on disk. */
    public static AntiAliasingConfig readStartupSnapshot() {
        return createDefault().startupSnapshot();
    }

    AntiAliasingConfig startupSnapshot() {
        load(false);
        return snapshot();
    }

    public synchronized LoadState load() {
        return load(true);
    }

    private LoadState load(boolean writable) {
        dirty = false;
        revision++;
        String json;
        try {
            // If a non-atomic replace was interrupted, recover its last complete copy.
            Path source = path;
            if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS) && !Files.notExists(backup, LinkOption.NOFOLLOW_LINKS)) {
                if (writable) Files.copy(backup, path);
                else source = backup;
            }
            json = Files.readString(source);
        } catch (NoSuchFileException missing) {
            if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
                    || !Files.notExists(backup, LinkOption.NOFOLLOW_LINKS)) return reject(LoadState.INACCESSIBLE, missing);
            config = new AntiAliasingConfig();
            config.sanitize();
            dirty = true;
            state = LoadState.MISSING;
            if (writable) save();
            return state;
        } catch (IOException | SecurityException error) {
            return reject(LoadState.INACCESSIBLE, error);
        }
        // Gson.fromJson(String, ...) enables lenient syntax even for migration candidates.
        // Read one complete object without accepting comments, unquoted keys or extra data.
        try (var reader = new JsonReader(new StringReader(json))) {
            validateTokens(json);
            reader.beginObject();
            var object = new JsonObject();
            var adapter = GSON.getAdapter(JsonElement.class);
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (object.has(name)) return reject(LoadState.MALFORMED, null);
                object.add(name, adapter.read(reader));
            }
            reader.endObject();
            if (reader.peek() != JsonToken.END_DOCUMENT) return reject(LoadState.MALFORMED, null);
            var version = object.get("configVersion");
            if (version != null) {
                if (!version.isJsonPrimitive() || !version.getAsJsonPrimitive().isNumber())
                    return reject(LoadState.MALFORMED, null);
                var number = version.getAsBigDecimal();
                if (number.compareTo(java.math.BigDecimal.valueOf(AntiAliasingConfig.CURRENT_CONFIG_VERSION)) > 0)
                    return reject(LoadState.FUTURE, null);
                if (number.intValueExact() < 0) return reject(LoadState.MALFORMED, null);
            }
            var loaded = GSON.fromJson(object, AntiAliasingConfig.class);
            dirty = loaded.needsMigration();
            loaded.sanitize();
            config = loaded;
            state = LoadState.LOADED;
        } catch (IOException | RuntimeException error) {
            return reject(LoadState.MALFORMED, error);
        }
        if (writable && dirty) save();
        return state;
    }

    // Older game releases ship Gson without Strictness. Even a non-lenient reader accepts
    // mixed-case literals, some non-JSON escapes and raw controls. Leave grammar to JsonReader.
    private static void validateTokens(String json) throws IOException {
        boolean quoted = false;
        int depth = 0;
        for (int i = 0; i < json.length(); ++i) {
            char ch = json.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
            } else if (quoted) {
                if (ch < 0x20) throw new IOException("Unescaped control character");
                if (ch == '\\' && (++i >= json.length() || "\"\\/bfnrtu".indexOf(json.charAt(i)) < 0))
                    throw new IOException("Invalid string escape");
            } else if (ch == '{' || ch == '[') {
                if (++depth > 128) throw new IOException("Excessive JSON nesting");
            } else if (ch == '}' || ch == ']') {
                depth--;
            } else if (ch >= 'A' && ch <= 'Z'
                    && !(ch == 'E' && i > 0 && Character.isDigit(json.charAt(i - 1)))) {
                throw new IOException("Invalid literal");
            }
        }
    }

    private LoadState reject(LoadState reason, Exception error) {
        state = reason;
        SaltsAntiAliasing.LOGGER.warn("Preserving {} configuration at {}. Changes will be session-only.", reason, path, error);
        return state;
    }

    public synchronized AntiAliasingConfig snapshot() { return config.copy(); }
    public synchronized long revision() { return revision; }
    public synchronized AntiAliasingMode mode() { return config.mode; }
    public synchronized boolean recordMetricsEnabled() { return config.recordMetrics; }

    public synchronized void editLive(Consumer<AntiAliasingConfig> editor) {
        var next = config.copy();
        editor.accept(next);
        next.sanitize();
        config = next;
        dirty = true;
        revision++;
    }

    public boolean edit(Consumer<AntiAliasingConfig> editor) {
        boolean diagnostic = MetricsDiagnostics.enabled();
        var before = diagnostic ? snapshot() : null;
        editLive(editor);
        boolean persisted = save();
        if (diagnostic) MetricsDiagnostics.info("configuration", "configuration_changed",
                "configPath", path, "persisted", persisted, "previous", MetricsDiagnostics.configSnapshot(before),
                "current", MetricsDiagnostics.configSnapshot(snapshot()));
        return persisted;
    }

    public synchronized boolean resetControls() {
        var old = config;
        config = new AntiAliasingConfig();
        config.dlssBridgePath = old.dlssBridgePath;
        config.dlssPluginPath = old.dlssPluginPath;
        config.dlssLogPath = old.dlssLogPath;
        config.dlssApplicationId = old.dlssApplicationId;
        config.fsrBridgePath = old.fsrBridgePath;
        config.fsrRuntimePath = old.fsrRuntimePath;
        config.fsrLogPath = old.fsrLogPath;
        config.sanitize();
        dirty = true;
        revision++;
        return save();
    }

    public synchronized boolean save() {
        if (state != LoadState.LOADED && state != LoadState.MISSING) return false;
        if (!dirty) return true;
        Path temp = null;
        try {
            Files.createDirectories(path.getParent());
            temp = Files.createTempFile(path.getParent(), path.getFileName().toString(), ".tmp");
            try (Writer writer = Files.newBufferedWriter(temp)) {
                serialize.write(config.copy(), writer);
            }
            try {
                replace.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                boolean existed = Files.exists(path);
                if (existed) Files.copy(path, backup, REPLACE_EXISTING);
                try {
                    replace.move(temp, path, REPLACE_EXISTING);
                } catch (IOException | RuntimeException interrupted) {
                    if (existed) Files.copy(backup, path, REPLACE_EXISTING);
                    throw interrupted;
                }
            }
            dirty = false;
            return true;
        } catch (IOException | RuntimeException error) {
            SaltsAntiAliasing.LOGGER.error("Could not save settings to {}", path, error);
            return false;
        } finally {
            if (temp != null) {
                try { Files.deleteIfExists(temp); }
                catch (IOException | SecurityException error) {
                    SaltsAntiAliasing.LOGGER.warn("Could not remove temporary configuration {}", temp, error);
                }
            }
        }
    }
}
