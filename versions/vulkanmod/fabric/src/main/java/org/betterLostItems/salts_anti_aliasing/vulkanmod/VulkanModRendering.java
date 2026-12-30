package org.betterLostItems.salts_anti_aliasing.vulkanmod;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import org.betterLostItems.salts_anti_aliasing.client.SaltsAntiAliasingClient;
import org.betterLostItems.salts_anti_aliasing.client.config.*;
import org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugAnalyzer;
import org.betterLostItems.salts_anti_aliasing.client.debug.EdgeDebugStats;
import org.betterLostItems.salts_anti_aliasing.client.render.common.FrameDecision;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth;
import org.betterLostItems.salts_anti_aliasing.client.render.common.RenderRuntime;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanNativeDeviceRegistry;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.VulkanHeapBudget;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.FsrRuntime;
import org.betterLostItems.salts_anti_aliasing.client.render.vulkan.fsr.NativeDrainException;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.gpu.*;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.motion.EntityMotionGeometry;
import org.betterLostItems.salts_anti_aliasing.vulkanmod.motion.ParticleMotionGeometry;

import static org.betterLostItems.salts_anti_aliasing.vulkanmod.SaltsVulkanModClient.*;
import static org.lwjgl.vulkan.VK10.*;

/** Shared world/hand lifecycle. The concrete entry point supplies only typed renderer hooks. */
public abstract class VulkanModRendering implements ClientModInitializer {
    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger("salts_anti_aliasing");
    private static final TemporalView temporal = new TemporalView();
    private static final EdgeDebugAnalyzer edgeAnalyzer = new EdgeDebugAnalyzer();
    private static final MotionStreams streams = new MotionStreams();
    private static AntiAliasingConfig requested = new AntiAliasingConfig();
    static AntiAliasingConfig config = requested;
    static VulkanContext context;
    private static VulkanPostEffects effects;
    private static NativeUpscalers nativeUpscalers;
    static MultisampleWorld msaa, hand;
    private record Samples(long image, int color, int depth, int width, int height,
                           int samples, boolean coverage, int frames, int colorUsage) {}
    private static boolean retireFailedHand;
    private static Samples msaaKey, handKey, unavailableHand;
    private static VulkanFrameResources[] handFrames;
    private static VulkanImageResource opaque;
    static TextureTarget scene;
    static RenderTarget output, redirectedScene;
    static boolean renderingWorld, renderingHand;
    private static boolean reloadPending, activeWorld, resolvedWorld, handAttempted;
    private static boolean creatingScene;
    public static boolean creatingScene() { return creatingScene; }
    private static long worldPassesBeforeFrame, resolvedFrames, opaqueCaptures;
    private static long retiredWorldPasses, retiredHandPasses;
    private static int inputWidth, inputHeight, lastMipBias;
    private static RuntimeException failure, captureFailure;
    private static long failedGeneration, retryAt;
    private static int attempts;
    private static final int MAX_RETRIES = 3;

    private static int viewDepth;
    public static void enterView() { viewDepth++; }
    public static void exitView() { viewDepth--; }
    public static boolean nestedView() { return viewDepth > 1; }
    // Extraction can precede renderLevel. Standalone zoom/panorama calls enter view
    // depth one without starting our main world and must not advance its history.
    public static boolean particleView() { return viewDepth == 0 || (viewDepth == 1 && renderingWorld); }

