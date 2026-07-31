package dev.jcode.cli.command;

import dev.jcode.agent.SessionControl;
import dev.jcode.cli.TerminalIO;
import dev.jcode.model.ModelCatalog;

import java.util.Objects;

public record CommandContext(
        SessionControl session,
        TerminalIO terminal,
        ModelCatalog modelCatalog
) {
    public CommandContext {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(terminal, "terminal");
        Objects.requireNonNull(modelCatalog, "modelCatalog");
    }

    public CommandContext(SessionControl session, TerminalIO terminal) {
        this(session, terminal, ModelCatalog.empty());
    }
}
