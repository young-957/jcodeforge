package dev.jcodeforge.model;

import java.time.Duration;
import java.util.Objects;

public record ModelRetryPolicy(
        int maxRetries,
        Duration initialDelay,
        Duration maximumDelay
) {
    private static final double MINIMUM_JITTER = 0.8;
    private static final double JITTER_RANGE = 0.4;

    public ModelRetryPolicy {
        initialDelay = Objects.requireNonNull(initialDelay, "initialDelay");
        maximumDelay = Objects.requireNonNull(maximumDelay, "maximumDelay");
        if (maxRetries < 0) {
            throw new IllegalArgumentException("maxRetries must not be negative");
        }
        if (initialDelay.isNegative() || initialDelay.isZero()) {
            throw new IllegalArgumentException("initialDelay must be positive");
        }
        if (maximumDelay.compareTo(initialDelay) < 0) {
            throw new IllegalArgumentException(
                    "maximumDelay must not be shorter than initialDelay"
            );
        }
    }

    public static ModelRetryPolicy defaults() {
        return new ModelRetryPolicy(
                2,
                Duration.ofMillis(400),
                Duration.ofSeconds(30)
        );
    }

    Duration delayFor(int retryNumber, Duration retryAfter, double randomUnit) {
        if (retryNumber <= 0) {
            throw new IllegalArgumentException("retryNumber must be positive");
        }
        Objects.requireNonNull(retryAfter, "retryAfter");
        if (randomUnit < 0.0 || randomUnit > 1.0) {
            throw new IllegalArgumentException("randomUnit must be between 0 and 1");
        }

        long multiplier = 1L << Math.min(retryNumber - 1, 30);
        long initialMillis = initialDelay.toMillis();
        long exponentialMillis;
        try {
            exponentialMillis = Math.multiplyExact(initialMillis, multiplier);
        } catch (ArithmeticException ignored) {
            exponentialMillis = Long.MAX_VALUE;
        }
        long cappedMillis = Math.min(exponentialMillis, maximumDelay.toMillis());
        double jitter = MINIMUM_JITTER + (randomUnit * JITTER_RANGE);
        long jitteredMillis = Math.max(1L, Math.round(cappedMillis * jitter));
        long requestedMillis = Math.max(jitteredMillis, retryAfter.toMillis());
        return Duration.ofMillis(Math.min(requestedMillis, maximumDelay.toMillis()));
    }
}
