package dev.jcodeforge.tools;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcodeforge.model.ToolSpec;

public interface Tool {
    ToolSpec spec();

    ToolRisk risk();

    ToolExecutionResult execute(JsonNode input, ToolContext context);

    default String describeAction(JsonNode input) {
        return spec().name() + " " + input;
    }
}

