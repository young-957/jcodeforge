package dev.jcodeforge.provider.openai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpServer;
import dev.jcodeforge.model.ChatMessage;
import dev.jcodeforge.model.ModelRequest;
import dev.jcodeforge.model.ModelStreamListener;
import dev.jcodeforge.model.ModelTransportException;
import dev.jcodeforge.model.ReasoningEffort;
import dev.jcodeforge.model.StopReason;
import dev.jcodeforge.model.TextBlock;
import dev.jcodeforge.model.ThinkingBlock;
import dev.jcodeforge.model.ToolCallBlock;
import dev.jcodeforge.model.ToolResultBlock;
import dev.jcodeforge.model.ToolSpec;
import dev.jcodeforge.tools.ToolSchemas;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiCompatibleModelClientTest {
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final OpenAiCompatibleModelClient client = new OpenAiCompatibleModelClient(
            new OpenAiCompatibleConfig(
                    "test-key",
                    URI.create("https://example.invalid/v1"),
                    Duration.ofSeconds(1)
            )
    );

    @Test
    void serializesToolConversationToChatCompletionsShape() throws Exception {
        var input = JsonNodeFactory.instance.objectNode().put("path", "README.md");
        ModelRequest request = new ModelRequest(
                "test-model",
                1_000,
                "system",
                List.of(
                        ChatMessage.userText("read it"),
                        ChatMessage.assistant(List.of(
                                new TextBlock("Checking."),
                                new ToolCallBlock("call-1", "read_file", input)
                        )),
                        ChatMessage.toolResults(List.of(
                                new ToolResultBlock("call-1", "file contents", false)
                        ))
                ),
                List.of(new ToolSpec("read_file", "Read a file.", ToolSchemas.objectSchema()))
        );

        var json = client.toRequestJson(request);

        assertEquals("system", json.path("messages").get(0).path("role").asText());
        assertEquals("read it", json.path("messages").get(1).path("content").asText());
        assertEquals(
                "read_file",
                json.path("messages").get(2)
                        .path("tool_calls").get(0)
                        .path("function").path("name").asText()
        );
        String arguments = json.path("messages").get(2)
                .path("tool_calls").get(0)
                .path("function").path("arguments").asText();
        assertEquals("README.md", objectMapper.readTree(arguments).path("path").asText());
        assertEquals("tool", json.path("messages").get(3).path("role").asText());
        assertEquals("call-1", json.path("messages").get(3).path("tool_call_id").asText());
        assertEquals(
                "read_file",
                json.path("tools").get(0).path("function").path("name").asText()
        );
    }

    @Test
    void serializesReasoningEffortAndThinkingHistory() {
        ModelRequest request = new ModelRequest(
                "test-model",
                1_000,
                "system",
                List.of(ChatMessage.assistant(List.of(
                        new ThinkingBlock("inspect carefully", ""),
                        new TextBlock("done")
                ))),
                List.of(),
                ReasoningEffort.HIGH
        );

        var json = client.toRequestJson(request);

        assertEquals("high", json.path("reasoning_effort").asText());
        assertEquals(
                "inspect carefully",
                json.path("messages").get(1).path("reasoning_content").asText()
        );
        assertEquals("done", json.path("messages").get(1).path("content").asText());
        assertEquals(false, client.toRequestJson(simpleRequest()).has("reasoning_effort"));
    }

    @Test
    void serializesDeepSeekThinkingControlsForExplicitReasoningEffort() {
        OpenAiCompatibleModelClient deepSeekClient = new OpenAiCompatibleModelClient(
                new OpenAiCompatibleConfig(
                        "deepseek-key",
                        URI.create("https://api.deepseek.com"),
                        Duration.ofSeconds(1),
                        OpenAiCompatibleDialect.DEEPSEEK
                )
        );
        ModelRequest request = new ModelRequest(
                "deepseek-v4-flash",
                1_000,
                "system",
                List.of(ChatMessage.userText("hello")),
                List.of(),
                ReasoningEffort.HIGH
        );

        var json = deepSeekClient.toRequestJson(request);

        assertEquals("enabled", json.path("thinking").path("type").asText());
        assertEquals("high", json.path("reasoning_effort").asText());
        assertEquals(false, deepSeekClient.toRequestJson(simpleRequest()).has("thinking"));
    }

    @Test
    void readsDeepSeekCredentialAndUsesOfficialBaseUrlByDefault() {
        OpenAiCompatibleConfig config = OpenAiCompatibleConfig.deepSeekFromEnvironment(
                Map.of("DEEPSEEK_API_KEY", "deepseek-key")
        );

        assertEquals("deepseek-key", config.apiKey());
        assertEquals("https://api.deepseek.com", config.baseUri().toString());
        assertEquals(OpenAiCompatibleDialect.DEEPSEEK, config.dialect());
        assertEquals(
                "https://api.deepseek.com/chat/completions",
                config.chatCompletionsUri().toString()
        );
        assertEquals("https://api.deepseek.com/models", config.modelsUri().toString());
    }

    @Test
    void parsesOpenAiCompatibleReasoningContent() {
        String response = """
                {
                  "choices": [{
                    "message": {
                      "role": "assistant",
                      "reasoning_content": "inspect first",
                      "content": "finished"
                    },
                    "finish_reason": "stop"
                  }],
                  "usage": {}
                }
                """;

        var parsed = client.parseResponse(response);

        assertEquals(
                "inspect first",
                assertInstanceOf(ThinkingBlock.class, parsed.content().get(0)).thinking()
        );
        assertEquals(
                "finished",
                assertInstanceOf(TextBlock.class, parsed.content().get(1)).text()
        );
    }

    @Test
    void parsesTextToolCallsAndUsage() {
        String response = """
                {
                  "choices": [{
                    "message": {
                      "role": "assistant",
                      "content": "Checking.",
                      "tool_calls": [{
                        "id": "call-1",
                        "type": "function",
                        "function": {
                          "name": "read_file",
                          "arguments": "{\\"path\\":\\"README.md\\"}"
                        }
                      }]
                    },
                    "finish_reason": "tool_calls"
                  }],
                  "usage": {
                    "prompt_tokens": 20,
                    "completion_tokens": 8
                  }
                }
                """;

        var parsed = client.parseResponse(response);

        assertEquals(StopReason.TOOL_USE, parsed.stopReason());
        assertEquals(20, parsed.usage().inputTokens());
        assertEquals(8, parsed.usage().outputTokens());
        assertEquals("Checking.", assertInstanceOf(TextBlock.class, parsed.content().get(0)).text());
        ToolCallBlock call = assertInstanceOf(ToolCallBlock.class, parsed.content().get(1));
        assertEquals("read_file", call.name());
        assertEquals("README.md", call.input().path("path").asText());
    }

    @Test
    void classifiesDeepSeekResourceExhaustionAsRetryable() {
        String response = """
                {
                  "choices": [{
                    "message": {"role": "assistant", "content": ""},
                    "finish_reason": "insufficient_system_resource"
                  }],
                  "usage": {}
                }
                """;

        ModelTransportException failure = assertThrows(
                ModelTransportException.class,
                () -> client.parseResponse(response)
        );

        assertTrue(failure.retryable());
    }

    @Test
    void appendsChatCompletionsToArkCodingV3BaseUrl() {
        OpenAiCompatibleConfig config = OpenAiCompatibleConfig.fromEnvironment(Map.of(
                "JFORGE_API_KEY", "test-key",
                "JFORGE_BASE_URL", "https://ark.cn-beijing.volces.com/api/coding/v3/"
        ));

        assertEquals(
                "https://ark.cn-beijing.volces.com/api/coding/v3/chat/completions",
                config.chatCompletionsUri().toString()
        );
        assertEquals(
                "https://ark.cn-beijing.volces.com/api/coding/v3/models",
                config.modelsUri().toString()
        );
    }

    @Test
    void acceptsLegacyJCodeEnvironmentVariables() {
        OpenAiCompatibleConfig config = OpenAiCompatibleConfig.fromEnvironment(Map.of(
                "JCODE_API_KEY", "legacy-key",
                "JCODE_BASE_URL", "https://example.com/v1"
        ));

        assertEquals("legacy-key", config.apiKey());
        assertEquals("https://example.com/v1", config.baseUri().toString());
    }

    @Test
    void streamsTextToolCallsAndUsageAgainstLocalGateway() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> accept = new AtomicReference<>();
        server.createContext("/v1/chat/completions", exchange -> {
            requestBody.set(new String(
                    exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8
            ));
            accept.set(exchange.getRequestHeaders().getFirst("Accept"));
            byte[] response = """
                    data: {"choices":[{"delta":{"reasoning_content":"Inspect "},"finish_reason":null}]}

                    data: {"choices":[{"delta":{"reasoning_content":"first. "},"finish_reason":null}]}

                    data: {"choices":[{"delta":{"content":"Checking "},"finish_reason":null}]}

                    data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call-1","type":"function","function":{"name":"read_","arguments":"{\\"path\\":"}}]},"finish_reason":null}]}

                    data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"file","arguments":"\\"README.md\\"}"}}]},"finish_reason":null}]}

                    data: {"choices":[{"delta":{},"finish_reason":"tool_calls"}]}

                    data: {"choices":[],"usage":{"prompt_tokens":20,"completion_tokens":8}}

                    data: [DONE]

                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("content-type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            OpenAiCompatibleModelClient localClient = new OpenAiCompatibleModelClient(
                    new OpenAiCompatibleConfig(
                            "local-key",
                            URI.create(
                                    "http://127.0.0.1:"
                                            + server.getAddress().getPort()
                                            + "/v1"
                            ),
                            Duration.ofSeconds(2)
                    )
            );
            List<String> deltas = new ArrayList<>();
            List<String> thinkingDeltas = new ArrayList<>();

            var response = localClient.stream(simpleRequest(), new ModelStreamListener() {
                @Override
                public void onThinkingDelta(String thinking) {
                    thinkingDeltas.add(thinking);
                }

                @Override
                public void onTextDelta(String text) {
                    deltas.add(text);
                }
            });

            assertEquals(List.of("Checking "), deltas);
            assertEquals(List.of("Inspect ", "first. "), thinkingDeltas);
            assertEquals("Checking ", response.text());
            assertEquals(StopReason.TOOL_USE, response.stopReason());
            assertEquals(20, response.usage().inputTokens());
            assertEquals(8, response.usage().outputTokens());
            ToolCallBlock call = assertInstanceOf(
                    ToolCallBlock.class,
                    response.content().get(2)
            );
            assertEquals("read_file", call.name());
            assertEquals("README.md", call.input().path("path").asText());
            var sent = objectMapper.readTree(requestBody.get());
            assertEquals(true, sent.path("stream").asBoolean());
            assertEquals(
                    true,
                    sent.path("stream_options").path("include_usage").asBoolean()
            );
            assertEquals("text/event-stream", accept.get());
        } finally {
            server.stop(0);
        }
    }

    private static ModelRequest simpleRequest() {
        return new ModelRequest(
                "test-model",
                100,
                "system",
                List.of(ChatMessage.userText("hello")),
                List.of()
        );
    }
}
