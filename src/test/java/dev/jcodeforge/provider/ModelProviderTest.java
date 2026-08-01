package dev.jcodeforge.provider;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModelProviderTest {
    @Test
    void parsesDeepSeekAsAFirstClassProvider() {
        assertEquals(ModelProvider.DEEPSEEK, ModelProvider.parse("deepseek"));
        assertEquals(ModelProvider.DEEPSEEK, ModelProvider.parse("deep-seek"));
        assertEquals("deepseek", ModelProvider.DEEPSEEK.cliValue());
    }
}
