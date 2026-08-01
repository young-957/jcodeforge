package dev.jcodeforge.provider.openai;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

public record OpenAiCompatibleConfig(
        String apiKey,
        URI baseUri,
        Duration timeout,
        OpenAiCompatibleDialect dialect
) {
    public OpenAiCompatibleConfig(String apiKey, URI baseUri, Duration timeout) {
        this(apiKey, baseUri, timeout, OpenAiCompatibleDialect.GENERIC);
    }

    public OpenAiCompatibleConfig {
        Objects.requireNonNull(apiKey, "apiKey");
        Objects.requireNonNull(baseUri, "baseUri");
        Objects.requireNonNull(timeout, "timeout");
        Objects.requireNonNull(dialect, "dialect");
        if (apiKey.isBlank()) {
            throw new IllegalArgumentException("OpenAI-compatible API key must not be blank");
        }
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
    }

    public static OpenAiCompatibleConfig fromEnvironment() {
        return fromEnvironment(System.getenv());
    }

    static OpenAiCompatibleConfig fromEnvironment(Map<String, String> environment) {
        String apiKey = firstNonBlank(
                environment.get("JFORGE_API_KEY"),
                environment.get("JCODE_API_KEY"),
                environment.get("OPENAI_API_KEY"),
                environment.get("ARK_API_KEY")
        );
        String baseUrl = firstNonBlank(
                environment.get("JFORGE_BASE_URL"),
                environment.get("JCODE_BASE_URL"),
                environment.get("OPENAI_BASE_URL"),
                environment.get("ARK_BASE_URL")
        );
        if (baseUrl == null) {
            baseUrl = "https://api.openai.com/v1";
        }
        return new OpenAiCompatibleConfig(
                apiKey == null ? "" : apiKey,
                URI.create(baseUrl),
                Duration.ofMinutes(10),
                OpenAiCompatibleDialect.GENERIC
        );
    }

    public static OpenAiCompatibleConfig deepSeekFromEnvironment() {
        return deepSeekFromEnvironment(System.getenv());
    }

    static OpenAiCompatibleConfig deepSeekFromEnvironment(
            Map<String, String> environment
    ) {
        String apiKey = firstNonBlank(
                environment.get("JFORGE_API_KEY"),
                environment.get("JCODE_API_KEY"),
                environment.get("DEEPSEEK_API_KEY")
        );
        String baseUrl = firstNonBlank(
                environment.get("JFORGE_BASE_URL"),
                environment.get("JCODE_BASE_URL"),
                environment.get("DEEPSEEK_BASE_URL")
        );
        return new OpenAiCompatibleConfig(
                apiKey == null ? "" : apiKey,
                URI.create(baseUrl == null ? "https://api.deepseek.com" : baseUrl),
                Duration.ofMinutes(10),
                OpenAiCompatibleDialect.DEEPSEEK
        );
    }

    public URI chatCompletionsUri() {
        String value = baseUri.toString();
        value = value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        if (value.endsWith("/chat/completions")) {
            return URI.create(value);
        }
        return URI.create(value + "/chat/completions");
    }

    public URI modelsUri() {
        String value = baseUri.toString();
        value = value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        if (value.endsWith("/chat/completions")) {
            return URI.create(
                    value.substring(0, value.length() - "/chat/completions".length()) + "/models"
            );
        }
        if (value.endsWith("/models")) {
            return URI.create(value);
        }
        return URI.create(value + "/models");
    }

    public boolean arkCodingGateway() {
        String host = baseUri.getHost();
        String path = baseUri.getPath();
        return host != null
                && host.endsWith("volces.com")
                && path != null
                && (path.equals("/api/coding/v3") || path.startsWith("/api/coding/v3/"));
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return "OpenAiCompatibleConfig[baseUri=" + baseUri
                + ", dialect=" + dialect + ", apiKey=***]";
    }
}
