package dev.jcodeforge.provider;

import dev.jcodeforge.model.ModelTransportException;
import org.junit.jupiter.api.Test;

import java.io.EOFException;
import java.net.http.HttpHeaders;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpModelSupportTest {
    @Test
    void classifiesRetryableStatusHonorsRetryAfterAndRedactsCredentials() {
        HttpHeaders headers = HttpHeaders.of(
                Map.of("retry-after", List.of("2")),
                (name, value) -> true
        );

        ModelTransportException failure = HttpModelSupport.statusFailure(
                "Test API",
                429,
                headers,
                "{\"message\":\"secret-token is limited\"}",
                "secret-token"
        );

        assertTrue(failure.retryable());
        assertEquals(Duration.ofSeconds(2), failure.retryAfter());
        assertTrue(failure.getMessage().contains("[redacted]"));
        assertFalse(failure.getMessage().contains("secret-token"));
    }

    @Test
    void treatsAuthenticationFailuresAsPermanent() {
        ModelTransportException failure = HttpModelSupport.statusFailure(
                "Test API",
                401,
                HttpHeaders.of(Map.of(), (name, value) -> true),
                "unauthorized",
                "secret"
        );

        assertFalse(failure.retryable());
    }

    @Test
    void givesUnexpectedEofAnActionableRetryableMessage() {
        ModelTransportException failure = HttpModelSupport.ioFailure(
                "Test API",
                new EOFException("EOF reached while reading")
        );

        assertTrue(failure.retryable());
        assertTrue(failure.getMessage().contains("closed before the response completed"));
    }
}
