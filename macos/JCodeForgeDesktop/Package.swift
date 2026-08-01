// swift-tools-version: 6.0
import PackageDescription

// Swift Testing ships inside the Command Line Tools framework dir, which is not
// on the default search path when only CLT (not full Xcode) is installed.
let testingFrameworkPath = "/Library/Developer/CommandLineTools/Library/Developer/Frameworks"
let testingInteropPath = "/Library/Developer/CommandLineTools/Library/Developer/usr/lib"

let package = Package(
    name: "JCodeForgeDesktop",
    platforms: [
        .macOS(.v14)
    ],
    products: [
        .executable(name: "JCodeForgeDesktop", targets: ["JCodeForgeDesktop"]),
        .library(name: "BridgeClient", targets: ["BridgeClient"]),
        .library(name: "ConversationCore", targets: ["ConversationCore"]),
    ],
    targets: [
        .target(
            name: "BridgeClient",
            path: "Sources/BridgeClient"
        ),
        .target(
            name: "ConversationCore",
            path: "Sources/ConversationCore"
        ),
        .executableTarget(
            name: "JCodeForgeDesktop",
            dependencies: ["BridgeClient", "ConversationCore"],
            path: "Sources/JCodeForgeDesktop"
        ),
        .executableTarget(
            name: "BridgeSmokeCheck",
            dependencies: ["BridgeClient", "ConversationCore"],
            path: "Sources/BridgeSmokeCheck"
        ),
        .executableTarget(
            name: "RenderPerfBench",
            dependencies: ["JCodeForgeDesktop", "ConversationCore"],
            path: "Sources/RenderPerfBench"
        ),
        .testTarget(
            name: "BridgeClientTests",
            dependencies: ["BridgeClient"],
            path: "Tests/BridgeClientTests",
            swiftSettings: [
                .unsafeFlags(["-F", testingFrameworkPath])
            ],
            linkerSettings: [
                .unsafeFlags(["-F", testingFrameworkPath,
                              "-Xlinker", "-rpath", "-Xlinker", testingFrameworkPath,
                              "-Xlinker", "-rpath", "-Xlinker", testingInteropPath])
            ]
        ),
        .testTarget(
            name: "ConversationCoreTests",
            dependencies: ["ConversationCore"],
            path: "Tests/ConversationCoreTests",
            swiftSettings: [
                .unsafeFlags(["-F", testingFrameworkPath])
            ],
            linkerSettings: [
                .unsafeFlags(["-F", testingFrameworkPath,
                              "-Xlinker", "-rpath", "-Xlinker", testingFrameworkPath,
                              "-Xlinker", "-rpath", "-Xlinker", testingInteropPath])
            ]
        ),
        .testTarget(
            name: "JCodeForgeDesktopTests",
            dependencies: ["JCodeForgeDesktop", "BridgeClient", "ConversationCore"],
            path: "Tests/JCodeForgeDesktopTests",
            swiftSettings: [
                .unsafeFlags(["-F", testingFrameworkPath])
            ],
            linkerSettings: [
                .unsafeFlags(["-F", testingFrameworkPath,
                              "-Xlinker", "-rpath", "-Xlinker", testingFrameworkPath,
                              "-Xlinker", "-rpath", "-Xlinker", testingInteropPath])
            ]
        ),
    ]
)
