// swift-tools-version:5.9
import PackageDescription

let package = Package(
    name: "OpenClawChat",
    platforms: [
        .iOS(.v15)
    ],
    products: [
        .library(
            name: "OpenClawChat",
            targets: ["OpenClawChat"]
        )
    ],
    dependencies: [
        .package(url: "https://github.com/livekit/client-sdk-swift.git", from: "2.0.0")
    ],
    targets: [
        .target(
            name: "OpenClawChat",
            dependencies: [
                .product(name: "LiveKit", package: "client-sdk-swift")
            ],
            path: "OpenClawChat"
        )
    ]
)
