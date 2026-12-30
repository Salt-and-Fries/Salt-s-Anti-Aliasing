package org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr;

import org.betterLostItems.salts_anti_aliasing.client.platform.LoaderAccess;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.metrics.MetricsDiagnostics;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;

/**
 * Extracts host-specific AMD FSR native files from the mod jar to a loadable directory.
 */
final class FsrBundledNativeResolver {
    record Platform(String key, String bridge, String runtime) {
        String root() {
            return "assets/" + SaltsAntiAliasing.MOD_ID + "/native/" + key + "/";
        }
    }

    static Optional<Platform> platform(String osName, String architecture) {
        String os = osName.toLowerCase(Locale.ROOT);
        String arch = switch (architecture.toLowerCase(Locale.ROOT)) {
            case "amd64", "x86_64" -> "x86_64";
            case "aarch64", "arm64" -> "arm64";
            default -> "";
        };
        if (arch.isEmpty()) return Optional.empty();
        if (os.startsWith("windows") && arch.equals("x86_64"))
            return Optional.of(new Platform("windows-x86_64", "salts_fsr_bridge.dll", "amd_fidelityfx_vk.dll"));
        if (os.equals("linux"))
            return Optional.of(new Platform("linux-" + arch, "libsalts_fsr_bridge.so", "libamd_fidelityfx_vk.so"));
        if (os.startsWith("mac") || os.equals("darwin"))
            return Optional.of(new Platform("macos-" + arch, "libsalts_fsr_bridge.dylib", "libamd_fidelityfx_vk.dylib"));
        return Optional.empty();
    }

    static Optional<Platform> host() {
        return platform(System.getProperty("os.name", ""), System.getProperty("os.arch", ""));
    }

    private FsrBundledNativeResolver() {
    }

    record Bundle(Path bridge, Path runtime, String bridgeDigest, String runtimeDigest) {
        FsrNativeConfiguration configuration(String logPath) {
            return new FsrNativeConfiguration(bridge.toString(), runtime.getParent().toString(), logPath);
        }
    }

    // The class loader and its jar are immutable for a game session. Only cache
    // successful extraction, and hash the actual files again at native load.
    private static Bundle installed;

    static synchronized Optional<FsrNativeConfiguration> resolve(String logPath) {
        if (installed != null) return Optional.of(installed.configuration(logPath));
        Platform activePlatform = host().orElse(null);
        if (activePlatform == null) {
            MetricsDiagnostics.infoOnce(
                    "fsr.bundle.unsupported-platform",
                    "fsr.bundle",
                    "bundled_runtime_not_applicable",
                    "osName", System.getProperty("os.name", ""),
                    "osArchitecture", System.getProperty("os.arch", "")
            );
            return Optional.empty();
        }

        try {
            installed = extract(activePlatform, LoaderAccess.gameDir()
                    .resolve(SaltsAntiAliasing.MOD_ID).resolve("native").resolve(modVersion()));
            MetricsDiagnostics.info(
                    "fsr.bundle",
                    "bundled_runtime_resolved",
                    "platform", activePlatform.key(),
                    "bridgePath", installed.bridge(),
                    "runtimePath", installed.runtime(),
                    "bridgeSha256", installed.bridgeDigest(),
                    "runtimeSha256", installed.runtimeDigest(),
                    "logPath", logPath
            );
            return Optional.of(installed.configuration(logPath));
        } catch (IOException | NoSuchAlgorithmException exception) {
            SaltsAntiAliasing.LOGGER.warn("Unable to extract bundled AMD FSR native runtime", exception);
            MetricsDiagnostics.error(
                    "fsr.bundle",
                    "bundled_runtime_resolution_failed",
                    exception,
                    "platform", activePlatform.key(),
                    "modVersion", modVersion(),
                    "resourceRoot", activePlatform.root()
            );
            return Optional.empty();
        }
    }

    static Bundle extract(Platform platform, Path directory) throws IOException, NoSuchAlgorithmException {
        ResourceBytes bridge = readResource(platform.root() + platform.bridge());
        ResourceBytes runtime = readResource(platform.root() + platform.runtime());
        String hash = hashText(bridge.sha256() + runtime.sha256()).substring(0, 16);
        Path target = directory.resolve(platform.key()).resolve(hash).toAbsolutePath();
        Files.createDirectories(target);
        return new Bundle(extractIfNeeded(bridge, target.resolve(platform.bridge())),
                extractIfNeeded(runtime, target.resolve(platform.runtime())), bridge.sha256(), runtime.sha256());
    }

    static synchronized void verifyBeforeLoad(FsrNativeConfiguration configuration) throws IOException {
        Bundle bundle = installed;
        if (bundle == null || !configuration.equals(bundle.configuration(configuration.logPath()))) return;
        try {
            if (matches(bundle.bridge(), bundle.bridgeDigest()) && matches(bundle.runtime(), bundle.runtimeDigest())) return;
        } catch (NoSuchAlgorithmException failure) {
            installed = null;
            throw new IOException("SHA-256 unavailable", failure);
        } catch (IOException failure) {
            installed = null;
            throw failure;
        }
        installed = null;
        if (!resolve(configuration.logPath()).filter(configuration::equals).isPresent())
            throw new IOException("Cannot repair the FSR installation");
    }

    private static boolean matches(Path path, String expected) throws IOException, NoSuchAlgorithmException {
        if (!Files.isRegularFile(path)) return false;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream input = Files.newInputStream(path)) {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        return expected.equals(HexFormat.of().formatHex(digest.digest()));
    }

    private static ResourceBytes readResource(String resourcePath) throws IOException, NoSuchAlgorithmException {
        try (InputStream stream = FsrBundledNativeResolver.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IOException("Missing bundled FSR native resource: " + resourcePath);
            }

            byte[] bytes = stream.readAllBytes();
            return new ResourceBytes(bytes, sha256(bytes));
        }
    }

    private static Path extractIfNeeded(ResourceBytes resource, Path target) throws IOException, NoSuchAlgorithmException {
        if (matches(target, resource.sha256())) {
            return target;
        }

        Path temp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            Files.write(temp, resource.bytes());
            try {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
        return target;
    }

    private static String modVersion() {
        return LoaderAccess.version(SaltsAntiAliasing.MOD_ID)
                .orElse("dev")
                .replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String sha256(byte[] bytes) throws NoSuchAlgorithmException {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static String hashText(String value) throws NoSuchAlgorithmException {
        return sha256(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private record ResourceBytes(byte[] bytes, String sha256) {
    }
}
