import SwiftUI
import UIKit

struct RemoteEventPad: UIViewRepresentable {
    let onEvent: (String) -> Void

    func makeUIView(context: Context) -> RemoteEventUIView {
        let view = RemoteEventUIView()
        view.onEvent = onEvent
        return view
    }

    func updateUIView(_ uiView: RemoteEventUIView, context: Context) {
        uiView.onEvent = onEvent
    }
}

final class RemoteEventUIView: UIView {
    var onEvent: ((String) -> Void)?

    private var selectBeganAt: Date?
    private let label = UILabel()

    override var canBecomeFocused: Bool { true }

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = UIColor.white.withAlphaComponent(0.15)
        layer.cornerRadius = 16

        label.text = "Remote Event Pad"
        label.textAlignment = .center
        label.font = UIFont.preferredFont(forTextStyle: .headline)
        label.textColor = .white
        label.translatesAutoresizingMaskIntoConstraints = false
        addSubview(label)

        NSLayoutConstraint.activate([
            label.centerXAnchor.constraint(equalTo: centerXAnchor),
            label.centerYAnchor.constraint(equalTo: centerYAnchor),
        ])

        isAccessibilityElement = true
        accessibilityLabel = "Remote Event Pad"
        accessibilityIdentifier = "remote-event-pad"
    }

    required init?(coder: NSCoder) {
        fatalError("init(coder:) has not been implemented")
    }

    override func didUpdateFocus(in context: UIFocusUpdateContext, with coordinator: UIFocusAnimationCoordinator) {
        super.didUpdateFocus(in: context, with: coordinator)
        coordinator.addCoordinatedAnimations {
            self.backgroundColor = self.isFocused
                ? UIColor.systemBlue.withAlphaComponent(0.75)
                : UIColor.white.withAlphaComponent(0.15)
        }
    }

    override func pressesBegan(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        var handled = false
        for press in presses {
            if press.type == .select {
                selectBeganAt = Date()
                handled = true
            } else if let name = eventName(for: press.type) {
                onEvent?(name)
                handled = true
            }
        }
        if !handled {
            super.pressesBegan(presses, with: event)
        }
    }

    override func pressesEnded(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        var handled = false
        for press in presses {
            if press.type == .select {
                let elapsed = selectBeganAt.map { Date().timeIntervalSince($0) } ?? 0
                selectBeganAt = nil
                onEvent?(elapsed >= 0.7 ? "Long Select" : "Select")
                handled = true
            } else if eventName(for: press.type) != nil {
                handled = true
            }
        }
        if !handled {
            super.pressesEnded(presses, with: event)
        }
    }

    override func pressesCancelled(_ presses: Set<UIPress>, with event: UIPressesEvent?) {
        var handled = false
        for press in presses {
            if press.type == .select {
                let elapsed = selectBeganAt.map { Date().timeIntervalSince($0) } ?? 0
                selectBeganAt = nil
                if elapsed >= 0.7 {
                    onEvent?("Long Select")
                }
                handled = true
            } else if eventName(for: press.type) != nil {
                handled = true
            }
        }
        if !handled {
            super.pressesCancelled(presses, with: event)
        }
    }

    private func eventName(for pressType: UIPress.PressType) -> String? {
        switch pressType {
        case .upArrow:
            return "Up"
        case .downArrow:
            return "Down"
        case .leftArrow:
            return "Left"
        case .rightArrow:
            return "Right"
        case .playPause:
            return "Play/Pause"
        case .pageUp:
            return "Page Up"
        case .pageDown:
            return "Page Down"
        case .menu:
            return nil
        default:
            if #available(tvOS 18.1, *) {
                if pressType == .tvRemoteOneTwoThree {
                    return "123"
                }
                if pressType == .tvRemoteFourColors {
                    return "Four Colors"
                }
            }
            return nil
        }
    }
}
