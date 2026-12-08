import Foundation
import XCTest
import os

struct RunningApp {
    
    #if os(tvOS)
    static let springboardBundleId = "com.apple.HeadBoard"
    #else
    static let springboardBundleId = "com.apple.springboard"
    #endif
    private static let logger = Logger(
        subsystem: Bundle.main.bundleIdentifier!,
        category: String(describing: Self.self)
    )
    private init() {}
    
    static func getForegroundAppId(_ appIds: [String]) -> String {
        if appIds.isEmpty {
            logger.info("Empty installed apps found")
            return ""
        }
        
        return appIds.first { appId in
            let app = XCUIApplication(bundleIdentifier: appId)
            
            return app.state == .runningForeground
        } ?? RunningApp.springboardBundleId
    }
    
    static func getForegroundApp() -> XCUIApplication? {
        let runningAppIds = XCUIApplication.activeAppsInfo().compactMap { $0["bundleId"] as? String }
        
        NSLog("Detected running apps: \(runningAppIds)")

        // Only return an app that is actually foreground for automation. A process can appear in
        // activeAppsInfo() while its XCUIApplication state is not yet .runningForeground (e.g. showing
        // a splash screen). Snapshotting it then throws "Application ... is not running", which callers
        // escalate as a fatal AppCrash. Returning nil instead lets callers fall back to the springboard hierarchy
        // and retry.
        return runningAppIds
            .map { XCUIApplication(bundleIdentifier: $0) }
            .first { $0.state == .runningForeground }
    }
    
}
