package dev.jcodeforge.provider.anthropic;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.sun.net.httpserver.HttpServer;
import dev.jcodeforge.model.ChatMessage;
import dev.jcodeforge.model.ModelRequest;
import dev.jcodeforge.model.ModelStreamListener;
import dev.jcodeforge.model.ModelTransportException;
import dev.jcodeforge.model.RedactedThinkingBlock;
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
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnthropicHttpModelClientTest {
    private final AnthropicHttpModelClient client = new AnthropicHttpModelClient(new AnthropicConfig(
            "test-key",
            AnthropicAuthMode.X_API_KEY,
            URI.create("https://example.invalid"),
            "2023-06-01",
            Duration.ofSeconds(1)
    ));

    @Test
    void serializesAnthropicToolUseConversationShape() {
        var input = JsonNodeFactory.instance.objectNode().put("path", "README.md");
        ToolSpec tool = new ToolSpec("read_file", "Read a file.", ToolSchemas.objectSchema());
        ModelRequest request = new ModelRequest(
                "test-model",
                1_000,
                "system",
                List.of(
                        ChatMessage.userText("read it"),
                        ChatMessage.assistant(List.of(new ToolCallBlock("tool-1", "read_file", input))),
                        ChatMessage.toolResults(List.of(
                                new ToolResultBlock("tool-1", "file contents", false)
                        ))
                ),
                List.of(tool)
        );

        var json = client.toRequestJson(request);

        assertEquals("test-model", json.path("model").asText());
        assertEquals("tool_use", json.path("messages").get(1).path("content").get(0).path("type").asText());
        assertEquals(
                "tool_result",
                json.path("messages").get(2).path("content").get(0).path("type").asText()
        );
        assertFalse(json.path("messages").get(2).path("content").get(0).has("is_error"));
        assertEquals("read_file", json.path("tools").get(0).path("name").asText());
    }

    @Test
    void serializesReasoningEffortAsAnthropicOutputConfig() {
        ModelRequest request = new ModelRequest(
                "test-model",
                1_000,
                "system",
                List.of(ChatMessage.userText("think")),
                List.of(),
                ReasoningEffort.MEDIUM
        );

        var json = client.toRequestJson(request);

        assertEquals("medium", json.path("output_config").path("effort").asText());
        assertFalse(client.toRequestJson(simpleRequest()).has("output_config"));
    }

    @Test
    void parsesTextToolCallsStopReasonAndUsage() {
        String response = """
                {
                  "content": [
                    {
                      "type": "thinking",
                      "thinking": "I should inspect the file.",
                      "signature": "opaque-signature"
                    },
                    {"type": "text", "text": "Checking."},
                    {
                      "type": "tool_use",
                      "id": "tool-1",
                      "name": "read_file",
                      "input": {"path": "README.md"}
                    }
                  ],
                  "stop_reason": "tool_use",
                  "usage": {"input_tokens": 12, "output_tokens": 7}
                }
                """;

        var parsed = client.parseResponse(response);

        assertEquals(StopReason.TOOL_USE, parsed.stopReason());
        assertEquals(12, parsed.usage().inputTokens());
        assertEquals(7, parsed.usage().outputTokens());
        ThinkingBlock thinking = assertInstanceOf(ThinkingBlock.class, parsed.content().get(0));
        assertEquals("opaque-signature", thinking.signature());
        ToolCallBlock call = assertInstanceOf(ToolCallBlock.class, parsed.content().get(2));
        assertEquals("read_file", call.name());
        assertEquals("README.md", call.input().path("path").asText());
    }

    @Test
    void roundTripsThinkingBlocksWithoutDisplayingThemAsText() {
        ModelRequest request = new ModelRequest(
                "test-model",
                100,
                "system",
                List.of(ChatMessage.assistant(List.of(
                        new ThinkingBlock("private reasoning", "signature"),
                        new RedactedThinkingBlock("opaque-data"),
                        new ToolCallBlock(
                                "tool-1",
                                "read_file",
                                JsonNodeFactory.instance.objectNode().put("path", "README.md")
                        )
                ))),
                List.of()
        );

        var content = client.toRequestJson(request).path("messages").get(0).path("content");

        assertEquals("thinking", content.get(0).path("type").asText());
        assertEquals("signature", content.get(0).path("signature").asText());
        assertEquals("redacted_thinking", content.get(1).path("type").asText());
        assertEquals("opaque-data", content.get(1).path("data").asText());
    }

    @Test
    void usesBearerAuthenticationForAuthTokens() {
        AnthropicHttpModelClient bearerClient = new AnthropicHttpModelClient(new AnthropicConfig(
                "test-token",
                AnthropicAuthMode.BEARER,
                URI.create("https://ark.cn-beijing.volces.com/api/coding"),
                "2023-06-01",
                Duration.ofSeconds(1)
        ));

        HttpRequest request = bearerClient.buildHttpRequest(simpleRequest());

        assertEquals(
                "https://ark.cn-beijing.volces.com/api/coding/v1/messages",
                request.uri().toString()
        );
        assertEquals("Bearer test-token", request.headers().firstValue("authorization").orElseThrow());
        assertTrue(request.headers().firstValue("x-api-key").isEmpty());
    }

    @Test
    void usesBearerAuthenticationForArkModelCatalog() {
        AnthropicHttpModelClient bearerClient = new AnthropicHttpModelClient(new AnthropicConfig(
                "test-token",
                AnthropicAuthMode.BEARER,
                URI.create("https://ark.cn-beijing.volces.com/api/coding"),
                "2023-06-01",
                Duration.ofSeconds(1)
        ));

        HttpRequest request = bearerClient.buildModelsRequest();

        assertEquals(
                "https://ark.cn-beijing.volces.com/api/coding/v1/models",
                request.uri().toString()
        );
        assertEquals("GET", request.method());
        assertEquals("Bearer test-token", request.headers().firstValue("authorization").orElseThrow());
    }

    @Test
    void usesApiKeyHeaderForAnthropicApiKeys() {
        HttpRequest request = client.buildHttpRequest(simpleRequest());

        assertEquals("test-key", request.headers().firstValue("x-api-key").orElseThrow());
        assertTrue(request.headers().firstValue("authorization").isEmpty());
    }

    @Test
    void infersArkBearerModeForGenericCredential() {
        AnthropicConfig config = AnthropicConfig.fromEnvironment(Map.of(
                "JFORGE_API_KEY", "generic-token",
                "JFORGE_BASE_URL", "https://ark.cn-beijing.volces.com/api/coding/"
        ));

        assertEquals(AnthropicAuthMode.BEARER, config.authMode());
        assertEquals(
                "https://ark.cn-beijing.volces.com/api/coding/v1/messages",
                config.messagesUri().toString()
        );
    }

    @Test
    void acceptsLegacyJCodeEnvironmentVariables() {
        AnthropicConfig config = AnthropicConfig.fromEnvironment(Map.of(
                "JCODE_API_KEY", "legacy-token",
                "JCODE_BASE_URL", "https://ark.cn-beijing.volces.com/api/coding/"
        ));

        assertEquals("legacy-token", config.credential());
        assertEquals(AnthropicAuthMode.BEARER, config.authMode());
    }

    @Test
    void authTokenTakesBearerMode() {
        AnthropicConfig config = AnthropicConfig.fromEnvironment(Map.of(
                "ANTHROPIC_AUTH_TOKEN", "auth-token",
                "ANTHROPIC_BASE_URL", "https://gateway.example"
        ));

        assertEquals(AnthropicAuthMode.BEARER, config.authMode());
    }

    @Test
    void completesAnAnthropicRequestAgainstLocalGateway() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestPath = new AtomicReference<>();
        AtomicReference<String> authorization = new AtomicReference<>();
        AtomicReference<String> requestBody = new AtomicReference<>();
        server.createContext("/api/coding/v1/messages", exchange -> {
            requestPath.set(exchange.getRequestURI().getPath());
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] response = """
                    {
                      "content": [{"type": "text", "text": "local-ok"}],
                      "stop_reason": "end_turn",
                      "usage": {"input_tokens": 3, "output_tokens": 1}
                    }
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("content-type", "application/json");
            exchange.sendResponseHeaders(200, response.length);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            AnthropicHttpModelClient localClient = new AnthropicHttpModelClient(new AnthropicConfig(
                    "local-token",
                    AnthropicAuthMode.BEARER,
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/api/coding"),
                    "2023-06-01",
                    Duration.ofSeconds(2)
            ));

            var response = localClient.complete(simpleRequest());

            assertEquals(StopReason.END_TURN, response.stopReason());
            assertEquals("local-ok", response.text());
            assertEquals("/api/coding/v1/messages", requestPath.get());
            assertEquals("Bearer local-token", authorization.get());
            assertEquals(
                    "test-model",
                    new com.fasterxml.jackson.databind.ObjectMapper()
                            .readTree(requestBody.get()).path("model").asText()
            );
        } finally {
            server.stop(0);
        }
    }

    @Test
    void streamsTextThinkingToolInputAndUsageAgainstLocalGateway() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        AtomicReference<String> requestBody = new AtomicReference<>();
        AtomicReference<String> accept = new AtomicReference<>();
        server.createContext("/v1/messages", exchange -> {
            requestBody.set(new String(
                    exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8
            ));
            accept.set(exchange.getRequestHeaders().getFirst("Accept"));
            byte[] response = """
                    event: message_start
                    data: {"type":"message_start","message":{"usage":{"input_tokens":5,"output_tokens":1}}}

                    event: content_block_start
                    data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}

                    event: content_block_delta
                    data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"inspect"}}

                    event: content_block_delta
                    data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"opaque"}}

                    event: content_block_stop
                    data: {"type":"content_block_stop","index":0}

                    event: content_block_start
                    data: {"type":"content_block_start","index":1,"content_block":{"type":"text","text":""}}

                    event: content_block_delta
                    data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"正在"}}

                    event: content_block_delta
                    data: {"type":"content_block_delta","index":1,"delta":{"type":"text_delta","text":"检查"}}

                    event: content_block_stop
                    data: {"type":"content_block_stop","index":1}

                    event: content_block_start
                    data: {"type":"content_block_start","index":2,"content_block":{"type":"tool_use","id":"tool-1","name":"read_file","input":{}}}

                    event: content_block_delta
                    data: {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"{\\"path\\":"}}

                    event: content_block_delta
                    data: {"type":"content_block_delta","index":2,"delta":{"type":"input_json_delta","partial_json":"\\"README.md\\"}"}}

                    event: content_block_stop
                    data: {"type":"content_block_stop","index":2}

                    event: message_delta
                    data: {"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":11}}

                    event: message_stop
                    data: {"type":"message_stop"}

                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("content-type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            AnthropicHttpModelClient localClient = localClient(server);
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

            assertEquals(List.of("正在", "检查"), deltas);
            assertEquals(List.of("inspect"), thinkingDeltas);
            assertEquals("正在检查", response.text());
            assertEquals(StopReason.TOOL_USE, response.stopReason());
            assertEquals(5, response.usage().inputTokens());
            assertEquals(11, response.usage().outputTokens());
            ThinkingBlock thinking = assertInstanceOf(
                    ThinkingBlock.class,
                    response.content().get(0)
            );
            assertEquals("inspect", thinking.thinking());
            assertEquals("opaque", thinking.signature());
            assertEquals(
                    "正在检查",
                    assertInstanceOf(TextBlock.class, response.content().get(1)).text()
            );
            ToolCallBlock call = assertInstanceOf(
                    ToolCallBlock.class,
                    response.content().get(2)
            );
            assertEquals("read_file", call.name());
            assertEquals("README.md", call.input().path("path").asText());
            assertTrue(
                    new com.fasterxml.jackson.databind.ObjectMapper()
                            .readTree(requestBody.get()).path("stream").asBoolean()
            );
            assertEquals("text/event-stream", accept.get());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void classifiesAStreamWithoutMessageStopAsRetryable() throws IOException {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/messages", exchange -> {
            byte[] response = """
                    event: message_start
                    data: {"type":"message_start","message":{"usage":{"input_tokens":1}}}

                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("content-type", "text/event-stream");
            exchange.sendResponseHeaders(200, 0);
            exchange.getResponseBody().write(response);
            exchange.close();
        });
        server.start();

        try {
            ModelTransportException failure = assertThrows(
                    ModelTransportException.class,
                    () -> localClient(server).stream(
                            simpleRequest(),
                            ModelStreamListener.noop()
                    )
            );

            assertTrue(failure.retryable());
            assertTrue(failure.getMessage().contains("message_stop"));
        } finally {
            server.stop(0);
        }
    }

    private static AnthropicHttpModelClient localClient(HttpServer server) {
        return new AnthropicHttpModelClient(new AnthropicConfig(
                "local-token",
                AnthropicAuthMode.BEARER,
                URI.create("http://127.0.0.1:" + server.getAddress().getPort()),
                "2023-06-01",
                Duration.ofSeconds(2)
        ));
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
