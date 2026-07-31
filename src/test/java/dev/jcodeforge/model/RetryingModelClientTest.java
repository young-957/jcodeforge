package dev.jcodeforge.model;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RetryingModelClientTest {
    @Test
    void retriesTransientFailuresAndReportsTheBackoff() {
        AtomicInteger attempts = new AtomicInteger();
        ModelClient delegate = request -> {
            if (attempts.getAndIncrement() == 0) {
                throw new ModelTransportException(
                        "temporary EOF",
                        true,
                        Duration.ofSeconds(2)
                );
            }
            return response("recovered");
        };
        List<Duration> sleeps = new ArrayList<>();
        RetryingModelClient client = new RetryingModelClient(
                delegate,
                new ModelRetryPolicy(2, Duration.ofMillis(100), Duration.ofSeconds(5)),
                sleeps::add,
                () -> 0.5
        );
        List<ModelRetry> retries = new ArrayList<>();
        StringBuilder text = new StringBuilder();

        ModelResponse result = client.stream(simpleRequest(), new ModelStreamListener() {
            @Override
            public void onTextDelta(String delta) {
                text.append(delta);
            }

            @Override
            public void onRetry(ModelRetry retry) {
                retries.add(retry);
            }
        });

        assertEquals("recovered", result.text());
        assertEquals("recovered", text.toString());
        assertEquals(2, attempts.get());
        assertEquals(List.of(Duration.ofSeconds(2)), sleeps);
        assertEquals(1, retries.size());
        assertEquals(1, retries.get(0).retryNumber());
    }

    @Test
    void doesNotRetryPermanentFailures() {
        AtomicInteger attempts = new AtomicInteger();
        ModelClient delegate = request -> {
            attempts.incrementAndGet();
            throw new ModelTransportException(
                    "HTTP 401",
                    false,
                    Duration.ZERO
            );
        };
        RetryingModelClient client = clientWithoutWaiting(delegate);

        assertThrows(
                ModelTransportException.class,
                () -> client.stream(simpleRequest(), ModelStreamListener.noop())
        );
        assertEquals(1, attempts.get());
    }

    @Test
    void doesNotAutomaticallyRetryAfterTextWasAlreadyShown() {
        AtomicInteger attempts = new AtomicInteger();
        ModelClient delegate = new ModelClient() {
            @Override
            public ModelResponse complete(ModelRequest request) {
                throw new AssertionError("unexpected non-streaming call");
            }

            @Override
            public ModelResponse stream(
                    ModelRequest request,
                    ModelStreamListener listener
            ) {
                attempts.incrementAndGet();
                listener.onTextDelta("partial");
                throw new ModelTransportException(
                        "stream EOF",
                        true,
                        Duration.ZERO
                );
            }
        };
        RetryingModelClient client = clientWithoutWaiting(delegate);
        StringBuilder visible = new StringBuilder();

        assertThrows(
                ModelTransportException.class,
                () -> client.stream(simpleRequest(), new ModelStreamListener() {
                    @Override
                    public void onTextDelta(String text) {
                        visible.append(text);
                    }
                })
        );

        assertEquals(1, attempts.get());
        assertEquals("partial", visible.toString());
    }

    @Test
    void doesNotAutomaticallyRetryAfterThinkingWasEmitted() {
        AtomicInteger attempts = new AtomicInteger();
        ModelClient delegate = new ModelClient() {
            @Override
            public ModelResponse complete(ModelRequest request) {
                throw new AssertionError("unexpected non-streaming call");
            }

            @Override
            public ModelResponse stream(ModelRequest request, ModelStreamListener listener) {
                attempts.incrementAndGet();
                listener.onThinkingDelta("partial thought");
                throw new ModelTransportException("stream EOF", true, Duration.ZERO);
            }
        };
        RetryingModelClient client = clientWithoutWaiting(delegate);
        StringBuilder visible = new StringBuilder();

        assertThrows(
                ModelTransportException.class,
                () -> client.stream(simpleRequest(), new ModelStreamListener() {
                    @Override
                    public void onThinkingDelta(String thinking) {
                        visible.append(thinking);
                    }
                })
        );

        assertEquals(1, attempts.get());
        assertEquals("partial thought", visible.toString());
    }

    @Test
    void stopsAfterTheConfiguredRetryLimit() {
        AtomicInteger attempts = new AtomicInteger();
        ModelClient delegate = request -> {
            attempts.incrementAndGet();
            throw new ModelTransportException("still down", true, Duration.ZERO);
        };
        List<Duration> sleeps = new ArrayList<>();
        RetryingModelClient client = new RetryingModelClient(
                delegate,
                new ModelRetryPolicy(2, Duration.ofMillis(10), Duration.ofSeconds(1)),
                sleeps::add,
                () -> 0.5
        );

        assertThrows(ModelTransportException.class, () -> client.complete(simpleRequest()));

        assertEquals(3, attempts.get());
        assertEquals(2, sleeps.size());
        assertTrue(sleeps.get(1).compareTo(sleeps.get(0)) > 0);
    }

    private static RetryingModelClient clientWithoutWaiting(ModelClient delegate) {
        return new RetryingModelClient(
                delegate,
                new ModelRetryPolicy(2, Duration.ofMillis(10), Duration.ofSeconds(1)),
                ignored -> {
                },
                () -> 0.5
        );
    }

    private static ModelRequest simpleRequest() {
        return new ModelRequest("model", 100, "system", List.of(), List.of());
    }

    private static ModelResponse response(String text) {
        return new ModelResponse(
                List.of(new TextBlock(text)),
                StopReason.END_TURN,
                TokenUsage.EMPTY
        );
    }
}
