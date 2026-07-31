package dev.jcodeforge.model;

/**
 * Provider-neutral callbacks emitted while a model response is arriving.
 */
public interface ModelStreamListener {
    default void onThinkingDelta(String thinking) {
    }

    default void onTextDelta(String text) {
    }

    default void onRetry(ModelRetry retry) {
    }

    static ModelStreamListener noop() {
        return new ModelStreamListener() {
        };
    }
}
