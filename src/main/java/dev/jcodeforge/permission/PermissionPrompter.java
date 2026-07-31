package dev.jcodeforge.permission;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcodeforge.tools.Tool;

@FunctionalInterface
public interface PermissionPrompter {
    PermissionResponse request(Tool tool, JsonNode input);

    static PermissionPrompter denyAll() {
        return (tool, input) -> PermissionResponse.DENY_ONCE;
    }
}
