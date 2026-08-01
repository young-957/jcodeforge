import Foundation

/// Resolves the Java executable and the Bridge JAR so the app can launch the
/// host without asking the user to configure a CLASSPATH by hand.
public struct RuntimeCoordinator: Sendable {
    public init() {}

    /// Candidate `java` executables in priority order. The first that exists
    /// and is executable wins.
    public static func resolveJava() -> String? {
        var candidates: [String] = []
        if let javaHome = ProcessInfo.processInfo.environment["JAVA_HOME"] {
            candidates.append("\(javaHome)/bin/java")
        }
        candidates.append(contentsOf: [
            "/opt/homebrew/opt/openjdk@21/bin/java",
            "/Library/Java/JavaVirtualMachines/Contents/Home/bin/java",
            "/usr/bin/java",
        ])
        let fm = FileManager.default
        return candidates.first { path in
            fm.isExecutableFile(atPath: path)
        }
    }

    /// Default Bridge JAR locations tried when the user has not configured one.
    /// Overridable in Settings; the resolved path is persisted there.
    public static func defaultJarCandidates() -> [String] {
        var candidates: [String] = []
        if let env = ProcessInfo.processInfo.environment["JFORGE_BRIDGE_JAR"] {
            candidates.append(env)
        }
        // Bundled inside the .app's Resources (when launched as a packaged app).
        if let resourceURL = Bundle.main.resourceURL {
            candidates.append(resourceURL.appendingPathComponent("jcodeforge-bridge.jar").path)
        }
        let jarName = "jcodeforge-0.1.0-SNAPSHOT-all.jar"
        let cwd = FileManager.default.currentDirectoryPath
        candidates.append("\(cwd)/target/\(jarName)")
        candidates.append("\(cwd)/../target/\(jarName)")
        // SwiftPM test/build cwd is macos/JCodeForgeDesktop; repo root is two up.
        candidates.append("\(cwd)/../../target/\(jarName)")
        return candidates
    }

    public static func resolveJar(explicit: String? = nil) -> String? {
        let candidates = (explicit.map { [$0] } ?? []) + defaultJarCandidates()
        let fm = FileManager.default
        return candidates.first { fm.fileExists(atPath: $0) }
    }

    public static func launchArguments(jarPath: String) -> [String] {
        ["-cp", jarPath, "dev.jcodeforge.bridge.BridgeHost"]
    }
}
