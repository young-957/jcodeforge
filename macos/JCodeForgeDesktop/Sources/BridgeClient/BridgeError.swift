import Foundation

public enum BridgeError: Error, LocalizedError, Equatable {
    case malformedMessage(String)
    case notInitialized
    case requestFailed(code: String, message: String)
    case processLaunchFailed(String)
    case hostClosed
    case timeout
    case unknownSession(String)
    case unknownProject(String)

    public var errorDescription: String? {
        switch self {
        case .malformedMessage(let detail): return "Malformed bridge message: \(detail)"
        case .notInitialized: return "Bridge host is not initialized"
        case .requestFailed(let code, let message): return "[\(code)] \(message)"
        case .processLaunchFailed(let detail): return "Failed to launch Java bridge: \(detail)"
        case .hostClosed: return "Java bridge closed unexpectedly"
        case .timeout: return "Bridge request timed out"
        case .unknownSession(let id): return "Unknown session: \(id)"
        case .unknownProject(let id): return "Unknown project: \(id)"
        }
    }
}

public enum BridgeRuntimeState: String, Sendable, Equatable {
    case notStarted
    case starting
    case running
    case terminated
    case failed
}
