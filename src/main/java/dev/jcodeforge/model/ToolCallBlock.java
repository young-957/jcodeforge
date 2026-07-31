package dev.jcodeforge.model;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

public record ToolCallBlock(String id, String name, JsonNode input) implements ContentBlock {
    public ToolCallBlock {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(input, "input");
    }
}

