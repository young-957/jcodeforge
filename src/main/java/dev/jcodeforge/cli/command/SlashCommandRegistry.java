package dev.jcodeforge.cli.command;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public final class SlashCommandRegistry {
    private final Map<String, SlashCommand> commandsByName = new LinkedHashMap<>();
    private final List<SlashCommand> commands = new ArrayList<>();

    public SlashCommandRegistry register(SlashCommand command) {
        Objects.requireNonNull(command, "command");
        registerName(command.name(), command);
        for (String alias : command.aliases()) {
            registerName(alias, command);
        }
        commands.add(command);
        return this;
    }

    public CommandDisposition execute(String input, CommandContext context) {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(context, "context");
        String trimmed = input.trim();
        if (!trimmed.startsWith("/")) {
            throw new IllegalArgumentException("Slash command must start with '/'");
        }

        String invocation = trimmed.substring(1).trim();
        int separator = firstWhitespace(invocation);
        String name = separator < 0 ? invocation : invocation.substring(0, separator);
        String arguments = separator < 0 ? "" : invocation.substring(separator).trim();
        SlashCommand command = commandsByName.get(normalize(name));
        if (command == null) {
            context.terminal().println(
                    "Unknown command: /" + name + ". Type /help for available commands."
            );
            return CommandDisposition.CONTINUE;
        }
        return command.execute(context, arguments);
    }

    public List<SlashCommand> commands() {
        return List.copyOf(commands);
    }

    private void registerName(String name, SlashCommand command) {
        String normalized = normalize(name);
        if (normalized.isEmpty() || normalized.chars().anyMatch(Character::isWhitespace)) {
            throw new IllegalArgumentException("Invalid slash command name: " + name);
        }
        SlashCommand previous = commandsByName.putIfAbsent(normalized, command);
        if (previous != null) {
            throw new IllegalArgumentException("Duplicate slash command name: " + name);
        }
    }

    private static int firstWhitespace(String value) {
        for (int index = 0; index < value.length(); index++) {
            if (Character.isWhitespace(value.charAt(index))) {
                return index;
            }
        }
        return -1;
    }

    private static String normalize(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }
}
