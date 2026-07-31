package dev.jcodeforge.model;

import java.time.Duration;
import java.util.Objects;

/**
 * A classified HTTP or network failure. Only failures explicitly marked
 * retryable are considered by {@link RetryingModelClient}.
 */
public final class ModelTransportException extends ModelException {
    private final boolean retryable;
    private final Duration retryAfter;

    public ModelTransportException(
            String message,
            Throwable cause,
            boolean retryable,
            Duration retryAfter
    ) {
        super(message, cause);
        this.retryable = retryable;
        this.retryAfter = Objects.requireNonNull(retryAfter, "retryAfter");
        if (retryAfter.isNegative()) {
            throw new IllegalArgumentException("retryAfter must not be negative");
        }
    }

    public ModelTransportException(
            String message,
            boolean retryable,
            Duration retryAfter
    ) {
        this(message, null, retryable, retryAfter);
    }

    public boolean retryable() {
        return retryable;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
