package dev.jcodeforge.cli.command;

import java.util.List;

public interface SlashCommand {
    String name();

    String usage();

    String description();

    default List<String> aliases() {
        return List.of();
    }

    CommandDisposition execute(CommandContext context, String arguments);
}
