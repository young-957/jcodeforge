package dev.jcodeforge.provider.anthropic;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.jcodeforge.model.ChatMessage;
import dev.jcodeforge.model.ContentBlock;
import dev.jcodeforge.model.ModelCatalog;
import dev.jcodeforge.model.ModelClient;
import dev.jcodeforge.model.ModelDescriptor;
import dev.jcodeforge.model.ModelException;
import dev.jcodeforge.model.ModelRequest;
import dev.jcodeforge.model.ModelResponse;
import dev.jcodeforge.model.ModelStreamListener;
import dev.jcodeforge.model.ModelTransportException;
import dev.jcodeforge.model.RedactedThinkingBlock;
import dev.jcodeforge.model.ReasoningEffort;
import dev.jcodeforge.model.StopReason;
import dev.jcodeforge.model.TextBlock;
import dev.jcodeforge.model.ThinkingBlock;
import dev.jcodeforge.model.TokenUsage;
import dev.jcodeforge.model.ToolCallBlock;
import dev.jcodeforge.model.ToolResultBlock;
import dev.jcodeforge.model.ToolSpec;
import dev.jcodeforge.provider.HttpModelSupport;
import dev.jcodeforge.provider.ModelCatalogParser;
import dev.jcodeforge.provider.SseEventReader;

import java.io.InputStream;
import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Thin adapter for Anthropic's Messages API.
 *
 * <p>The rest of JCodeForge only depends on {@link ModelClient}; all provider-specific
 * JSON shapes remain in this package.</p>
 */
