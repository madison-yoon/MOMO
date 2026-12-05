package com.momo.backend.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.core.env.StandardEnvironment;
import jakarta.annotation.PostConstruct;
import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;

/** 자동 보완의 승인·실행 상한. 실제 일일 예산/90:10 예약은 기존 예산 서비스가 담당한다. */
@Component
public class MovieMaintenance {
    private final ApiCallBudgetService budgets;
    @Autowired private Environment environment = new StandardEnvironment();
    @Value("${momo.maintenance.policy:approved}") private String policy = "approved";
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
    @PostConstruct void validatePolicy() { developmentPolicy(); }

    private boolean developmentPolicy() {
        if (!"approved".equals(policy) && !"development".equals(policy)) {
            throw new IllegalStateException("알 수 없는 영화 유지보수 정책입니다.");
        }
        boolean development = "development".equals(policy);
        boolean production = environment.acceptsProfiles(Profiles.of("production"));
        boolean local = environment.acceptsProfiles(Profiles.of("local"));
        if (production && local) throw new IllegalStateException("운영과 개발 프로필을 함께 활성화할 수 없습니다.");
        if (development && (production || !local)) {
            throw new IllegalStateException("개발 유지보수 정책은 local 프로필에서만 허용됩니다.");
        }
        return development;
    }

    public enum Job { CATALOG, METADATA, POSTER }
    public static Run current() { return CURRENT.get(); }

    public synchronized Run begin(Job job) {
        if (activeRuns.containsKey(job) && !activeRuns.get(job).isFinished()) return null;
        boolean development = developmentPolicy();
        int items = switch (job) { case CATALOG -> catalogPages; case METADATA -> metadataItems; case POSTER -> posterItems; };
        if (!enabled || items <= 0 || maxDurationMs < 0 || (!development && maxDurationMs == 0)) return null;
        var configured = Map.of("KOBIS", kobisCalls, "KMDB", kmdbCalls, "TMDB", tmdbCalls);
        var providers = switch (job) {
            case CATALOG -> List.of("KOBIS");
            case METADATA -> List.of("KOBIS", "KMDB", "TMDB");
            case POSTER -> List.of("KMDB", "TMDB");
        };
        Map<String, Long> caps = new HashMap<>();
        for (String provider : providers) {
            long cap = configured.get(provider);
            if (cap < 0 || (!development && (cap == 0 || !budgets.hasFiniteDailyLimit(provider)))) return null;
            caps.put(provider, cap == 0 ? Long.MAX_VALUE : cap);
        }
        Run run = new Run(items, Duration.ofMillis(maxDurationMs), caps, System::nanoTime, !development);
        activeRuns.put(job, run);
        return run;
    }

    public static final class Run {
        private final int maxItems;
        private final long started, durationNanos;
        private final LongSupplier clock;
        private final boolean requiresApproval;
        private final Map<String, Long> caps, used = new HashMap<>();
        private int items, outstandingTasks;
        private boolean stopped, submissionFinished, callsFinished;
        public Run(int maxItems, Duration duration, Map<String, Long> caps) {
            this(maxItems, duration, caps, System::nanoTime);
        }
        Run(int maxItems, Duration duration, Map<String, Long> caps, LongSupplier clock) {
            this(maxItems, duration, caps, clock, true);
        }
        private Run(int maxItems, Duration duration, Map<String, Long> caps, LongSupplier clock, boolean requiresApproval) {
            if (maxItems <= 0 || duration.isNegative() || (requiresApproval && duration.isZero()) || caps.isEmpty()
                    || caps.values().stream().anyMatch(v -> v <= 0)) throw new IllegalArgumentException("실행 상한이 필요합니다.");
            this.maxItems = maxItems; this.durationNanos = duration.isZero() ? Long.MAX_VALUE : duration.toNanos();
            this.requiresApproval = requiresApproval;
            this.caps = Map.copyOf(caps); this.clock = clock; this.started = clock.getAsLong();
        }
        public boolean requiresApproval() { return requiresApproval; }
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
            if (!isActive() || callsFinished || items >= maxItems) return false;
            items++; return true;
        }
        public synchronized void beforeCall(String provider) {
            if (!isActive()) throw stop("deadline-or-stop");
            if (!caps.containsKey(provider)) throw stop("provider-not-approved");
            long count = used.getOrDefault(provider, 0L);
            // A finite search ending is not cancellation: verified results may still commit
            // while the original deadline/interrupt/explicit-stop checks remain active.
            if (callsFinished || count >= caps.getOrDefault(provider, 0L)) {
                callsFinished = true;
                throw new CallLimitReached();
            }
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
    public static final class CallLimitReached extends Stopped {
        public CallLimitReached() { super("call-limit"); }
    }
    public static class Stopped extends RuntimeException {
        public Stopped(String reason) { super("영화 보완 실행 중단: " + reason); }
    }
}
