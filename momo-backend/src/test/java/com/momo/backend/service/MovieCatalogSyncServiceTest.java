package com.momo.backend.service;

import com.momo.backend.client.KobisApiClient;
import com.momo.backend.entity.MovieCatalogSyncState;
import com.momo.backend.repository.MovieCatalogSyncStateRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.*;

class MovieCatalogSyncServiceTest {

    @Test
    void locksTheSharedDatabaseStateBeforeCallingKobisAndRecordsProviderFailure() {
        KobisApiClient kobisApiClient = mock(KobisApiClient.class);
        MovieCatalogSyncStateRepository stateRepository =
                mock(MovieCatalogSyncStateRepository.class);
        MovieCatalogSyncState state = MovieCatalogSyncState.initial();

        when(stateRepository.findByIdForUpdate(1)).thenReturn(Optional.of(state));
        when(kobisApiClient.searchCatalogMovies(1, 100, null, null))
                .thenThrow(new IllegalStateException("provider unavailable"));

        MovieCatalogSyncService service = new MovieCatalogSyncService(
                kobisApiClient,
                mock(ObjectMapper.class),
                mock(MoviePersistenceService.class),
                mock(MovieService.class),
                stateRepository
        );
        ReflectionTestUtils.setField(service, "enabled", true);

        try (var scope = new MovieMaintenance.Run(1, java.time.Duration.ofSeconds(30), java.util.Map.of("KOBIS", 2L)).attach()) {
            service.syncNextPage();
        }

        var order = inOrder(stateRepository, kobisApiClient);
        order.verify(stateRepository).insertInitialIfAbsent();
        order.verify(stateRepository).findByIdForUpdate(1);
        order.verify(kobisApiClient).searchCatalogMovies(1, 100, null, null);

        verify(stateRepository).save(state);
        assertTrue(state.getLastError().contains("provider unavailable"));
    }

    @Test
    void doesNotTouchTheDatabaseWhenCatalogSynchronizationIsDisabled() {
        MovieCatalogSyncStateRepository stateRepository =
                mock(MovieCatalogSyncStateRepository.class);
        MovieCatalogSyncService service = new MovieCatalogSyncService(
                mock(KobisApiClient.class),
                mock(ObjectMapper.class),
                mock(MoviePersistenceService.class),
                mock(MovieService.class),
                stateRepository
        );
        ReflectionTestUtils.setField(service, "enabled", false);

        service.syncNextPage();

        verifyNoInteractions(stateRepository);
    }
    @Test void doesNotStartWithoutAnApprovedMaintenanceRun() {
        var states = mock(MovieCatalogSyncStateRepository.class);
        var client = mock(KobisApiClient.class);
        var service = new MovieCatalogSyncService(client, new ObjectMapper(),
                mock(MoviePersistenceService.class), mock(MovieService.class), states);
        ReflectionTestUtils.setField(service, "enabled", true);
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(service::syncNextPage);
        verifyNoInteractions(states, client);
    }
    @Test void pageLimitAndRestartUseThePersistedCursor() {
        var client = mock(KobisApiClient.class);
        var states = mock(MovieCatalogSyncStateRepository.class);
        var state = MovieCatalogSyncState.initial();
        when(states.findByIdForUpdate(1)).thenReturn(Optional.of(state));
        when(client.searchCatalogMovies(anyInt(), eq(100), isNull(), isNull()))
                .thenReturn("{\"movieListResult\":{\"totCnt\":300,\"movieList\":[{\"movieCd\":\"20260001\",\"movieNm\":\"movie\"}]}}");
        var persistence = mock(MoviePersistenceService.class);
        var service = new MovieCatalogSyncService(client, new ObjectMapper(), persistence, mock(MovieService.class), states);
        ReflectionTestUtils.setField(service, "enabled", true);
        try (var scope = new MovieMaintenance.Run(1, java.time.Duration.ofSeconds(30), java.util.Map.of("KOBIS", 2L)).attach()) {
            assertTrue(service.syncNextPage());
            org.junit.jupiter.api.Assertions.assertFalse(service.syncNextPage());
        }
        org.junit.jupiter.api.Assertions.assertEquals(2, state.getNextPage());
        try (var scope = new MovieMaintenance.Run(1, java.time.Duration.ofSeconds(30), java.util.Map.of("KOBIS", 2L)).attach()) {
            assertTrue(service.syncNextPage());
        }
        org.junit.jupiter.api.Assertions.assertEquals(3, state.getNextPage());
        verify(client).searchCatalogMovies(1, 100, null, null);
        verify(client).searchCatalogMovies(2, 100, null, null);
        verify(persistence, times(2)).saveSearchMovies(anyList());
    }

