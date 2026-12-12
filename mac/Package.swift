// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "ContinueWatch",
    platforms: [.macOS(.v13)],
    products: [
        .executable(name: "ContinueWatch", targets: ["ContinueWatch"]),
    ],
    targets: [
        // Platform independent sync logic (port of android/core).
        .target(name: "SyncCore"),
        .executableTarget(name: "ContinueWatch", dependencies: ["SyncCore"]),
        .testTarget(name: "SyncCoreTests", dependencies: ["SyncCore"]),
    ]
)
