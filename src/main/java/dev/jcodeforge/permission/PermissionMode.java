package dev.jcodeforge.permission;

import java.util.Locale;

public enum PermissionMode {
    PLAN("plan"),
    DEFAULT("default"),
    ACCEPT_EDITS("accept_edits"),
    BYPASS("bypass");

    private final String cliValue;

    PermissionMode(String cliValue) {
        this.cliValue = cliValue;
    }

    public String cliValue() {
        return cliValue;
    }

    public static PermissionMode parse(String value) {
        String normalized = value.toLowerCase(Locale.ROOT).replace('-', '_');
        for (PermissionMode mode : values()) {
            if (mode.cliValue.equals(normalized)) {
                return mode;
            }
        }
        throw new IllegalArgumentException(
                "Unknown permission mode '" + value + "'. Expected plan, default, accept_edits, or bypass"
        );
    }
}

