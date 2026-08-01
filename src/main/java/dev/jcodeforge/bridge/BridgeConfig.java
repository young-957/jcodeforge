package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcodeforge.model.ReasoningEffort;
import dev.jcodeforge.permission.PermissionMode;
import dev.jcodeforge.provider.ModelProvider;

import java.util.Objects;

/**
 * Parsed {@code initialize} payload. Credentials arrive here over stdin and
 * are never read from the environment, the command line, or written to logs.
 */
public record BridgeConfig(
        ModelProvider provider,
        String baseUrl,
        String authMode,
        String apiVersion,
        String apiKey,
        String model,
        ReasoningEffort reasoningEffort,
        boolean thinkingVisible,
        PermissionMode permissionMode,
        int maxTurns,
        int maxTokens
) {
    public BridgeConfig {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(apiKey, "apiKey");
        Objects.requireNonNull(model, "model");
        Objects.requireNonNull(reasoningEffort, "reasoningEffort");
        Objects.requireNonNull(permissionMode, "permissionMode");
        if (apiKey.isBlank()) {
            throw new IllegalArgumentException("apiKey must not be blank");
        }
        if (model.isBlank()) {
            throw new IllegalArgumentException("model must not be blank");
        }
        if (maxTurns <= 0 || maxTokens <= 0) {
            throw new IllegalArgumentException("maxTurns and maxTokens must be positive");
        }
    }

    public static BridgeConfig fromPayload(JsonNode payload) {
        Objects.requireNonNull(payload, "payload");
        ModelProvider provider = ModelProvider.parse(
                requiredText(payload, BridgeProtocol.FIELD_PROVIDER)
        );
        String apiKey = requiredText(payload, BridgeProtocol.FIELD_API_KEY);
        String model = requiredText(payload, BridgeProtocol.FIELD_MODEL);
        String baseUrl = optionalText(payload, BridgeProtocol.FIELD_BASE_URL);
        String authMode = optionalText(payload, BridgeProtocol.FIELD_AUTH_MODE);
        String apiVersion = optionalText(payload, BridgeProtocol.FIELD_API_VERSION);
        ReasoningEffort reasoning = optionalText(payload, BridgeProtocol.FIELD_REASONING) == null
                ? ReasoningEffort.AUTO
                : ReasoningEffort.parse(optionalText(payload, BridgeProtocol.FIELD_REASONING));
        boolean thinkingVisible = payload.path(BridgeProtocol.FIELD_THINKING_VISIBLE).asBoolean(false);
        PermissionMode permissionMode = optionalText(payload, BridgeProtocol.FIELD_PERMISSION_MODE) == null
                ? PermissionMode.DEFAULT
                : PermissionMode.parse(optionalText(payload, BridgeProtocol.FIELD_PERMISSION_MODE));
        int maxTurns = payload.path(BridgeProtocol.FIELD_MAX_TURNS).asInt(30);
        int maxTokens = payload.path(BridgeProtocol.FIELD_MAX_TOKENS).asInt(8192);
        return new BridgeConfig(
                provider,
                baseUrl,
                authMode,
                apiVersion,
                apiKey,
                model,
                reasoning,
                thinkingVisible,
                permissionMode,
                maxTurns,
                maxTokens
        );
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing required field '" + field + "' in initialize payload");
        }
        return value.asText();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
    }

    @Override
    public String toString() {
        return "BridgeConfig[provider=" + provider + ", model=" + model + ", apiKey=***]";
    }
}
