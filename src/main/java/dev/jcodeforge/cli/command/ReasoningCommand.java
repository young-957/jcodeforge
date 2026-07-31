package dev.jcodeforge.cli.command;

import dev.jcodeforge.model.ReasoningEffort;

import java.util.List;

public final class ReasoningCommand implements SlashCommand {
    private static final List<ReasoningEffort> EFFORTS = List.of(
            ReasoningEffort.AUTO,
            ReasoningEffort.LOW,
            ReasoningEffort.MEDIUM,
            ReasoningEffort.HIGH
    );

    @Override
    public String name() {
        return "reasoning";
    }

    @Override
    public String usage() {
        return "/reasoning [auto|low|medium|high]";
    }

    @Override
    public String description() {
        return "Show or select the reasoning effort.";
    }

    @Override
    public CommandDisposition execute(CommandContext context, String arguments) {
        ReasoningEffort requested;
        if (arguments.isBlank()) {
            requested = selectEffort(context);
            if (requested == null) {
                context.terminal().println("Reasoning effort unchanged.");
                return CommandDisposition.CONTINUE;
            }
        } else {
            try {
                requested = ReasoningEffort.parse(arguments);
            } catch (IllegalArgumentException e) {
                context.terminal().println("Unable to change reasoning effort: " + e.getMessage());
                return CommandDisposition.CONTINUE;
            }
        }

        ReasoningEffort previous = context.session().reasoningEffort();
        context.session().switchReasoningEffort(requested);
        if (previous == requested) {
            context.terminal().println("Reasoning effort unchanged: " + requested.apiValue());
        } else {
            context.terminal().println(
                    "Reasoning effort changed: " + previous.apiValue()
                            + " -> " + requested.apiValue()
            );
        }
        context.terminal().println(
                requested == ReasoningEffort.AUTO
                        ? "The provider/model default will be used."
                        : "The new effort applies to the next model request."
        );
        return CommandDisposition.CONTINUE;
    }

    private static ReasoningEffort selectEffort(CommandContext context) {
        ReasoningEffort current = context.session().reasoningEffort();
        int selected = context.terminal().select(
                "Reasoning effort (current: " + current.apiValue() + "):",
                List.of(
                        "Auto — use the provider/model default",
                        "Low — faster and more economical",
                        "Medium — balanced",
                        "High — more thorough"
                ),
                EFFORTS.indexOf(current)
        );
        return selected < 0 ? null : EFFORTS.get(selected);
    }
}
