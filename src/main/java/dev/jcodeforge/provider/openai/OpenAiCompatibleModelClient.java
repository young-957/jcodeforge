package dev.jcodeforge.provider.openai;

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
import dev.jcodeforge.model.ReasoningEffort;
import dev.jcodeforge.model.Role;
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

import java.io.IOException;
import java.io.InputStream;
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
 * Adapter for OpenAI-compatible Chat Completions endpoints, including the
 * Volcengine Ark Coding Plan /api/coding/v3 gateway and DeepSeek API.
 */
public final class OpenAiCompatibleModelClient implements ModelClient, ModelCatalog {
    private final OpenAiCompatibleConfig config;
    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;

    public OpenAiCompatibleModelClient(OpenAiCompatibleConfig config) {
        this(
                config,
                HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(30))
                        .followRedirects(HttpClient.Redirect.NORMAL)
                        .build(),
                new ObjectMapper()
        );
    }

    OpenAiCompatibleModelClient(
            OpenAiCompatibleConfig config,
            HttpClient httpClient,
            ObjectMapper objectMapper
    ) {
        this.config = Objects.requireNonNull(config, "config");
        this.httpClient = Objects.requireNonNull(httpClient, "httpClient");
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    @Override
    public ModelResponse complete(ModelRequest request) {
        return parseResponse(send(buildHttpRequest(request), "OpenAI-compatible API"));
    }

    @Override
    public ModelResponse stream(ModelRequest request, ModelStreamListener listener) {
        Objects.requireNonNull(listener, "listener");
        HttpResponse<InputStream> response = sendStream(buildStreamingHttpRequest(request));
        try (InputStream body = response.body()) {
            OpenAiStreamAccumulator accumulator =
                    new OpenAiStreamAccumulator(
                            objectMapper,
                            listener,
                            config.apiKey()
                    );
            SseEventReader.read(body, accumulator::accept);
            return accumulator.finish();
        } catch (IOException e) {
            throw HttpModelSupport.ioFailure("OpenAI-compatible API stream", e);
        }
    }

    @Override
    public List<ModelDescriptor> listModels() {
        List<ModelDescriptor> models = new ArrayList<>(
                parseModelCatalog(send(buildModelsRequest(), "OpenAI-compatible models API"))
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
                requestJson.putObject("stream_options").put("include_usage", true);
            }
            body = objectMapper.writeValueAsString(requestJson);
        } catch (JsonProcessingException e) {
            throw new ModelException("Failed to serialize the model request", e);
        }

        return HttpRequest.newBuilder(config.chatCompletionsUri())
                .timeout(config.timeout())
                .header("content-type", "application/json")
                .header("accept", streaming ? "text/event-stream" : "application/json")
                .header("authorization", "Bearer " + config.apiKey())
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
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
                            "OpenAI-compatible API",
                            response.statusCode(),
                            response.headers(),
                            HttpModelSupport.readErrorBody(body),
                            config.apiKey()
                    );
                }
            }
            return response;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException("OpenAI-compatible API request interrupted", e);
        } catch (IOException e) {
            throw HttpModelSupport.ioFailure("OpenAI-compatible API", e);
        }
    }

    HttpRequest buildModelsRequest() {
        return HttpRequest.newBuilder(config.modelsUri())
                .timeout(config.timeout())
                .header("accept", "application/json")
                .header("authorization", "Bearer " + config.apiKey())
                .GET()
                .build();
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
                        config.apiKey()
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

    ObjectNode toRequestJson(ModelRequest request) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("model", request.model());
        root.put("max_tokens", request.maxTokens());
        if (request.reasoningEffort() != ReasoningEffort.AUTO) {
            root.put("reasoning_effort", request.reasoningEffort().apiValue());
            if (config.dialect() == OpenAiCompatibleDialect.DEEPSEEK) {
                root.putObject("thinking").put("type", "enabled");
            }
        }
        ArrayNode messages = root.putArray("messages");
        messages.addObject()
                .put("role", "system")
                .put("content", request.systemPrompt());
        for (ChatMessage message : request.messages()) {
            appendMessage(messages, message);
        }

        ArrayNode tools = root.putArray("tools");
        for (ToolSpec tool : request.tools()) {
            ObjectNode function = tools.addObject()
                    .put("type", "function")
                    .putObject("function");
            function.put("name", tool.name());
            function.put("description", tool.description());
            function.set("parameters", tool.inputSchema());
        }
        root.put("tool_choice", "auto");
        return root;
    }

    private void appendMessage(ArrayNode messages, ChatMessage message) {
        if (message.role() == Role.USER && containsToolResults(message)) {
            for (ContentBlock block : message.content()) {
                if (!(block instanceof ToolResultBlock result)) {
                    throw new IllegalArgumentException(
                            "OpenAI-compatible user messages cannot mix text and tool results"
                    );
                }
                ObjectNode toolMessage = messages.addObject();
                toolMessage.put("role", "tool");
                toolMessage.put("tool_call_id", result.toolUseId());
                toolMessage.put(
                        "content",
                        result.error() ? "ERROR:\n" + result.content() : result.content()
                );
            }
            return;
        }

        if (message.role() == Role.USER) {
            ObjectNode user = messages.addObject();
            user.put("role", "user");
            user.put("content", joinedText(message));
            return;
        }

        ObjectNode assistant = messages.addObject();
        assistant.put("role", "assistant");
        String thinking = joinedThinking(message);
        if (!thinking.isEmpty()) {
            assistant.put("reasoning_content", thinking);
        }
        String text = joinedText(message);
        if (text.isEmpty()) {
            assistant.putNull("content");
        } else {
            assistant.put("content", text);
        }
        ArrayNode calls = null;
        for (ContentBlock block : message.content()) {
            if (block instanceof ToolCallBlock call) {
                if (calls == null) {
                    calls = assistant.putArray("tool_calls");
                }
                ObjectNode functionCall = calls.addObject();
                functionCall.put("id", call.id());
                functionCall.put("type", "function");
                ObjectNode function = functionCall.putObject("function");
                function.put("name", call.name());
                try {
                    function.put("arguments", objectMapper.writeValueAsString(call.input()));
                } catch (JsonProcessingException e) {
                    throw new ModelException("Failed to serialize tool arguments", e);
                }
            } else if (!(block instanceof TextBlock) && !(block instanceof ThinkingBlock)) {
                throw new IllegalArgumentException(
                        "Unsupported assistant content block: " + block.getClass().getSimpleName()
                );
            }
        }
    }

    ModelResponse parseResponse(String responseBody) {
        try {
            JsonNode root = objectMapper.readTree(responseBody);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                throw new ModelException("OpenAI-compatible response does not contain choices");
            }
            JsonNode choice = choices.get(0);
            throwIfInsufficientResources(choice.path("finish_reason").asText(null));
            JsonNode message = choice.path("message");
            List<ContentBlock> blocks = new ArrayList<>();
            String thinking = reasoningText(message);
            if (!thinking.isEmpty()) {
                blocks.add(new ThinkingBlock(thinking, ""));
            }
            JsonNode content = message.get("content");
            if (content != null && content.isTextual() && !content.asText().isEmpty()) {
                blocks.add(new TextBlock(content.asText()));
            }

            JsonNode toolCalls = message.path("tool_calls");
            if (toolCalls.isArray()) {
                for (JsonNode call : toolCalls) {
                    JsonNode function = call.path("function");
                    blocks.add(new ToolCallBlock(
                            requiredText(call, "id"),
                            requiredText(function, "name"),
                            parseArguments(function.get("arguments"))
                    ));
                }
            }
            if (blocks.isEmpty()) {
                blocks.add(new TextBlock(""));
            }

            JsonNode usage = root.path("usage");
            StopReason stopReason = mapFinishReason(choice.path("finish_reason").asText(null));
            if (!toolCalls.isEmpty()) {
                stopReason = StopReason.TOOL_USE;
            }
            return new ModelResponse(
                    blocks,
                    stopReason,
                    new TokenUsage(
                            usage.path("prompt_tokens").asLong(0),
                            usage.path("completion_tokens").asLong(0)
                    )
            );
        } catch (JsonProcessingException e) {
            throw new ModelException("Failed to parse OpenAI-compatible response", e);
        }
    }

    List<ModelDescriptor> parseModelCatalog(String responseBody) {
        try {
            return ModelCatalogParser.parse(
                    objectMapper.readTree(responseBody),
                    config.arkCodingGateway()
            );
        } catch (JsonProcessingException e) {
            throw new ModelException("Failed to parse OpenAI-compatible model catalog", e);
        }
    }

    private JsonNode parseArguments(JsonNode arguments) throws JsonProcessingException {
        if (arguments == null || arguments.isNull()) {
            return objectMapper.createObjectNode();
        }
        if (arguments.isObject()) {
            return arguments.deepCopy();
        }
        if (!arguments.isTextual()) {
            throw new ModelException("Tool arguments must be a JSON string or object");
        }
        String value = arguments.asText();
        if (value.isBlank()) {
            return objectMapper.createObjectNode();
        }
        JsonNode parsed = objectMapper.readTree(value);
        if (!parsed.isObject()) {
            throw new ModelException("Tool arguments must decode to a JSON object");
        }
        return parsed;
    }

    private static boolean containsToolResults(ChatMessage message) {
        return message.content().stream().anyMatch(ToolResultBlock.class::isInstance);
    }

    private static String joinedText(ChatMessage message) {
        return message.content().stream()
                .filter(TextBlock.class::isInstance)
                .map(TextBlock.class::cast)
                .map(TextBlock::text)
                .reduce("", (left, right) -> left + right);
    }

    private static String joinedThinking(ChatMessage message) {
        return message.content().stream()
                .filter(ThinkingBlock.class::isInstance)
                .map(ThinkingBlock.class::cast)
                .map(ThinkingBlock::thinking)
                .reduce("", (left, right) -> left + right);
    }

    private static String reasoningText(JsonNode messageOrDelta) {
        JsonNode reasoning = messageOrDelta.get("reasoning_content");
        if (reasoning == null || !reasoning.isTextual()) {
            reasoning = messageOrDelta.get("reasoning");
        }
        return reasoning != null && reasoning.isTextual() ? reasoning.asText() : "";
    }

    private static StopReason mapFinishReason(String finishReason) {
        if (finishReason == null) {
            return StopReason.UNKNOWN;
        }
        return switch (finishReason) {
            case "tool_calls", "function_call" -> StopReason.TOOL_USE;
            case "stop" -> StopReason.END_TURN;
            case "length" -> StopReason.MAX_TOKENS;
            case "content_filter" -> StopReason.REFUSAL;
            default -> StopReason.UNKNOWN;
        };
    }

    private static void throwIfInsufficientResources(String finishReason) {
        if ("insufficient_system_resource".equals(finishReason)) {
            throw new ModelTransportException(
                    "OpenAI-compatible API stopped because provider inference resources "
                            + "were temporarily unavailable",
                    true,
                    Duration.ZERO
            );
        }
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new ModelException("OpenAI-compatible response is missing required field: " + field);
        }
        return value.asText();
    }

    private static final class OpenAiStreamAccumulator {
        private final ObjectMapper objectMapper;
        private final ModelStreamListener listener;
        private final String credential;
        private final StringBuilder thinking = new StringBuilder();
        private final StringBuilder text = new StringBuilder();
        private final Map<Integer, StreamToolCall> toolCalls = new TreeMap<>();
        private StopReason stopReason = StopReason.UNKNOWN;
        private long inputTokens;
        private long outputTokens;
        private boolean done;
        private boolean finishReasonSeen;

        private OpenAiStreamAccumulator(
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
                done = true;
                return false;
            }

            JsonNode root;
            try {
                root = objectMapper.readTree(event.data());
            } catch (JsonProcessingException e) {
                throw new ModelException("Failed to parse OpenAI-compatible stream event", e);
            }
            if (root.has("error")) {
                throw streamError(root.path("error"), credential);
            }
            updateUsage(root.path("usage"));

            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                return true;
            }
            JsonNode choice = choices.get(0);
            JsonNode delta = choice.path("delta");
            String reasoning = reasoningText(delta);
            if (!reasoning.isEmpty()) {
                thinking.append(reasoning);
                listener.onThinkingDelta(reasoning);
            }
            JsonNode content = delta.get("content");
            if (content != null && content.isTextual() && !content.asText().isEmpty()) {
                text.append(content.asText());
                listener.onTextDelta(content.asText());
            }

            JsonNode streamedTools = delta.path("tool_calls");
            if (streamedTools.isArray()) {
                for (JsonNode streamedTool : streamedTools) {
                    int index = requiredIndex(streamedTool);
                    toolCalls.computeIfAbsent(index, ignored -> new StreamToolCall())
                            .apply(streamedTool);
                }
            }

            JsonNode finishReason = choice.get("finish_reason");
            if (finishReason != null && finishReason.isTextual()) {
                throwIfInsufficientResources(finishReason.asText());
                stopReason = mapFinishReason(finishReason.asText());
                finishReasonSeen = true;
            }
            return true;
        }

        private void updateUsage(JsonNode usage) {
            if (usage.has("prompt_tokens")) {
                inputTokens = usage.path("prompt_tokens").asLong(inputTokens);
            }
            if (usage.has("completion_tokens")) {
                outputTokens = usage.path("completion_tokens").asLong(outputTokens);
            }
        }

        private ModelResponse finish() {
            if (!done && !finishReasonSeen) {
                throw new ModelTransportException(
                        "OpenAI-compatible API stream ended before a finish marker",
                        true,
                        Duration.ZERO
                );
            }

            List<ContentBlock> blocks = new ArrayList<>();
            if (!thinking.isEmpty()) {
                blocks.add(new ThinkingBlock(thinking.toString(), ""));
            }
            if (!text.isEmpty()) {
                blocks.add(new TextBlock(text.toString()));
            }
            for (StreamToolCall toolCall : toolCalls.values()) {
                blocks.add(toolCall.build(objectMapper));
            }
            if (blocks.isEmpty()) {
                blocks.add(new TextBlock(""));
            }
            if (!toolCalls.isEmpty()) {
                stopReason = StopReason.TOOL_USE;
            }
            return new ModelResponse(
                    blocks,
                    stopReason,
                    new TokenUsage(inputTokens, outputTokens)
            );
        }

        private static int requiredIndex(JsonNode toolCall) {
            JsonNode index = toolCall.get("index");
            if (index == null || !index.canConvertToInt() || index.asInt() < 0) {
                throw new ModelException(
                        "OpenAI-compatible stream tool call has an invalid index"
                );
            }
            return index.asInt();
        }

        private static ModelTransportException streamError(
                JsonNode error,
                String credential
        ) {
            String type = error.path("type").asText(
                    error.path("code").asText("stream_error")
            );
            String message = error.path("message").asText("Unknown stream error");
            String normalized = type.toLowerCase(java.util.Locale.ROOT);
            boolean retryable = normalized.contains("rate_limit")
                    || normalized.contains("server")
                    || normalized.contains("overload")
                    || normalized.contains("timeout");
            return new ModelTransportException(
                    "OpenAI-compatible API stream error (" + type + "): "
                            + HttpModelSupport.redactCredential(message, credential),
                    retryable,
                    Duration.ZERO
            );
        }
    }

    private static final class StreamToolCall {
        private String id = "";
        private final StringBuilder name = new StringBuilder();
        private final StringBuilder arguments = new StringBuilder();

        private void apply(JsonNode delta) {
            String streamedId = delta.path("id").asText("");
            if (!streamedId.isEmpty()) {
                id = streamedId;
            }
            JsonNode function = delta.path("function");
            String nameDelta = function.path("name").asText("");
            if (!nameDelta.isEmpty()) {
                name.append(nameDelta);
            }
            String argumentsDelta = function.path("arguments").asText("");
            if (!argumentsDelta.isEmpty()) {
                arguments.append(argumentsDelta);
            }
        }

        private ToolCallBlock build(ObjectMapper objectMapper) {
            if (id.isBlank() || name.isEmpty()) {
                throw new ModelException(
                        "OpenAI-compatible stream returned an incomplete tool call"
                );
            }
            JsonNode input;
            if (arguments.isEmpty()) {
                input = objectMapper.createObjectNode();
            } else {
                try {
                    input = objectMapper.readTree(arguments.toString());
                } catch (JsonProcessingException e) {
                    throw new ModelException(
                            "Failed to parse streamed OpenAI-compatible tool arguments",
                            e
                    );
                }
                if (!input.isObject()) {
                    throw new ModelException(
                            "Streamed OpenAI-compatible tool arguments must be a JSON object"
                    );
                }
            }
            return new ToolCallBlock(id, name.toString(), input);
        }
    }

}