    public static AntiAliasingConfig configSnapshot() { return requested.copy(); }
    public static int particleQuads() { return streams.particleQuads(); }
    public static int mipBiasQuarterSteps() { return renderingWorld && !nestedView() ? lastMipBias : 0; }
    public static int lastMipBiasQuarterSteps() { return lastMipBias; }
    public static long opaqueCaptures() { return opaqueCaptures; }
    public static RuntimeException failure() { return failure; }
    public static long resolvedFrames() { return resolvedFrames; }
    public static int inputWidth() { return inputWidth; }
    public static int inputHeight() { return inputHeight; }
    public static int samples() { return config.usesSceneMsaa() && msaa != null ? msaa.samples() : 1; }
    public static int handSamples() { return hand == null || unavailableHand != null ? 1 : hand.samples(); }
    public static long worldMultisamplePasses() { return retiredWorldPasses + (msaa == null ? 0 : msaa.begunPasses()); }
    public static int worldSampleMask() { return msaa == null ? 1 : msaa.supportedSamples(); }
    public static boolean worldCoverage() { return msaa != null && msaa.coverage(); }
    public static boolean handCoverage() { return hand != null && hand.coverage(); }
    public static boolean graphicsReleased() {
        return context == null && msaa == null && hand == null && scene == null && effects == null && opaque == null;
    }
    public static int handSampleMask() { return hand == null ? 1 : hand.supportedSamples(); }
    public static float uploadedSharpenStrength() { return effects == null ? 0 : effects.uploadedSharpenStrength(); }
    public static long handMultisamplePasses() { return retiredHandPasses + (hand == null ? 0 : hand.begunPasses()); }
    public static RenderTarget sceneOverride() { return renderingWorld && !nestedView() ? redirectedScene : null; }
    public static boolean temporalActive() { return renderingWorld && !nestedView() && config.usesHistoryBuffers(); }
    public static TemporalView temporal() { return temporal; }

    @Override public void onInitializeClient() {
        SaltsAntiAliasingClient.initialize(new RenderRuntime.Adapter() {
            public void changed(AntiAliasingConfig next) {
                var previous = requested;
                requested = next;
                if (previous.tuning.upscalerHandAa != next.tuning.upscalerHandAa
                        || previous.tuning.upscalerHandAlphaToCoverage != next.tuning.upscalerHandAlphaToCoverage)
                    unavailableHand = null;
                if (previous.mode != next.mode || previous.debugViewsEnabled != next.debugViewsEnabled)
                    edgeAnalyzer.reset(next.mode);
                if (previous.sceneInputsChanged(next) || (failure != null
                        && (previous.sharpenStrength != next.sharpenStrength || previous.tuning.debugView != next.tuning.debugView))) {
                    temporal.invalidate();
                    clearFailure();
                }
                if (previous.mode.usesFsrFrameGeneration() != next.mode.usesFsrFrameGeneration()) {
                    var fsr = FsrRuntime.instance();
                    if (fsr.isFrameGenerationSwapchainRequested() != next.mode.usesFsrFrameGeneration())
                        fsr.configure(next);
                    if (VulkanNativeDeviceRegistry.latest() != null) scheduleSwapChainUpdate();
                }
            }

            public boolean frameGenerationConnected() { return true; }
            public EdgeDebugStats edgeStats() { return edgeAnalyzer.latestStats(); }
            public void retry() { resourcesReloaded(); }
            public String status() { return RenderingHealth.describe(requested.mode) + " / VulkanMod"; }
            public String allocations() {
                var result = RenderingHealth.lastFrame();
                var estimate = SceneBudget.estimate(requested, result.outputWidth(), result.outputHeight());
                return String.format(java.util.Locale.ROOT, "AA backend images: %.1f MiB / %s",
                        VulkanImageResource.ownedBytes() / 1048576.0, estimate.describe());
            }
            public String motionSummary() {
                return "Moving vertices: " + EntityMotionGeometry.coverage().movingVertices() + " / particles: " + particleQuads();
            }
            public String motionDetails() { return EntityMotionGeometry.coverage().toString(); }
        });
    }

    public static void configure(AntiAliasingMode mode) {
        configure(c -> {
            c.mode = mode;
            c.tuning.debugView = RenderTuning.DebugView.NONE;
            c.debugViewsEnabled = false;
        });
    }

    public static void configure(java.util.function.Consumer<AntiAliasingConfig> editor) {
        SaltsAntiAliasingClient.runtime().editSettingsLive(editor);
        clearFailure();
    }

    public static void resourcesReloaded() {
        clearFailure();
        reloadPending = true;
        temporal.invalidate();
    }

    private static void clearFailure() {
        attempts = 0;
        failure = null;
        unavailableHand = null;
    }

    public static boolean motionEligible() {
        if (failure != null || !requested.usesHistoryBuffers() || !requested.tuning.entityMotion) return false;
        return renderingWorld ? config.usesHistoryBuffers() :
                executable(requested.mode) || (requested.mode.usesFsrFrameGeneration()
                        && executable(AntiAliasingMode.FSR3_SUPER_RESOLUTION));
    }

