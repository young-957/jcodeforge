package dev.jcodeforge.model;

public enum StopReason {
    TOOL_USE,
    END_TURN,
    MAX_TOKENS,
    STOP_SEQUENCE,
    REFUSAL,
    PAUSE_TURN,
    MAX_TURNS,
    UNKNOWN;

    public static StopReason fromApiValue(String value) {
        if (value == null) {
            return UNKNOWN;
        }
        return switch (value) {
            case "tool_use" -> TOOL_USE;
            case "end_turn" -> END_TURN;
            case "max_tokens" -> MAX_TOKENS;
            case "stop_sequence" -> STOP_SEQUENCE;
            case "refusal" -> REFUSAL;
            case "pause_turn" -> PAUSE_TURN;
            default -> UNKNOWN;
        };
    }
}
