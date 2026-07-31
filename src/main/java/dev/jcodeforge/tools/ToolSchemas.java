package dev.jcodeforge.tools;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

public final class ToolSchemas {
    private ToolSchemas() {
    }

    public static ObjectNode objectSchema() {
        ObjectNode schema = JsonNodeFactory.instance.objectNode();
        schema.put("type", "object");
        schema.set("properties", JsonNodeFactory.instance.objectNode());
        schema.put("additionalProperties", false);
        return schema;
    }

    public static ObjectNode stringProperty(String description) {
        ObjectNode property = JsonNodeFactory.instance.objectNode();
        property.put("type", "string");
        property.put("description", description);
        return property;
    }

    public static ObjectNode integerProperty(String description, int minimum, int maximum) {
        ObjectNode property = JsonNodeFactory.instance.objectNode();
        property.put("type", "integer");
        property.put("description", description);
        property.put("minimum", minimum);
        property.put("maximum", maximum);
        return property;
    }

    public static ObjectNode booleanProperty(String description) {
        ObjectNode property = JsonNodeFactory.instance.objectNode();
        property.put("type", "boolean");
        property.put("description", description);
        return property;
    }

    public static void addProperty(ObjectNode schema, String name, ObjectNode property) {
        ((ObjectNode) schema.get("properties")).set(name, property);
    }

    public static void require(ObjectNode schema, String... names) {
        ArrayNode required = schema.putArray("required");
        for (String name : names) {
            required.add(name);
        }
    }
}

