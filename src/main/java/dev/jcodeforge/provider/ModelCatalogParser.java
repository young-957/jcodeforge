package dev.jcodeforge.provider;

import com.fasterxml.jackson.databind.JsonNode;
import dev.jcodeforge.model.ModelDescriptor;
import dev.jcodeforge.model.ModelException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ModelCatalogParser {
    private ModelCatalogParser() {
    }

    public static List<ModelDescriptor> parse(JsonNode root, boolean preferModelName) {
        JsonNode data = root.path("data");
        if (!data.isArray()) {
            throw new ModelException("Model catalog response does not contain a data array");
        }

        Map<String, ModelDescriptor> newestById = new LinkedHashMap<>();
        for (JsonNode model : data) {
            if (!isUsableForCoding(model)) {
                continue;
            }
            String rawId = text(model, "id");
            if (rawId == null) {
                continue;
            }
            String name = text(model, "name");
            String id = preferModelName && name != null ? name : rawId;
            String displayName = firstNonBlank(
                    text(model, "display_name"),
                    name,
                    id
            );
            long contextWindow = model.path("token_limits").path("context_window").asLong(0);
            long createdAt = model.path("created").asLong(0);
            ModelDescriptor descriptor = new ModelDescriptor(
                    id,
                    displayName,
                    Math.max(0, contextWindow),
                    Math.max(0, createdAt)
            );
            newestById.merge(
                    id,
                    descriptor,
                    (existing, candidate) ->
                            candidate.createdAt() > existing.createdAt() ? candidate : existing
            );
        }

        List<ModelDescriptor> models = new ArrayList<>(newestById.values());
        models.sort(
                Comparator.comparingLong(ModelDescriptor::createdAt)
                        .reversed()
                        .thenComparing(ModelDescriptor::id)
        );
        return List.copyOf(models);
    }

    private static boolean isUsableForCoding(JsonNode model) {
        String status = text(model, "status");
        if ("Shutdown".equalsIgnoreCase(status) || "Retiring".equalsIgnoreCase(status)) {
            return false;
        }

        JsonNode taskTypes = model.get("task_type");
        if (taskTypes != null && taskTypes.isArray() && !taskTypes.isEmpty()) {
            boolean textGeneration = false;
            for (JsonNode taskType : taskTypes) {
                if ("TextGeneration".equals(taskType.asText())) {
                    textGeneration = true;
                    break;
                }
            }
            if (!textGeneration) {
                return false;
            }
        }

        boolean hasArkCapabilityMetadata = model.has("domain")
                || model.has("task_type")
                || model.has("features");
        if (hasArkCapabilityMetadata) {
            return model.path("features").path("tools").path("function_calling").asBoolean(false);
        }
        return true;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            return null;
        }
        return value.asText();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        throw new IllegalArgumentException("At least one value must be non-blank");
    }
}
