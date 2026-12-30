package org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

/** Opt-in Linux backend. Only the player supplies and links NVIDIA's native SDK. */
final class LinuxNgx {
    static final String RUNTIME = "libnvidia-ngx-dlss.so.310.9.16";
    private LinuxNgx() {}

    static final boolean HOST = "Linux".equalsIgnoreCase(System.getProperty("os.name", ""));

    static Path validate(Path folder) throws IOException {
        String digest = switch (System.getProperty("os.arch", "").toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> "30982c937afed85c96b8d313323de9a650a2eec6de1bb0f714b21750f4ce98f6";
            case "aarch64", "arm64" -> "ac59314b13b99f7688c13953052bbdbd5868460eccc95cb19fc27fa08ae3e64c";
            default -> throw new IOException("Unsupported Linux NGX architecture");
        };
        Path directory = folder.toRealPath();
        Path runtime = directory.resolve(RUNTIME);
        if (!Files.isRegularFile(runtime) || Files.size(runtime) > 160L * 1024 * 1024)
            throw new IOException("Expected NVIDIA's Linux release runtime " + RUNTIME);
        try (var paths = Files.newDirectoryStream(directory, "libnvidia-ngx-dlss.so*")) {
            for (Path path : paths) {
                if (!Files.isSameFile(path, runtime)) throw new IOException("Mixed Linux DLSS versions");
            }
        }
        try (var stream = Files.newInputStream(runtime)) {
            if (!digest.equals(DlssBridgeResolver.hash(stream)))
                throw new IOException("Unexpected Linux DLSS release checksum or architecture");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        return directory;
    }
}
