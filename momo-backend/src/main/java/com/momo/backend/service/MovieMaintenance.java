package com.momo.backend.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;

/** 자동 보완의 승인·실행 상한. 실제 일일 예산/90:10 예약은 기존 예산 서비스가 담당한다. */
@Component
public class MovieMaintenance {
    private final ApiCallBudgetService budgets;
    @Value("${momo.maintenance.enabled:false}") private boolean enabled;
    @Value("${momo.maintenance.max-duration-ms:30000}") private long maxDurationMs = 30000;
    @Value("${momo.maintenance.catalog.max-pages:1}") private int catalogPages = 1;
    @Value("${momo.maintenance.metadata.max-items:1}") private int metadataItems = 1;
    @Value("${momo.maintenance.poster.max-items:5}") private int posterItems = 5;
    // 0은 무제한이 아니라 승인 전 실행 금지다. 공급자 quota를 임의로 가정하지 않는다.
    @Value("${momo.maintenance.max-kobis-calls:0}") private long kobisCalls;
    @Value("${momo.maintenance.max-kmdb-calls:0}") private long kmdbCalls;
    @Value("${momo.maintenance.max-tmdb-calls:0}") private long tmdbCalls;
    private final Map<Job, Run> activeRuns = new EnumMap<>(Job.class);
    private static final ThreadLocal<Run> CURRENT = new ThreadLocal<>();

    public MovieMaintenance(ApiCallBudgetService budgets) { this.budgets = budgets; }
    public enum Job { CATALOG, METADATA, POSTER }
    public static Run current() { return CURRENT.get(); }

    public synchronized Run begin(Job job) {
        if (activeRuns.containsKey(job) && !activeRuns.get(job).isFinished()) return null;
        int items = switch (job) { case CATALOG -> catalogPages; case METADATA -> metadataItems; case POSTER -> posterItems; };
        if (!enabled || items <= 0 || maxDurationMs <= 0) return null;
        var configured = Map.of("KOBIS", kobisCalls, "KMDB", kmdbCalls, "TMDB", tmdbCalls);
        var providers = switch (job) {
            case CATALOG -> List.of("KOBIS");
            case METADATA -> List.of("KOBIS", "KMDB", "TMDB");
            case POSTER -> List.of("KMDB", "TMDB");
        };
        Map<String, Long> caps = new HashMap<>();
        for (String provider : providers) {
            if (configured.get(provider) <= 0 || !budgets.hasFiniteDailyLimit(provider)) return null;
            caps.put(provider, configured.get(provider));
        }
        Run run = new Run(items, Duration.ofMillis(maxDurationMs), caps);
        activeRuns.put(job, run);
        return run;
    }

    public static final class Run {
        private final int maxItems;
        private final long started, durationNanos;
        private final LongSupplier clock;
        private final Map<String, Long> caps, used = new HashMap<>();
        private int items, outstandingTasks;
        private boolean stopped, submissionFinished;
        public Run(int maxItems, Duration duration, Map<String, Long> caps) {
            this(maxItems, duration, caps, System::nanoTime);
        }
        Run(int maxItems, Duration duration, Map<String, Long> caps, LongSupplier clock) {
            if (maxItems <= 0 || duration.isNegative() || duration.isZero() || caps.isEmpty()
                    || caps.values().stream().anyMatch(v -> v <= 0)) throw new IllegalArgumentException("실행 상한이 필요합니다.");
            this.maxItems = maxItems; this.durationNanos = duration.toNanos();
            this.caps = Map.copyOf(caps); this.clock = clock; this.started = clock.getAsLong();
        }
        public int maxItems() { return maxItems; }
        public synchronized void taskSubmitted() { outstandingTasks++; }
        public synchronized void taskCompleted() { if (outstandingTasks > 0) outstandingTasks--; }
        public synchronized void finishSubmission() { submissionFinished = true; }
        public synchronized boolean isFinished() { return submissionFinished && outstandingTasks == 0; }
        public synchronized boolean isActive() {
            if (Thread.currentThread().isInterrupted() || clock.getAsLong() - started >= durationNanos) stopped = true;
            return !stopped;
        }
        public synchronized boolean tryStartItem() {
            if (!isActive() || items >= maxItems) return false;
            items++; return true;
        }
        public synchronized void beforeCall(String provider) {
            if (!isActive()) throw stop("deadline-or-stop");
            long count = used.getOrDefault(provider, 0L);
            if (count >= caps.getOrDefault(provider, 0L)) throw stop("call-limit");
            used.put(provider, count + 1);
        }
        public synchronized Stopped stop(String reason) { stopped = true; return new Stopped(reason); }
        public Attachment attach() { return new Attachment(this); }
    }
    public static final class Attachment implements AutoCloseable {
        private final Run previous;
        private boolean closed;
        private Attachment(Run run) { previous = CURRENT.get(); CURRENT.set(run); }
        @Override public void close() {
            if (!closed) { closed = true; if (previous == null) CURRENT.remove(); else CURRENT.set(previous); }
        }
    }
    public static final class Stopped extends RuntimeException {
        public Stopped(String reason) { super("영화 보완 실행 중단: " + reason); }
    }
}