    private static boolean executable(AntiAliasingMode mode) {
        if (failure != null) return false;
        if (requested.usesSceneMsaa() && !NativeVulkanSetup.dynamicRenderingEnabled()) return false;
        if (mode.usesFsrFrameGeneration() && !FsrRuntime.instance().isFrameGenerationSwapchainOwned()) return false;
        return SaltsAntiAliasingClient.runtime().canConfigureMode(mode);
    }

    public static void renderMainWorld(Runnable render) {
        var client = Minecraft.getInstance();
        if (client.level == null || !recording() || !AcquiredImageWait.claimMainView()) {
            render.run();
            return;
        }
        boolean returned = false;
        try {
            beginWorld(client);
            render.run();
            returned = true;
        } finally {
            try {
                // A cancelled renderLevel never reached the world resolve hook. Do not
                // resolve a partial scene or commit it as a valid temporal sample.
                if (!returned || renderingWorld) {
                    temporal.invalidate();
                    EntityMotionGeometry.endWorldCapture();
                    if (config.mode.usesFsrFrameGeneration()) FsrRuntime.instance().discardPreparedFrame();
                    RenderingHealth.failure(config.mode, "World rendering interrupted");
                    if (renderingWorld) {
                        renderingWorld = false;
                        redirectedScene = null;
                        endPass();
                        restoreMain();
                    }
                }
                endHand();
            } finally {
                renderingWorld = renderingHand = resolvedWorld = false;
                redirectedScene = null;
                RenderingHealth.finish();
            }
        }
    }

    private static void beginWorld(Minecraft client) {
        activeWorld = true;
        handAttempted = resolvedWorld = false;
        captureFailure = null;
        var fsr = FsrRuntime.instance();
        if (fsr.consumeFrameGenerationSurfaceReconfigurationRequested()) scheduleSwapChainUpdate();
        if (failure != null && requested.mode.usesFsrQualityControl()) {
            if (failedGeneration != fsr.recoveryGeneration()) clearFailure();
            else if (failure instanceof NativeUpscalers.FrameGenerationFailure rejected) {
                // The failed frame has now been submitted. Disable interpolation without
                // changing the desired mode, and let FrameDecision select ordinary FSR3.
                fsr.onFrameGenerationEvaluationFailure(rejected.result);
                clearFailure();
            }
            else if (attempts <= MAX_RETRIES && System.nanoTime() >= retryAt) failure = null;
        }
        if (reloadPending) {
            releaseGraphics();
            reloadPending = false;
        }
        output = client.getMainRenderTarget();
        var decision = FrameDecision.resolve(requested, output.width, output.height, VulkanModRendering::executable);
        config = requested;
        if (decision.effective() != requested.mode) {
            config = requested.copy();
            decision.applyTo(config);
        }
        RenderingHealth.begin(decision);
        if (failure != null) RenderingHealth.failure(decision.effective(), failure.getMessage());
        if (config.mode == AntiAliasingMode.OFF && (failure != null || config.sharpenStrength <= 0 && !config.debugViewsEnabled)) {
            if (context != null) releaseGraphics();
            else {
                output = null;
                clearCapture();
            }
            return;
        }
        try {
            prepareWorld(client, decision);
            if (decision.temporal() && config.tuning.entityMotion) EntityMotionGeometry.beginFrame(config);
            else clearCapture();
        } catch (RuntimeException error) {
            requireRecoverySafe(error);
            failed(error);
            renderingWorld = false;
            redirectedScene = null;
            restoreMain();
        }
    }

    private static void requireRecoverySafe(RuntimeException error) {
        if (error instanceof NativeDrainException) throw error;
        VulkanContext.requireUsableDevice(error);
    }

    private static void failed(RuntimeException error) {
        failure = error;
        temporal.invalidate();
        attempts++;
        if (config.mode.usesFsrQualityControl()) {
            var fsr = FsrRuntime.instance();
            if (config.mode.usesFsrFrameGeneration()) fsr.discardPreparedFrame();
            failedGeneration = fsr.recoveryGeneration();
            retryAt = System.nanoTime() + (250_000_000L << Math.min(attempts, MAX_RETRIES));
        }
        RenderingHealth.failure(config.mode, error.getMessage());
        if (attempts == 1) LOGGER.error("{} failed. Rendering the original scene.", config.mode, error);
    }

