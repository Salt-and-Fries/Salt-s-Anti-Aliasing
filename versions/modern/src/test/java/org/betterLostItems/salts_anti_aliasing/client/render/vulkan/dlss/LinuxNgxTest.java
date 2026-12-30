package org.betterLostItems.salts_anti_aliasing.client.render.vulkan.dlss;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

public final class LinuxNgxTest {
    @Test void damagedOrMixedRuntimeIsRejectedBeforeLoading(@TempDir Path folder) throws Exception {
        assertThrows(IOException.class, () -> LinuxNgx.validate(folder));
        Files.writeString(folder.resolve(LinuxNgx.RUNTIME), "not an NVIDIA release");
        assertThrows(IOException.class, () -> LinuxNgx.validate(folder));
        Files.writeString(folder.resolve("libnvidia-ngx-dlss.so"), "a different release");
        assertThrows(IOException.class, () -> LinuxNgx.validate(folder));
    }

    // The Actions jobs use Mesa, never a user's real NVIDIA renderer.
    public static void checkNonNvidiaDevice(DlssVulkanDeviceInfo device) {
        var bridge = new DlssNativeBridge();
        var config = new DlssNativeConfiguration(System.getenv("SALTS_TEST_NGX_BRIDGE"),
                System.getenv("SALTS_TEST_NGX_RUNTIME"), "", 0);
        try {
            assertEquals(DlssRuntimeStatus.VULKAN_DEVICE_MISSING, bridge.configure(config, null));
            for (String requirement : bridge.requirements())
                assertTrue(requirement.matches("(instance|device):VK_[A-Za-z0-9_]+"), requirement);
            assertEquals(DlssRuntimeStatus.UNSUPPORTED, bridge.configure(config, device));
            assertEquals("DLSS 310.9.16 / Linux NGX", bridge.runtimeDescription());
            assertArrayEquals(new long[2], bridge.clearCompatibilityStatistics());
        } finally {
            bridge.shutdown();
        }
    }
}
