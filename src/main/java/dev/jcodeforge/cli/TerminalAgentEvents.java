package dev.jcodeforge.cli;

import dev.jcodeforge.agent.AgentEventListener;
import dev.jcodeforge.model.ModelRetry;
import dev.jcodeforge.model.ToolCallBlock;
import dev.jcodeforge.tools.ToolExecutionResult;

import java.util.Objects;

public final class TerminalAgentEvents implements AgentEventListener {
    private final TerminalIO terminal;
    private final StreamingMarkdownRenderer markdown;
    private final boolean debug;

    public TerminalAgentEvents(TerminalIO terminal, boolean debug) {
        this.terminal = Objects.requireNonNull(terminal, "terminal");
        this.markdown = new StreamingMarkdownRenderer(terminal);
        this.debug = debug;
    }

    @Override
    public void onModelRequest(int turn, int messageCount) {
        if (debug) {
            terminal.println("[model] turn=" + turn + " messages=" + messageCount);
        }
    }

    @Override
    public void onAssistantTextDelta(String text) {
        markdown.append(text);
    }

    @Override
    public void onAssistantTextComplete() {
        markdown.complete();
    }

    @Override
    public void onModelRetry(ModelRetry retry) {
        terminal.println(
                "[retry] " + retry.reason()
                        + "; retrying " + retry.retryNumber() + "/" + retry.maxRetries()
                        + " in " + formatDelay(retry) + "."
        );
    }

    @Override
    public void onToolStart(ToolCallBlock call, String description) {
        terminal.println("[tool] " + description);
    }

    @Override
    public void onToolFinish(ToolCallBlock call, ToolExecutionResult result) {
        if (result.success()) {
            terminal.println("[tool] " + call.name() + " completed");
        } else {
            terminal.println("[tool] " + call.name() + " failed: " + firstLine(result.output()));
        }
        if (debug) {
            terminal.println(result.output());
        }
    }

    @Override
    public void onStatus(String message) {
        terminal.println("[status] " + message);
    }

    private static String firstLine(String output) {
        int newline = output.indexOf('\n');
        String first = newline >= 0 ? output.substring(0, newline) : output;
        return first.length() <= 300 ? first : first.substring(0, 300) + "…";
    }

    private static String formatDelay(ModelRetry retry) {
        long millis = retry.delay().toMillis();
        if (millis < 1_000) {
            return millis + " ms";
        }
        double seconds = millis / 1_000.0;
        return seconds == Math.rint(seconds)
                ? Long.toString(Math.round(seconds)) + " s"
                : String.format(java.util.Locale.ROOT, "%.1f s", seconds);
    }
}
