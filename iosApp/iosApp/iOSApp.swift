import SwiftUI
import Shared

@main
struct iOSApp: App {
    init() {
        IosSpeechBridgeHolder.shared.bridge = SherpaOnnxSpeechEngine()
    }

    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}
