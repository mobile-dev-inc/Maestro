import Foundation
import FlyingFox
import os
import XCTest
import Network

@MainActor
struct PressButtonHandler: HTTPHandler {
    private let logger = Logger(
        subsystem: Bundle.main.bundleIdentifier!,
        category: String(describing: Self.self)
    )

    func handleRequest(_ request: HTTPRequest) async throws -> HTTPResponse {
        guard let requestBody = try? await JSONDecoder().decode(PressButtonRequest.self, from: request.bodyData) else {
            return AppError(type: .precondition, message: "Incorrect request body for PressButton Handler").httpResponse
        }

        if let duration = requestBody.duration, duration <= 0 {
            return AppError(type: .precondition, message: "PressButton duration must be positive").httpResponse
        }
        
        switch requestBody.button {
        case .home:
            #if os(tvOS)
            pressRemote(.home, duration: requestBody.duration)
            #else
            XCUIDevice.shared.press(.home)
            #endif
        case .lock:
            #if os(tvOS)
            pressRemote(.home, duration: requestBody.duration)
            #else
            XCUIDevice.shared.perform(NSSelectorFromString("pressLockButton"))
            #endif
        case .volumeUp:
            #if !targetEnvironment(simulator)
            XCUIDevice.shared.press(.volumeUp)
            #else
            return AppError(type: .precondition, message: "Volume buttons are only supported on physical devices").httpResponse
            #endif
        case .volumeDown:
            #if !targetEnvironment(simulator)
            XCUIDevice.shared.press(.volumeDown)
            #else
            return AppError(type: .precondition, message: "Volume buttons are only supported on physical devices").httpResponse
            #endif
        #if os(tvOS)
        case .up:
            pressRemote(.up, duration: requestBody.duration)
        case .down:
            pressRemote(.down, duration: requestBody.duration)
        case .left:
            pressRemote(.left, duration: requestBody.duration)
        case .right:
            pressRemote(.right, duration: requestBody.duration)
        case .select:
            pressRemote(.select, duration: requestBody.duration)
        case .menu:
            pressRemote(.menu, duration: requestBody.duration)
        case .playPause:
            pressRemote(.playPause, duration: requestBody.duration)
        case .pageUp:
            pressRemote(.pageUp, duration: requestBody.duration)
        case .pageDown:
            pressRemote(.pageDown, duration: requestBody.duration)
        case .guide:
            pressRemote(.guide, duration: requestBody.duration)
        case .tvProvider:
            if #available(tvOS 18.1, *) {
                pressRemote(.tvProvider, duration: requestBody.duration)
            } else {
                return AppError(type: .precondition, message: "TV Provider button requires tvOS 18.1 or later").httpResponse
            }
        case .oneTwoThree:
            if #available(tvOS 18.1, *) {
                pressRemote(.oneTwoThree, duration: requestBody.duration)
            } else {
                return AppError(type: .precondition, message: "123 button requires tvOS 18.1 or later").httpResponse
            }
        case .fourColors:
            if #available(tvOS 18.1, *) {
                pressRemote(.fourColors, duration: requestBody.duration)
            } else {
                return AppError(type: .precondition, message: "Four Colors button requires tvOS 18.1 or later").httpResponse
            }
        #endif
        }
        return HTTPResponse(statusCode: .ok)
    }

    #if os(tvOS)
    private func pressRemote(_ button: XCUIRemote.Button, duration: Double?) {
        if let duration {
            XCUIRemote.shared.press(button, forDuration: duration)
        } else {
            XCUIRemote.shared.press(button)
        }
    }
    #endif
}