public final class AnthropicHttpModelClient implements ModelClient, ModelCatalog {
    private final AnthropicConfig config;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public AnthropicHttpModelClient(AnthropicConfig config) {
        this(
                config,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(30))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build(),
                new ObjectMapper()
        );
    }

    AnthropicHttpModelClient(AnthropicConfig config, HttpClient httpClient, ObjectMapper objectMapper) {
        this.config = Objects.requireNonNull(config, "config");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @Override
    public ModelResponse complete(ModelRequest request) {
        HttpRequest httpRequest = buildHttpRequest(request);
        return parseResponse(send(httpRequest, "Anthropic API"));
    }

    @Override
    public ModelResponse stream(ModelRequest request, ModelStreamListener listener) {
        Objects.requireNonNull(listener, "listener");
        HttpResponse<InputStream> response = sendStream(buildStreamingHttpRequest(request));
        try (InputStream body = response.body()) {
            AnthropicStreamAccumulator accumulator =
                    new AnthropicStreamAccumulator(
                            objectMapper,
                            listener,
                            config.credential()
                    );
            SseEventReader.read(body, accumulator::accept);
            return accumulator.finish();
        } catch (IOException e) {
            throw HttpModelSupport.ioFailure("Anthropic API stream", e);
        }
    }

    @Override
    public List<ModelDescriptor> listModels() {
        List<ModelDescriptor> models = new ArrayList<>(
                parseModelCatalog(send(buildModelsRequest(), "Anthropic models API"))
        );
        if (config.arkCodingGateway()
                && models.stream().noneMatch(model -> model.id().equals("ark-code-latest"))) {
            models.add(0, new ModelDescriptor(
                    "ark-code-latest",
                    "Ark console-managed latest model",
                    0,
                    Long.MAX_VALUE
            ));
        }
        return List.copyOf(models);
    }

    private String send(HttpRequest httpRequest, String apiName) {
        try {
            HttpResponse<String> response = httpClient.send(
                    httpRequest,
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
            );
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw HttpModelSupport.statusFailure(
                        apiName,
                        response.statusCode(),
                        response.headers(),
                        response.body(),
                        config.credential()
                );
            }
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException(apiName + " request interrupted", e);
        } catch (IOException e) {
            throw HttpModelSupport.ioFailure(apiName, e);
        }
    }

    HttpRequest buildHttpRequest(ModelRequest request) {
        return buildHttpRequest(request, false);
    }

    HttpRequest buildStreamingHttpRequest(ModelRequest request) {
        return buildHttpRequest(request, true);
    }

    private HttpRequest buildHttpRequest(ModelRequest request, boolean streaming) {
        String body;
        try {
            ObjectNode requestJson = toRequestJson(request);
            if (streaming) {
                requestJson.put("stream", true);
            }
            body = objectMapper.writeValueAsString(requestJson);
        } catch (JsonProcessingException e) {
            throw new ModelException("Failed to serialize the model request", e);
        }

        HttpRequest.Builder builder = HttpRequest.newBuilder(config.messagesUri())
                .timeout(config.timeout())
                .header("content-type", "application/json")
                .header("accept", streaming ? "text/event-stream" : "application/json")
                .header("anthropic-version", config.apiVersion())
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        return applyAuthentication(builder).build();
    }

    HttpRequest buildModelsRequest() {
        HttpRequest.Builder builder = HttpRequest.newBuilder(config.modelsUri())
                .timeout(config.timeout())
                .header("accept", "application/json")
                .header("anthropic-version", config.apiVersion())
                .GET();
        return applyAuthentication(builder).build();
    }

    private HttpRequest.Builder applyAuthentication(HttpRequest.Builder builder) {
        switch (config.authMode()) {
            case X_API_KEY -> builder.header("x-api-key", config.credential());
            case BEARER -> builder.header("authorization", "Bearer " + config.credential());
        }
        return builder;
    }

    private HttpResponse<InputStream> sendStream(HttpRequest request) {
        try {
            HttpResponse<InputStream> response = httpClient.send(
                    request,
                    HttpResponse.BodyHandlers.ofInputStream()
            );
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                try (InputStream body = response.body()) {
                    throw HttpModelSupport.statusFailure(
                            "Anthropic API",
                            response.statusCode(),
                            response.headers(),
                            HttpModelSupport.readErrorBody(body),
                            config.credential()
                    );
                }
            }
            return response;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException("Anthropic API request interrupted", e);
        } catch (IOException e) {
            throw HttpModelSupport.ioFailure("Anthropic API", e);
        }
    }

    ObjectNode toRequestJson(ModelRequest request) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", request.model());
        root.put("max_tokens", request.maxTokens());
        root.put("system", request.systemPrompt());
        if (request.reasoningEffort() != ReasoningEffort.AUTO) {
            root.putObject("output_config")
                    .put("effort", request.reasoningEffort().apiValue());
        }

        ArrayNode messages = root.putArray("messages");
        for (ChatMessage message : request.messages()) {
            ObjectNode messageJson = messages.addObject();
            messageJson.put("role", message.role().apiValue());
            ArrayNode content = messageJson.putArray("content");
            for (ContentBlock block : message.content()) {
                content.add(toContentJson(block));
            }
        }

        ArrayNode tools = root.putArray("tools");
        for (ToolSpec tool : request.tools()) {
            ObjectNode toolJson = tools.addObject();
            toolJson.put("name", tool.name());
            toolJson.put("description", tool.description());
            toolJson.set("input_schema", tool.inputSchema());
        }
        return root;
    }

    private ObjectNode toContentJson(ContentBlock block) {
        ObjectNode json = objectMapper.createObjectNode();
        if (block instanceof TextBlock text) {
            json.put("type", "text");
            json.put("text", text.text());
            return json;
        }
        if (block instanceof ThinkingBlock thinking) {
            json.put("type", "thinking");
            json.put("thinking", thinking.thinking());
            if (!thinking.signature().isBlank()) {
                json.put("signature", thinking.signature());
            }
            return json;
        }
        if (block instanceof RedactedThinkingBlock redactedThinking) {
            json.put("type", "redacted_thinking");
            json.put("data", redactedThinking.data());
            return json;
        }
        if (block instanceof ToolCallBlock toolCall) {
            json.put("type", "tool_use");
            json.put("id", toolCall.id());
            json.put("name", toolCall.name());
            json.set("input", toolCall.input());
            return json;
        }
        if (block instanceof ToolResultBlock toolResult) {
            json.put("type", "tool_result");
            json.put("tool_use_id", toolResult.toolUseId());
            json.put("content", toolResult.content());
            if (toolResult.error()) {
                json.put("is_error", true);
            }
            return json;
        }
        throw new IllegalArgumentException("Unsupported content block: " + block.getClass().getName());
    }

    ModelResponse parseResponse(String responseBody) {
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            List<ContentBlock> blocks = new ArrayList<>();
            JsonNode content = root.path("content");
            if (!content.isArray()) {
                throw new ModelException("Anthropic response does not contain a content array");
            }
            for (JsonNode block : content) {
                String type = block.path("type").asText();
                switch (type) {
                    case "text" -> blocks.add(new TextBlock(block.path("text").asText()));
                    case "thinking" -> blocks.add(new ThinkingBlock(
                            block.path("thinking").asText(),
                            block.path("signature").asText("")
                    ));
                    case "redacted_thinking" -> blocks.add(new RedactedThinkingBlock(
                            requiredText(block, "data")
                    ));
                    case "tool_use" -> blocks.add(new ToolCallBlock(
                            requiredText(block, "id"),
                            requiredText(block, "name"),
                            block.path("input").deepCopy()
                    ));
                    default -> throw new ModelException("Unsupported Anthropic content block: " + type);
                }
            }

            JsonNode usage = root.path("usage");
            TokenUsage tokenUsage = new TokenUsage(
                    usage.path("input_tokens").asLong(0),
                    usage.path("output_tokens").asLong(0)
            );
            return new ModelResponse(
                    blocks,
                    StopReason.fromApiValue(root.path("stop_reason").asText(null)),
                    tokenUsage
            );
        } catch (JsonProcessingException e) {
            throw new ModelException("Failed to parse Anthropic response", e);
        }
    }

    List<ModelDescriptor> parseModelCatalog(String responseBody) {
        try {
            return ModelCatalogParser.parse(
                    objectMapper.readTree(responseBody),
                    config.arkCodingGateway()
            );
        } catch (JsonProcessingException e) {
            throw new ModelException("Failed to parse Anthropic model catalog", e);
        }
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new ModelException("Anthropic response is missing required field: " + field);
        }
        return value.asText();
    }

    private static final class AnthropicStreamAccumulator {
        private final ObjectMapper objectMapper;
        private final ModelStreamListener listener;
        private final String credential;
        private final Map<Integer, StreamBlock> blocks = new TreeMap<>();
        private long inputTokens;
        private long outputTokens;
        private StopReason stopReason = StopReason.UNKNOWN;
        private boolean messageStopped;

        private AnthropicStreamAccumulator(
                ObjectMapper objectMapper,
                ModelStreamListener listener,
                String credential
        ) {
            this.objectMapper = objectMapper;
            this.listener = listener;
            this.credential = credential;
        }

        private boolean accept(SseEventReader.Event event) {
            if (event.data().equals("[DONE]")) {
                messageStopped = true;
                return false;
            }

            JsonNode root;
            try {
                root = objectMapper.readTree(event.data());
            } catch (JsonProcessingException e) {
                throw new ModelException("Failed to parse Anthropic stream event", e);
            }
            String type = root.path("type").asText(event.name());
            switch (type) {
                case "message_start" -> updateUsage(root.path("message").path("usage"));
                case "content_block_start" -> startBlock(root);
                case "content_block_delta" -> updateBlock(root);
                case "content_block_stop", "ping" -> {
                    // No state change is required.
                }
                case "message_delta" -> {
                    stopReason = StopReason.fromApiValue(
                            root.path("delta").path("stop_reason").asText(null)
                    );
                    updateUsage(root.path("usage"));
                }
                case "message_stop" -> messageStopped = true;
                case "error" -> throw streamError(root, credential);
                default -> {
                    // Anthropic may add event types over time. Unknown events are ignored.
                }
            }
            return !messageStopped;
        }

        private void startBlock(JsonNode event) {
            int index = requiredIndex(event);
            JsonNode block = event.path("content_block");
            StreamBlock builder = StreamBlock.start(block, listener);
            if (blocks.putIfAbsent(index, builder) != null) {
                throw new ModelException(
                        "Anthropic stream started content block " + index + " more than once"
                );
            }
        }

        private void updateBlock(JsonNode event) {
            int index = requiredIndex(event);
            StreamBlock block = blocks.get(index);
            if (block == null) {
                throw new ModelException(
                        "Anthropic stream updated unknown content block " + index
                );
            }
            block.apply(event.path("delta"), listener);
        }

        private void updateUsage(JsonNode usage) {
            if (usage.has("input_tokens")) {
                inputTokens = usage.path("input_tokens").asLong(inputTokens);
            }
            if (usage.has("output_tokens")) {
                outputTokens = usage.path("output_tokens").asLong(outputTokens);
            }
        }

        private ModelResponse finish() {
            if (!messageStopped) {
                throw new ModelTransportException(
                        "Anthropic API stream ended before message_stop",
                        true,
                        Duration.ZERO
                );
            }
            List<ContentBlock> content = blocks.values().stream()
                    .map(block -> block.build(objectMapper))
                    .filter(Objects::nonNull)
                    .toList();
            if (content.isEmpty()) {
                content = List.of(new TextBlock(""));
            }
            return new ModelResponse(
                    content,
                    stopReason,
                    new TokenUsage(inputTokens, outputTokens)
            );
        }

        private static ModelTransportException streamError(
                JsonNode root,
                String credential
        ) {
            JsonNode error = root.path("error");
            String errorType = error.path("type").asText("stream_error");
            String message = error.path("message").asText("Unknown stream error");
            boolean retryable = errorType.equals("overloaded_error")
                    || errorType.equals("rate_limit_error")
                    || errorType.equals("api_error");
            return new ModelTransportException(
                    "Anthropic API stream error (" + errorType + "): "
                            + HttpModelSupport.redactCredential(message, credential),
                    retryable,
                    Duration.ZERO
            );
        }

        private static int requiredIndex(JsonNode event) {
            JsonNode index = event.get("index");
            if (index == null || !index.canConvertToInt() || index.asInt() < 0) {
                throw new ModelException("Anthropic stream event has an invalid block index");
            }
            return index.asInt();
        }
    }

    private static final class StreamBlock {
        private final String type;
        private final String id;
        private final String name;
        private final JsonNode initialInput;
        private final String redactedData;
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder thinking = new StringBuilder();
        private final StringBuilder signature = new StringBuilder();
        private final StringBuilder partialJson = new StringBuilder();

        private StreamBlock(
                String type,
                String id,
                String name,
                JsonNode initialInput,
                String redactedData
        ) {
            this.type = type;
            this.id = id;
            this.name = name;
            this.initialInput = initialInput;
            this.redactedData = redactedData;
        }

        private static StreamBlock start(
                JsonNode block,
                ModelStreamListener listener
        ) {
            String type = block.path("type").asText("");
            StreamBlock result = new StreamBlock(
                    type,
                    block.path("id").asText(""),
                    block.path("name").asText(""),
                    block.path("input").deepCopy(),
                    block.path("data").asText("")
            );
            switch (type) {
                case "text" -> {
                    String initialText = block.path("text").asText("");
                    result.text.append(initialText);
                    if (!initialText.isEmpty()) {
                        listener.onTextDelta(initialText);
                    }
                }
                case "thinking" -> {
                    String initialThinking = block.path("thinking").asText("");
                    result.thinking.append(initialThinking);
                    result.signature.append(block.path("signature").asText(""));
                    if (!initialThinking.isEmpty()) {
                        listener.onThinkingDelta(initialThinking);
                    }
                }
                default -> {
                    // Remaining known types carry all state in their start event or deltas.
                }
            }
            return result;
        }

        private void apply(JsonNode delta, ModelStreamListener listener) {
            switch (delta.path("type").asText("")) {
                case "text_delta" -> {
                    String value = delta.path("text").asText("");
                    text.append(value);
                    if (!value.isEmpty()) {
                        listener.onTextDelta(value);
                    }
                }
                case "thinking_delta" -> {
                    String value = delta.path("thinking").asText("");
                    thinking.append(value);
                    if (!value.isEmpty()) {
                        listener.onThinkingDelta(value);
                    }
                }
                case "signature_delta" ->
                        signature.append(delta.path("signature").asText(""));
                case "input_json_delta" ->
                        partialJson.append(delta.path("partial_json").asText(""));
                default -> {
                    // Unknown delta types are forward-compatible no-ops.
                }
            }
        }

        private ContentBlock build(ObjectMapper objectMapper) {
            return switch (type) {
                case "text" -> new TextBlock(text.toString());
                case "thinking" -> new ThinkingBlock(
                        thinking.toString(),
                        signature.toString()
                );
                case "redacted_thinking" -> new RedactedThinkingBlock(redactedData);
                case "tool_use" -> new ToolCallBlock(
                        requireValue(id, "tool id"),
                        requireValue(name, "tool name"),
                        toolInput(objectMapper)
                );
                default -> null;
            };
        }

        private JsonNode toolInput(ObjectMapper objectMapper) {
            if (partialJson.isEmpty()) {
                return initialInput != null && initialInput.isObject()
                        ? initialInput
                        : objectMapper.createObjectNode();
            }
            try {
                JsonNode parsed = objectMapper.readTree(partialJson.toString());
                if (!parsed.isObject()) {
                    throw new ModelException(
                            "Anthropic streamed tool input must decode to a JSON object"
                    );
                }
                return parsed;
            } catch (JsonProcessingException e) {
                throw new ModelException("Failed to parse streamed Anthropic tool input", e);
            }
        }

        private static String requireValue(String value, String field) {
            if (value == null || value.isBlank()) {
                throw new ModelException("Anthropic stream is missing " + field);
            }
            return value;
        }
    }

}