    private static void checkTargetBudget(String label, int width, int height, int samples) {
        var budget = VulkanHeapBudget.read(context.device(), context.allocator());
        long pixels = (long) width * height * samples;
        var request = new SceneBudget(pixels, pixels * 8L);
        // Let the multisample allocator retry supported lower counts under pressure.
        if (samples == 1 && budget.impossible(pixels * 4L))
            throw new IllegalArgumentException(label + " exceeds the largest GPU heap. " + request.describe());
        budget.warnIfTight(label, request);
    }

    private static void prepareWorld(Minecraft client, FrameDecision decision) {
        if (context == null) {
            context = createContext();
            nativeUpscalers = new NativeUpscalers(context);
        }
        if (effects == null || effects.framesInFlight() != framesInFlight()) {
            if (effects != null) effects.close();
            effects = new VulkanPostEffects(context, framesInFlight());
            effects.vendor(nativeUpscalers);
            effects.debugSamples(VulkanModRendering::debugSample);
            temporal.invalidate();
        }
        var destination = borrow(output, false);
        int width = destination.width, height = destination.height;
        if (width != decision.outputWidth() || height != decision.outputHeight())
            RenderingHealth.begin(new FrameDecision(decision.requested(), decision.effective(), width, height,
                    decision.temporal(), decision.multisample()));
        boolean sdk = config.mode.usesDlssQualityControl() || config.mode.usesXessQualityControl() || config.mode.usesFsrQualityControl();
        if (!sdk) nativeUpscalers.deactivate();
        boolean separate = config.usesInternalResolutionPath() || (destination.usage & VK_IMAGE_USAGE_SAMPLED_BIT) == 0;
        retireUnused(separate, decision.multisample());
        effects.opaque(null);
        if (separate) {
            int sceneWidth = config.sceneDimension(width);
            int sceneHeight = config.sceneDimension(height);
            if (sdk) {
                var resolution = nativeUpscalers.size(config, width, height);
                sceneWidth = resolution.width();
                sceneHeight = resolution.height();
            }
            if (scene == null || scene.width != sceneWidth || scene.height != sceneHeight) {
                NativeVulkanSetup.checkSceneSize(sceneWidth, sceneHeight);
                if (scene != null) {
                    awaitCompletion();
                    scene.destroyBuffers();
                    scene = null;
                }
                checkTargetBudget("VulkanMod scene", sceneWidth, sceneHeight, 1);
                creatingScene = true;
                try { scene = createScene(sceneWidth, sceneHeight); }
                finally { creatingScene = false; }
            }
            redirectedScene = scene;
        }
        var target = redirectedScene == null ? output : redirectedScene;
        if (decision.multisample()) {
            var color = borrow(target, false);
            var depth = borrow(target, true);
            var key = new Samples(target == output ? 0L : color.image, color.format, depth.format,
                    color.width, color.height, config.sceneSamples().samples(), config.sceneAlphaToCoverage(), framesInFlight(), color.usage);
            if (!key.equals(msaaKey)) {
                if (msaa != null) {
                    awaitCompletion();
                    releaseWorldMsaa();
                }
                checkTargetBudget("VulkanMod world MSAA", color.width, color.height, key.samples());
                msaa = worldTarget(target, color, depth);
                msaaKey = key;
            }
            worldPassesBeforeFrame = msaa.begunPasses();
            endPass();
            msaa.newFrame(borrow(target, false), borrow(target, true), net.vulkanmod.vulkan.VRenderSystem.clearColor);
            RenderingHealth.samples(msaa.samples());
        }
        renderingWorld = true;
        bindWorld();
        inputWidth = target == output ? width : target.width;
        inputHeight = target == output ? height : target.height;
        lastMipBias = TerrainTextureDetail.quarterSteps(config, inputWidth, width);
        if (decision.temporal()) {
            temporal.prepare(client.level, client.options.getCameraType(), client.getCameraEntity(), config,
                    inputWidth, inputHeight, width);
        } else temporal.disconnect();
    }

    private static void debugSample(VulkanPostEffects.DebugSample sample) {
        if (config.debugViewsEnabled && sample.mode() == config.mode)
            edgeAnalyzer.acceptRgba(sample.rgba(), sample.width(), sample.height(), sample.mode());
    }

