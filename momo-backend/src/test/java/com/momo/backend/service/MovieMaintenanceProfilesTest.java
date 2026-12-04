package com.momo.backend.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.*;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.test.util.ReflectionTestUtils;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 실제 프로필 파일과 가상 .env만 읽는다. DB·스케줄러·HTTP 클라이언트는 기동하지 않는다. */
class MovieMaintenanceProfilesTest {
    @TempDir Path directory;

    @Test void ideDefaultsKeepLegacyJobsEvenWithOperatingDefaultsInTheSharedEnvFile() throws Exception {
        try (var ctx = context(Map.of())) {
            assertTrue(ctx.getEnvironment().acceptsProfiles(Profiles.of("local")));
            var policy = ctx.getBean(MovieMaintenance.class);
            for (var job : MovieMaintenance.Job.values()) {
                var run = policy.begin(job);
                assertNotNull(run); assertFalse(run.requiresApproval());
                assertEquals(Long.MAX_VALUE, ReflectionTestUtils.getField(run, "durationNanos"));
                for (int i = 0; i < 10; i++) run.beforeCall(job == MovieMaintenance.Job.CATALOG ? "KOBIS" : "KMDB");
            }
            assertEquals("0", ctx.getEnvironment().getProperty("momo.maintenance.poster.max-failures"));
            verifyNoInteractions(ctx.getBean(ApiCallBudgetService.class));
        }
    }

    @Test void localDockerEnvironmentKeepsZeroCapsAndAllowsOptionalDevelopmentLimits() throws Exception {
        var env = new HashMap<String,Object>();
        env.put("SPRING_PROFILES_ACTIVE", "local"); env.put("MOMO_MAINTENANCE_POLICY", "development");
        env.put("MOMO_MAINTENANCE_ENABLED", "true"); env.put("MOMO_MAINTENANCE_MAX_DURATION_MS", "0");
        env.put("MOMO_MAINTENANCE_MAX_KOBIS_CALLS", "0");
        try (var ctx = context(env)) {
            assertFalse(ctx.getBean(MovieMaintenance.class).begin(MovieMaintenance.Job.CATALOG).requiresApproval());
        }
        env.put("MOMO_MAINTENANCE_MAX_DURATION_MS", "1000"); env.put("MOMO_MAINTENANCE_MAX_KOBIS_CALLS", "1");
        try (var ctx = context(env)) {
            var run = ctx.getBean(MovieMaintenance.class).begin(MovieMaintenance.Job.CATALOG);
            assertEquals(1_000_000_000L, ReflectionTestUtils.getField(run, "durationNanos"));
            run.beforeCall("KOBIS");
            assertThrows(MovieMaintenance.Stopped.class, () -> run.beforeCall("KOBIS"));
        }
    }

    @Test void productionWithoutNewSettingsRemainsDisabledAndMissingPolicyCannotFallBackToDevelopment() throws Exception {
        try (var ctx = context(Map.of("SPRING_PROFILES_ACTIVE", "production"))) {
            var policy = ctx.getBean(MovieMaintenance.class);
            for (var job : MovieMaintenance.Job.values()) assertNull(policy.begin(job));
            assertEquals("approved", ctx.getEnvironment().getProperty("momo.maintenance.policy"));
        }
        var env = Map.<String,Object>of("SPRING_PROFILES_ACTIVE", "production", "MOMO_MAINTENANCE_ENABLED", "true",
                "MOMO_MAINTENANCE_MAX_KOBIS_CALLS", "2", "MOMO_MAINTENANCE_MAX_DURATION_MS", "30000");
        try (var ctx = context(env)) {
            var budgets = ctx.getBean(ApiCallBudgetService.class);
            var policy = ctx.getBean(MovieMaintenance.class);
            assertNull(policy.begin(MovieMaintenance.Job.CATALOG));
            when(budgets.hasFiniteDailyLimit("KOBIS")).thenReturn(true);
            assertTrue(policy.begin(MovieMaintenance.Job.CATALOG).requiresApproval());
        }
    }

    @Test void productionRejectsDevelopmentOrMixedProfileOverrideAtStartup() {
        assertThrows(org.springframework.beans.BeansException.class, () -> context(Map.of(
                "SPRING_PROFILES_ACTIVE", "production", "MOMO_MAINTENANCE_POLICY", "development")));
        assertThrows(org.springframework.beans.BeansException.class, () -> context(Map.of(
                "SPRING_PROFILES_ACTIVE", "production,local", "MOMO_MAINTENANCE_POLICY", "development")));
        assertThrows(org.springframework.beans.BeansException.class, () -> context(Map.of(
                "SPRING_PROFILES_ACTIVE", "production,local", "MOMO_MAINTENANCE_POLICY", "approved")));
    }

    @Test void unknownProfileDefaultsToApprovedRatherThanDevelopment() throws Exception {
        try (var ctx = context(Map.of("SPRING_PROFILES_ACTIVE", "other"))) {
            assertNull(ctx.getBean(MovieMaintenance.class).begin(MovieMaintenance.Job.CATALOG));
            assertEquals("approved", ReflectionTestUtils.getField(ctx.getBean(MovieMaintenance.class), "policy"));
        }
    }

    private AnnotationConfigApplicationContext context(Map<String,Object> env) throws Exception {
        Path fixture = directory.resolve("shared.env");
        Files.writeString(fixture, "MOMO_MAINTENANCE_ENABLED=false\nMOMO_MAINTENANCE_MAX_DURATION_MS=30000\nMOMO_MAINTENANCE_POSTER_MAX_FAILURES=3\nMOMO_KOBIS_DAILY_BUDGET=0\nMOMO_KMDB_DAILY_BUDGET=0\nMOMO_TMDB_DAILY_BUDGET=0\n");
        Path resources = Path.of("src/main/resources");
        String base = Files.readString(resources.resolve("application.properties"))
                .replace("spring.config.import=optional:file:./.env[.properties],optional:file:../.env[.properties]",
                        "spring.config.import=optional:" + fixture.toUri() + "[.properties]");
        Files.writeString(directory.resolve("application.properties"), base);
        for (String profile : List.of("local", "production"))
            Files.copy(resources.resolve("application-" + profile + ".properties"), directory.resolve("application-" + profile + ".properties"), StandardCopyOption.REPLACE_EXISTING);
        var ctx = new AnnotationConfigApplicationContext();
        var sources = ctx.getEnvironment().getPropertySources();
        sources.replace("systemEnvironment", new SystemEnvironmentPropertySource("systemEnvironment", env));
        sources.replace("systemProperties", new MapPropertySource("systemProperties", Map.of()));
        sources.addFirst(new MapPropertySource("fixture-config", Map.of("spring.config.location", directory.resolve("application.properties").toUri().toString())));
        try {
            new ConfigDataApplicationContextInitializer().initialize(ctx);
            ctx.registerBean(ApiCallBudgetService.class, () -> mock(ApiCallBudgetService.class));
            ctx.register(MovieMaintenance.class); ctx.refresh(); return ctx;
        } catch (RuntimeException failure) { ctx.close(); throw failure; }
    }
}
