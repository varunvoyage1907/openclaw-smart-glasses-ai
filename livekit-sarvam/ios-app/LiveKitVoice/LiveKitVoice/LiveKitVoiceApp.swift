import SwiftUI
import LiveKit

@main
struct LiveKitVoiceApp: App {
    var body: some Scene {
        WindowGroup {
            ContentView()
                .environment(\.liveKitURL, "ws://76.13.247.120:7880")
                .environment(\.liveKitAPIKey, "devkey")
                .environment(\.liveKitAPISecret, "secret")
        }
    }
}

// Note: LiveKit server is running at ws://76.13.247.120:7880
// The agent is automatically dispatched when a participant joins a room

// Environment keys for LiveKit configuration
private struct LiveKitURLKey: EnvironmentKey {
    static let defaultValue: String = ""
}

private struct LiveKitAPIKeyKey: EnvironmentKey {
    static let defaultValue: String = ""
}

private struct LiveKitAPISecretKey: EnvironmentKey {
    static let defaultValue: String = ""
}

extension EnvironmentValues {
    var liveKitURL: String {
        get { self[LiveKitURLKey.self] }
        set { self[LiveKitURLKey.self] = newValue }
    }
    
    var liveKitAPIKey: String {
        get { self[LiveKitAPIKeyKey.self] }
        set { self[LiveKitAPIKeyKey.self] = newValue }
    }
    
    var liveKitAPISecret: String {
        get { self[LiveKitAPISecretKey.self] }
        set { self[LiveKitAPISecretKey.self] = newValue }
    }
}
