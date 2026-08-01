package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Objects;

/**
 * One NDJSON line on the wire. {@code requestId}, {@code projectId},
 * {@code sessionId} and {@code sequence} are nullable: requests always carry a
 * {@code requestId}; unsolicited session events do not.
 */
public record BridgeEnvelope(
        String protocolVersion,
        String requestId,
        String projectId,
        String sessionId,
        Long sequence,
        String timestamp,
        String type,
        JsonNode payload
) {
    public BridgeEnvelope {
        Objects.requireNonNull(protocolVersion, "protocolVersion");
        Objects.requireNonNull(timestamp, "timestamp");
        Objects.requireNonNull(type, "type");
    }
}
