package dev.jcodeforge.cli.command;

import dev.jcodeforge.agent.SessionControl;
import dev.jcodeforge.cli.TerminalIO;
import dev.jcodeforge.model.ModelCatalog;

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
