package dev.jcodeforge.permission;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcodeforge.tools.Tool;
import dev.jcodeforge.tools.ToolRisk;

import java.util.Objects;

public final class ModePermissionPolicy implements PermissionPolicy {
    private final PermissionMode mode;

    public ModePermissionPolicy(PermissionMode mode) {
        this.mode = Objects.requireNonNull(mode, "mode");
    }

    @Override
    public PermissionDecision decide(Tool tool, JsonNode input) {
        ToolRisk risk = tool.risk();
        if (risk == ToolRisk.READ_ONLY) {
            return PermissionDecision.ALLOW;
        }
        return switch (mode) {
            case PLAN -> PermissionDecision.DENY;
            case DEFAULT -> PermissionDecision.ASK;
            case ACCEPT_EDITS -> risk == ToolRisk.WORKSPACE_WRITE
                    ? PermissionDecision.ALLOW
                    : PermissionDecision.ASK;
            case BYPASS -> PermissionDecision.ALLOW;
        };
    }
}

