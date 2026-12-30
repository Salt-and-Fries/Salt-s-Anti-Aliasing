package org.betterLostItems.salts_anti_aliasing.client.metrics;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.betterLostItems.salts_anti_aliasing.client.platform.LoaderAccess;
import org.betterLostItems.salts_anti_aliasing.SaltsAntiAliasing;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingConfig;
import org.betterLostItems.salts_anti_aliasing.client.config.AntiAliasingMode;

import java.io.IOException;
import java.io.Writer;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.*;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Collects frame-time, FPS, and mode data into rolling metrics reports without affecting rendering
 * when recording is disabled.
 */
public final class PerformanceMetricsRecorder {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter FILE_TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").withZone(ZoneId.systemDefault());

    private static final double NANOS_PER_SECOND = 1_000_000_000.0d;
    private static final double NANOS_PER_MILLISECOND = 1_000_000.0d;
    private static final long WRITE_INTERVAL_NANOS = Duration.ofSeconds(5).toNanos();
    private static final long URGENT_WRITE_INTERVAL_NANOS = Duration.ofSeconds(1).toNanos();
    private static final double LAG_SPIKE_THRESHOLD_MS = 50.0d;
    private static final double LAG_SPIKE_RESET_MS = 40.0d;
    private static final double SEVERE_SPIKE_THRESHOLD_MS = 100.0d;
    private static final double SEVERE_SPIKE_RESET_MS = 80.0d;
    private static final int FPS_DROP_BASELINE_WINDOW = 120;
    private static final int FPS_DROP_MIN_BASELINE_SAMPLES = 30;
    private static final double FPS_DROP_RATIO = 0.72d;
    private static final double FPS_DROP_RECOVERY_RATIO = 0.88d;
    private static final double FPS_DROP_MIN_DELTA = 12.0d;
    private static final double BELOW_60_FPS = 60.0d;
    private static final double BELOW_45_FPS = 45.0d;
    private static final double BELOW_30_FPS = 30.0d;
    private static final int MAX_DIAGNOSTIC_EVENTS = 4_096;

