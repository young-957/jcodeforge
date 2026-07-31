package dev.jcodeforge.cli.command;

import java.util.List;

public final class ExitCommand implements SlashCommand {
    @Override
    public String name() {
        return "exit";
    }

    @Override
    public List<String> aliases() {
        return List.of("quit");
    }

    @Override
    public String usage() {
        return "/exit";
    }

    @Override
    public String description() {
        return "Exit JCodeForge. Alias: /quit.";
    }

    @Override
    public CommandDisposition execute(CommandContext context, String arguments) {
        if (!arguments.isEmpty()) {
            context.terminal().println("Usage: " + usage());
            return CommandDisposition.CONTINUE;
        }
        return CommandDisposition.EXIT;
    }
}
