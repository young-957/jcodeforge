package dev.jcodeforge.cli.command;

import java.nio.file.Path;
import java.util.Objects;

public final class SessionCommand implements SlashCommand {
    private final String sessionId;
    private final Path transcript;
    private final boolean resumed;

    public SessionCommand(String sessionId, Path transcript, boolean resumed) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId");
        this.transcript = Objects.requireNonNull(transcript, "transcript");
        this.resumed = resumed;
    }

    @Override
    public String name() {
        return "session";
    }

    @Override
    public String usage() {
        return "/session";
    }

    @Override
    public String description() {
        return "Show the current persistent session.";
    }

    @Override
    public CommandDisposition execute(CommandContext context, String arguments) {
        if (!arguments.isEmpty()) {
            context.terminal().println("Usage: " + usage());
            return CommandDisposition.CONTINUE;
        }
        context.terminal().println("Session ID: " + sessionId);
        context.terminal().println("Transcript: " + transcript);
        context.terminal().println("Messages: " + context.session().messageCount());
        context.terminal().println(
                "Pending turn: " + (context.session().hasPendingTurn() ? "yes" : "no")
        );
        context.terminal().println("Opened: " + (resumed ? "resumed" : "new"));
        return CommandDisposition.CONTINUE;
    }
}
