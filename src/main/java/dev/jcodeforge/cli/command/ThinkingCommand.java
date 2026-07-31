package dev.jcodeforge.cli.command;

import java.util.Locale;

public final class ThinkingCommand implements SlashCommand {
    @Override
    public String name() {
        return "thinking";
    }

    @Override
    public String usage() {
        return "/thinking [on|off]";
    }

    @Override
    public String description() {
        return "Show or hide provider-supplied thinking summaries.";
    }

    @Override
    public CommandDisposition execute(CommandContext context, String arguments) {
        Boolean requested = arguments.isBlank()
                ? selectVisibility(context)
                : parseVisibility(arguments);
        if (requested == null) {
            if (arguments.isBlank()) {
                context.terminal().println("Thinking display unchanged.");
            } else {
                context.terminal().println("Use /thinking on or /thinking off.");
            }
            return CommandDisposition.CONTINUE;
        }

        context.thinkingDisplay().setThinkingVisible(requested);
        context.terminal().println(
                requested
                        ? "Thinking summaries will be shown when the provider returns them."
                        : "Thinking summaries are hidden."
        );
        return CommandDisposition.CONTINUE;
    }

    private static Boolean selectVisibility(CommandContext context) {
        boolean visible = context.thinkingDisplay().thinkingVisible();
        int selected = context.terminal().select(
                "Thinking display (currently " + (visible ? "on" : "off") + "):",
                java.util.List.of(
                        "On — show provider-supplied thinking summaries",
                        "Off — show final answers only"
                ),
                visible ? 0 : 1
        );
        return selected < 0 ? null : selected == 0;
    }

    private static Boolean parseVisibility(String value) {
        return switch (value.trim().toLowerCase(Locale.ROOT)) {
            case "on", "show", "true", "yes", "1" -> true;
            case "off", "hide", "false", "no", "0" -> false;
            default -> null;
        };
    }
}
