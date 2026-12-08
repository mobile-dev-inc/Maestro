// swift-tools-version: 5.9

import PackageDescription

let package = Package(
    name: "MaestroDriverLib",
    platforms: [
        .iOS(.v15),
        .tvOS(.v17)
    ],
    products: [
        .library(
            name: "MaestroDriverLib",
            targets: ["MaestroDriverLib"]
        ),
    ],
    targets: [
        .target(
            name: "MaestroDriverLib",
            path: "Sources/MaestroDriverLib"
        ),
        .testTarget(
            name: "MaestroDriverLibTests",
            dependencies: ["MaestroDriverLib"],
            path: "Tests/MaestroDriverLibTests"
        ),
    ]
)