package dev.jcodeforge.provider.anthropic;

import java.util.Locale;

public enum AnthropicAuthMode {
    X_API_KEY,
    BEARER;

    public static AnthropicAuthMode parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Anthropic auth mode must not be blank");
        }
        return switch (value.trim().toLowerCase(Locale.ROOT).replace('-', '_')) {
            case "api_key", "x_api_key" -> X_API_KEY;
            case "bearer", "auth_token" -> BEARER;
            default -> throw new IllegalArgumentException(
                    "Unsupported JFORGE_AUTH_MODE: " + value + ". Use bearer or api_key."
            );
        };
    }
}
