package dev.jcodeforge.session;

import dev.jcodeforge.model.ChatMessage;

import java.util.List;

/**
 * Append-only persistence boundary used by the agent loop.
 *
 * <p>The agent knows which provider-neutral events occurred, while concrete
 * storage and JSON encoding remain in the session package.</p>
 */
public interface SessionJournal extends AutoCloseable {
    void appendMessage(ChatMessage message);

    void modelChanged(String model);

    void cleared();

    /** Persist a prompt without adding it to model-visible conversation history. */
    default void queuedPromptAdded(QueuedPrompt prompt) {
    }

    default void queuedPromptUpdated(QueuedPrompt prompt) {
    }

    default void queuedPromptRemoved(String promptId) {
    }

    /** Atomically removes a queued prompt and turns it into model-visible user history. */
    default void queuedPromptStarted(QueuedPrompt prompt) {
    }

    default void queuedPromptsReordered(List<String> promptIds) {
    }

    @Override
    default void close() {
    }

    static SessionJournal noop() {
        return NoopSessionJournal.INSTANCE;
    }

    enum NoopSessionJournal implements SessionJournal {
        INSTANCE;

        @Override
        public void appendMessage(ChatMessage message) {
        }

        @Override
        public void modelChanged(String model) {
        }

        @Override
        public void cleared() {
        }
    }
}
