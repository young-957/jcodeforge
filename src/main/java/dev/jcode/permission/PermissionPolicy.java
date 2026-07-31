package dev.jcode.permission;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcode.tools.Tool;

@FunctionalInterface
public interface PermissionPolicy {
    PermissionDecision decide(Tool tool, JsonNode input);
}

