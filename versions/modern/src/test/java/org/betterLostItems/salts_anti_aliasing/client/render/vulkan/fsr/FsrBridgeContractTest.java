package org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

final class FsrBridgeContractTest {
    @TempDir Path root;

    @Test
    void explicitPathIsCanonicalAndMissingFilesCannotFallBackToLoaderSearch() throws Exception {
        String dll = System.getProperty("os.name", "").startsWith("Windows")
                ? "amd_fidelityfx_vk.dll" : "libamd_fidelityfx_vk.so";
        assertThrows(IOException.class, () -> FsrNativeBridge.resolveRuntime(root));
        Path file = Files.createFile(root.resolve(dll));
        assertEquals(file.toRealPath(), FsrNativeBridge.resolveRuntime(file));
        assertEquals(file.toRealPath(), FsrNativeBridge.resolveRuntime(root));
        assertThrows(IOException.class, () -> FsrNativeBridge.resolveRuntime(root.resolve("wrong.dll")));
    }

    @Test
    void packagedBridgeNegotiatesEveryRequiredExportAndFrameFieldOnWindowsX64() throws Exception {
        if (!System.getProperty("os.name").startsWith("Windows") ||
                !java.util.Set.of("amd64", "x86_64").contains(System.getProperty("os.arch"))) {
            assertTrue(FsrBundledNativeResolver.resolve("").isEmpty());
            return;
        }
        Path dll = Path.of(getClass().getResource(
                "/assets/salts_anti_aliasing/native/windows-x86_64/salts_fsr_bridge.dll").toURI());
        assertTrue(Files.isRegularFile(dll));
        System.load(dll.toAbsolutePath().toString());
        var negotiate = FsrNativeBridge.class.getDeclaredMethod("negotiateNative", Class.class);
        negotiate.setAccessible(true);
        assertEquals(1, negotiate.invoke(null, FsrEvaluateParameters.class));
        var shutdown = FsrNativeBridge.class.getDeclaredMethod("shutdownNative");
        shutdown.setAccessible(true);
        shutdown.invoke(null);
        shutdown.invoke(null);
    }
}
