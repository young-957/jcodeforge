package dev.jcodeforge.permission;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcodeforge.tools.Tool;

@FunctionalInterface
public interface PermissionPolicy {
    PermissionDecision decide(Tool tool, JsonNode input);
}

