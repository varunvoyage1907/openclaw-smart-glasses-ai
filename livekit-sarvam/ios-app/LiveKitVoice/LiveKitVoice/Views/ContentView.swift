import SwiftUI

struct ContentView: View {
    @Environment(\.liveKitURL) var liveKitURL
    @Environment(\.liveKitAPIKey) var liveKitAPIKey
    @Environment(\.liveKitAPISecret) var liveKitAPISecret
    
    @StateObject private var session: VoiceSession
    
    init() {
        // Initialize with default values, will be updated from environment
        _session = StateObject(wrappedValue: VoiceSession(
            serverURL: "ws://76.13.247.120:7880",
            apiKey: "devkey",
            apiSecret: "secret"
        ))
    }
    
    var body: some View {
        VoiceCallView(session: session)
    }
}

struct VoiceCallView: View {
    @ObservedObject var session: VoiceSession
    @State private var callDuration: TimeInterval = 0
    @State private var timer: Timer?
    
    var body: some View {
        ZStack {
            // Background gradient
            LinearGradient(
                gradient: Gradient(colors: [Color(hex: "1A1A2E"), Color(hex: "16213E")]),
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea()
            
            VStack(spacing: 0) {
                // Header
                headerView
                
                Spacer()
                
                // Status and duration
                statusView
                
                Spacer()
                
                // Waveform visualization
                waveformView
                
                Spacer()
                
                // Transcript section
                transcriptSection
                
                Spacer()
                
                // Call button
                callButtonSection
                
                Spacer()
                    .frame(height: 40)
            }
        }
    }
    
    // MARK: - Header
    
    private var headerView: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text("LiveKit Voice")
                    .font(.title2)
                    .fontWeight(.bold)
                    .foregroundColor(.white)
                
                HStack(spacing: 8) {
                    Circle()
                        .fill(session.isConnected ? Color.green : Color.gray)
                        .frame(width: 8, height: 8)
                    
                    Text(session.connectionState.displayText)
                        .font(.caption)
                        .foregroundColor(.gray)
                }
            }
            
            Spacer()
            
