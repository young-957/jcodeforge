package dev.jcodeforge.permission;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import dev.jcodeforge.model.ToolSpec;
import dev.jcodeforge.tools.Tool;
import dev.jcodeforge.tools.ToolContext;
import dev.jcodeforge.tools.ToolExecutionResult;
import dev.jcodeforge.tools.ToolRisk;
import dev.jcodeforge.tools.ToolSchemas;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModePermissionPolicyTest {
    private static final JsonNode INPUT = JsonNodeFactory.instance.objectNode();

    @Test
    void planOnlyAllowsReads() {
        ModePermissionPolicy policy = new ModePermissionPolicy(PermissionMode.PLAN);

        assertEquals(PermissionDecision.ALLOW, policy.decide(tool(ToolRisk.READ_ONLY), INPUT));
        assertEquals(PermissionDecision.DENY, policy.decide(tool(ToolRisk.WORKSPACE_WRITE), INPUT));
        assertEquals(PermissionDecision.DENY, policy.decide(tool(ToolRisk.PROCESS_EXECUTION), INPUT));
    }

    @Test
    void acceptEditsStillAsksBeforeShellExecution() {
        ModePermissionPolicy policy = new ModePermissionPolicy(PermissionMode.ACCEPT_EDITS);

        assertEquals(PermissionDecision.ALLOW, policy.decide(tool(ToolRisk.WORKSPACE_WRITE), INPUT));
        assertEquals(PermissionDecision.ASK, policy.decide(tool(ToolRisk.PROCESS_EXECUTION), INPUT));
    }

    private static Tool tool(ToolRisk risk) {
        return new Tool() {
            @Override
            public ToolSpec spec() {
                return new ToolSpec("test", "test", ToolSchemas.objectSchema());
            }

            @Override
            public ToolRisk risk() {
                return risk;
            }

            @Override
            public ToolExecutionResult execute(JsonNode input, ToolContext context) {
                return ToolExecutionResult.success("ok");
            }
        };
    }
}

