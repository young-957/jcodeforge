package dev.jcodeforge.provider;

import dev.jcodeforge.model.ModelTransportException;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.http.HttpHeaders;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;

public final class HttpModelSupport {
    private static final int MAXIMUM_ERROR_BODY_BYTES = 16 * 1024;
    private static final int MAXIMUM_ERROR_MESSAGE_CHARS = 4_000;
    private static final Duration MAXIMUM_RETRY_AFTER = Duration.ofMinutes(5);

    private HttpModelSupport() {
    }

    public static ModelTransportException statusFailure(
            String apiName,
            int statusCode,
            HttpHeaders headers,
            String body,
            String credential
    ) {
        String safeBody = abbreviate(
                redactCredential(body, credential),
                MAXIMUM_ERROR_MESSAGE_CHARS
        );
        String suffix = safeBody == null || safeBody.isBlank() ? "" : ": " + safeBody;
        return new ModelTransportException(
                apiName + " returned HTTP " + statusCode + suffix,
                isRetryableStatus(statusCode),
                retryAfter(headers)
        );
    }

    public static ModelTransportException ioFailure(String apiName, IOException failure) {
        String message;
        if (containsCause(failure, EOFException.class)
                || containsIgnoreCase(failure.getMessage(), "eof")) {
            message = apiName + " connection closed before the response completed (EOF)";
        } else if (containsCause(failure, HttpTimeoutException.class)) {
            message = apiName + " request timed out";
        } else if (containsCause(failure, ConnectException.class)) {
            message = apiName + " could not connect to the model gateway";
        } else {
            String detail = failure.getMessage();
            message = apiName + " request failed"
                    + (detail == null || detail.isBlank() ? "" : ": " + detail);
        }
        return new ModelTransportException(message, failure, true, Duration.ZERO);
    }

    public static String readErrorBody(InputStream input) throws IOException {
        byte[] bytes = input.readNBytes(MAXIMUM_ERROR_BODY_BYTES + 1);
        String body = new String(
                bytes,
                0,
                Math.min(bytes.length, MAXIMUM_ERROR_BODY_BYTES),
                StandardCharsets.UTF_8
        );
        return bytes.length > MAXIMUM_ERROR_BODY_BYTES ? body + "…" : body;
    }

    public static String redactCredential(String text, String credential) {
        if (text == null || text.isEmpty() || credential == null || credential.isEmpty()) {
            return text;
        }
        return text.replace(credential, "[redacted]");
    }

    private static boolean isRetryableStatus(int statusCode) {
        return statusCode == 408
                || statusCode == 425
                || statusCode == 429
                || statusCode == 500
                || statusCode == 502
                || statusCode == 503
                || statusCode == 504
                || statusCode == 529;
    }

    private static Duration retryAfter(HttpHeaders headers) {
        String value = headers.firstValue("retry-after").orElse(null);
        if (value == null || value.isBlank()) {
            return Duration.ZERO;
        }
        try {
            long seconds = Long.parseLong(value.trim());
            return seconds <= 0
                    ? Duration.ZERO
                    : Duration.ofSeconds(
                            Math.min(seconds, MAXIMUM_RETRY_AFTER.toSeconds())
                    );
        } catch (NumberFormatException ignored) {
            try {
                Instant retryAt = ZonedDateTime.parse(
                        value.trim(),
                        DateTimeFormatter.RFC_1123_DATE_TIME
                ).toInstant();
                Duration delay = Duration.between(Instant.now(), retryAt);
                if (delay.isNegative()) {
                    return Duration.ZERO;
                }
                return delay.compareTo(MAXIMUM_RETRY_AFTER) > 0
                        ? MAXIMUM_RETRY_AFTER
                        : delay;
            } catch (DateTimeParseException ignoredDate) {
                return Duration.ZERO;
            }
        }
    }

    private static String abbreviate(String text, int maximum) {
        if (text == null || text.length() <= maximum) {
            return text;
        }
        return text.substring(0, maximum) + "…";
    }

    private static boolean containsIgnoreCase(String value, String fragment) {
        return value != null
                && value.toLowerCase(Locale.ROOT).contains(fragment.toLowerCase(Locale.ROOT));
    }

    private static boolean containsCause(Throwable failure, Class<? extends Throwable> type) {
        Throwable current = failure;
        while (current != null) {
            if (type.isInstance(current)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }
}
