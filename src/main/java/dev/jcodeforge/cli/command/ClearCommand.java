package dev.jcodeforge.cli.command;

public final class ClearCommand implements SlashCommand {
    @Override
    public String name() {
        return "clear";
    }

    @Override
    public String usage() {
        return "/clear";
    }

    @Override
    public String description() {
        return "Clear the current conversation context.";
    }

    @Override
    public CommandDisposition execute(CommandContext context, String arguments) {
        if (!arguments.isEmpty()) {
            context.terminal().println("Usage: " + usage());
            return CommandDisposition.CONTINUE;
        }
        context.session().clear();
        context.terminal().println("Session context cleared.");
        return CommandDisposition.CONTINUE;
    }
}