    @Test void anExpiredRunDoesNotReadOrAdvanceTheCursor() {
        var states = mock(MovieCatalogSyncStateRepository.class);
        var client = mock(KobisApiClient.class);
        var service = new MovieCatalogSyncService(client, new ObjectMapper(), mock(MoviePersistenceService.class), mock(MovieService.class), states);
        ReflectionTestUtils.setField(service, "enabled", true);
        var clock = new java.util.concurrent.atomic.AtomicLong();
        var run = new MovieMaintenance.Run(2, java.time.Duration.ofMillis(1), java.util.Map.of("KOBIS", 2L), clock::get);
        clock.set(1_000_000);
        try (var scope = run.attach()) { org.junit.jupiter.api.Assertions.assertFalse(service.syncNextPage()); }
        verifyNoInteractions(states, client);
    }
    @Test void replayAfterPartialStorageDoesNotInsertTheSameMovieTwice() {
        var client = mock(KobisApiClient.class);
        when(client.searchCatalogMovies(1, 100, null, null))
                .thenReturn("{\"movieListResult\":{\"totCnt\":100,\"movieList\":[{\"movieCd\":\"20260001\",\"movieNm\":\"movie\"}]}}");
        var states = mock(MovieCatalogSyncStateRepository.class);
        var state = MovieCatalogSyncState.initial();
        when(states.findByIdForUpdate(1)).thenReturn(Optional.of(state));
        var rows = new java.util.HashMap<String, com.momo.backend.entity.Movie>();
        var movies = mock(com.momo.backend.repository.MovieRepository.class);
        when(movies.findById(anyString())).thenAnswer(call -> Optional.ofNullable(rows.get(call.getArgument(0))));
        when(movies.saveAndFlush(any())).thenAnswer(call -> {
            com.momo.backend.entity.Movie movie = call.getArgument(0);
            rows.put(movie.getMovieCode(), movie); return movie;
        });
        var posterQueue = mock(MovieService.class);
        doThrow(new IllegalStateException("interrupted after storage")).doNothing().when(posterQueue).enqueueCatalogPosterSearches(anyList());
        var service = new MovieCatalogSyncService(client, new ObjectMapper(),
                new MoviePersistenceService(new MoviePersistenceWriter(movies)), posterQueue, states);
        ReflectionTestUtils.setField(service, "enabled", true);
        try (var scope = new MovieMaintenance.Run(1, java.time.Duration.ofSeconds(30), java.util.Map.of("KOBIS", 2L)).attach()) {
            org.junit.jupiter.api.Assertions.assertFalse(service.syncNextPage());
        }
        org.junit.jupiter.api.Assertions.assertEquals(1, state.getNextPage());
        ReflectionTestUtils.setField(state, "retryAfter", null);
        try (var scope = new MovieMaintenance.Run(1, java.time.Duration.ofSeconds(30), java.util.Map.of("KOBIS", 2L)).attach()) {
            assertTrue(service.syncNextPage());
        }
        org.junit.jupiter.api.Assertions.assertEquals(1, rows.size());
        verify(movies, times(1)).saveAndFlush(any());
    }

}
