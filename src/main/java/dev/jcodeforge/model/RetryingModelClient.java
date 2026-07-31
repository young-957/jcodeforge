package dev.jcodeforge.model;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Provider-neutral retry decorator. A streaming attempt is never retried after
 * streamed content has already been emitted, which prevents duplicated output.
 */
public final class RetryingModelClient implements ModelClient, ModelCatalog {
    private final ModelClient delegate;
    private final ModelRetryPolicy policy;
    private final Sleeper sleeper;
    private final DoubleSupplier random;

    public RetryingModelClient(ModelClient delegate) {
        this(
                delegate,
                ModelRetryPolicy.defaults(),
                duration -> Thread.sleep(duration.toMillis()),
                () -> ThreadLocalRandom.current().nextDouble()
        );
    }

    RetryingModelClient(
            ModelClient delegate,
            ModelRetryPolicy policy,
            Sleeper sleeper,
            DoubleSupplier random
    ) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.sleeper = Objects.requireNonNull(sleeper, "sleeper");
        this.random = Objects.requireNonNull(random, "random");
    }

    @Override
    public ModelResponse complete(ModelRequest request) {
        return executeWithRetries(
                () -> delegate.complete(request),
                ModelStreamListener.noop(),
                false
        );
    }

    @Override
    public ModelResponse stream(ModelRequest request, ModelStreamListener listener) {
        Objects.requireNonNull(listener, "listener");
        return executeWithRetries(
                new StreamingAttempt(delegate, request, listener),
                listener,
                true
        );
    }

    @Override
    public List<ModelDescriptor> listModels() {
        if (!(delegate instanceof ModelCatalog catalog)) {
            return List.of();
        }
        return executeWithRetries(
                catalog::listModels,
                ModelStreamListener.noop(),
                false
        );
    }

    @Override
    public void close() {
        delegate.close();
    }

    private <T> T executeWithRetries(
            Attempt<T> attempt,
            ModelStreamListener listener,
            boolean streaming
    ) {
        for (int retryNumber = 0; ; retryNumber++) {
            if (attempt instanceof StreamingAttempt streamingAttempt) {
                streamingAttempt.beginAttempt();
            }
            try {
                return attempt.execute();
            } catch (ModelTransportException failure) {
                boolean outputWasShown = streaming
                        && attempt instanceof StreamingAttempt streamingAttempt
                        && streamingAttempt.outputWasShown();
                if (!failure.retryable()
                        || outputWasShown
                        || retryNumber >= policy.maxRetries()) {
                    throw failure;
                }

                int nextRetry = retryNumber + 1;
                Duration delay = policy.delayFor(
                        nextRetry,
                        failure.retryAfter(),
                        random.getAsDouble()
                );
                listener.onRetry(new ModelRetry(
                        nextRetry,
                        policy.maxRetries(),
                        delay,
                        conciseReason(failure)
                ));
                sleep(delay);
            }
        }
    }

    private void sleep(Duration delay) {
        try {
            sleeper.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ModelException("Model retry wait interrupted", e);
        }
    }

    private static String conciseReason(ModelTransportException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) {
            return "temporary model transport failure";
        }
        int newline = message.indexOf('\n');
        String firstLine = newline >= 0 ? message.substring(0, newline) : message;
        return firstLine.length() <= 240
                ? firstLine
                : firstLine.substring(0, 240) + "…";
    }

    @FunctionalInterface
    interface Attempt<T> {
        T execute();
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    private static final class StreamingAttempt implements Attempt<ModelResponse> {
        private final ModelClient delegate;
        private final ModelRequest request;
        private final ModelStreamListener downstream;
        private boolean outputWasShown;

        private StreamingAttempt(
                ModelClient delegate,
                ModelRequest request,
                ModelStreamListener downstream
        ) {
            this.delegate = delegate;
            this.request = request;
            this.downstream = downstream;
        }

        @Override
        public ModelResponse execute() {
            return delegate.stream(request, new ModelStreamListener() {
                @Override
                public void onThinkingDelta(String thinking) {
                    if (!thinking.isEmpty()) {
                        outputWasShown = true;
                    }
                    downstream.onThinkingDelta(thinking);
                }

                @Override
                public void onTextDelta(String text) {
                    if (!text.isEmpty()) {
                        outputWasShown = true;
                    }
                    downstream.onTextDelta(text);
                }

                @Override
                public void onRetry(ModelRetry retry) {
                    downstream.onRetry(retry);
                }
            });
        }

        private void beginAttempt() {
            outputWasShown = false;
        }

        private boolean outputWasShown() {
            return outputWasShown;
        }
    }
}