            // Microphone indicator
            if session.isConnected {
                Image(systemName: session.isMicrophoneEnabled ? "mic.fill" : "mic.slash.fill")
                    .font(.title2)
                    .foregroundColor(session.isMicrophoneEnabled ? .green : .red)
                    .onTapGesture {
                        Task {
                            await session.toggleMicrophone()
                        }
                    }
            }
        }
        .padding(.horizontal, 24)
        .padding(.top, 20)
    }
    
    // MARK: - Status View
    
    private var statusView: some View {
        VStack(spacing: 16) {
            if session.isConnected {
                Text(formatDuration(callDuration))
                    .font(.system(size: 48, weight: .light, design: .monospaced))
                    .foregroundColor(.white)
            }
            
            Text(statusMessage)
                .font(.headline)
                .foregroundColor(.white.opacity(0.8))
                .multilineTextAlignment(.center)
                .padding(.horizontal)
        }
    }
    
    private var statusMessage: String {
        if session.isAgentSpeaking {
            return "AI Speaking..."
        } else if session.isUserSpeaking {
            return "Listening..."
        } else if session.isConnected {
            return "Ready - Speak now"
        } else {
            return "Tap to start call"
        }
    }
    
    // MARK: - Waveform
    
    private var waveformView: some View {
        WaveformView(
            audioLevel: session.audioLevel,
            isActive: session.isUserSpeaking || session.isAgentSpeaking,
            color: session.isAgentSpeaking ? .blue : .green
        )
        .frame(height: 100)
        .padding(.horizontal, 40)
    }
    
    // MARK: - Transcript Section
    
    private var transcriptSection: some View {
        VStack(alignment: .leading, spacing: 8) {
            if !session.transcript.isEmpty {
                Text("You:")
                    .font(.caption)
                    .foregroundColor(.gray)
                Text(session.transcript)
                    .font(.body)
                    .foregroundColor(.white)
                    .padding()
                    .background(Color.white.opacity(0.1))
                    .cornerRadius(12)
            }
            
            if !session.agentResponse.isEmpty {
                Text("AI:")
                    .font(.caption)
                    .foregroundColor(.gray)
                Text(session.agentResponse)
                    .font(.body)
                    .foregroundColor(.white)
                    .padding()
                    .background(Color.blue.opacity(0.2))
                    .cornerRadius(12)
            }
        }
        .padding(.horizontal, 24)
        .frame(maxHeight: 200)
    }
    
    // MARK: - Call Button
    
    private var callButtonSection: some View {
        VStack(spacing: 16) {
            Button(action: {
                Task {
                    if session.isConnected {
                        await session.disconnect()
                        stopTimer()
                    } else {
                        await session.connect()
                        startTimer()
                    }
                }
            }) {
                ZStack {
                    Circle()
                        .fill(session.isConnected ? Color.red : Color.green)
                        .frame(width: 80, height: 80)
                    
                    Image(systemName: session.isConnected ? "phone.down.fill" : "phone.fill")
                        .font(.system(size: 32))
                        .foregroundColor(.white)
                }
            }
            
            Text(session.isConnected ? "Tap to end" : "Tap to start")
                .font(.caption)
                .foregroundColor(.gray)
        }
    }
    
    // MARK: - Timer
    
    private func startTimer() {
        callDuration = 0
        timer = Timer.scheduledTimer(withTimeInterval: 1, repeats: true) { _ in
            callDuration += 1
        }
    }
    
    private func stopTimer() {
        timer?.invalidate()
        timer = nil
        callDuration = 0
    }
    
    private func formatDuration(_ duration: TimeInterval) -> String {
        let minutes = Int(duration) / 60
        let seconds = Int(duration) % 60
        return String(format: "%02d:%02d", minutes, seconds)
    }
}

// MARK: - Waveform View

struct WaveformView: View {
    let audioLevel: Float
    let isActive: Bool
    var color: Color = .green
    
    @State private var phase: CGFloat = 0
    
    var body: some View {
        GeometryReader { geometry in
            Canvas { context, size in
                let midY = size.height / 2
                let amplitude = CGFloat(audioLevel) * size.height * 0.4
                
                var path = Path()
                path.move(to: CGPoint(x: 0, y: midY))
                
                for x in stride(from: 0, to: size.width, by: 2) {
                    let relativeX = x / size.width
                    let sine = sin(relativeX * .pi * 4 + phase)
                    let y = midY + (isActive ? sine * amplitude : 0)
                    path.addLine(to: CGPoint(x: x, y: y))
                }
                
                context.stroke(
                    path,
                    with: .color(color),
                    lineWidth: 3
                )
            }
        }
        .onAppear {
            withAnimation(.linear(duration: 1).repeatForever(autoreverses: false)) {
                phase = .pi * 2
            }
        }
    }
}

// MARK: - Color Extension

extension Color {
    init(hex: String) {
        let hex = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
        var int: UInt64 = 0
        Scanner(string: hex).scanHexInt64(&int)
        let a, r, g, b: UInt64
        switch hex.count {
        case 3:
            (a, r, g, b) = (255, (int >> 8) * 17, (int >> 4 & 0xF) * 17, (int & 0xF) * 17)
        case 6:
            (a, r, g, b) = (255, int >> 16, int >> 8 & 0xFF, int & 0xFF)
        case 8:
            (a, r, g, b) = (int >> 24, int >> 16 & 0xFF, int >> 8 & 0xFF, int & 0xFF)
        default:
            (a, r, g, b) = (255, 0, 0, 0)
        }
        self.init(
            .sRGB,
            red: Double(r) / 255,
            green: Double(g) / 255,
            blue: Double(b) / 255,
            opacity: Double(a) / 255
        )
    }
}

#Preview {
    ContentView()
}
