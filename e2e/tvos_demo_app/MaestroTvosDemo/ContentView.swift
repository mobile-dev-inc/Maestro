import SwiftUI

struct ContentView: View {
    @ObservedObject var model: DemoAppModel

    var body: some View {
        NavigationStack {
            VStack(spacing: 32) {
                VStack(spacing: 12) {
                    Text("Maestro tvOS Demo")
                        .font(.largeTitle)
                        .bold()
                    Text("DeepLink: \(model.lastDeepLink)")
                        .font(.headline)
                        .foregroundStyle(.secondary)
                        .accessibilityIdentifier("deeplink-status")
                }

                VStack(spacing: 20) {
                    NavigationLink("Navigation Grid") {
                        NavigationGridView(model: model)
                    }
                    NavigationLink("Text Input") {
                        TextInputView(model: model)
                    }
                    NavigationLink("Remote Events") {
                        RemoteEventsView(model: model)
                    }
                }
                .frame(maxWidth: 500)
            }
            .padding(48)
        }
    }
}

struct NavigationGridView: View {
    @ObservedObject var model: DemoAppModel
    @State private var selectedItem: String = "none"

    var body: some View {
        VStack(spacing: 32) {
            Text("Navigation Grid")
                .font(.title2)
                .bold()
            Text("Selected: \(selectedItem)")
                .font(.headline)
                .accessibilityIdentifier("selected-item")
            Text("DeepLink: \(model.lastDeepLink)")
                .font(.subheadline)
                .foregroundStyle(.secondary)

            Grid(horizontalSpacing: 32, verticalSpacing: 32) {
                GridRow {
                    Button("Top Left") { selectedItem = "Top Left" }
                    Button("Top Right") { selectedItem = "Top Right" }
                }
                GridRow {
                    Button("Bottom Left") { selectedItem = "Bottom Left" }
                    Button("Bottom Right") { selectedItem = "Bottom Right" }
                }
            }
        }
        .padding(48)
    }
}

struct TextInputView: View {
    @ObservedObject var model: DemoAppModel
    @State private var text: String = ""

    var body: some View {
        VStack(spacing: 32) {
            Text("Text Input")
                .font(.title2)
                .bold()
            Text("Typed: \(text)")
                .font(.headline)
                .accessibilityIdentifier("typed-output")
            Text("DeepLink: \(model.lastDeepLink)")
                .font(.subheadline)
                .foregroundStyle(.secondary)

            TextField("Enter text", text: $text)
                .frame(maxWidth: 600)
        }
        .padding(48)
    }
}

struct RemoteEventsView: View {
    @ObservedObject var model: DemoAppModel
    @State private var lastEvent: String = "none"
    @State private var pressCount: Int = 0

    var body: some View {
        VStack(spacing: 28) {
            Text("Remote Events")
                .font(.title2)
                .bold()
            Text("Last Event: \(lastEvent)")
                .font(.title3)
                .accessibilityIdentifier("last-remote-event")
            Text("Press Count: \(pressCount)")
                .font(.headline)
                .foregroundStyle(.secondary)
                .accessibilityIdentifier("remote-press-count")
            Text("DeepLink: \(model.lastDeepLink)")
                .font(.subheadline)
                .foregroundStyle(.secondary)

            RemoteEventPad { eventName in
                lastEvent = eventName
                pressCount += 1
            }
            .frame(width: 520, height: 140)
        }
        .padding(48)
    }
}
