
import Foundation
import XCTest

struct PressButtonRequest: Codable {
    enum Button: String, Codable {
        case home
        case lock
        case volumeUp
        case volumeDown
        #if os(tvOS)
        case up
        case down
        case left
        case right
        case select
        case menu
        case playPause
        case pageUp
        case pageDown
        case guide
        case tvProvider
        case oneTwoThree
        case fourColors
        #endif
    }

    let button: Button
    let duration: Double?
}
