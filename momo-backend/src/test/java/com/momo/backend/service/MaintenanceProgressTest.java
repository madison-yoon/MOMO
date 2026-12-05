package com.momo.backend.service;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.momo.backend.client.*;
import com.momo.backend.entity.Movie;
import com.momo.backend.repository.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MaintenanceProgressTest {
    @Test void exhaustedSearchStillAllowsCommitButNeverAnotherCallOrItem() {
        var clock = new AtomicLong();
        var run = new MovieMaintenance.Run(2, Duration.ofMillis(30), Map.of("TMDB", 1L, "KMDB", 1L), clock::get);
        run.beforeCall("TMDB");
        assertThrows(MovieMaintenance.CallLimitReached.class, () -> run.beforeCall("TMDB"));
        assertTrue(run.isActive());
        assertFalse(run.tryStartItem());
        assertThrows(MovieMaintenance.CallLimitReached.class, () -> run.beforeCall("KMDB"));
        clock.set(30_000_000);
        assertFalse(run.isActive());
        assertThrows(MovieMaintenance.Stopped.class, () -> run.beforeCall("TMDB"));
    }

    static class DetailFixture {
        final MovieRepository repo = mock(MovieRepository.class);
        final KobisApiClient kobis = mock(KobisApiClient.class);
        final KmdbService kmdb = mock(KmdbService.class);
        final TmdbService tmdb = mock(TmdbService.class);
        final MovieService service;
        final List<Movie> movies = List.of(
            new Movie("19808242", "Movie", "", "20200101", "", "Drama", "Director", "", ""),
            new Movie("19808243", "Movie", "", "20200101", "", "Drama", "Director", "", ""));
        DetailFixture() {
            when(repo.findById(anyString())).thenAnswer(i -> movies.stream().filter(m -> m.getMovieCode().equals(i.getArgument(0))).findFirst());
            when(repo.saveAndFlush(any(Movie.class))).thenAnswer(i -> i.getArgument(0));
            when(kobis.getMovieDetail(anyString())).thenAnswer(i -> {
                MovieMaintenance.current().beforeCall("KOBIS");
                return "{\"movieInfoResult\":{\"movieInfo\":{\"movieCd\":\""+i.getArgument(0)+"\",\"movieNm\":\"Movie\",\"movieNmEn\":\"Verified Movie\",\"openDt\":\"20200101\",\"showTm\":\"110\",\"genres\":[{\"genreNm\":\"Drama\"}],\"directors\":[{\"peopleNm\":\"Director\"}]}}}";
            });
            when(kmdb.findMovieSupplement(anyString(), anyString(), anyString(), anyString())).thenReturn(Optional.empty());
            when(tmdb.findMovieSupplement(anyString(), anyString(), anyString(), anyString())).thenAnswer(i -> {
                MovieMaintenance.current().beforeCall("TMDB"); return Optional.empty();
            });
            when(tmdb.findMovieOverview(anyString(), anyString())).thenAnswer(i -> {
                MovieMaintenance.current().beforeCall("TMDB"); return Optional.of("must not be reached");
            });
            service = new MovieService(mock(MoviePosterAsyncService.class), kobis, kmdb, tmdb, new ObjectMapper(), repo,
                mock(MovieCacheRepository.class), mock(MoviePosterCacheService.class),
                new MoviePersistenceService(new MoviePersistenceWriter(repo)), mock(MoviePosterCacheRepository.class),
                mock(MovieExternalIdMappingRepository.class), mock(PosterFileStorageService.class),
                Caffeine.newBuilder().maximumSize(10).build());
        }
        MovieMaintenance.Run run() { return new MovieMaintenance.Run(1, Duration.ofSeconds(30), Map.of("KOBIS", 2L, "TMDB", 1L)); }
    }

    @Test void verifiedFieldsCommitAtCapAndTheNextEligibleMovieAdvances() {
        var f = new DetailFixture();
        for (int tick=0; tick<2; tick++) {
            Movie next = f.movies.stream().filter(m -> m.canAttemptKobisDetail(LocalDateTime.now())).findFirst().orElseThrow();
            try (var scope=f.run().attach()) { f.service.getMovieDetail(next.getMovieCode()); }
            assertEquals("110", next.getShowTime());
            assertEquals("Verified Movie", next.getTitleEn());
            assertNotNull(next.getKobisDetailAttemptedAt());
            assertNull(next.getOverviewAttemptedAt(), "blocked overview is not recorded as attempted");
            assertNull(next.getOverview());
        }
        verify(f.kobis).getMovieDetail("19808242");
        verify(f.kobis).getMovieDetail("19808243");
    }

    @Test void explicitCancellationDiscardsTheEnrichmentCopy() {
        var f=new DetailFixture(); var run=f.run();
        doAnswer(i -> { throw run.stop("operator-stop"); }).when(f.tmdb).findMovieSupplement(anyString(), anyString(), anyString(), anyString());
        try(var scope=run.attach()) { assertThrows(MovieMaintenance.Stopped.class, () -> f.service.getMovieDetail("19808242")); }
        assertEquals("", f.movies.getFirst().getShowTime());
        assertNull(f.movies.getFirst().getKobisDetailAttemptedAt());
        verify(f.repo, never()).saveAndFlush(any());
        verify(f.tmdb, never()).findMovieOverview(anyString(), anyString());
    }

    @Test void deadlineAfterNormalCapStillForbidsSaving() {
        var f=new DetailFixture(); var clock=new AtomicLong();
        var run=new MovieMaintenance.Run(1,Duration.ofMillis(10),Map.of("KOBIS",2L,"TMDB",1L),clock::get);
        doAnswer(i -> {
            try { run.beforeCall("TMDB"); return Optional.empty(); }
            finally { clock.set(10_000_000); }
        }).when(f.tmdb).findMovieOverview(anyString(),anyString());
        try(var scope=run.attach()) { assertThrows(MovieMaintenance.Stopped.class, () -> f.service.getMovieDetail("19808242")); }
        verify(f.repo,never()).saveAndFlush(any());
    }

    @Test void cancelledMetadataSearchDoesNotTryAnotherLanguageOrFallback() {
        var client=mock(KmdbApiClient.class); var fallback=mock(TmdbService.class);
        when(client.searchMovie(anyString())).thenThrow(new MovieMaintenance.Stopped("operator-stop"));
        var kmdb=new KmdbService(client,fallback,new ObjectMapper());
        assertThrows(MovieMaintenance.Stopped.class,()->kmdb.findMovieSupplement("Movie","English","20200101","Director"));
        verify(client,times(1)).searchMovie(anyString()); verifyNoInteractions(fallback);
    }

    static final String SEARCH="""
        {"results":[
        {"id":1,"title":"Movie","original_title":"Movie","release_date":"2020-01-01","poster_path":"/verified.jpg"},
        {"id":2,"title":"Movie","original_title":"Movie","release_date":"2020-01-01","poster_path":"/wrong.jpg"},
        {"id":3,"title":"Movie","original_title":"Movie","release_date":"2020-01-01","poster_path":"/unchecked.jpg"}]}
        """;
    static final String VALID="""
        {"credits":{"crew":[{"job":"Director","name":"Director"}]},"release_dates":{"results":[]}}
        """;

    @Test void sharedPosterCapRetainsOnlyThePreviouslyVerifiedCandidate() {
        var client=mock(TmdbApiClient.class); var run=new MovieMaintenance.Run(2,Duration.ofSeconds(30),Map.of("TMDB",3L));
        when(client.searchMovie(anyString(),anyString())).thenAnswer(i->{run.beforeCall("TMDB");return SEARCH;});
        when(client.getMovieDetail(anyLong())).thenAnswer(i->{run.beforeCall("TMDB");return (long)i.getArgument(0)==1 ? VALID : VALID.replace("Director\"}","Wrong\"}");});
        var tmdb=new TmdbService(client,new ObjectMapper());
        try(var scope=run.attach()) {
            assertEquals("https://image.tmdb.org/t/p/w500/verified.jpg",tmdb.findMoviePosterUrl("Movie","English","20200101","Director"));
            assertTrue(run.isActive());
            assertThrows(MovieMaintenance.CallLimitReached.class,()->tmdb.findMoviePosterUrl("Other","","20200101","Director"));
        }
        verify(client,times(1)).searchMovie("Movie","ko-KR");
        verify(client,never()).searchMovie("English","en-US");
    }

    @Test void unverifiedPosterAtCapIsNotAccepted() {
        var client=mock(TmdbApiClient.class);
        when(client.searchMovie(anyString(),anyString())).thenReturn(SEARCH);
        when(client.getMovieDetail(anyLong())).thenThrow(new MovieMaintenance.CallLimitReached());
        assertThrows(MovieMaintenance.CallLimitReached.class,()->new TmdbService(client,new ObjectMapper()).findMoviePosterUrl("Movie","","20200101","Director"));
    }

    @Test void actualCancellationCannotReturnAnEarlierPosterCandidate() {
        var client=mock(TmdbApiClient.class);
        when(client.searchMovie(anyString(),anyString())).thenReturn(SEARCH);
        when(client.getMovieDetail(1L)).thenReturn(VALID);
        when(client.getMovieDetail(2L)).thenThrow(new MovieMaintenance.Stopped("operator-stop"));
        assertThrows(MovieMaintenance.Stopped.class,()->new TmdbService(client,new ObjectMapper()).findMoviePosterUrl("Movie","English","20200101","Director"));
        verify(client,never()).getMovieDetail(3L);
        verify(client,never()).searchMovie("English","en-US");
    }
    @Test void verifiedPosterActuallyPersistsWhenTheSearchEndsAtTheCap() {
        var client=mock(TmdbApiClient.class);
        when(client.searchMovie(anyString(),anyString())).thenReturn(SEARCH);
        when(client.getMovieDetail(1L)).thenReturn(VALID);
        when(client.getMovieDetail(2L)).thenThrow(new MovieMaintenance.CallLimitReached());
        var tmdb=new TmdbService(client,new ObjectMapper());
        var kmdb=mock(KmdbService.class);
        when(kmdb.findPosterUrl(anyString(),anyString(),anyString(),anyString(),anyString()))
            .thenAnswer(i -> tmdb.findMoviePosterUrl("Movie","English","20200101","Director"));
        var cache=mock(MoviePosterCacheService.class); var persistence=mock(MoviePosterPersistenceService.class);
        when(persistence.saveSuccess(anyString(),anyString(),anyString())).thenReturn(true);
        var service=new MoviePosterAsyncService(kmdb,cache,persistence,mock(MovieRepository.class));
        var run=new MovieMaintenance.Run(2,Duration.ofSeconds(30),Map.of("TMDB",3L));
        try(var scope=run.attach()) { service.searchPosterAsync("19808242","Movie","20200101","claim"); }
        verify(persistence).saveSuccess("19808242","claim","https://image.tmdb.org/t/p/w500/verified.jpg");
        verifyNoInteractions(cache);
    }

    @Test void incompletePosterSearchReturnsClaimWithoutCountingAMatchingFailure() {
        var kmdb=mock(KmdbService.class); var cache=mock(MoviePosterCacheService.class);
        var persistence=mock(MoviePosterPersistenceService.class);
        when(kmdb.findPosterUrl(anyString(),anyString(),anyString(),anyString(),anyString()))
            .thenThrow(new MovieMaintenance.CallLimitReached());
        new MoviePosterAsyncService(kmdb,cache,persistence,mock(MovieRepository.class))
            .searchPosterAsync("19808242","Movie","20200101","claim");
        verify(cache).releaseProcessingClaim("19808242","claim");
        verify(cache,never()).markAsFailed(anyString(),anyString());
        verifyNoInteractions(persistence);
    }

    @Test void finiteDailyBudgetStopStillForbidsSaving() {
        var f=new DetailFixture(); var run=f.run();
        doAnswer(i -> { throw run.stop("daily-budget-exhausted"); }).when(f.tmdb)
            .findMovieSupplement(anyString(),anyString(),anyString(),anyString());
        try(var scope=run.attach()) { assertThrows(MovieMaintenance.Stopped.class,()->f.service.getMovieDetail("19808242")); }
        verify(f.repo,never()).saveAndFlush(any());
    }

    @Test void interruptAfterFiniteSearchStillForbidsSaving() {
        var f=new DetailFixture(); var run=f.run();
        doAnswer(i -> {
            try { run.beforeCall("TMDB"); return Optional.empty(); }
            finally { Thread.currentThread().interrupt(); }
        }).when(f.tmdb).findMovieOverview(anyString(),anyString());
        try(var scope=run.attach()) { assertThrows(MovieMaintenance.Stopped.class,()->f.service.getMovieDetail("19808242")); }
        finally { Thread.interrupted(); }
        verify(f.repo,never()).saveAndFlush(any());
    }

    @Test void kmdbRetainsVerifiedUnambiguousPosterBeforeAnotherLanguageHitsCap() {
        var client=mock(KmdbApiClient.class); var fallback=mock(TmdbService.class);
        when(client.searchMovie("Movie")).thenReturn("""
            {"Data":[{"Result":[{"DOCID":"verified","title":"Movie","titleEng":"English",
            "repRlsDate":"20200101","directors":{"director":[{"directorNm":"Director"}]},
            "posters":"https://example.com/verified.jpg"}]}]}
            """);
        when(client.searchMovie("English")).thenThrow(new MovieMaintenance.CallLimitReached());
        assertEquals("https://example.com/verified.jpg",new KmdbService(client,fallback,new ObjectMapper())
            .findPosterUrl("19808242","Movie","English","20200101","Director"));
        verifyNoInteractions(fallback);
    }

    @Test void unapprovedProviderIsCancellationRatherThanNormalSearchCompletion() {
        var run=new MovieMaintenance.Run(1,Duration.ofSeconds(30),Map.of("TMDB",1L));
        var failure=assertThrows(MovieMaintenance.Stopped.class,()->run.beforeCall("UNKNOWN"));
        assertFalse(failure instanceof MovieMaintenance.CallLimitReached);
        assertFalse(run.isActive());
    }

}
