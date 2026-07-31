package dev.jcodeforge.cli.command;

import dev.jcodeforge.agent.SessionControl;
import dev.jcodeforge.cli.TerminalIO;
import dev.jcodeforge.cli.ThinkingDisplayControl;
import dev.jcodeforge.model.ModelCatalog;

import java.util.Objects;

public record CommandContext(
        SessionControl session,
        TerminalIO terminal,
        ModelCatalog modelCatalog,
        ThinkingDisplayControl thinkingDisplay
) {
    public CommandContext {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(terminal, "terminal");
        Objects.requireNonNull(modelCatalog, "modelCatalog");
        Objects.requireNonNull(thinkingDisplay, "thinkingDisplay");
    }

    public CommandContext(SessionControl session, TerminalIO terminal) {
        this(session, terminal, ModelCatalog.empty(), ThinkingDisplayControl.hidden());
    }

    public CommandContext(
            SessionControl session,
            TerminalIO terminal,
            ModelCatalog modelCatalog
    ) {
        this(session, terminal, modelCatalog, ThinkingDisplayControl.hidden());
    }
}
