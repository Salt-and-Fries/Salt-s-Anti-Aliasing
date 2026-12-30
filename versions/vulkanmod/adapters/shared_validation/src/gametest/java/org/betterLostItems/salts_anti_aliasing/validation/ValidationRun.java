package org.betterLostItems.salts_anti_aliasing.validation;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.fabricmc.loader.api.FabricLoader;
import org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.MsaaSampleLevel;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanNativeDeviceRegistry;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.VulkanImageResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.*;

/** Shared by Fabric GameTest and the integrated-server harness on older releases. */
final class ValidationRun {
    private final String runId = Objects.requireNonNull(System.getenv("SALTS_VULKANMOD_RUN_ID"), "Missing run ID");
    private final Set<AntiAliasingMode> requested = EnumSet.noneOf(AntiAliasingMode.class);
    private final Map<AntiAliasingMode, JsonObject> completed = new EnumMap<>(AntiAliasingMode.class);
    private final boolean full;
    private long generation, resolves, terrain, world, hand, opaque;
    private long initialImageBytes, finalImageBytes;

    ValidationRun() {
        String modes = System.getenv("SALTS_VULKANMOD_TEST_MODES");
        full = modes == null;
        if (full) requested.addAll(AntiAliasingMode.implementedModes());
        else for (String token : modes.split(",", -1)) {
            var mode = AntiAliasingMode.valueOf(token.trim());
            if (!AntiAliasingMode.implementedModes().contains(mode) || !requested.add(mode))
                throw new IllegalArgumentException("Unknown or duplicate test mode " + token);
        }
    }

    boolean full() { return full; }
    boolean onlyOff() { return requested.equals(Set.of(AntiAliasingMode.OFF)); }
    boolean wants(AntiAliasingMode mode) { return requested.contains(mode); }

    void begin(AntiAliasingMode mode) {
        generation = RenderingHealth.lastFrame().generation();
        resolves = SaltsVulkanModClient.resolvedFrames();
        terrain = TerrainProjectionChecks.checked();
        world = SaltsVulkanModClient.worldMultisamplePasses();
        hand = SaltsVulkanModClient.handMultisamplePasses();
        opaque = SaltsVulkanModClient.opaqueCaptures();
        SaltsVulkanModClient.configure(mode);
    }

    static void assertFrame(AntiAliasingMode mode, long before) {
        if (SaltsVulkanModClient.failure() != null) throw SaltsVulkanModClient.failure();
        var outcome = RenderingHealth.lastFrame();
        if (outcome.generation() <= before || outcome.requested() != mode || outcome.effective() != mode
                || !outcome.success() || !outcome.secondaryFailure().isEmpty())
            throw new AssertionError("No fresh successful " + mode + " frame after " + before + ". Last outcome " + outcome);
    }

    static int expectedSamples(int mask, int requested) {
        int expected = Integer.highestOneBit(mask & (Integer.highestOneBit(requested) * 2 - 1));
        // A Vulkan device may support 4x as its only multisample count.
        if (requested == 2 && expected < 2 && (mask & 4) != 0) return 4;
        if (expected < 2) throw new AssertionError("No multisample support for " + requested + "x, mask " + mask);
        return expected;
    }

    static void verifyMsaa(long before, MsaaSampleLevel samples, boolean coverage) {
        assertFrame(AntiAliasingMode.MSAA, before);
        var config = SaltsVulkanModClient.configSnapshot();
        int expected = expectedSamples(SaltsVulkanModClient.worldSampleMask(), samples.samples());
        if (config.msaaSampleLevel != samples || config.msaaAlphaToCoverage != coverage
                || SaltsVulkanModClient.worldCoverage() != coverage || SaltsVulkanModClient.samples() != expected
                || RenderingHealth.lastFrame().samples() != expected)
            throw new AssertionError("Wrong live settings for " + samples + "/" + coverage + ", expected " + expected);
    }

    static void setMsaa(MsaaSampleLevel samples, boolean coverage) {
        var runtime = SaltsAntiAliasingClient.runtime();
        runtime.setMsaaSampleLevel(samples);
        runtime.setMsaaAlphaToCoverage(coverage);
    }

    void verify(AntiAliasingMode mode) {
        if (VulkanNativeDeviceRegistry.latest() == null || !VulkanNativeDeviceRegistry.latest().complete())
            throw new AssertionError("Missing initialized Vulkan device");
        assertFrame(mode, generation);
        if (mode == AntiAliasingMode.OFF) initialImageBytes = VulkanImageResource.ownedBytes();
        if (!wants(mode)) return; // Initial OFF reference image for a filtered run.
        long rendered = SaltsVulkanModClient.resolvedFrames() - resolves;
        long projections = TerrainProjectionChecks.checked() - terrain;
        long worldDraws = SaltsVulkanModClient.worldMultisamplePasses() - world;
        long handDraws = SaltsVulkanModClient.handMultisamplePasses() - hand;
        long captures = SaltsVulkanModClient.opaqueCaptures() - opaque;
        if (mode != AntiAliasingMode.OFF && rendered < 30) throw new AssertionError(mode + " only resolved " + rendered + " frames");
        if (mode.usesHistoryBuffers() && projections < 20) throw new AssertionError(mode + " missing terrain projection checks");
        if (mode == AntiAliasingMode.MSAA && (worldDraws < 20 || SaltsVulkanModClient.samples() < 2))
            throw new AssertionError("No multisampled world draws");
        if (mode.usesDedicatedUpscalePass() && (handDraws < 20 || SaltsVulkanModClient.handSamples() < 2))
            throw new AssertionError(mode + " did not draw a multisampled hand");
        if (mode.usesFsrQualityControl() && captures < 20) throw new AssertionError(mode + " opaque capture did not run");
        var outcome = RenderingHealth.lastFrame();
        var row = new JsonObject();
        row.addProperty("mode", mode.name());
        row.addProperty("generation", outcome.generation());
        row.addProperty("resolves", rendered);
        row.addProperty("projections", projections);
        row.addProperty("samples", outcome.samples());
        row.addProperty("worldPasses", worldDraws);
        row.addProperty("handPasses", handDraws);
        row.addProperty("opaqueCaptures", captures);
        if (completed.put(mode, row) != null) throw new AssertionError("Duplicate validation mode " + mode);
    }

    void verifyDisconnected() {
        finalImageBytes = VulkanImageResource.ownedBytes();
        if (!SaltsVulkanModClient.graphicsReleased() || finalImageBytes > initialImageBytes)
            throw new AssertionError("World resources retained after disconnect, " + initialImageBytes + " -> " + finalImageBytes);
    }

    void finish() {
        if (!completed.keySet().equals(requested)) throw new AssertionError("Incomplete run " + completed.keySet() + " of " + requested);
        var report = new JsonObject();
        report.addProperty("runId", runId);
        report.addProperty("status", "PASS");
        report.addProperty("deviceValidated", true);
        report.addProperty("initialImageBytes", initialImageBytes);
        report.addProperty("disconnectedImageBytes", finalImageBytes);
        var rows = new JsonArray();
        completed.values().forEach(rows::add);
        report.add("completed", rows);
        report.add("skipped", new JsonArray());
        try {
            Files.writeString(FabricLoader.getInstance().getGameDir().resolve("salts-validation-result.json"),
                    report.toString(), StandardOpenOption.CREATE_NEW);
        } catch (IOException error) {
            throw new AssertionError("Cannot write unique validation result", error);
        }
    }
}
