import SwiftUI

final class DemoAppModel: ObservableObject {
    @Published var lastDeepLink: String = "none"
}

@main
struct MaestroTvosDemoApp: App {
    @StateObject private var model = DemoAppModel()

    var body: some Scene {
        WindowGroup {
            ContentView(model: model)
                .onOpenURL { url in
                    model.lastDeepLink = url.absoluteString
                }
        }
    }
}
