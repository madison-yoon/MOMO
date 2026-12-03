package com.momo.backend.entity;

import com.momo.backend.dto.movie.BoxOfficeResponse;
import com.momo.backend.dto.movie.MovieDetailResponse;
import com.momo.backend.dto.movie.MovieSearchResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MovieReleaseDateTest {
    @ParameterizedTest
    @CsvSource({"20161207,20161207", "2016-12-07,20161207", "2024-02-29,20240229"})
    void normalizesNewMoviesAndResponseDates(String input, String expected) {
        assertEquals(expected, movie(input).getReleaseDate());
        assertEquals(expected, new MovieSearchResponse("20167904", "movie", input, "", "").releaseDate());
        assertEquals(expected, new BoxOfficeResponse(2, "20167904", "movie", input, "", "", "").releaseDate());
        assertEquals(expected, new MovieDetailResponse("20167904", "movie", "", input, "", "", "", List.of(), "", "").releaseDate());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "not-a-date", "20230229", "2026-02-30", "20261301", "00000101", "2016/12/07"})
    void invalidDatesAreSafelyAbsent(String input) {
        assertEquals("", movie(input).getReleaseDate());
        assertEquals("", new MovieSearchResponse("20167904", "movie", input, "", "").releaseDate());
    }

    @Test
    void supplementsLegacyDateWithoutReplacingTheOriginalValidDate() {
        Movie movie = movie("");
        ReflectionTestUtils.setField(movie, "releaseDate", "2016-12-07");
        movie.supplementMissingDetails("", "20260101", "", "", "", "", "", "KOBIS");
        assertEquals("20161207", movie.getReleaseDate());
    }

    @Test
    void invalidSupplementDoesNotPreventLaterValidSupplement() {
        Movie movie = movie("");
        movie.supplementMissingDetails("", "20260230", "", "", "", "", "", "KOBIS");
        assertEquals("", movie.getReleaseDate());
        movie.supplementMissingDetails("", "2024-02-29", "", "", "", "", "", "KOBIS");
        assertEquals("20240229", movie.getReleaseDate());
    }

    private Movie movie(String date) {
        return new Movie("20167904", "movie", "", date, "", "", "", "", "");
    }
}
