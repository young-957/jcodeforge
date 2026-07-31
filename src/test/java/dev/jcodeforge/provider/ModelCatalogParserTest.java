package dev.jcodeforge.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ModelCatalogParserTest {
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void filtersArkCatalogToActiveTextGenerationModelsWithToolCalling() throws Exception {
        var root = objectMapper.readTree("""
                {
                  "data": [
                    {
                      "id": "older-id",
                      "name": "coding-model",
                      "status": "Active",
                      "created": 10,
                      "task_type": ["TextGeneration"],
                      "features": {"tools": {"function_calling": true}},
                      "token_limits": {"context_window": 100000}
                    },
                    {
                      "id": "newer-id",
                      "name": "coding-model",
                      "created": 20,
                      "task_type": ["TextGeneration"],
                      "features": {"tools": {"function_calling": true}},
                      "token_limits": {"context_window": 200000}
                    },
                    {
                      "id": "retired-id",
                      "name": "retired-model",
                      "status": "Retiring",
                      "task_type": ["TextGeneration"],
                      "features": {"tools": {"function_calling": true}}
                    },
                    {
                      "id": "image-id",
                      "name": "image-model",
                      "task_type": ["TextToImage"],
                      "features": {"tools": {"function_calling": true}}
                    },
                    {
                      "id": "no-tools-id",
                      "name": "no-tools-model",
                      "task_type": ["TextGeneration"],
                      "features": {"tools": {"function_calling": false}}
                    }
                  ]
                }
                """);

        var models = ModelCatalogParser.parse(root, true);

        assertEquals(1, models.size());
        assertEquals("coding-model", models.get(0).id());
        assertEquals(200_000, models.get(0).contextWindow());
        assertEquals(20, models.get(0).createdAt());
    }

    @Test
    void keepsStandardProviderModelsWithoutArkCapabilityMetadata() throws Exception {
        var root = objectMapper.readTree("""
                {
                  "data": [
                    {
                      "id": "provider-model-id",
                      "display_name": "Provider Model",
                      "created": 123
                    }
                  ]
                }
                """);

        var models = ModelCatalogParser.parse(root, false);

        assertEquals(1, models.size());
        assertEquals("provider-model-id", models.get(0).id());
        assertEquals("Provider Model", models.get(0).displayName());
    }
}
