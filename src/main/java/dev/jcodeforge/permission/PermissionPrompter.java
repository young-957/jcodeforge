package dev.jcodeforge.permission;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcodeforge.tools.Tool;

@FunctionalInterface
public interface PermissionPrompter {
    boolean approve(Tool tool, JsonNode input);

    static PermissionPrompter denyAll() {
        return (tool, input) -> false;
    }
}

