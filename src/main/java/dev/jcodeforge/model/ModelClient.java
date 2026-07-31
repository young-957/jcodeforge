package dev.jcodeforge.model;

@FunctionalInterface
public interface ModelClient extends AutoCloseable {
    ModelResponse complete(ModelRequest request);

    default ModelResponse stream(ModelRequest request, ModelStreamListener listener) {
        ModelResponse response = complete(request);
        for (ContentBlock block : response.content()) {
            if (block instanceof ThinkingBlock thinking && !thinking.thinking().isEmpty()) {
                listener.onThinkingDelta(thinking.thinking());
            } else if (block instanceof TextBlock text && !text.text().isEmpty()) {
                listener.onTextDelta(text.text());
            }
        }
        return response;
    }

    @Override
    default void close() {
    }
}
