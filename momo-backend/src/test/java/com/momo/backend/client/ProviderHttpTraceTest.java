package com.momo.backend.client;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.momo.backend.observability.ApiCallTrace;
import com.momo.backend.service.*;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ProviderHttpTraceTest {
    @Test void kmdbProductionClientTracesOnlyDispatchedHttpWithoutCredentials() { check(false); }
    @Test void tmdbProductionClientTracesOnlyDispatchedHttpWithoutCredentials() { check(true); }
    private void check(boolean tmdb) {
        var budget=mock(ApiCallBudgetService.class);
        Object client=tmdb
            ? new TmdbApiClient("https://provider.invalid", "never-log-this-key", Duration.ofSeconds(1), Duration.ofSeconds(1), new ApiCallMetrics(), budget)
            : new KmdbApiClient("https://provider.invalid", "never-log-this-key", Duration.ofSeconds(1), Duration.ofSeconds(1), new ApiCallMetrics(), budget);
        var builder=((RestClient)ReflectionTestUtils.getField(client,"restClient")).mutate();
        var server=MockRestServiceServer.bindTo(builder).build();
        ReflectionTestUtils.setField(client,"restClient",builder.build());
        server.expect(anything()).andRespond(withSuccess("{}",MediaType.APPLICATION_JSON));
        var logger=(Logger)LoggerFactory.getLogger(ApiCallTrace.class);
        var events=new ListAppender<ILoggingEvent>(); events.start(); logger.addAppender(events);
        try (var scope=ApiCallTrace.open(ApiCallTrace.Source.SCHEDULER)) {
            if (tmdb) ((TmdbApiClient)client).searchMovie("private query");
            else ((KmdbApiClient)client).searchMovie("private query");
            doThrow(new MovieMaintenance.CallLimitReached()).when(budget).acquire(anyString(),any());
            assertThrows(MovieMaintenance.CallLimitReached.class,()-> {
                if (tmdb) ((TmdbApiClient)client).searchMovie("private query");
                else ((KmdbApiClient)client).searchMovie("private query");
            });
            assertEquals(1,events.list.size());
            String message=events.list.getFirst().getFormattedMessage();
            assertTrue(message.contains("source=SCHEDULER"));
            assertTrue(message.contains("provider="+(tmdb?"TMDB":"KMDB")));
            assertFalse(message.contains("never-log-this-key"));
            assertFalse(message.contains("private query"));
            assertFalse(message.contains("https://"));
            server.verify();
        } finally { logger.detachAppender(events); events.stop(); }
    }
}
