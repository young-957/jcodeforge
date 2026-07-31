package dev.jcodeforge.cli.command;

public final class RetryCommand implements SlashCommand {
    @Override
    public String name() {
        return "retry";
    }

    @Override
    public String usage() {
        return "/retry";
    }

    @Override
    public String description() {
        return "Retry a failed or interrupted model turn without duplicating input.";
    }

    @Override
    public CommandDisposition execute(CommandContext context, String arguments) {
        if (!arguments.isBlank()) {
            context.terminal().println("Usage: /retry");
            return CommandDisposition.CONTINUE;
        }
        if (!context.session().hasPendingTurn()) {
            context.terminal().println("There is no failed or interrupted turn to retry.");
            return CommandDisposition.CONTINUE;
        }
        context.session().retry();
        return CommandDisposition.CONTINUE;
    }
}
