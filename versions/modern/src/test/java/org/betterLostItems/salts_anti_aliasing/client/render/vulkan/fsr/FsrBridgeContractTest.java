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
        String dll = System.mapLibraryName("amd_fidelityfx_vk");
        assertThrows(IOException.class, () -> FsrNativeBridge.resolveRuntime(root));
        Path file = Files.createFile(root.resolve(dll));
        assertEquals(file.toRealPath(), FsrNativeBridge.resolveRuntime(file));
        assertEquals(file.toRealPath(), FsrNativeBridge.resolveRuntime(root));
        assertThrows(IOException.class, () -> FsrNativeBridge.resolveRuntime(root.resolve("wrong.dll")));
    }

    @Test
    void canonicalPlatformNamesAndUnsupportedHosts() {
        for (String arch : java.util.List.of("x86_64", "AMD64", "aarch64", "arm64")) {
            String cpu = arch.equals("AMD64") || arch.equals("x86_64") ? "x86_64" : "arm64";
            var linux = FsrBundledNativeResolver.platform("LINUX", arch).orElseThrow();
            var mac = FsrBundledNativeResolver.platform("Mac OS X", arch).orElseThrow();
            assertEquals("linux-" + cpu, linux.key());
            assertEquals("macos-" + cpu, mac.key());
            assertTrue(linux.bridge().endsWith(".so"));
            assertTrue(mac.runtime().endsWith(".dylib"));
            assertEquals(mac, FsrBundledNativeResolver.platform("Darwin", arch).orElseThrow());
        }
        assertTrue(FsrBundledNativeResolver.platform("Windows 11", "arm64").isEmpty());
        assertTrue(FsrBundledNativeResolver.platform("Linux", "i386").isEmpty());
        assertTrue(FsrBundledNativeResolver.platform("Unknown", "amd64").isEmpty());
    }

    @Test
    void extractionRepairsChangedFilesInAPathWithSpaces() throws Exception {
        var host = FsrBundledNativeResolver.host().orElseThrow();
        var directory = root.resolve("AA tests");
        var bundle = FsrBundledNativeResolver.extract(host, directory);
        long size = Files.size(bundle.runtime());
        assertTrue(size > 1024);
        Files.writeString(bundle.runtime(), "broken");
        Files.delete(bundle.bridge());
        assertEquals(bundle, FsrBundledNativeResolver.extract(host, directory));
        assertEquals(size, Files.size(bundle.runtime()));
        assertEquals(bundle.runtime().toRealPath(), FsrNativeBridge.resolveRuntime(bundle.runtime().getParent()));
    }

    @Test
    void fidelityFxExportsAreLoadableOnThisHost() throws Exception {
        var host = FsrBundledNativeResolver.host().orElseThrow();
        Path library = Path.of(getClass().getResource("/" + host.root() + host.runtime()).toURI());
        try (var arena = java.lang.foreign.Arena.ofConfined()) {
            var symbols = java.lang.foreign.SymbolLookup.libraryLookup(library, arena);
            for (String name : java.util.List.of("ffxCreateContext", "ffxDestroyContext", "ffxConfigure",
                    "ffxQuery", "ffxDispatch")) assertTrue(symbols.find(name).isPresent(), name);
            if (!host.key().startsWith("windows-")) assertTrue(symbols.find("saltsBindVulkan").isPresent());
        }
    }

    @Test
    void packagedBridgeNegotiatesEveryRequiredExportAndFrameField() throws Exception {
        var host = FsrBundledNativeResolver.host().orElseThrow();
        Path dll = Path.of(getClass().getResource("/" + host.root() + host.bridge()).toURI());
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
