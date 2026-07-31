package dev.jcodeforge.tools;

import com.fasterxml.jackson.databind.JsonNode;

public final class JsonInputs {
    private JsonInputs() {
    }

    public static String requiredText(JsonNode input, String field) {
        String value = requiredString(input, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException("Missing or blank string field: " + field);
        }
        return value;
    }

    public static String requiredString(JsonNode input, String field) {
        JsonNode value = input.get(field);
        if (value == null || !value.isTextual()) {
            throw new IllegalArgumentException("Missing string field: " + field);
        }
        return value.asText();
    }

    public static String optionalText(JsonNode input, String field, String defaultValue) {
        JsonNode value = input.get(field);
        if (value == null || value.isNull()) {
            return defaultValue;
        }
        if (!value.isTextual()) {
            throw new IllegalArgumentException("Field must be a string: " + field);
        }
        return value.asText();
    }

    public static int optionalInt(JsonNode input, String field, int defaultValue, int min, int max) {
        JsonNode value = input.get(field);
        int result;
        if (value == null || value.isNull()) {
            result = defaultValue;
        } else if (value.canConvertToInt()) {
            result = value.intValue();
        } else {
            throw new IllegalArgumentException("Field must be an integer: " + field);
        }
        if (result < min || result > max) {
            throw new IllegalArgumentException(
                    "Field " + field + " must be between " + min + " and " + max
            );
        }
        return result;
    }

    public static boolean optionalBoolean(JsonNode input, String field, boolean defaultValue) {
        JsonNode value = input.get(field);
        if (value == null || value.isNull()) {
            return defaultValue;
        }
        if (!value.isBoolean()) {
            throw new IllegalArgumentException("Field must be a boolean: " + field);
        }
        return value.booleanValue();
    }
}
