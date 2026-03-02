import SwiftUI

struct SettingsView: View {
    @Environment(\.dismiss) private var dismiss
    @ObservedObject private var settings = AppSettings.shared
    
    var body: some View {
        NavigationView {
            Form {
                openClawSection
                sarvamSection
                sessionSection
                aboutSection
            }
            .navigationTitle("Settings")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .navigationBarTrailing) {
                    Button("Done") {
                        dismiss()
                    }
                }
            }
        }
    }
    
    private var openClawSection: some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                Text("Server URL (Text Chat)")
                    .font(.caption)
                    .foregroundColor(.gray)
                TextField("http://example.com:port", text: $settings.openClawURL)
                    .textFieldStyle(.roundedBorder)
                    .autocapitalization(.none)
                    .disableAutocorrection(true)
            }
            
            VStack(alignment: .leading, spacing: 8) {
                Text("Auth Token")
                    .font(.caption)
                    .foregroundColor(.gray)
                SecureField("Enter token", text: $settings.openClawToken)
                    .textFieldStyle(.roundedBorder)
            }
            
            VStack(alignment: .leading, spacing: 8) {
                Text("Voice Relay URL (Voice Calls)")
                    .font(.caption)
                    .foregroundColor(.gray)
                TextField("ws://example.com:port", text: $settings.voiceRelayURL)
                    .textFieldStyle(.roundedBorder)
                    .autocapitalization(.none)
                    .disableAutocorrection(true)
            }
        } header: {
            Text("Server Connection")
        } footer: {
            Text("OpenClaw for text chat, Voice Relay for voice calls (with server-side TTS)")
        }
    }
    
    private var sarvamSection: some View {
        Section {
            VStack(alignment: .leading, spacing: 8) {
                Text("API Key (for Speech-to-Text)")
                    .font(.caption)
                    .foregroundColor(.gray)
                SecureField("Enter Sarvam API key", text: $settings.sarvamAPIKey)
                    .textFieldStyle(.roundedBorder)
            }
        } header: {
            Text("Speech Recognition (Sarvam AI)")
        } footer: {
            Text("Used for speech-to-text on device. Text-to-speech runs on server.")
        }
    }
    
    private var sessionSection: some View {
        Section {
            HStack {
                Text("Session ID")
                Spacer()
                Text(SharedSessionManager.shared.sessionId.prefix(8) + "...")
                    .font(.caption)
                    .foregroundColor(.gray)
            }
            
            Button("New Session") {
                SharedSessionManager.shared.resetSession()
            }
            .foregroundColor(.cyan)
        } header: {
            Text("Chat Session")
        } footer: {
            Text("Your session ID is used to maintain conversation context across app restarts")
        }
    }
    
    private var aboutSection: some View {
        Section {
            HStack {
                Text("Version")
                Spacer()
                Text("1.0.0")
                    .foregroundColor(.gray)
            }
            
            Button("Reset to Defaults") {
                settings.reset()
            }
            .foregroundColor(.red)
        } header: {
            Text("About")
        }
    }
}

struct SettingsView_Previews: PreviewProvider {
    static var previews: some View {
        SettingsView()
    }
}
