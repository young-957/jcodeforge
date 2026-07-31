package dev.jcodeforge.model;

import java.util.Locale;

/**
 * Provider-neutral reasoning effort. AUTO omits the provider parameter and
 * preserves that model's default behavior.
 */
public enum ReasoningEffort {
    AUTO("auto"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high");

    private final String apiValue;

    ReasoningEffort(String apiValue) {
        this.apiValue = apiValue;
    }

    public String apiValue() {
        return apiValue;
    }

    public static ReasoningEffort parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("reasoning effort must not be blank");
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if (normalized.equals("default")) {
            return AUTO;
        }
        for (ReasoningEffort effort : values()) {
            if (effort.apiValue.equals(normalized)) {
                return effort;
            }
        }
        throw new IllegalArgumentException(
                "unknown reasoning effort '" + value + "' (expected auto, low, medium, or high)"
        );
    }
}
