package com.momo.backend.service;

import com.momo.backend.repository.ApiCallBudgetStateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.ZoneId;
import java.sql.SQLException;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;
import static org.junit.jupiter.api.Assertions.*;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ApiCallBudgetServiceTest {

    @Mock
    private ApiCallBudgetStateRepository repository;

    private ApiCallBudgetService service;
    private PlatformTransactionManager transactions;
    private long prefetchUsed;
    private long demandUsed;

    @BeforeEach
    void setUp() {
        transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenAnswer(call -> {
            TransactionDefinition definition = call.getArgument(0);
            assertEquals(TransactionDefinition.PROPAGATION_REQUIRES_NEW, definition.getPropagationBehavior());
            return new SimpleTransactionStatus();
        });
        service = new ApiCallBudgetService(repository, transactions);
        ReflectionTestUtils.setField(service, "kobisDailyLimit", 1_000L);
        ReflectionTestUtils.setField(service, "kmdbDailyLimit", 1_000L);
        ReflectionTestUtils.setField(service, "tmdbDailyLimit", 1_000L);
        when(repository.insertIfAbsent(anyString(), anyString(), any(LocalDate.class))).thenReturn(1);
        lenient().when(repository.incrementPrefetchIfAvailable(anyString(), anyLong())).thenAnswer(invocation -> {
            long limit = invocation.getArgument(1);
            if (prefetchUsed >= limit) return 0;
            prefetchUsed++;
            return 1;
        });
        lenient().when(repository.incrementDemandIfAvailable(anyString(), anyLong())).thenAnswer(invocation -> {
            long limit = invocation.getArgument(1);
            if (demandUsed >= limit) return 0;
            demandUsed++;
            return 1;
        });
    }

    @Test
    void insertsRowThenUsesAtomicCounterUpdate() {
        service.acquire("KOBIS", ApiCallBudgetService.TrafficType.PREFETCH);
        InOrder order = inOrder(repository);
        order.verify(repository).insertIfAbsent(startsWith("KOBIS_"), eq("KOBIS"), any(LocalDate.class));
        order.verify(repository).incrementPrefetchIfAvailable(startsWith("KOBIS_"), eq(900L));
    }

    @Test
    void prefetchCannotConsumeReservedUserSearchBudget() {
        for (int i = 0; i < 900; i++) {
            service.acquire("KOBIS", ApiCallBudgetService.TrafficType.PREFETCH);
        }
        assertThrows(ApiCallBudgetService.ApiBudgetExceededException.class,
                () -> service.acquire("KOBIS", ApiCallBudgetService.TrafficType.PREFETCH));
        service.acquire("KOBIS", ApiCallBudgetService.TrafficType.USER_SEARCH);
    }

    @Test
    void userSearchCannotConsumeReservedPrefetchBudget() {
        for (int i = 0; i < 100; i++) {
            service.acquire("KOBIS", ApiCallBudgetService.TrafficType.USER_SEARCH);
        }
        assertThrows(ApiCallBudgetService.ApiBudgetExceededException.class,
                () -> service.acquire("KOBIS", ApiCallBudgetService.TrafficType.USER_SEARCH));
        service.acquire("KOBIS", ApiCallBudgetService.TrafficType.PREFETCH);
    }

    @Test
    void unknownDailyLimitStillCountsWithoutInventingACap() {
        ReflectionTestUtils.setField(service, "kmdbDailyLimit", 0L);
        service.acquire("KMDB", ApiCallBudgetService.TrafficType.PREFETCH);
        verify(repository).incrementPrefetchIfAvailable(startsWith("KMDB_"), eq(Long.MAX_VALUE));
    }

    @Test void deadlockRollsBackBeforeRetryingInNewTransaction() {
        when(repository.incrementPrefetchIfAvailable(anyString(), anyLong()))
                .thenThrow(lockFailure(1213, "40001")).thenReturn(1);
        service.acquire("KMDB", ApiCallBudgetService.TrafficType.PREFETCH);
        InOrder order = inOrder(transactions, repository);
        order.verify(transactions).getTransaction(any());
        order.verify(repository).insertIfAbsent(anyString(), eq("KMDB"), any());
        order.verify(repository).incrementPrefetchIfAvailable(anyString(), anyLong());
        order.verify(transactions).rollback(any());
        order.verify(transactions).getTransaction(any());
        order.verify(repository).insertIfAbsent(anyString(), eq("KMDB"), any());
        order.verify(repository).incrementPrefetchIfAvailable(anyString(), anyLong());
        order.verify(transactions).commit(any());
    }

    @Test void lockTimeoutRetriesButStopsAfterThreeRollbacks() {
        when(repository.incrementPrefetchIfAvailable(anyString(), anyLong()))
                .thenThrow(lockFailure(1205, "HY000"));
        assertThrows(CannotAcquireLockException.class,
                () -> service.acquire("TMDB", ApiCallBudgetService.TrafficType.PREFETCH));
        verify(transactions, times(3)).rollback(any());
        verify(transactions, never()).commit(any());
    }

    @Test void mysqlDriverLockTimeoutWithState40001IsRetried() {
        when(repository.incrementPrefetchIfAvailable(anyString(), anyLong()))
                .thenThrow(lockFailure(1205, "40001")).thenReturn(1);
        service.acquire("KMDB", ApiCallBudgetService.TrafficType.PREFETCH);
        verify(transactions, times(2)).getTransaction(any());
        verify(transactions).rollback(any());
        verify(transactions).commit(any());
    }

    @Test void quotaExhaustionIsNotRetried() {
        when(repository.incrementPrefetchIfAvailable(anyString(), anyLong())).thenReturn(0);
        assertThrows(ApiCallBudgetService.ApiBudgetExceededException.class,
                () -> service.acquire("KOBIS", ApiCallBudgetService.TrafficType.PREFETCH));
        verify(transactions).getTransaction(any());
        verify(transactions).rollback(any());
    }

    @Test void connectionAndUnknownCommitFailuresAreNotRetried() {
        when(repository.incrementPrefetchIfAvailable(anyString(), anyLong()))
                .thenThrow(new DataAccessResourceFailureException("connection lost"));
        assertThrows(DataAccessResourceFailureException.class,
                () -> service.acquire("KOBIS", ApiCallBudgetService.TrafficType.PREFETCH));
        verify(transactions).getTransaction(any());
    }

    @Test void commitOutcomeUnknownDoesNotRepeatReservation() {
        doThrow(new org.springframework.transaction.TransactionSystemException("commit outcome unknown"))
                .when(transactions).commit(any());
        assertThrows(org.springframework.transaction.TransactionSystemException.class,
                () -> service.acquire("KOBIS", ApiCallBudgetService.TrafficType.PREFETCH));
        verify(transactions).getTransaction(any());
        verify(repository).incrementPrefetchIfAvailable(anyString(), anyLong());
    }

    @Test void providerNormalizationAndKoreanDateArePreserved() {
        service.acquire("kmdb", ApiCallBudgetService.TrafficType.PREFETCH);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        verify(repository).insertIfAbsent("KMDB_" + today, "KMDB", today);
    }

    private CannotAcquireLockException lockFailure(int code, String state) {
        return new CannotAcquireLockException("test lock conflict", new SQLException("test", state, code));
    }    @Test void maintenanceUsesOnlyPrefetchAndStopsBeforeAnAdditionalHttpAttempt() {
        var run = new MovieMaintenance.Run(1, java.time.Duration.ofSeconds(30), java.util.Map.of("KOBIS", 1L));
        var httpAttempts = new java.util.concurrent.atomic.AtomicInteger();
        try (var scope = run.attach()) {
            service.acquire("KOBIS", ApiCallBudgetService.TrafficType.USER_SEARCH);
            httpAttempts.incrementAndGet();
            assertThrows(MovieMaintenance.Stopped.class, () -> {
                service.acquire("KOBIS", ApiCallBudgetService.TrafficType.USER_SEARCH);
                httpAttempts.incrementAndGet();
            });
        }
        assertEquals(1, httpAttempts.get());
        verify(repository).incrementPrefetchIfAvailable(anyString(), eq(900L));
        verify(repository, never()).incrementDemandIfAvailable(anyString(), anyLong());
        verify(transactions, times(1)).getTransaction(any());
    }

    @Test void exhaustedDailyPrefetchBudgetStopsTheMaintenanceRunWithoutUsingDemand() {
        prefetchUsed = 900;
        var run = new MovieMaintenance.Run(1, java.time.Duration.ofSeconds(30), java.util.Map.of("KOBIS", 5L));
        try (var scope = run.attach()) {
            assertThrows(MovieMaintenance.Stopped.class, () -> service.acquire("KOBIS", ApiCallBudgetService.TrafficType.USER_SEARCH));
        }
        assertFalse(run.isActive());
        verify(repository, never()).incrementDemandIfAvailable(anyString(), anyLong());
    }
    @Test void deadlineReachedDuringReservationPreventsHttpButKeepsTheCommittedBudget() {
        var clock = new java.util.concurrent.atomic.AtomicLong();
        var run = new MovieMaintenance.Run(1, java.time.Duration.ofMillis(1), java.util.Map.of("KOBIS", 2L), clock::get);
        doAnswer(call -> { clock.set(1_000_000); return null; }).when(transactions).commit(any());
        var httpAttempts = new java.util.concurrent.atomic.AtomicInteger();
        try (var scope = run.attach()) {
            assertThrows(MovieMaintenance.Stopped.class, () -> {
                service.acquire("KOBIS", ApiCallBudgetService.TrafficType.USER_SEARCH);
                httpAttempts.incrementAndGet();
            });
        }
        assertEquals(0, httpAttempts.get());
        assertEquals(1, prefetchUsed);
        verify(transactions).commit(any());
        verify(transactions, never()).rollback(any());
    }
    @Test void disabledMaintenanceAndZeroRunCapsDoNotBlockNormalUserRequests() {
        var policy = new MovieMaintenance(service);
        assertNull(policy.begin(MovieMaintenance.Job.CATALOG));
        assertNull(MovieMaintenance.current());
        service.acquire("KOBIS", ApiCallBudgetService.TrafficType.USER_SEARCH);
        verify(repository).incrementDemandIfAvailable(anyString(), eq(100L));
        verify(repository, never()).incrementPrefetchIfAvailable(anyString(), anyLong());
    }
    @Test void localMaintenanceKeepsZeroDailyBudgetRecordingAndOriginalTrafficType() {
        ReflectionTestUtils.setField(service, "kobisDailyLimit", 0L);
        var policy = new MovieMaintenance(service);
        var env = new org.springframework.core.env.StandardEnvironment(); env.setActiveProfiles("local");
        ReflectionTestUtils.setField(policy, "environment", env);
        ReflectionTestUtils.setField(policy, "policy", "development");
        ReflectionTestUtils.setField(policy, "enabled", true);
        ReflectionTestUtils.setField(policy, "maxDurationMs", 0L);
        var run = policy.begin(MovieMaintenance.Job.CATALOG);
        try (var scope = run.attach()) {
            service.acquire("KOBIS", ApiCallBudgetService.TrafficType.USER_SEARCH);
            service.acquire("KOBIS", ApiCallBudgetService.TrafficType.PREFETCH);
        }
        verify(repository).incrementDemandIfAvailable(anyString(), eq(Long.MAX_VALUE));
        verify(repository).incrementPrefetchIfAvailable(anyString(), eq(Long.MAX_VALUE));
        assertEquals(1, demandUsed); assertEquals(1, prefetchUsed);
    }

}
