import Foundation

/// One NDJSON line on the wire. The payload is a loosely-typed dictionary so
/// the client can decode any event without a per-type schema; typed accessors
/// live in `BridgeEventPayloads.swift`.
public struct BridgeEnvelope: @unchecked Sendable {
    public let protocolVersion: String
    public let requestId: String?
    public let projectId: String?
    public let sessionId: String?
    public let sequence: Int?
    public let timestamp: String
    public let type: String
    public let payload: [String: Any]

    public init(
        protocolVersion: String,
        requestId: String?,
        projectId: String?,
        sessionId: String?,
        sequence: Int?,
        timestamp: String,
        type: String,
        payload: [String: Any]
    ) {
        self.protocolVersion = protocolVersion
        self.requestId = requestId
        self.projectId = projectId
        self.sessionId = sessionId
        self.sequence = sequence
        self.timestamp = timestamp
        self.type = type
        self.payload = payload
    }
}

/// Wraps the untyped payload dictionary with safe, typed accessors.
public struct BridgePayload {
    public let raw: [String: Any]
    public init(_ raw: [String: Any]) { self.raw = raw }

    public func string(_ key: String) -> String? {
        if let s = raw[key] as? String { return s }
        if let n = raw[key] as? NSNumber { return n.stringValue }
        return nil
    }
    public func bool(_ key: String) -> Bool {
        (raw[key] as? Bool) ?? ((raw[key] as? NSNumber)?.boolValue ?? false)
    }
    public func int(_ key: String) -> Int {
        if let n = raw[key] as? NSNumber { return n.intValue }
        if let s = raw[key] as? String, let i = Int(s) { return i }
        return 0
    }
    public func double(_ key: String) -> Double {
        if let n = raw[key] as? NSNumber { return n.doubleValue }
        return 0
    }
    public func dict(_ key: String) -> [String: Any]? { raw[key] as? [String: Any] }
    public func array(_ key: String) -> [Any]? { raw[key] as? [Any] }
}