    public static void captureOpaque() {
        if (nestedView()) return;
        if (!renderingWorld || !config.mode.usesFsrQualityControl() || captureFailure != null) return;
        var target = redirectedScene == null ? output : redirectedScene;
        try {
            var input = borrow(target, false);
            if (opaque == null || opaque.width != input.width || opaque.height != input.height || opaque.format != input.format) {
                if (opaque != null) awaitCompletion();
                var next = VulkanImageResource.create(context, input.width, input.height, input.format, VK_IMAGE_ASPECT_COLOR_BIT, 1);
                if (opaque != null) opaque.close();
                opaque = next;
            }
        } catch (RuntimeException error) {
            requireRecoverySafe(error);
            captureFailure = error;
            return;
        }
        // Failed suspension or resumption cannot safely continue the surrounding world draw.
        var resume = suspendPass(false);
        try {
            var source = borrow(target, false);
            if (effects.captureOpaque(commands(), frameIndex(), source, opaque)) opaqueCaptures++;
        } catch (RuntimeException error) {
            requireRecoverySafe(error);
            captureFailure = error;
        } finally {
            resume.run();
        }
    }

    public static void beginHand() {
        if (nestedView()) return;
        afterWorld();
        if (!resolvedWorld || handAttempted || context == null || failure != null || config.tuning.upscalerHandAa.samples() <= 1
                || !config.mode.usesDedicatedUpscalePass()) return;
        handAttempted = true;
        if (!NativeVulkanSetup.handSupported()) {
            RenderingHealth.secondaryFailure("Hand AA requires dynamic rendering and sample shading");
            return;
        }
        boolean interrupted = false;
        Samples key = null;
        try {
            var color = borrow(output, false);
            var depth = borrow(output, true);
            key = new Samples(0, color.format, depth.format, color.width, color.height, config.tuning.upscalerHandAa.samples(),
                    config.tuning.upscalerHandAlphaToCoverage, framesInFlight(), color.usage);
            if (key.equals(unavailableHand)) {
                RenderingHealth.secondaryFailure("Hand AA unavailable for these attachments");
                return;
            }
            if (!key.equals(handKey)) {
                // Previous hand targets belong to the prior submission. Retire them while
                // the single-sample main pass is still active, before budgeting the new pair.
                if (hand != null) {
                    awaitCompletion();
                    releaseHand();
                }
                if ((color.usage & VK_IMAGE_USAGE_SAMPLED_BIT) == 0)
                    throw new IllegalStateException("The hand background cannot be sampled on this surface");
                var frames = new VulkanFrameResources[framesInFlight()];
                java.util.Arrays.setAll(frames, index -> new VulkanFrameResources());
                checkTargetBudget("VulkanMod hand MSAA", color.width, color.height, key.samples());
                hand = handTarget(color, depth);
                handFrames = frames;
                handKey = key;
            }
            var frame = handFrames[frameIndex()];
            frame.beginAfterFence();
            endPass();
            interrupted = true;
            hand.seedHand(commands(), frame, borrow(output, false), borrow(output, true));
            renderingHand = true;
            bindHand();
            unavailableHand = null;
        } catch (RuntimeException error) {
            requireRecoverySafe(error);
            renderingHand = false;
            unavailableHand = key;
            // A failed seed/bind can have recorded references. This submission must
            // reach the queue before the next frame waits and retires the pair.
            retireFailedHand = hand != null;
            RenderingHealth.secondaryFailure(error.getMessage());
            LOGGER.warn("Rendering the hand without multisampling", error);
            if (interrupted) restoreHandTarget();
        }
    }

    public static void endHand() {
        if (nestedView()) return;
        if (!renderingHand) return;
        renderingHand = false;
        endPass();
        restoreHandTarget();
    }

