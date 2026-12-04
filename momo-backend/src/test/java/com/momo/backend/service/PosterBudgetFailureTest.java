package com.momo.backend.service;

import com.momo.backend.client.KmdbApiClient;
import com.momo.backend.client.TmdbApiClient;
import com.momo.backend.repository.MovieRepository;
import com.momo.backend.service.ApiCallBudgetService.ApiBudgetExceededException;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class PosterBudgetFailureTest {
    @Test void kmdbBudgetStopMustNotBecomeNoMatchOrFallback() {
        var client = mock(KmdbApiClient.class);
        var tmdb = mock(TmdbService.class);
        when(client.searchMovie(anyString())).thenThrow(new ApiBudgetExceededException("KMDB", "test cap"));
        var service = new KmdbService(client, tmdb, new ObjectMapper());
        assertThrows(ApiBudgetExceededException.class,
                () -> service.findPosterUrl("20260001", "Movie", "", "20200101", ""));
        verifyNoInteractions(tmdb);
    }
    @Test void tmdbSearchBudgetStopMustNotBecomeNoMatch() {
        var client = mock(TmdbApiClient.class);
        when(client.searchMovie(anyString(), anyString())).thenThrow(new ApiBudgetExceededException("TMDB", "test cap"));
        var service = new TmdbService(client, new ObjectMapper());
        assertThrows(ApiBudgetExceededException.class,
                () -> service.findMoviePosterUrl("Movie", "", "20200101", ""));
    }
    @Test void tmdbDetailBudgetStopMustNotSelectAnUnverifiedPoster() {
        var client = mock(TmdbApiClient.class);
        when(client.searchMovie(anyString(), anyString())).thenReturn("""
                {"results":[{"id":44,"title":"Movie","original_title":"Movie","release_date":"2020-01-01","poster_path":"/movie.jpg"}]}
                """);
        when(client.getMovieDetail(44L)).thenThrow(new ApiBudgetExceededException("TMDB", "test cap"));
        var service = new TmdbService(client, new ObjectMapper());
        assertThrows(ApiBudgetExceededException.class,
                () -> service.findMoviePosterUrl("Movie", "", "20200101", ""));
    }
    @Test void budgetStopReturnsTheClaimWithoutIncrementingFailures() {
        var kmdb = mock(KmdbService.class);
        var cache = mock(MoviePosterCacheService.class);
        var persistence = mock(MoviePosterPersistenceService.class);
        when(kmdb.findPosterUrl(anyString(), anyString(), anyString(), anyString(), anyString()))
                .thenThrow(new ApiBudgetExceededException("KMDB", "test cap"));
        var service = new MoviePosterAsyncService(kmdb, cache, persistence, mock(MovieRepository.class));
        service.searchPosterAsync("20260001", "Movie", "20200101", "token");
        verify(cache).releaseProcessingClaim("20260001", "token");
        verify(cache, never()).markAsFailed(anyString(), anyString());
        verifyNoInteractions(persistence);
    }
}
