package dev.jcode.session;

import java.util.Objects;

public record StoredSession(
        SessionState state,
        SessionJournal journal,
        boolean resumed
) implements AutoCloseable {
    public StoredSession {
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(journal, "journal");
    }

    @Override
    public void close() {
        journal.close();
    }
}
