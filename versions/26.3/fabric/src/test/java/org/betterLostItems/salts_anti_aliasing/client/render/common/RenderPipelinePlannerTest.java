package org.betterLostItems.salts_anti_aliasing.client.render.common;

import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;
import org.betterLostItems.salts_anti_aliasing.client.config.RenderTuning;
import org.betterLostItems.salts_anti_aliasing.client.config.MsaaSampleLevel;
import org.betterLostItems.salts_anti_aliasing.client.config.NisUpscaleQualityPreset;
import org.betterLostItems.salts_anti_aliasing.client.config.SsaaScaleLevel;
import org.betterLostItems.salts_anti_aliasing.client.render.api.RenderBackend;
import org.betterLostItems.salts_anti_aliasing.client.render.api.RenderBackendType;
import org.betterLostItems.salts_anti_aliasing.client.render.api.RenderCapability;
import org.betterLostItems.salts_anti_aliasing.client.render.api.RenderTargetDescriptor;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class RenderPipelinePlannerTest {
    private static final RenderBackend BACKEND = new FullCapabilityBackend();
    private final RenderPipelinePlanner planner = new RenderPipelinePlanner();

    @Test
    void omitsOptionalSharpeningAtZero() {
        PipelinePlan plan = planner.plan(BACKEND, config(AntiAliasingMode.FXAA, 0.0f));

        assertFalse(passIds(plan).contains("nis_sharpen"));
    }

    @Test
    void appendsOneFinalSharpenPassForNonFsrModes() {
        PipelinePlan plan = planner.plan(BACKEND, config(AntiAliasingMode.SMAA, 0.5f));
        List<String> passIds = passIds(plan);

        assertEquals(1, passIds.stream().filter("nis_sharpen"::equals).count());
        assertEquals("nis_sharpen", passIds.getLast());
    }

    @Test
    void nisSharpeningUsesTheResolvedImageWithoutUpscaling() {
        for (var mode : List.of(AntiAliasingMode.OFF, AntiAliasingMode.SMAA, AntiAliasingMode.FXAA)) {
            var config = config(mode, 0.0f);
            config.tuning.sharpener = RenderTuning.Sharpener.NIS;
            var unsharpened = planner.plan(BACKEND, config).passes();
            assertTrue(unsharpened.stream().noneMatch(pass -> pass.id().equals("nis_sharpen")));

            config.sharpenStrength = 0.5f;
            var passes = planner.plan(BACKEND, config).passes();
            assertEquals(unsharpened, passes.subList(0, passes.size() - 1));
            assertEquals("nis_sharpen", passes.getLast().id());
            assertEquals(List.of(mode == AntiAliasingMode.SMAA ? "smaa_color"
                    : mode == AntiAliasingMode.FXAA ? "fxaa_color" : "scene_color"), passes.getLast().readTargets());
        }
    }

    @Test
    void keepsFsrSharpeningInsideTheNativeUpscaler() {
        PipelinePlan plan = planner.plan(BACKEND, config(AntiAliasingMode.FSR3_SUPER_RESOLUTION, 0.5f));
        List<String> passIds = passIds(plan);

        assertTrue(passIds.contains("fsr_super_resolution"));
        assertFalse(passIds.contains("nis_sharpen"));
    }

    @Test
    void plansTheEightHundredPercentSsaaSceneTarget() {
        AntiAliasingConfig config = config(AntiAliasingMode.SSAA, 0.0f);
        config.ssaaScaleLevel = SsaaScaleLevel.X800;
        config.sanitize();

        PipelinePlan plan = planner.plan(BACKEND, config);
        RenderTargetDescriptor sceneColor = plan.targets().stream()
                .filter(target -> target.id().equals("scene_color"))
                .findFirst()
                .orElseThrow();

        assertEquals(8.0f, sceneColor.scale());
        assertTrue(passIds(plan).contains("ssaa_resolve"));
    }

    @Test
    void spatialUpscalersReadTheResolvedInputBeforeFinalSharpening() {
        for (var mode : List.of(AntiAliasingMode.FSR1_UPSCALE, AntiAliasingMode.NIS_UPSCALE, AntiAliasingMode.SGSR1_UPSCALE)) {
            var config = config(mode, .25f);
            for (var method : RenderTuning.SpatialAa.values()) {
                config.tuning.spatialAa = method;
                var plan = planner.plan(BACKEND, config);
                var passes = plan.passes();
                var upscale = passes.get(passes.size() - 2);
                assertEquals(switch (mode) {
                    case NIS_UPSCALE -> "nis_upscale";
                    case FSR1_UPSCALE -> "fsr1_easu";
                    default -> "sgsr1_upscale";
                }, upscale.id());
                assertEquals("nis_sharpen", passes.getLast().id());
                assertEquals(upscale.writeTargets(), passes.getLast().readTargets());
                assertEquals(method == RenderTuning.SpatialAa.TAA, config.usesHistoryBuffers());
                assertEquals(method == RenderTuning.SpatialAa.TAA, plan.targets().stream()
                        .anyMatch(target -> target.id().equals("history_color") && target.persistentAcrossFrames()));
                if (method == RenderTuning.SpatialAa.OFF) {
                    assertEquals(2, passes.size());
                    assertEquals(List.of("scene_color"), upscale.readTargets());
                    continue;
                }
                var resolve = passes.get(passes.size() - 3);
                assertEquals(switch (method) {
                    case FXAA -> "fxaa_resolve";
                    case SMAA -> "smaa_neighborhood_blend";
                    case TAA -> "taa_resolve";
                    case MSAA -> "msaa_scene_resolve";
                    case SSAA -> "ssaa_resolve";
                    case OFF -> throw new AssertionError();
                }, resolve.id());
                assertEquals(resolve.writeTargets(), upscale.readTargets());
                var input = plan.targets().stream().filter(t -> upscale.readTargets().contains(t.id())).findFirst().orElseThrow();
                assertEquals(config.inputScale(), input.scale());
            }
        }
    }

    @Test
    void spatialAaKeepsHandAndStandaloneSettingsSeparateAndRoundsInputFirst() {
        var config = config(AntiAliasingMode.FSR1_UPSCALE, 0);
        config.nisUpscaleQualityPreset = NisUpscaleQualityPreset.QUALITY;
        config.ssaaScaleLevel = SsaaScaleLevel.X800;
        config.tuning.spatialAa = RenderTuning.SpatialAa.SSAA;
        config.tuning.spatialSsaaScale = SsaaScaleLevel.X200;
        assertEquals(1478, config.inputDimension(1920));
        assertEquals(832, config.inputDimension(1080));
        assertEquals(2956, config.sceneDimension(1920));
        assertEquals(1664, config.sceneDimension(1080));
        assertEquals(1.54f, config.sceneRenderScale());

        config.tuning.spatialAa = RenderTuning.SpatialAa.MSAA;
        config.msaaSampleLevel = MsaaSampleLevel.X16;
        config.tuning.spatialMsaaSamples = MsaaSampleLevel.X2;
        config.tuning.spatialAlphaToCoverage = true;
        config.tuning.upscalerHandAa = RenderTuning.HandAa.MSAA_4X;
        assertTrue(config.usesSceneMsaa());
        assertEquals(2, config.sceneSamples().samples());
        assertEquals(List.of(MsaaSampleLevel.X4, MsaaSampleLevel.X8), RenderTuning.spatialSamples(1 | 4 | 8 | 16));
        assertTrue(RenderTuning.spatialSamples(1).isEmpty());
        var next = config.copy();
        next.tuning.upscalerHandAa = RenderTuning.HandAa.OFF;
        assertFalse(config.sceneInputsChanged(next));
        next.tuning.spatialAa = RenderTuning.SpatialAa.TAA;
        assertTrue(config.sceneInputsChanged(next));
        assertTrue(config.sceneAlphaToCoverage());
        assertEquals(4, config.tuning.upscalerHandAa.samples());
        config.mode = AntiAliasingMode.MSAA;
        assertEquals(16, config.sceneSamples().samples());
        assertFalse(config.sceneAlphaToCoverage());
        config.mode = AntiAliasingMode.SSAA;
        assertEquals(8f, config.sceneRenderScale());
        config.tuning.spatialAa = RenderTuning.SpatialAa.TAA;
        assertFalse(config.usesTaa());
        assertFalse(config.usesHistoryBuffers());
        assertFalse(config.usesSceneMsaa());

        config.tuning.spatialMsaaSamples = MsaaSampleLevel.X16;
        config.tuning.spatialSsaaScale = SsaaScaleLevel.X800;
        config.sanitize();
        assertEquals(MsaaSampleLevel.X8, config.tuning.spatialMsaaSamples);
        assertEquals(SsaaScaleLevel.X200, config.tuning.spatialSsaaScale);
        config.tuning.resetSpatialAa(new RenderTuning());
        assertEquals(RenderTuning.SpatialAa.SMAA, config.tuning.spatialAa);
        assertFalse(config.tuning.spatialAlphaToCoverage);
    }

    private static AntiAliasingConfig config(AntiAliasingMode mode, float sharpenStrength) {
        AntiAliasingConfig config = new AntiAliasingConfig();
        config.sanitize();
        config.mode = mode;
        config.sharpenStrength = sharpenStrength;
        config.sanitize();
        return config;
    }

    private static List<String> passIds(PipelinePlan plan) {
        return plan.passes().stream().map(pass -> pass.id()).toList();
    }

    private static final class FullCapabilityBackend implements RenderBackend {
        @Override
        public RenderBackendType type() {
            return RenderBackendType.VULKAN;
        }

        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public Set<RenderCapability> capabilities() {
            return EnumSet.allOf(RenderCapability.class);
        }

        @Override
        public void declareTargets(Collection<RenderTargetDescriptor> targets) {
        }

        @Override
        public List<RenderTargetDescriptor> declaredTargets() {
            return List.of();
        }
    }
}
