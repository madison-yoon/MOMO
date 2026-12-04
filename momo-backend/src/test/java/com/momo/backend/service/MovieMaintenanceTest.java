package com.momo.backend.service;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MovieMaintenanceTest {
    @Test void explicitApprovalAndFiniteBudgetsAreRequired() {
        var budgets = mock(ApiCallBudgetService.class);
        var policy = new MovieMaintenance(budgets);
        assertNull(policy.begin(MovieMaintenance.Job.CATALOG));
        ReflectionTestUtils.setField(policy, "enabled", true);
        assertNull(policy.begin(MovieMaintenance.Job.CATALOG));
        ReflectionTestUtils.setField(policy, "kobisCalls", 2L);
        assertNull(policy.begin(MovieMaintenance.Job.CATALOG));
        when(budgets.hasFiniteDailyLimit("KOBIS")).thenReturn(true);
        assertNotNull(policy.begin(MovieMaintenance.Job.CATALOG));
        assertNull(policy.begin(MovieMaintenance.Job.POSTER));
    }
    @Test void itemLimitDoesNotCancelAlreadyQueuedWorkAndContextIsRestored() {
        var run = new MovieMaintenance.Run(1, Duration.ofSeconds(30), Map.of("KMDB", 2L));
        assertTrue(run.tryStartItem()); assertFalse(run.tryStartItem());
        try (var scope = run.attach()) {
            assertSame(run, MovieMaintenance.current());
            run.beforeCall("KMDB");
        }
        assertNull(MovieMaintenance.current());
        assertTrue(run.isActive());
    }
    @Test void deadlineAndExplicitStopPreventNewWorkWithoutSleeping() {
        var clock = new AtomicLong();
        var run = new MovieMaintenance.Run(2, Duration.ofMillis(10), Map.of("KOBIS", 2L), clock::get);
        assertTrue(run.tryStartItem()); clock.set(10_000_000);
        assertFalse(run.tryStartItem());
        assertThrows(MovieMaintenance.Stopped.class, () -> run.beforeCall("KOBIS"));
        var resumed = new MovieMaintenance.Run(1, Duration.ofSeconds(30), Map.of("KOBIS", 1L));
        resumed.stop("operator-stop");
        assertFalse(resumed.tryStartItem());
    }
    @Test void concurrentWorkersShareAnAtomicCallLimit() throws Exception {
        var run = new MovieMaintenance.Run(10, Duration.ofSeconds(30), Map.of("KMDB", 2L));
        var success = new AtomicInteger();
        try (var pool = Executors.newFixedThreadPool(4)) {
            var tasks = new java.util.ArrayList<Future<?>>();
            for (int i = 0; i < 20; i++) tasks.add(pool.submit(() -> {
                try (var scope = run.attach()) {
                    try { run.beforeCall("KMDB"); success.incrementAndGet(); }
                    catch (MovieMaintenance.Stopped expected) { }
                }
                assertNull(MovieMaintenance.current());
            }));
            for (var task : tasks) task.get(5, TimeUnit.SECONDS);
        }
        assertEquals(2, success.get());
    }

    @Test void newRunWaitsForQueuedWorkersFromThePreviousRun() {
        var budgets = mock(ApiCallBudgetService.class);
        when(budgets.hasFiniteDailyLimit(anyString())).thenReturn(true);
        var policy = new MovieMaintenance(budgets);
        ReflectionTestUtils.setField(policy, "enabled", true);
        ReflectionTestUtils.setField(policy, "kmdbCalls", 5L);
        ReflectionTestUtils.setField(policy, "tmdbCalls", 5L);
        var run = policy.begin(MovieMaintenance.Job.POSTER);
        run.taskSubmitted(); run.finishSubmission();
        assertNull(policy.begin(MovieMaintenance.Job.POSTER));
        run.taskCompleted();
        assertNotNull(policy.begin(MovieMaintenance.Job.POSTER));
    }
    @Test void uppercaseContainerVariablesBindWithoutStartingTheApplicationOrDatabase() {
        var env = Map.<String, Object>of("MOMO_MAINTENANCE_ENABLED", "true",
                "MOMO_MAINTENANCE_MAX_DURATION_MS", "30000", "MOMO_MAINTENANCE_POSTER_MAX_ITEMS", "2",
                "MOMO_MAINTENANCE_MAX_KMDB_CALLS", "1", "MOMO_MAINTENANCE_MAX_TMDB_CALLS", "1");
        try (var context = context(env)) {
            var policy = context.getBean(MovieMaintenance.class);
            var run = policy.begin(MovieMaintenance.Job.POSTER);
            assertNotNull(run); assertEquals(2, run.maxItems());
            run.beforeCall("KMDB");
            assertThrows(MovieMaintenance.Stopped.class, () -> run.beforeCall("KMDB"));
        }
    }

    @Test void missingNewVariablesRemainDisabledWithZeroCallCaps() {
        try (var context = context(Map.of())) {
            var policy = context.getBean(MovieMaintenance.class);
            for (var job : MovieMaintenance.Job.values()) assertNull(policy.begin(job));
            assertEquals(0L, ReflectionTestUtils.getField(policy, "kobisCalls"));
            assertEquals(0L, ReflectionTestUtils.getField(policy, "kmdbCalls"));
            assertEquals(0L, ReflectionTestUtils.getField(policy, "tmdbCalls"));
        }
        assertNull(MovieMaintenance.current());
    }

    @Test void completionAllowsTheNextRunButDoesNotResetTheOldCallCounterOrLeakContext() {
        var budgets = mock(ApiCallBudgetService.class);
        when(budgets.hasFiniteDailyLimit(anyString())).thenReturn(true);
        var policy = new MovieMaintenance(budgets);
        ReflectionTestUtils.setField(policy, "enabled", true);
        ReflectionTestUtils.setField(policy, "kmdbCalls", 1L);
        ReflectionTestUtils.setField(policy, "tmdbCalls", 1L);
        var first = policy.begin(MovieMaintenance.Job.POSTER);
        first.taskSubmitted(); first.finishSubmission(); first.beforeCall("KMDB");
        assertNull(policy.begin(MovieMaintenance.Job.POSTER));
        first.taskCompleted();
        var second = policy.begin(MovieMaintenance.Job.POSTER);
        assertNotNull(second);
        try (var scope = first.attach()) {
            assertThrows(MovieMaintenance.Stopped.class, () -> MovieMaintenance.current().beforeCall("KMDB"));
        }
        assertNull(MovieMaintenance.current());
        try (var scope = second.attach()) { assertDoesNotThrow(() -> MovieMaintenance.current().beforeCall("KMDB")); }
        assertNull(MovieMaintenance.current());
    }

    private org.springframework.context.annotation.AnnotationConfigApplicationContext context(Map<String, Object> values) {
        var context = new org.springframework.context.annotation.AnnotationConfigApplicationContext();
        var sources = context.getEnvironment().getPropertySources();
        sources.replace("systemEnvironment", new org.springframework.core.env.SystemEnvironmentPropertySource("systemEnvironment", values));
        sources.replace("systemProperties", new org.springframework.core.env.MapPropertySource("systemProperties", Map.of()));
        context.registerBean(ApiCallBudgetService.class, () -> {
            var budgets = mock(ApiCallBudgetService.class);
            when(budgets.hasFiniteDailyLimit(anyString())).thenReturn(true);
            return budgets;
        });
        context.register(MovieMaintenance.class);
        context.refresh();
        return context;
    }
    @Test void developmentPolicyPreservesLegacyZeroBudgetAndNoTimeLimit() {
        var budgets = mock(ApiCallBudgetService.class);
        var policy = new MovieMaintenance(budgets);
        var env = new org.springframework.core.env.StandardEnvironment(); env.setActiveProfiles("local");
        ReflectionTestUtils.setField(policy, "environment", env);
        ReflectionTestUtils.setField(policy, "policy", "development");
        ReflectionTestUtils.setField(policy, "enabled", true);
        ReflectionTestUtils.setField(policy, "maxDurationMs", 0L);
        var run = policy.begin(MovieMaintenance.Job.METADATA);
        assertNotNull(run);
        assertFalse(run.requiresApproval());
        assertEquals(Long.MAX_VALUE, ReflectionTestUtils.getField(run, "durationNanos"));
        for (int i = 0; i < 20; i++) run.beforeCall("KOBIS");
        verifyNoInteractions(budgets);
    }

    @Test void productionProfileRejectsDevelopmentPolicyEvenWithLocalAlsoIncluded() {
        var policy = new MovieMaintenance(mock(ApiCallBudgetService.class));
        var env = new org.springframework.core.env.StandardEnvironment(); env.setActiveProfiles("production", "local");
        ReflectionTestUtils.setField(policy, "environment", env);
        ReflectionTestUtils.setField(policy, "policy", "development");
        ReflectionTestUtils.setField(policy, "enabled", true);
        assertThrows(IllegalStateException.class, () -> policy.begin(MovieMaintenance.Job.CATALOG));
    }

}
