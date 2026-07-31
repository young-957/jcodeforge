package dev.jcodeforge.model;

import java.util.Objects;

public record TextBlock(String text) implements ContentBlock {
    public TextBlock {
        Objects.requireNonNull(text, "text");
    }
}

