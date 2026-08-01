package dev.jcodeforge.provider.openai;

/**
 * Provider-specific behavior layered on top of the OpenAI Chat Completions
 * wire format. Keeping this explicit avoids inferring protocol semantics from
 * a mutable user-supplied URL.
 */
public enum OpenAiCompatibleDialect {
    GENERIC,
    DEEPSEEK
}
