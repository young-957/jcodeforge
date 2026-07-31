package dev.jcodeforge.session;

import dev.jcodeforge.model.ChatMessage;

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
