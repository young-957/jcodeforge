package dev.jcodeforge.bridge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.PrintStream;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Serializes {@link BridgeEnvelope}s to stdout under a lock so that events
 * from concurrent session virtual threads never interleave on the wire.
 */
public final class BridgeEventWriter {
    private final PrintStream out;
    private final BridgeCodec codec;
    private final ReentrantLock lock = new ReentrantLock();

    public BridgeEventWriter(PrintStream out, BridgeCodec codec) {
        this.out = Objects.requireNonNull(out, "out");
        this.codec = Objects.requireNonNull(codec, "codec");
    }

    public void write(BridgeEnvelope envelope) {
        String line = codec.encode(envelope);
        lock.lock();
        try {
            out.println(line);
            out.flush();
        } finally {
            lock.unlock();
        }
    }

    /** Correlated success response for a request. */
    public void result(String requestId, JsonNode payload) {
        Objects.requireNonNull(requestId, "requestId");
        write(new BridgeEnvelope(
                BridgeProtocol.PROTOCOL_VERSION,
                requestId,
                null,
                null,
                null,
                now(),
                BridgeProtocol.EV_RESULT,
                payload
        ));
    }

    /** Correlated or unsolicited error. */
    public void error(String requestId, String sessionId, String code, String message, JsonNode detail) {
        ObjectNode payload = codec.mapper().createObjectNode();
        if (code != null) {
            payload.put("code", code);
        }
        payload.put("message", message);
        if (detail != null) {
            payload.set("detail", detail);
        }
        write(new BridgeEnvelope(
                BridgeProtocol.PROTOCOL_VERSION,
                requestId,
                null,
                sessionId,
                null,
                now(),
                BridgeProtocol.EV_ERROR,
                payload
        ));
    }

    /** Unsolicited session event with a monotonic sequence number. */
    public void sessionEvent(
            String type,
            String projectId,
            String sessionId,
            long sequence,
            JsonNode payload
    ) {
        write(new BridgeEnvelope(
                BridgeProtocol.PROTOCOL_VERSION,
                null,
                projectId,
                sessionId,
                sequence,
                now(),
                type,
                payload
        ));
    }

    public ObjectMapper mapper() {
        return codec.mapper();
    }

    private static String now() {
        return Instant.now().toString();
    }
}
