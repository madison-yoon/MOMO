package com.momo.backend.service;

import com.momo.backend.entity.*;
import com.momo.backend.repository.MoviePosterCacheRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.LocalDateTime;
import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest(showSql = false, properties = {
    "spring.datasource.url=jdbc:h2:mem:poster-recovery-bounds;MODE=MySQL;DB_CLOSE_DELAY=-1",
    "spring.datasource.driver-class-name=org.h2.Driver", "spring.datasource.username=sa",
    "spring.datasource.password=", "spring.jpa.hibernate.ddl-auto=create-drop"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class MoviePosterRecoveryRepositoryTest {
    @Autowired MoviePosterCacheRepository posters;
    @Test void exhaustedFailuresDoNotHideLaterRetryableRowsAndTokensRejectOldResults() {
        for (int i = 1; i <= 51; i++) {
            var cache = new MoviePosterCache(String.format("2026%04d", i), "movie", "20240101");
            ReflectionTestUtils.setField(cache, "status", PosterStatus.FAILED);
            ReflectionTestUtils.setField(cache, "retryCount", i <= 50 ? 3 : 1);
            ReflectionTestUtils.setField(cache, "updatedAt", LocalDateTime.now().minusDays(1));
            posters.saveAndFlush(cache);
        }
        var eligible = posters.findRetryableFailures(3, PageRequest.of(0, 1));
        assertEquals("20260051", eligible.getFirst().getMovieCode());
        var stale = new MoviePosterCache("20260099", "movie", "20240101");
        ReflectionTestUtils.setField(stale, "status", PosterStatus.PROCESSING);
        ReflectionTestUtils.setField(stale, "claimToken", "old-token");
        ReflectionTestUtils.setField(stale, "updatedAt", LocalDateTime.now().minusHours(1));
        posters.saveAndFlush(stale);
        var now = LocalDateTime.now();
        assertEquals(1, posters.tryClaim("20260099", "new-token", now, now.minusMinutes(10), now.minusMinutes(10)));
        assertEquals(0, posters.completeClaim("20260099", "old-token", "/posters/old.jpg", now));
        assertEquals(1, posters.completeClaim("20260099", "new-token", "/posters/new.jpg", now));
        assertEquals(0, posters.tryClaim("20260099", "duplicate-token", now, now.minusMinutes(10), now.minusMinutes(10)));
    }
}
