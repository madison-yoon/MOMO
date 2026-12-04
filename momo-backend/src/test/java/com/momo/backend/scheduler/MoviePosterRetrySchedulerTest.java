package com.momo.backend.scheduler;

import com.momo.backend.entity.*;
import com.momo.backend.repository.*;
import com.momo.backend.service.*;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.*;
import java.util.*;
import static org.mockito.Mockito.*;

class MoviePosterRetrySchedulerTest {
    @Test void unapprovedRunDoesNotReadOrClaimJobs() {
        var repository = mock(MoviePosterCacheRepository.class);
        var cache = mock(MoviePosterCacheService.class);
        var poster = mock(MoviePosterAsyncService.class);
        var movies = mock(MovieRepository.class);
        var scheduler = new MoviePosterRetryScheduler(repository, cache, poster, movies, mock(MovieMaintenance.class));
        scheduler.retryPendingPosterDownloads();
        verifyNoInteractions(repository, cache, poster, movies);
    }
    @Test void staleClaimsUseSharedRunAndStopAtTheConfiguredItemLimit() {
        var repository = mock(MoviePosterCacheRepository.class);
        var cache = mock(MoviePosterCacheService.class);
        var poster = mock(MoviePosterAsyncService.class);
        var movies = mock(MovieRepository.class);
        var policy = mock(MovieMaintenance.class);
        var run = new MovieMaintenance.Run(1, Duration.ofSeconds(30), Map.of("KMDB", 5L));
        when(policy.begin(MovieMaintenance.Job.POSTER)).thenReturn(run);
        var first = new MoviePosterCache("20260001", "movie", "20240101");
        var second = new MoviePosterCache("20260002", "movie", "20240101");
        ReflectionTestUtils.setField(first, "status", PosterStatus.PROCESSING);
        ReflectionTestUtils.setField(second, "status", PosterStatus.PROCESSING);
        when(repository.findTop50ByStatusAndUpdatedAtBeforeOrderByPriorityAscUpdatedAtAsc(eq(PosterStatus.PROCESSING), any())).thenReturn(List.of(first, second));
        when(movies.findById("20260001")).thenReturn(Optional.of(new Movie("20260001", "movie", "", "20240101", "", "", "", "", "")));
        when(cache.tryMarkAsProcessing("20260001")).thenReturn("new-token");
        var scheduler = new MoviePosterRetryScheduler(repository, cache, poster, movies, policy);
        scheduler.retryPendingPosterDownloads();
        verify(repository).findRetryableFailures(eq(3), any());
        verify(poster).searchPosterAsync("20260001", "movie", "20240101", "new-token", run);
        verifyNoMoreInteractions(poster);
        verify(cache, never()).tryMarkAsProcessing("20260002");
    }
}
