package org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss;

import com.google.gson.Gson;
import org.betterLostItems.salts_anti_aliasing.client.platform.LoaderAccess;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.charset.StandardCharsets;
import java.security.NoSuchAlgorithmException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.nio.file.Path;
import java.util.Map;
import java.util.List;
import java.util.LinkedHashMap;

/** Private process-local Vulkan layer manifest; contains only this project's bridge path. */
final class DlssClearCompatibility {
    private DlssClearCompatibility() {}

    static Path prepare(String bridgePath) throws IOException {
        return publish(LoaderAccess.gameDir(), Path.of(bridgePath));
    }

    static Path publish(Path gameDirectory, Path bridge) throws IOException {
        Path resolved = bridge.toRealPath();
        byte[] payload = manifest(resolved).getBytes(StandardCharsets.UTF_8);
        String identity;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(payload);
            try (var input = Files.newInputStream(resolved)) {
                digest.update(DlssBridgeResolver.hash(input).getBytes(StandardCharsets.US_ASCII));
            }
            identity = HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        Path directory = gameDirectory.resolve("salts_anti_aliasing/native/dlss/vulkan-layer").resolve(identity);
        Files.createDirectories(directory);
        Path target = directory.resolve("dlss-clear-layer.json");
        if (!Files.exists(target)) {
            Path staged = Files.createTempFile(directory, "manifest-", ".tmp");
            try {
                Files.write(staged, payload);
                try {
                    Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
                } catch (AtomicMoveNotSupportedException noAtomicMove) {
                    // Link the fully written inode into place without a partial-copy window.
                    Files.createLink(target, staged);
                }
            } catch (IOException racingLaunch) {
                // On Windows a concurrent reader can make the losing atomic move
                // return ACCESS_DENIED. Only accept a byte-identical winner below.
                if (!Files.isRegularFile(target)) throw racingLaunch;
            } finally {
                Files.deleteIfExists(staged);
            }
        }
        if (!MessageDigest.isEqual(payload, Files.readAllBytes(target)))
            throw new IOException("Unexpected contents in the DLSS layer manifest " + target);
        return directory;
    }

    static String manifest(Path bridge) {
        var manifest = new LinkedHashMap<String, Object>();
        manifest.put("file_format_version", "1.2.0");
        manifest.put("layers", List.of(Map.of(
                "name", "VK_LAYER_SALTS_dlss_clear_compat",
                "type", "GLOBAL",
                "library_path", bridge.toAbsolutePath().toString().replace('\\', '/'),
                "api_version", "1.2.0",
                "implementation_version", "1",
                "description", "Salt's DLSS clear synchronization compatibility",
                "functions", Map.of(
                        "vkGetInstanceProcAddr", "saltsLayerGetInstanceProcAddr",
                        "vkGetDeviceProcAddr", "saltsLayerGetDeviceProcAddr",
                        "vkNegotiateLoaderLayerInterfaceVersion", "saltsLayerNegotiateLoaderLayerInterfaceVersion"))));
        return new Gson().toJson(manifest);
    }
}
