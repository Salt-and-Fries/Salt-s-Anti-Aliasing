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
import java.util.Optional;

/**
 * Extracts bundled Windows x64 AMD FSR native files from the mod jar to a loadable directory.
 */
final class FsrBundledNativeResolver {
    private static final String PLATFORM_WINDOWS_X64 = "windows-x86_64";
    private static final String BRIDGE_FILE = "salts_fsr_bridge.dll";
    private static final String RUNTIME_FILE = "amd_fidelityfx_vk.dll";
    private static final String RESOURCE_ROOT =
            "assets/" + SaltsAntiAliasing.MOD_ID + "/native/" + PLATFORM_WINDOWS_X64 + "/";

    private FsrBundledNativeResolver() {
    }

    private record Bundle(Path bridge, Path runtime, String bridgeDigest, String runtimeDigest) {
        FsrNativeConfiguration configuration(String logPath) {
            return new FsrNativeConfiguration(bridge.toString(), runtime.getParent().toString(), logPath);
        }
    }

    // The class loader and its jar are immutable for a game session. Only cache
    // successful extraction, and hash the actual files again at native load.
    private static Bundle installed;

    static synchronized Optional<FsrNativeConfiguration> resolve(String logPath) {
        if (installed != null) return Optional.of(installed.configuration(logPath));
        String activePlatform = platformKey();
        if (!PLATFORM_WINDOWS_X64.equals(activePlatform)) {
            MetricsDiagnostics.infoOnce(
                    "fsr.bundle.unsupported-platform",
                    "fsr.bundle",
                    "bundled_runtime_not_applicable",
                    "requiredPlatform", PLATFORM_WINDOWS_X64,
                    "activePlatform", activePlatform,
                    "osName", System.getProperty("os.name", ""),
                    "osArchitecture", System.getProperty("os.arch", "")
            );
            return Optional.empty();
        }

        try {
            ResourceBytes bridge = readResource(BRIDGE_FILE);
            ResourceBytes runtime = readResource(RUNTIME_FILE);
            String bundleHash = hashText(bridge.sha256() + runtime.sha256()).substring(0, 16);
            Path extractDirectory = LoaderAccess.gameDir()
                    .resolve(SaltsAntiAliasing.MOD_ID)
                    .resolve("native")
                    .resolve(modVersion())
                    .resolve(PLATFORM_WINDOWS_X64)
                    .resolve(bundleHash);

            Files.createDirectories(extractDirectory);
            Path bridgePath = extractIfNeeded(bridge, extractDirectory.resolve(BRIDGE_FILE));
            Path runtimePath = extractIfNeeded(runtime, extractDirectory.resolve(RUNTIME_FILE));
            MetricsDiagnostics.info(
                    "fsr.bundle",
                    "bundled_runtime_resolved",
                    "platform", activePlatform,
                    "modVersion", modVersion(),
                    "bundleHash", bundleHash,
                    "bridgePath", bridgePath,
                    "bridgeSizeBytes", bridge.bytes().length,
                    "bridgeSha256", bridge.sha256(),
                    "runtimePath", runtimePath,
                    "runtimeSizeBytes", runtime.bytes().length,
                    "runtimeSha256", runtime.sha256(),
                    "logPath", logPath
            );
            installed = new Bundle(bridgePath.toAbsolutePath(), runtimePath.toAbsolutePath(),
                    bridge.sha256(), runtime.sha256());
            return Optional.of(installed.configuration(logPath));
        } catch (IOException | NoSuchAlgorithmException exception) {
            SaltsAntiAliasing.LOGGER.warn("Unable to extract bundled AMD FSR native runtime", exception);
            MetricsDiagnostics.error(
                    "fsr.bundle",
                    "bundled_runtime_resolution_failed",
                    exception,
                    "platform", activePlatform,
                    "modVersion", modVersion(),
                    "resourceRoot", RESOURCE_ROOT
            );
            return Optional.empty();
        }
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

    private static ResourceBytes readResource(String fileName) throws IOException, NoSuchAlgorithmException {
        String resourcePath = RESOURCE_ROOT + fileName;
        try (InputStream stream = FsrBundledNativeResolver.class.getClassLoader().getResourceAsStream(resourcePath)) {
            if (stream == null) {
                throw new IOException("Missing bundled FSR native resource: " + resourcePath);
            }

            byte[] bytes = stream.readAllBytes();
            return new ResourceBytes(fileName, bytes, sha256(bytes));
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

    private static String platformKey() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String arch = System.getProperty("os.arch", "").toLowerCase();
        boolean windows = os.startsWith("windows");
        boolean x64 = arch.equals("amd64") || arch.equals("x86_64");
        return windows && x64 ? PLATFORM_WINDOWS_X64 : "";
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

    private record ResourceBytes(String fileName, byte[] bytes, String sha256) {
    }
}
