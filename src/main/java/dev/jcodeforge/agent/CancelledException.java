package dev.jcodeforge.agent;

/**
 * Raised when a turn is cooperatively cancelled via {@link AgentSession#cancel()}.
 *
 * <p>This is an additive, opt-in mechanism: the existing CLI never cancels, so
 * its behaviour is unchanged. The desktop Bridge uses it to implement the Stop
 * control without rewriting the agent loop.</p>
 */
public final class CancelledException extends RuntimeException {
    public CancelledException() {
        super("The turn was cancelled");
    }
}
