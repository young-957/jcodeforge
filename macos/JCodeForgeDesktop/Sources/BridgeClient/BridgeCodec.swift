import Foundation

/// Encodes and decodes `BridgeEnvelope`s as single-line JSON (NDJSON) using
/// Foundation's `JSONSerialization`, matching the Java `BridgeCodec`.
public struct BridgeCodec: Sendable {
    public init() {}

    public func encode(
        type: String,
        requestId: String?,
        projectId: String?,
        sessionId: String?,
        sequence: Int?,
        payload: [String: Any]
    ) throws -> Data {
        var envelope: [String: Any] = [
            "protocolVersion": BridgeProtocol.version,
            "timestamp": Self.nowIso(),
            "type": type,
        ]
        if let requestId { envelope["requestId"] = requestId }
        if let projectId { envelope["projectId"] = projectId }
        if let sessionId { envelope["sessionId"] = sessionId }
        if let sequence { envelope["sequence"] = sequence }
        if !payload.isEmpty { envelope["payload"] = payload }
        return try JSONSerialization.data(withJSONObject: envelope)
    }

    public func decode(_ data: Data) throws -> BridgeEnvelope {
        let object = try JSONSerialization.jsonObject(with: data)
        guard let dict = object as? [String: Any] else {
            throw BridgeError.malformedMessage("Bridge message must be a JSON object")
        }
        guard let protocolVersion = dict["protocolVersion"] as? String,
              let timestamp = dict["timestamp"] as? String,
              let type = dict["type"] as? String
        else {
            throw BridgeError.malformedMessage("Missing required envelope field")
        }
        let sequence: Int? = {
            if let n = dict["sequence"] as? NSNumber { return n.intValue }
            return nil
        }()
        return BridgeEnvelope(
            protocolVersion: protocolVersion,
            requestId: dict["requestId"] as? String,
            projectId: dict["projectId"] as? String,
            sessionId: dict["sessionId"] as? String,
            sequence: sequence,
            timestamp: timestamp,
            type: type,
            payload: (dict["payload"] as? [String: Any]) ?? [:]
        )
    }

    public static func nowIso() -> String {
        Date.now.formatted(.iso8601)
    }
}
