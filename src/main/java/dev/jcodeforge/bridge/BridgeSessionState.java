package dev.jcodeforge.bridge;

/**
 * Session lifecycle states surfaced to the UI. A state colour alone never
 * carries meaning; the Swift client always pairs it with an icon and label.
 */
public enum BridgeSessionState {
    IDLE("idle"),
    RUNNING("running"),
    WAITING_APPROVAL("waiting_approval"),
    NEEDS_ATTENTION("needs_attention"),
    COMPLETED("completed"),
    CANCELLED("cancelled");

    private final String wireValue;

    BridgeSessionState(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }
}
