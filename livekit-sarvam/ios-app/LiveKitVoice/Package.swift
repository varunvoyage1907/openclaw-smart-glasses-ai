// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "LiveKitVoice",
    platforms: [
        .iOS(.v15),
        .macOS(.v12)
    ],
    dependencies: [
        .package(url: "https://github.com/livekit/client-sdk-swift.git", from: "2.5.0"),
    ],
    targets: [
        .executableTarget(
            name: "LiveKitVoice",
            dependencies: [
                .product(name: "LiveKit", package: "client-sdk-swift"),
            ]
        ),
    ]
)
