package dev.jcodeforge.provider.anthropic;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;

public record AnthropicConfig(
        String credential,
        AnthropicAuthMode authMode,
        URI baseUri,
        String apiVersion,
        Duration timeout
) {
    public AnthropicConfig {
        Objects.requireNonNull(credential, "credential");
        Objects.requireNonNull(authMode, "authMode");
        Objects.requireNonNull(baseUri, "baseUri");
        Objects.requireNonNull(apiVersion, "apiVersion");
        Objects.requireNonNull(timeout, "timeout");
        if (credential.isBlank()) {
            throw new IllegalArgumentException(
                    "Missing Anthropic credential. Set ANTHROPIC_AUTH_TOKEN, "
                            + "ANTHROPIC_API_KEY, or JFORGE_API_KEY."
            );
        }
        if (timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must be positive");
        }
    }

    public static AnthropicConfig fromEnvironment() {
        return fromEnvironment(System.getenv());
    }

    static AnthropicConfig fromEnvironment(Map<String, String> environment) {
        String baseUrl = firstNonBlank(
                environment.get("JFORGE_BASE_URL"),
                environment.get("JCODE_BASE_URL"),
                environment.get("ANTHROPIC_BASE_URL")
        );
        if (baseUrl == null) {
            baseUrl = "https://api.anthropic.com";
        }

        String genericCredential = firstNonBlank(
                environment.get("JFORGE_API_KEY"),
                environment.get("JCODE_API_KEY")
        );
        String authToken = nonBlank(environment.get("ANTHROPIC_AUTH_TOKEN"));
        String apiKey = nonBlank(environment.get("ANTHROPIC_API_KEY"));
        String credential = firstNonBlank(genericCredential, authToken, apiKey);

        String configuredAuthMode = firstNonBlank(
                environment.get("JFORGE_AUTH_MODE"),
                environment.get("JCODE_AUTH_MODE")
        );
        AnthropicAuthMode authMode;
        if (configuredAuthMode != null) {
            authMode = AnthropicAuthMode.parse(configuredAuthMode);
        } else if (genericCredential != null) {
            authMode = isArkCodingUrl(baseUrl)
                    ? AnthropicAuthMode.BEARER
                    : AnthropicAuthMode.X_API_KEY;
        } else if (authToken != null) {
            authMode = AnthropicAuthMode.BEARER;
        } else {
            authMode = AnthropicAuthMode.X_API_KEY;
        }

        String apiVersion = environment.getOrDefault("ANTHROPIC_VERSION", "2023-06-01");
        return new AnthropicConfig(
                credential == null ? "" : credential,
                authMode,
                URI.create(baseUrl),
                apiVersion,
                Duration.ofMinutes(10)
        );
    }

    public URI messagesUri() {
        String value = baseUri.toString();
        value = value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        if (value.endsWith("/v1/messages")) {
            return URI.create(value);
        }
        if (value.endsWith("/v1")) {
            return URI.create(value + "/messages");
        }
        return URI.create(value + "/v1/messages");
    }

    public URI modelsUri() {
        String value = baseUri.toString();
        value = value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
        if (value.endsWith("/v1/messages")) {
            return URI.create(value.substring(0, value.length() - "/messages".length()) + "/models");
        }
        if (value.endsWith("/v1/models")) {
            return URI.create(value);
        }
        if (value.endsWith("/v1")) {
            return URI.create(value + "/models");
        }
        return URI.create(value + "/v1/models");
    }

    public boolean arkCodingGateway() {
        return isArkCodingUrl(baseUri.toString());
    }

    private static boolean isArkCodingUrl(String baseUrl) {
        URI uri = URI.create(baseUrl);
        String host = uri.getHost();
        String path = uri.getPath();
        return host != null
                && host.endsWith("volces.com")
                && path != null
                && (path.equals("/api/coding") || path.startsWith("/api/coding/"));
    }

    private static String nonBlank(String value) {
        return value != null && !value.isBlank() ? value : null;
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
        return "AnthropicConfig[baseUri=" + baseUri + ", authMode=" + authMode + ", credential=***]";
    }
}