    private static void restoreHandTarget() {
        borrow(output, false).transition(commands(), VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
        borrow(output, true).transition(commands(), VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        restoreMain();
    }

    public static void afterWorld() {
        if (nestedView()) return;
        if (!renderingWorld) return;
        EntityMotionGeometry.endWorldCapture();
        renderingWorld = false;
        var source = redirectedScene != null ? redirectedScene : output;
        var resume = suspendPass(true);
        redirectedScene = null;
        try {
            var destination = borrow(output, false);
            var sourceColor = source == output ? destination : borrow(source, false);
            var sourceDepth = borrow(source, true);
            try {
                if (config.usesSceneMsaa() && (msaa == null || msaa.begunPasses() == worldPassesBeforeFrame))
                    throw new IllegalStateException("World MSAA did not draw into the active scene");
                effects.motionGeometry(streams.geometry(config, temporal));
                effects.particleGeometry(streams.particles(config, temporal));
                effects.apply(commands(), frameIndex(), config, sourceColor, sourceDepth, destination, temporal);
                if (source != output) {
                    var depth = borrow(output, true);
                    effects.copyDepth(sourceDepth, depth);
                    depth.transition(commands(), VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
                }
                if (config.mode.usesFsrFrameGeneration() && config.tuning.debugView != RenderTuning.DebugView.NONE)
                    RenderingHealth.frameGenerationSkipped("Frame generation paused for debug view");
                RenderingHealth.success(config.mode, inputWidth, inputHeight);
                resolvedWorld = true;
                resolvedFrames++;
                attempts = 0;
            } catch (RuntimeException error) {
                requireRecoverySafe(error);
                failed(captureFailure != null ? captureFailure : error);
                // The world has already rendered at the input resolution. Keep that frame visible.
                if (source != output) effects.restoreColor(commands(), frameIndex(), sourceColor, destination);
            }
            destination.transition(commands(), VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            sourceColor.transition(commands(), VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL);
            sourceDepth.transition(commands(), VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL);
        } finally {
            resume.run();
        }
    }

    public static void disconnect() {
        if (!activeWorld) return;
        activeWorld = false;
        releaseGraphics();
        clearFailure();
        RenderingHealth.clear();
    }

    private static void awaitCompletion() {
        VulkanContext.check(VulkanContext.waitIdle(context.device()), "Wait before retiring AA resources");
    }

    private static void retireUnused(boolean separate, boolean multisample) {
        boolean useHand = !retireFailedHand && NativeVulkanSetup.handSupported()
                && config.mode.usesDedicatedUpscalePass() && config.tuning.upscalerHandAa.samples() > 1;
        boolean useOpaque = config.mode.usesFsrQualityControl();
        if (separate || scene == null) {
            if ((multisample || msaa == null) && (useHand || hand == null) && (useOpaque || opaque == null)) return;
        }
        awaitCompletion();
        if (!multisample) releaseWorldMsaa();
        if (!useHand) releaseHand();
        if (!useOpaque && opaque != null) { opaque.close(); opaque = null; }
        if (!separate && scene != null) { scene.destroyBuffers(); scene = null; }
    }

    private static void releaseWorldMsaa() {
        if (msaa != null) {
            retiredWorldPasses += msaa.begunPasses();
            msaa.close();
            msaa = null;
            msaaKey = null;
        }
    }

    private static void releaseHand() {
        if (handFrames != null) for (var frame : handFrames) frame.close();
        if (hand != null) {
            retiredHandPasses += hand.begunPasses();
            hand.close();
        }
        hand = null;
        retireFailedHand = false;
        handKey = null;
        handFrames = null;
    }

    private static void clearCapture() {
        streams.clear();
        EntityMotionGeometry.clear();
        ParticleMotionGeometry.clear();
    }

    private static void releaseGraphics() {
        temporal.disconnect();
        clearCapture();
        // Post-processing waits for presents and the whole device before releasing targets.
        if (effects != null) effects.close();
        else if (context != null) awaitCompletion();
        releaseHand();
        unavailableHand = null;
        if (opaque != null) opaque.close();
        releaseWorldMsaa();
        if (scene != null) scene.destroyBuffers();
        effects = null;
        scene = null;
        output = redirectedScene = null;
        context = null;
        msaa = null;
        msaaKey = null;
        opaque = null;
        nativeUpscalers = null;
        renderingWorld = renderingHand = resolvedWorld = false;
    }

    public static void close() {
        closeCursors();
        var runtime = SaltsAntiAliasingClient.runtimeOrNull();
        if (runtime != null) runtime.shutdownMetrics();
        releaseGraphics();
        MultisampleWorld.clearPasses();
    }
}