    private final Path metricsDirectory;
    private final Path latestReportPath;
    private final BooleanSupplier recordingEnabledSupplier;
    private final Supplier<AntiAliasingMode> modeSupplier;
    private final Supplier<AntiAliasingConfig> configSnapshotSupplier;
    private Session activeSession;
    private boolean closed;
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(1), task -> {
                var thread = new Thread(task, "Salt metrics writer");
                thread.setDaemon(true);
                return thread;
            });
    private volatile long retryAfter;
    private volatile boolean lastWriteFailed;
    private volatile int writeAttempts;

    public boolean lastWriteFailed() { return lastWriteFailed; }
    int writeAttempts() { return writeAttempts; }

    /**
     * Creates a performance metrics recorder instance with the collaborators or initial state
     * supplied by the caller.
     * @param recordingEnabledSupplier recording enabled supplier value supplied by the caller or
     * Minecraft callback
     * @param modeSupplier mode supplier value supplied by the caller or Minecraft callback
     * @param configSnapshotSupplier config snapshot supplier value supplied by the caller or
     * Minecraft callback
     */
    public PerformanceMetricsRecorder(
            BooleanSupplier recordingEnabledSupplier,
            Supplier<AntiAliasingMode> modeSupplier,
            Supplier<AntiAliasingConfig> configSnapshotSupplier
    ) {
        this(
                LoaderAccess.gameDir().resolve("logs"),
                recordingEnabledSupplier,
                modeSupplier,
                configSnapshotSupplier
        );
    }

    PerformanceMetricsRecorder(
            Path metricsDirectory,
            BooleanSupplier recordingEnabledSupplier,
            Supplier<AntiAliasingMode> modeSupplier,
            Supplier<AntiAliasingConfig> configSnapshotSupplier
    ) {
        this.metricsDirectory = metricsDirectory;
        this.latestReportPath = metricsDirectory.resolve("salts_anti_aliasing_metrics_latest.json");
        this.recordingEnabledSupplier = recordingEnabledSupplier;
        this.modeSupplier = modeSupplier;
        this.configSnapshotSupplier = configSnapshotSupplier;
        MetricsDiagnostics.configure(recordingEnabledSupplier, this::recordDiagnostic);
    }

    /**
     * Handles record frame as part of the anti-aliasing render, configuration, or compatibility
     * flow.
     * @param frameTimeNs duration of the rendered frame in nanoseconds
     * @param displayedFps FPS value reported by Minecraft for the same frame sample
     */
    public synchronized void recordFrame(long frameTimeNs, int displayedFps) {
        if (closed) {
            return;
        }
        if (!recordingEnabledSupplier.getAsBoolean()) {
            finishActiveSessionIfNeeded("record_metrics disabled");
            return;
        }

        if (frameTimeNs <= 0L) {
            return;
        }

        double fps = NANOS_PER_SECOND / frameTimeNs;
        if (!Double.isFinite(fps) || fps <= 0.0d) {
            return;
        }

        boolean startedSession = activeSession == null;
        if (startedSession) {
            startSession();
        }

        activeSession.recordFrame(modeSupplier.get(), frameTimeNs, displayedFps);
        if (startedSession || activeSession.shouldWriteSnapshot()) {
            writeLatestSnapshot();
        }
    }

    private synchronized void recordDiagnostic(MetricsDiagnostics.DiagnosticEvent event) {
        if (closed || !recordingEnabledSupplier.getAsBoolean()) {
            return;
        }

        boolean startedSession = activeSession == null;
        if (startedSession) {
            startSession();
        }
        activeSession.recordDiagnostic(event);
        boolean urgent = !"INFO".equals(event.level());
        if (startedSession
                || activeSession.shouldWriteSnapshot()
                || urgent && activeSession.shouldWriteUrgentSnapshot()) {
            writeLatestSnapshot();
        }
    }

    public synchronized void flushSnapshot() {
        if (!closed && activeSession != null) {
            // Periodic reports can be dropped behind an archive or during backoff. Readers
            // explicitly requesting this session must wait for this exact snapshot instead.
            activeSession.markWritten();
            var write = new FutureTask<Void>(snapshot(false, "recording"), null);
            writer.prestartCoreThread();
            try {
                if (!writer.getQueue().offer(write, 15, TimeUnit.SECONDS)) throw new TimeoutException();
                write.get(15, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                lastWriteFailed = true;
            } catch (ExecutionException | TimeoutException error) {
                lastWriteFailed = true;
                SaltsAntiAliasing.LOGGER.error("Metrics flush failed", error);
            }
        }
    }

    /**
     * Handles close as part of the anti-aliasing render, configuration, or compatibility flow.
     */
    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        finishActiveSessionIfNeeded("client shutdown");
        writer.shutdown();
        try {
            if (!writer.awaitTermination(15, TimeUnit.SECONDS)) {
                lastWriteFailed = true;
                SaltsAntiAliasing.LOGGER.error("Timed out flushing the metrics report");
            }
        } catch (InterruptedException interrupted) {
            lastWriteFailed = true;
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Handles start session as part of the anti-aliasing render, configuration, or compatibility
     * flow.
     */
    private void startSession() {
        AntiAliasingConfig startConfig = configSnapshotSupplier.get();
        activeSession = new Session(startConfig, metricsDirectory);
        SaltsAntiAliasing.LOGGER.info("Performance metrics recording enabled -> {}", latestReportPath);
    }

    /**
     * Handles finish active session if needed as part of the anti-aliasing render, configuration,
     * or compatibility flow.
     * @param endedBecause ended because value supplied by the caller or Minecraft callback
     */
    private void finishActiveSessionIfNeeded(String endedBecause) {
        if (activeSession == null) {
            return;
        }

        writeReports(true, endedBecause);
        activeSession = null;
    }

    /**
     * Coordinates write latest snapshot within the anti-aliasing render, configuration, or compatibility flow.
     */
    private void writeLatestSnapshot() {
        writeReports(false, "recording");
    }

    /**
     * Handles write reports as part of the anti-aliasing render, configuration, or compatibility
     * flow.
     * @param finalReport final report value supplied by the caller or Minecraft callback
     * @param endedBecause ended because value supplied by the caller or Minecraft callback
     */
    private void writeReports(boolean finalReport, String endedBecause) {
        if (activeSession == null) {
            return;
        }

        // Bound both successful and failed attempts, including urgent diagnostics.
        activeSession.markWritten();
        if (!finalReport && lastWriteFailed && System.nanoTime() - retryAfter < 0) return;
        var task = snapshot(finalReport, endedBecause);
        var queue = writer.getQueue();
        if (queue.peek() instanceof ReportWrite pending && !pending.archive) queue.remove(pending);
        try {
            writer.execute(task);
        } catch (RejectedExecutionException busy) {
            // An archive is waiting. Ordinary snapshots can coalesce, but a completed session must survive.
            if (!finalReport) return;
            try {
                if (!queue.offer(task, 15, TimeUnit.SECONDS)) {
                    lastWriteFailed = true;
                    SaltsAntiAliasing.LOGGER.error("Metrics writer stalled before archiving {}", task.path);
                }
            } catch (InterruptedException interrupted) {
                lastWriteFailed = true;
                Thread.currentThread().interrupt();
            }
        }
    }

    private ReportWrite snapshot(boolean archive, String reason) {
        var report = activeSession.createReport(configSnapshotSupplier.get(), latestReportPath, archive, reason);
        return new ReportWrite(report, activeSession.archiveReportPath, archive);
    }

    /** No references to mutable session state or to configuration suppliers on the writer. */
    private final class ReportWrite implements Runnable {
        private final MetricsReport report;
        private final Path path;
        private final boolean archive;

        ReportWrite(MetricsReport report, Path path, boolean archive) {
            this.report = report;
            this.path = path;
            this.archive = archive;
        }

        public void run() {
            try {
                writeAttempts++;
                Files.createDirectories(metricsDirectory);
                Aggregate.finishPercentiles(report.overall);
                report.perMode.values().forEach(Aggregate::finishPercentiles);
                writeJson(latestReportPath, report);
                if (archive) {
                    writeJson(path, report);
                    SaltsAntiAliasing.LOGGER.info("Saved performance metrics report to {}", path);
                }
                lastWriteFailed = false;
            } catch (IOException | RuntimeException error) {
                retryAfter = System.nanoTime() + WRITE_INTERVAL_NANOS;
                lastWriteFailed = true;
                SaltsAntiAliasing.LOGGER.error("Failed to write performance metrics report", error);
            }
        }
    }

    /**
     * Handles write json as part of the anti-aliasing render, configuration, or compatibility flow.
     * @param path path value supplied by the caller or Minecraft callback
     * @param report report value supplied by the caller or Minecraft callback
     */
    private static void writeJson(Path path, Object report) throws IOException {
        try (Writer writer = Files.newBufferedWriter(path)) {
            GSON.toJson(report, writer);
        }
    }

    /**
     * Handles round as part of the anti-aliasing render, configuration, or compatibility flow.
     * @param value value supplied by the caller or Minecraft callback
     * @return round produced by this helper
     */
    private static double round(double value) {
        return round(value, 2);
    }

    /**
     * Handles round as part of the anti-aliasing render, configuration, or compatibility flow.
     * @param value value supplied by the caller or Minecraft callback
     * @param decimals decimals value supplied by the caller or Minecraft callback
     * @return round produced by this helper
     */
    private static double round(double value, int decimals) {
        if (!Double.isFinite(value)) {
            return 0.0d;
        }

        double scale = Math.pow(10.0d, decimals);
        return Math.round(value * scale) / scale;
    }

    /**
     * Implements session behavior for Salt's Anti Aliasing. Performance telemetry code that samples
     * frame timing and writes compact reports for tuning anti-aliasing modes.
     */
    private static final class Session {
        private final Instant startedAt = Instant.now();
        private final AntiAliasingConfig configAtStart;
        private final EnumMap<AntiAliasingMode, Aggregate> perMode = new EnumMap<>(AntiAliasingMode.class);
        private final EnumMap<AntiAliasingMode, Integer> modeEntryCounts = new EnumMap<>(AntiAliasingMode.class);
        private final Aggregate overall = new Aggregate();
        private final RollingAverage fpsBaseline = new RollingAverage(FPS_DROP_BASELINE_WINDOW);
        private final Path archiveReportPath;
        private final java.util.ArrayDeque<MetricsDiagnostics.DiagnosticEvent> diagnosticEvents = new java.util.ArrayDeque<>();
        private final Map<String, Long> diagnosticCountsByLevel = new LinkedHashMap<>();
        private final Map<String, Long> diagnosticCountsByCategory = new LinkedHashMap<>();

        private AntiAliasingMode currentMode;
        private boolean inLagSpike;
        private boolean inSevereSpike;
        private boolean inFpsDrop;
        private long modeSwitches;
        private long droppedDiagnosticEvents;
        private long lastWrittenAtNano = System.nanoTime();
        private long lastUrgentWrittenAtNano;

        /**
         * Handles session as part of the anti-aliasing render, configuration, or compatibility
         * flow.
         * @param configAtStart config at start value supplied by the caller or Minecraft callback
         * @param metricsDirectory metrics directory value supplied by the caller or Minecraft
         * callback
         */
        private Session(AntiAliasingConfig configAtStart, Path metricsDirectory) {
            this.configAtStart = configAtStart.copy();
            for (AntiAliasingMode mode : AntiAliasingMode.implementedModes()) {
                perMode.put(mode, new Aggregate());
                modeEntryCounts.put(mode, 0);
            }

            String sessionFile = "salts_anti_aliasing_metrics_" + FILE_TIMESTAMP.format(startedAt) + "_" + System.nanoTime() + ".json";
            this.archiveReportPath = metricsDirectory.resolve(sessionFile);
        }

        /**
         * Handles record frame as part of the anti-aliasing render, configuration, or compatibility
         * flow.
         * @param mode anti-aliasing mode requested by UI, hotkey, or loaded config
         * @param frameTimeNs duration of the rendered frame in nanoseconds
         * @param displayedFps FPS value reported by Minecraft for the same frame sample
         */
        private void recordFrame(AntiAliasingMode mode, long frameTimeNs, int displayedFps) {
            double frameTimeMs = frameTimeNs / NANOS_PER_MILLISECOND;
            double fps = NANOS_PER_SECOND / frameTimeNs;
            if (!Double.isFinite(frameTimeMs) || frameTimeMs <= 0.0d) {
                return;
            }

            if (currentMode != mode) {
                AntiAliasingMode previousMode = currentMode;
                if (currentMode != null) {
                    modeSwitches++;
                }
                currentMode = mode;
                fpsBaseline.clear();
                modeEntryCounts.merge(mode, 1, Integer::sum);
                inLagSpike = false;
                inSevereSpike = false;
                inFpsDrop = false;
                recordInternalDiagnostic(
                        "INFO",
                        "performance",
                        "mode_observed",
                        "previousMode", previousMode,
                        "currentMode", mode,
                        "modeEntryCount", modeEntryCounts.getOrDefault(mode, 0)
                );
            }

            double baselineFps = fpsBaseline.average();
            boolean baselineReady = fpsBaseline.size() >= FPS_DROP_MIN_BASELINE_SAMPLES;

            overall.recordSample(fps, frameTimeMs, displayedFps);
            perMode.get(mode).recordSample(fps, frameTimeMs, displayedFps);

            if (frameTimeMs >= LAG_SPIKE_THRESHOLD_MS) {
                if (!inLagSpike) {
                    overall.lagSpikes++;
                    perMode.get(mode).lagSpikes++;
                    inLagSpike = true;
                    recordInternalDiagnostic(
                            "WARN",
                            "performance",
                            "lag_spike",
                            "mode", mode,
                            "frameTimeMs", round(frameTimeMs, 3),
                            "calculatedFps", round(fps),
                            "displayedFps", displayedFps,
                            "baselineFps", round(baselineFps)
                    );
                }
            } else if (frameTimeMs < LAG_SPIKE_RESET_MS) {
                inLagSpike = false;
            }

            if (frameTimeMs >= SEVERE_SPIKE_THRESHOLD_MS) {
                if (!inSevereSpike) {
                    overall.severeLagSpikes++;
                    perMode.get(mode).severeLagSpikes++;
                    inSevereSpike = true;
                    recordInternalDiagnostic(
                            "WARN",
                            "performance",
                            "severe_lag_spike",
                            "mode", mode,
                            "frameTimeMs", round(frameTimeMs, 3),
                            "calculatedFps", round(fps),
                            "displayedFps", displayedFps,
                            "baselineFps", round(baselineFps)
                    );
                }
            } else if (frameTimeMs < SEVERE_SPIKE_RESET_MS) {
                inSevereSpike = false;
            }

            if (baselineReady) {
                boolean fpsDrop = fps <= baselineFps * FPS_DROP_RATIO && (baselineFps - fps) >= FPS_DROP_MIN_DELTA;
                if (fpsDrop) {
                    if (!inFpsDrop) {
                        overall.fpsDrops++;
                        perMode.get(mode).fpsDrops++;
                        inFpsDrop = true;
                        recordInternalDiagnostic(
                                "WARN",
                                "performance",
                                "fps_drop",
                                "mode", mode,
                                "frameTimeMs", round(frameTimeMs, 3),
                                "calculatedFps", round(fps),
                                "displayedFps", displayedFps,
                                "baselineFps", round(baselineFps),
                                "percentOfBaseline", round(fps / baselineFps, 4)
                        );
                    }
                } else if (fps > baselineFps * FPS_DROP_RECOVERY_RATIO) {
                    inFpsDrop = false;
                }
            }

            fpsBaseline.push(fps);
        }

        private void recordDiagnostic(MetricsDiagnostics.DiagnosticEvent event) {
            diagnosticCountsByLevel.merge(event.level(), 1L, Long::sum);
            diagnosticCountsByCategory.merge(event.category(), 1L, Long::sum);
            if (diagnosticEvents.size() >= MAX_DIAGNOSTIC_EVENTS) {
                diagnosticEvents.removeFirst();
                droppedDiagnosticEvents++;
            }
            diagnosticEvents.add(event);
        }

        private void recordInternalDiagnostic(
                String level,
                String category,
                String event,
                Object... keyValues
        ) {
            recordDiagnostic(new MetricsDiagnostics.DiagnosticEvent(
                    Instant.now().toString(),
                    level,
                    category,
                    event,
                    Thread.currentThread().getName(),
                    MetricsDiagnostics.fields(keyValues),
                    null
            ));
        }

        /**
         * Coordinates should write snapshot within the anti-aliasing render, configuration, or compatibility flow.
         * @return whether the operation or state is enabled
         */
        private boolean shouldWriteSnapshot() {
            return System.nanoTime() - lastWrittenAtNano >= WRITE_INTERVAL_NANOS;
        }

        private boolean shouldWriteUrgentSnapshot() {
            return System.nanoTime() - lastUrgentWrittenAtNano >= URGENT_WRITE_INTERVAL_NANOS;
        }

        /**
         * Handles mark written as part of the anti-aliasing render, configuration, or compatibility
         * flow.
         */
        private void markWritten() {
            long now = System.nanoTime();
            lastWrittenAtNano = now;
            lastUrgentWrittenAtNano = now;
        }

        /**
         * Coordinates create report within the anti-aliasing render, configuration, or compatibility flow.
         * @param currentConfig current config value supplied by the caller or Minecraft callback
         * @param latestReportPath latest report path value supplied by the caller or Minecraft
         * callback
         * @param finalReport final report value supplied by the caller or Minecraft callback
         * @param endedBecause ended because value supplied by the caller or Minecraft callback
         * @return a newly created instance configured for the current mod/runtime context
         */
        private MetricsReport createReport(
                AntiAliasingConfig currentConfig,
                Path latestReportPath,
                boolean finalReport,
                String endedBecause
        ) {
            MetricsReport report = new MetricsReport();
            report.metadata = new ReportMetadata();
            report.metadata.reportVersion = 2;
            report.metadata.startedAt = startedAt.toString();
            report.metadata.endedAt = Instant.now().toString();
            report.metadata.finalReport = finalReport;
            report.metadata.endedBecause = endedBecause;
            report.metadata.latestReportPath = latestReportPath.toString();
            report.metadata.sessionReportPath = archiveReportPath.toString();

            report.lastCompletedWorldFrame = org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth.lastFrame();
            report.thresholds = new Thresholds();
            report.thresholds.lagSpikeThresholdMs = LAG_SPIKE_THRESHOLD_MS;
            report.thresholds.severeLagSpikeThresholdMs = SEVERE_SPIKE_THRESHOLD_MS;
            report.thresholds.fpsDropBaselineWindowFrames = FPS_DROP_BASELINE_WINDOW;
            report.thresholds.fpsDropPercentOfBaseline = FPS_DROP_RATIO;
            report.thresholds.fpsDropMinimumDelta = FPS_DROP_MIN_DELTA;

            report.configAtStart = configAtStart.copy();
            report.configAtReportTime = currentConfig.copy();

            report.session = new SessionSummary();
            report.session.modesObserved = countModesObserved();
            report.session.modeSwitches = modeSwitches;
            report.session.currentMode = currentMode == null ? AntiAliasingMode.OFF.displayName() : currentMode.displayName();

            report.overall = overall.toSummary(countModesObserved());
            report.perMode = new LinkedHashMap<>();
            for (AntiAliasingMode mode : AntiAliasingMode.implementedModes()) {
                PerformanceSummary summary = perMode.get(mode).toSummary(modeEntryCounts.getOrDefault(mode, 0));
                report.perMode.put(mode.name(), summary);
            }

            report.diagnostics = new DiagnosticsSummary();
            report.diagnostics.maximumRetainedEvents = MAX_DIAGNOSTIC_EVENTS;
            report.diagnostics.retainedEventCount = diagnosticEvents.size();
            report.diagnostics.droppedEventCount = droppedDiagnosticEvents;
            report.diagnostics.countsByLevel = new LinkedHashMap<>(diagnosticCountsByLevel);
            report.diagnostics.countsByCategory = new LinkedHashMap<>(diagnosticCountsByCategory);
            report.diagnostics.runtimeAtReportTime = RuntimeSnapshot.capture();
            report.diagnostics.events = List.copyOf(diagnosticEvents);

            return report;
        }

        /**
         * Coordinates count modes observed within the anti-aliasing render, configuration, or compatibility flow.
         * @return count modes observed produced by this helper
         */
        private int countModesObserved() {
            int observed = 0;
            for (int count : modeEntryCounts.values()) {
                if (count > 0) {
                    observed++;
                }
            }
            return observed;
        }
    }

    /**
     * Implements aggregate behavior for Salt's Anti Aliasing. Performance telemetry code that
     * samples frame timing and writes compact reports for tuning anti-aliasing modes.
     */
    private static final class Aggregate {
        private final DoubleSeries fpsSamples = new DoubleSeries();

        private long frames;
        private long lagSpikes;
        private long severeLagSpikes;
        private long fpsDrops;
        private long framesBelow60Fps;
        private long framesBelow45Fps;
        private long framesBelow30Fps;
        private double totalFrameTimeMs;
        private double totalDisplayedFps;
        private double minFps = Double.POSITIVE_INFINITY;
        private double maxFps = 0.0d;
        private double worstFrameTimeMs = 0.0d;
        private double bestFrameTimeMs = Double.POSITIVE_INFINITY;
        private double timeBelow60FpsMs;
        private double timeBelow45FpsMs;
        private double timeBelow30FpsMs;

        /**
         * Coordinates record sample within the anti-aliasing render, configuration, or compatibility flow.
         * @param fps fps value supplied by the caller or Minecraft callback
         * @param frameTimeMs frame time ms value supplied by the caller or Minecraft callback
         * @param displayedFps FPS value reported by Minecraft for the same frame sample
         */
        private void recordSample(double fps, double frameTimeMs, int displayedFps) {
            frames++;
            totalFrameTimeMs += frameTimeMs;
            totalDisplayedFps += displayedFps;
            minFps = Math.min(minFps, fps);
            maxFps = Math.max(maxFps, fps);
            worstFrameTimeMs = Math.max(worstFrameTimeMs, frameTimeMs);
            bestFrameTimeMs = Math.min(bestFrameTimeMs, frameTimeMs);
            fpsSamples.add(fps);

            if (fps < BELOW_60_FPS) {
                framesBelow60Fps++;
                timeBelow60FpsMs += frameTimeMs;
            }
            if (fps < BELOW_45_FPS) {
                framesBelow45Fps++;
                timeBelow45FpsMs += frameTimeMs;
            }
            if (fps < BELOW_30_FPS) {
                framesBelow30Fps++;
                timeBelow30FpsMs += frameTimeMs;
            }
        }

        /**
         * Handles to summary as part of the anti-aliasing render, configuration, or compatibility
         * flow.
         * @param modeEntries mode entries value supplied by the caller or Minecraft callback
         * @return to summary produced by this helper
         */
        private PerformanceSummary toSummary(int modeEntries) {
            PerformanceSummary summary = new PerformanceSummary();
            summary.modeEntries = modeEntries;
            summary.framesSampled = frames;

            double recordedSeconds = totalFrameTimeMs / 1000.0d;
            double recordedMinutes = recordedSeconds / 60.0d;
            summary.timeRecordedSeconds = round(recordedSeconds);
            summary.timeRecordedMinutes = round(recordedMinutes);

            if (frames == 0L || recordedSeconds <= 0.0d) {
                return summary;
            }

            summary.window = fpsSamples.snapshot();
            summary.averageFps = round(frames / recordedSeconds);
            summary.averageDisplayedFps = round(totalDisplayedFps / frames);
            summary.minimumFps = round(minFps);
            summary.maximumFps = round(maxFps);
            summary.averageFrameTimeMs = round(totalFrameTimeMs / frames, 3);
            summary.bestFrameTimeMs = round(bestFrameTimeMs, 3);
            summary.worstFrameTimeMs = round(worstFrameTimeMs, 3);

            summary.lagSpikesTotal = lagSpikes;
            summary.lagSpikesPerMinute = round(ratePerMinute(lagSpikes, recordedMinutes));
            summary.severeLagSpikesTotal = severeLagSpikes;
            summary.severeLagSpikesPerMinute = round(ratePerMinute(severeLagSpikes, recordedMinutes));
            summary.fpsDropsTotal = fpsDrops;
            summary.fpsDropsPerMinute = round(ratePerMinute(fpsDrops, recordedMinutes));

            summary.framesBelow60Fps = framesBelow60Fps;
            summary.framesBelow45Fps = framesBelow45Fps;
            summary.framesBelow30Fps = framesBelow30Fps;
            summary.timeBelow60FpsSeconds = round(timeBelow60FpsMs / 1000.0d);
            summary.timeBelow45FpsSeconds = round(timeBelow45FpsMs / 1000.0d);
            summary.timeBelow30FpsSeconds = round(timeBelow30FpsMs / 1000.0d);
            return summary;
        }

        private static void finishPercentiles(PerformanceSummary summary) {
            double[] sortedFps = summary.window;
            if (sortedFps == null || sortedFps.length == 0) return;
            Arrays.sort(sortedFps);
            summary.percentileWindowFrames = sortedFps.length;
            summary.medianFps = round(percentile(sortedFps, 0.50d));
            summary.onePercentLowFps = round(averageLowest(sortedFps, 0.01d));
            summary.fivePercentLowFps = round(averageLowest(sortedFps, 0.05d));
            // Durations have the reverse order. Interpolate after conversion, since
            // taking the reciprocal of an interpolated FPS biases short windows.
            summary.medianFrameTimeMs = round(durationPercentile(sortedFps, .50), 3);
            summary.percentile95FrameTimeMs = round(durationPercentile(sortedFps, .95), 3);
            summary.percentile99FrameTimeMs = round(durationPercentile(sortedFps, .99), 3);
            summary.window = null;
        }

        /**
         * Coordinates average lowest within the anti-aliasing render, configuration, or compatibility flow.
         * @param sortedAscending sorted ascending value supplied by the caller or Minecraft
         * callback
         * @param ratio ratio value supplied by the caller or Minecraft callback
         * @return average lowest produced by this helper
         */
        private static double averageLowest(double[] sortedAscending, double ratio) {
            if (sortedAscending.length == 0) {
                return 0.0d;
            }

            int count = Math.max(1, (int) Math.ceil(sortedAscending.length * ratio));
            double total = 0.0d;
            for (int index = 0; index < count; index++) {
                total += sortedAscending[index];
            }
            return total / count;
        }

        /**
         * Handles percentile as part of the anti-aliasing render, configuration, or compatibility
         * flow.
         * @param sortedFps FPS samples in ascending order
         * @param percentile duration quantile
         * @return percentile produced by this helper
         */
        private static double durationPercentile(double[] sortedFps, double percentile) {
            double rank = (1.0 - percentile) * (sortedFps.length - 1);
            int lower = (int) Math.floor(rank);
            double weight = rank - lower;
            return frameTimeMsFromFps(sortedFps[lower]) * (1.0 - weight)
                    + frameTimeMsFromFps(sortedFps[(int) Math.ceil(rank)]) * weight;
        }

        private static double percentile(double[] sortedAscending, double percentile) {
            if (sortedAscending.length == 0) {
                return 0.0d;
            }

            double clamped = Math.max(0.0d, Math.min(1.0d, percentile));
            double index = clamped * (sortedAscending.length - 1);
            int lower = (int) Math.floor(index);
            int upper = (int) Math.ceil(index);
            if (lower == upper) {
                return sortedAscending[lower];
            }

            double weight = index - lower;
            return sortedAscending[lower] * (1.0d - weight) + sortedAscending[upper] * weight;
        }

        /**
         * Coordinates frame time ms from fps within the anti-aliasing render, configuration, or compatibility flow.
         * @param fps fps value supplied by the caller or Minecraft callback
         * @return frame time ms from fps produced by this helper
         */
        private static double frameTimeMsFromFps(double fps) {
            if (!Double.isFinite(fps) || fps <= 0.0d) {
                return 0.0d;
            }
            return 1000.0d / fps;
        }

        /**
         * Coordinates rate per minute within the anti-aliasing render, configuration, or compatibility flow.
         * @param count count value supplied by the caller or Minecraft callback
         * @param minutes minutes value supplied by the caller or Minecraft callback
         * @return rate per minute produced by this helper
         */
        private static double ratePerMinute(long count, double minutes) {
            if (minutes <= 0.0d) {
                return 0.0d;
            }

            return count / minutes;
        }
    }

    /**
     * Implements rolling average behavior for Salt's Anti Aliasing. Performance telemetry code that
     * samples frame timing and writes compact reports for tuning anti-aliasing modes.
     */
    private static final class RollingAverage {
        private final double[] values;
        private int size;
        private int cursor;
        private double sum;

        /**
         * Coordinates rolling average within the anti-aliasing render, configuration, or compatibility flow.
         * @param capacity capacity value supplied by the caller or Minecraft callback
         */
        private RollingAverage(int capacity) {
            this.values = new double[Math.max(1, capacity)];
        }

        private void clear() {
            size = cursor = 0;
            sum = 0;
        }

        /**
         * Handles push as part of the anti-aliasing render, configuration, or compatibility flow.
         * @param value value supplied by the caller or Minecraft callback
         */
        private void push(double value) {
            if (size < values.length) {
                values[size++] = value;
                sum += value;
                return;
            }

            sum -= values[cursor];
            values[cursor] = value;
            sum += value;
            cursor = (cursor + 1) % values.length;
        }

        /**
         * Handles size as part of the anti-aliasing render, configuration, or compatibility flow.
         * @return size produced by this helper
         */
        private int size() {
            return size;
        }

        /**
         * Handles average as part of the anti-aliasing render, configuration, or compatibility
         * flow.
         * @return average produced by this helper
         */
        private double average() {
            return size == 0 ? 0.0d : sum / size;
        }
    }

    /**
     * Implements double series behavior for Salt's Anti Aliasing. Performance telemetry code that
     * samples frame timing and writes compact reports for tuning anti-aliasing modes.
     */
    static final class DoubleSeries {
        // Longer finite benchmark runs may opt into exact samples up to the specified bound.
        static final int LIMIT = Math.max(1, Math.min(1_000_000, Integer.getInteger("salts.metrics.sampleWindow", 8192)));
        private double[] values = new double[Math.min(256, LIMIT)];
        private int size;
        private int cursor;

        void add(double value) {
            if (size == values.length && size < LIMIT) {
                values = Arrays.copyOf(values, Math.min(LIMIT, values.length * 2));
            }
            values[cursor] = value;
            cursor = (cursor + 1) % LIMIT;
            if (size < LIMIT) size++;
        }

        double[] snapshot() { return Arrays.copyOf(values, size); }
    }

    /**
     * Implements metrics report behavior for Salt's Anti Aliasing. Performance telemetry code that
     * samples frame timing and writes compact reports for tuning anti-aliasing modes.
     */
    private static final class MetricsReport {
        public ReportMetadata metadata;
        public org.betterLostItems.salts_anti_aliasing.client.render.common.RenderingHealth.Outcome lastCompletedWorldFrame;
        public Thresholds thresholds;
        public AntiAliasingConfig configAtStart;
        public AntiAliasingConfig configAtReportTime;
        public SessionSummary session;
        public PerformanceSummary overall;
        public Map<String, PerformanceSummary> perMode;
        public DiagnosticsSummary diagnostics;
    }

    /**
     * Implements report metadata behavior for Salt's Anti Aliasing. Performance telemetry code that
     * samples frame timing and writes compact reports for tuning anti-aliasing modes.
     */
    private static final class ReportMetadata {
        public int reportVersion;
        public String startedAt;
        public String endedAt;
        public boolean finalReport;
        public String endedBecause;
        public String latestReportPath;
        public String sessionReportPath;
    }

    /**
     * Implements thresholds behavior for Salt's Anti Aliasing. Performance telemetry code that
     * samples frame timing and writes compact reports for tuning anti-aliasing modes.
     */
    private static final class Thresholds {
        public double lagSpikeThresholdMs;
        public double severeLagSpikeThresholdMs;
        public int fpsDropBaselineWindowFrames;
        public double fpsDropPercentOfBaseline;
        public double fpsDropMinimumDelta;
    }

    /**
     * Implements session summary behavior for Salt's Anti Aliasing. Performance telemetry code that
     * samples frame timing and writes compact reports for tuning anti-aliasing modes.
     */
    private static final class SessionSummary {
        public int modesObserved;
        public long modeSwitches;
        public String currentMode;
    }

    private static final class DiagnosticsSummary {
        public int maximumRetainedEvents;
        public int retainedEventCount;
        public long droppedEventCount;
        public Map<String, Long> countsByLevel;
        public Map<String, Long> countsByCategory;
        public RuntimeSnapshot runtimeAtReportTime;
        public List<MetricsDiagnostics.DiagnosticEvent> events;
    }

    private static final class RuntimeSnapshot {
        public long maximumHeapBytes;
        public long committedHeapBytes;
        public long freeHeapBytes;
        public long usedHeapBytes;
        public long totalPhysicalMemoryBytes;
        public long freePhysicalMemoryBytes;
        public long committedVirtualMemoryBytes;
        public long processCpuTimeNs;
        public double systemCpuLoad;
        public double processCpuLoad;
        public double systemLoadAverage;
        public int availableProcessors;
        public int activeThreads;

        private static RuntimeSnapshot capture() {
            Runtime runtime = Runtime.getRuntime();
            RuntimeSnapshot snapshot = new RuntimeSnapshot();
            snapshot.maximumHeapBytes = runtime.maxMemory();
            snapshot.committedHeapBytes = runtime.totalMemory();
            snapshot.freeHeapBytes = runtime.freeMemory();
            snapshot.usedHeapBytes = snapshot.committedHeapBytes - snapshot.freeHeapBytes;
            snapshot.availableProcessors = runtime.availableProcessors();
            snapshot.activeThreads = Thread.activeCount();
            java.lang.management.OperatingSystemMXBean operatingSystem =
                    ManagementFactory.getOperatingSystemMXBean();
            snapshot.systemLoadAverage = operatingSystem.getSystemLoadAverage();
            if (operatingSystem instanceof com.sun.management.OperatingSystemMXBean extended) {
                snapshot.totalPhysicalMemoryBytes = extended.getTotalMemorySize();
                snapshot.freePhysicalMemoryBytes = extended.getFreeMemorySize();
                snapshot.committedVirtualMemoryBytes = extended.getCommittedVirtualMemorySize();
                snapshot.processCpuTimeNs = extended.getProcessCpuTime();
                snapshot.systemCpuLoad = extended.getCpuLoad();
                snapshot.processCpuLoad = extended.getProcessCpuLoad();
            }
            return snapshot;
        }
    }

    /**
     * Implements performance summary behavior for Salt's Anti Aliasing. Performance telemetry code
     * that samples frame timing and writes compact reports for tuning anti-aliasing modes.
     */
    private static final class PerformanceSummary {
        private transient double[] window;
        public int percentileWindowFrames;
        public double percentile99FrameTimeMs;
        public int modeEntries;
        public long framesSampled;
        public double timeRecordedSeconds;
        public double timeRecordedMinutes;
        public double averageFps;
        public double averageDisplayedFps;
        public double medianFps;
        public double minimumFps;
        public double maximumFps;
        public double onePercentLowFps;
        public double fivePercentLowFps;
        public double averageFrameTimeMs;
        public double medianFrameTimeMs;
        public double percentile95FrameTimeMs;
        public double bestFrameTimeMs;
        public double worstFrameTimeMs;
        public long lagSpikesTotal;
        public double lagSpikesPerMinute;
        public long severeLagSpikesTotal;
        public double severeLagSpikesPerMinute;
        public long fpsDropsTotal;
        public double fpsDropsPerMinute;
        public long framesBelow60Fps;
        public long framesBelow45Fps;
        public long framesBelow30Fps;
        public double timeBelow60FpsSeconds;
        public double timeBelow45FpsSeconds;
        public double timeBelow30FpsSeconds;
    }
}
