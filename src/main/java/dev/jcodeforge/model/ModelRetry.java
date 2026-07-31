package dev.jcodeforge.model;

import java.time.Duration;
import java.util.Objects;

public record ModelRetry(
        int retryNumber,
        int maxRetries,
        Duration delay,
        String reason
) {
    public ModelRetry {
        if (retryNumber <= 0 || retryNumber > maxRetries) {
            throw new IllegalArgumentException("retryNumber must be between 1 and maxRetries");
        }
        delay = Objects.requireNonNull(delay, "delay");
        reason = Objects.requireNonNull(reason, "reason");
        if (delay.isNegative()) {
            throw new IllegalArgumentException("delay must not be negative");
        }
    }
}
