package dev.jcodeforge.bridge;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Objects;

/**
 * Encodes and decodes {@link BridgeEnvelope}s as single-line JSON (NDJSON).
 */
public final class BridgeCodec {
    private final ObjectMapper mapper;

    public BridgeCodec(ObjectMapper mapper) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    public BridgeCodec() {
        this(new ObjectMapper());
    }

    public ObjectMapper mapper() {
        return mapper;
    }

    public String encode(BridgeEnvelope envelope) {
        ObjectNode node = mapper.createObjectNode();
        node.put("protocolVersion", envelope.protocolVersion());
        if (envelope.requestId() != null) {
            node.put("requestId", envelope.requestId());
        }
        if (envelope.projectId() != null) {
            node.put("projectId", envelope.projectId());
        }
        if (envelope.sessionId() != null) {
            node.put("sessionId", envelope.sessionId());
        }
        if (envelope.sequence() != null) {
            node.put("sequence", envelope.sequence());
        }
        node.put("timestamp", envelope.timestamp());
        node.put("type", envelope.type());
        if (envelope.payload() != null && !envelope.payload().isNull()) {
            node.set("payload", envelope.payload());
        }
        return node.toString();
    }

    public BridgeEnvelope decode(String line) throws JsonProcessingException {
        JsonNode node = mapper.readTree(line);
        if (node == null || !node.isObject()) {
            throw new JsonProcessingException("Bridge message must be a JSON object: " + line) {
            };
        }
        Long sequence = null;
        JsonNode seqNode = node.get("sequence");
        if (seqNode != null && seqNode.canConvertToLong()) {
            sequence = seqNode.asLong();
        }
        return new BridgeEnvelope(
                requiredText(node, "protocolVersion"),
                optionalText(node, "requestId"),
                optionalText(node, "projectId"),
                optionalText(node, "sessionId"),
                sequence,
                requiredText(node, "timestamp"),
                requiredText(node, "type"),
                node.get("payload")
        );
    }

    private static String requiredText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual()) {
            throw new IllegalArgumentException("Missing text field '" + field + "' in: " + node);
        }
        return value.asText();
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isTextual() ? value.asText() : null;
    }
}
