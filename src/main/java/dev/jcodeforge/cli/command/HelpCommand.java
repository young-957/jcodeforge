package dev.jcodeforge.cli.command;

import java.util.Objects;

public final class HelpCommand implements SlashCommand {
    private final SlashCommandRegistry registry;

    public HelpCommand(SlashCommandRegistry registry) {
        this.registry = Objects.requireNonNull(registry, "registry");
    }

    @Override
    public String name() {
        return "help";
    }

    @Override
    public String usage() {
        return "/help";
    }

    @Override
    public String description() {
        return "Show available commands.";
    }

    @Override
    public CommandDisposition execute(CommandContext context, String arguments) {
        context.terminal().println("Available commands:");
        for (SlashCommand command : registry.commands()) {
            context.terminal().println("  " + command.usage() + "  " + command.description());
        }
        return CommandDisposition.CONTINUE;
    }
}
