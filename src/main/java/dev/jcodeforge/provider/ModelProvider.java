package dev.jcodeforge.provider;

import java.util.Locale;

public enum ModelProvider {
    ANTHROPIC("anthropic"),
    OPENAI_COMPATIBLE("openai"),
    DEEPSEEK("deepseek");

    private final String cliValue;

    ModelProvider(String cliValue) {
        this.cliValue = cliValue;
    }

    public String cliValue() {
        return cliValue;
    }

    public static ModelProvider parse(String value) {
        String normalized = value.toLowerCase(Locale.ROOT).replace('-', '_');
        return switch (normalized) {
            case "anthropic", "claude" -> ANTHROPIC;
            case "openai", "openai_compatible", "ark_openai" -> OPENAI_COMPATIBLE;
            case "deepseek", "deep_seek" -> DEEPSEEK;
            default -> throw new IllegalArgumentException(
                    "Unknown provider '" + value
                            + "'. Expected anthropic, openai, or deepseek"
            );
        };
    }
}
