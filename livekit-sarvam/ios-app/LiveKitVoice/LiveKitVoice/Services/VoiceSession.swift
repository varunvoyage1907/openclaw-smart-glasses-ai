import Foundation
import LiveKit
import Combine
import AVFoundation

/// Manages the LiveKit voice session for real-time voice AI
@MainActor
class VoiceSession: ObservableObject {
    
    // MARK: - Published Properties
    
    @Published var connectionState: ConnectionState = .disconnected
    @Published var isConnected: Bool = false
    @Published var isMicrophoneEnabled: Bool = false
    @Published var isAgentSpeaking: Bool = false
    @Published var isUserSpeaking: Bool = false
    @Published var audioLevel: Float = 0
    @Published var transcript: String = ""
    @Published var agentResponse: String = ""
    @Published var errorMessage: String?
    
    // MARK: - Private Properties
    
    private var room: Room?
    private var cancellables = Set<AnyCancellable>()
    
    private let serverURL: String
    private let apiKey: String
    private let apiSecret: String
    
    // MARK: - Initialization
    
    init(serverURL: String, apiKey: String, apiSecret: String) {
        self.serverURL = serverURL
        self.apiKey = apiKey
        self.apiSecret = apiSecret
    }
    
    // MARK: - Public Methods
    
    /// Connect to a voice session
    func connect(roomName: String = "voice-room") async {
        do {
            connectionState = .connecting
            
            // Configure audio session for voice chat
            try configureAudioSession()
            
            // Generate token
            let participantId = "ios-user-\(UUID().uuidString.prefix(8))"
            let token = TokenService.shared.generateToken(
                apiKey: apiKey,
                apiSecret: apiSecret,
                roomName: roomName,
                participantIdentity: participantId,
                participantName: "iOS User"
            )
            
            // Create room with options
            let roomOptions = RoomOptions(
                defaultCameraCaptureOptions: CameraCaptureOptions(),
                defaultAudioCaptureOptions: AudioCaptureOptions(
                    echoCancellation: true,
                    noiseSuppression: true,
                    autoGainControl: true
                ),
                defaultVideoPublishOptions: VideoPublishOptions(),
                defaultAudioPublishOptions: AudioPublishOptions(
                    dtx: true
                ),
                adaptiveStream: true,
                dynacast: true
            )
            
            room = Room(delegate: self, options: roomOptions)
            
            // Connect to the room
            try await room?.connect(url: serverURL, token: token)
            
            // Enable microphone
            try await room?.localParticipant.setMicrophone(enabled: true)
            
            connectionState = .connected
            isConnected = true
            isMicrophoneEnabled = true
            
            print("VoiceSession: Connected to room \(roomName)")
            
        } catch {
            connectionState = .error(error.localizedDescription)
            errorMessage = error.localizedDescription
            print("VoiceSession: Connection error - \(error)")
        }
    }
    
    /// Disconnect from the session
    func disconnect() async {
        await room?.disconnect()
        room = nil
        
        connectionState = .disconnected
        isConnected = false
        isMicrophoneEnabled = false
        isAgentSpeaking = false
        isUserSpeaking = false
        
        print("VoiceSession: Disconnected")
    }
    
    /// Toggle microphone
    func toggleMicrophone() async {
        guard let room = room else { return }
        
        do {
            let newState = !isMicrophoneEnabled
            try await room.localParticipant.setMicrophone(enabled: newState)
            isMicrophoneEnabled = newState
        } catch {
            print("VoiceSession: Failed to toggle microphone - \(error)")
        }
    }
    
    // MARK: - Private Methods
    
    private func configureAudioSession() throws {
        let session = AVAudioSession.sharedInstance()
        
        // Use voice chat mode for echo cancellation
        try session.setCategory(
            .playAndRecord,
            mode: .voiceChat,
            options: [.allowBluetooth, .allowBluetoothA2DP, .defaultToSpeaker]
        )
        
        try session.setActive(true)
        
        print("VoiceSession: Audio session configured")
    }
}

// MARK: - RoomDelegate

extension VoiceSession: RoomDelegate {
    
    nonisolated func room(_ room: Room, didUpdateConnectionState connectionState: ConnectionState, from oldValue: ConnectionState) {
        Task { @MainActor in
            self.connectionState = connectionState
            self.isConnected = connectionState == .connected
            
            print("VoiceSession: Connection state changed to \(connectionState)")
        }
    }
    
    nonisolated func room(_ room: Room, participant: RemoteParticipant, didSubscribeTrack publication: RemoteTrackPublication) {
        Task { @MainActor in
            print("VoiceSession: Subscribed to track from \(participant.identity ?? "unknown")")
            
            // Check if this is the agent's audio track
            if publication.kind == .audio {
                print("VoiceSession: Agent audio track subscribed")
            }
        }
    }
    
    nonisolated func room(_ room: Room, participant: RemoteParticipant, didUnsubscribeTrack publication: RemoteTrackPublication) {
        Task { @MainActor in
            print("VoiceSession: Unsubscribed from track")
        }
    }
    
    nonisolated func room(_ room: Room, participant: Participant, trackPublication: TrackPublication, didUpdateIsMuted isMuted: Bool) {
        Task { @MainActor in
            print("VoiceSession: Track mute state changed - \(isMuted)")
        }
    }
    
    nonisolated func room(_ room: Room, participant: RemoteParticipant?, didReceiveData data: Data, forTopic topic: String) {
        Task { @MainActor in
            // Handle data messages (transcripts, etc.)
            if let message = String(data: data, encoding: .utf8) {
                print("VoiceSession: Received data - \(message)")
                
                // Parse transcript or response messages
                if let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] {
                    if let transcript = json["transcript"] as? String {
                        self.transcript = transcript
                    }
                    if let response = json["response"] as? String {
                        self.agentResponse = response
                    }
                }
            }
        }
    }
    
    nonisolated func room(_ room: Room, participantDidJoin participant: RemoteParticipant) {
        Task { @MainActor in
            print("VoiceSession: Participant joined - \(participant.identity ?? "unknown")")
            
            // Check if this is the agent
            if participant.identity?.contains("agent") == true {
                print("VoiceSession: Agent joined the room")
            }
        }
    }
    
    nonisolated func room(_ room: Room, participantDidLeave participant: RemoteParticipant) {
        Task { @MainActor in
            print("VoiceSession: Participant left - \(participant.identity ?? "unknown")")
        }
    }
    
    nonisolated func room(_ room: Room, participant: Participant, didUpdateSpeakingStatus isSpeaking: Bool) {
        Task { @MainActor in
            if participant is LocalParticipant {
                self.isUserSpeaking = isSpeaking
            } else {
                self.isAgentSpeaking = isSpeaking
            }
        }
    }
}

// MARK: - Connection State

enum ConnectionState: Equatable {
    case disconnected
    case connecting
    case connected
    case reconnecting
    case error(String)
    
    var displayText: String {
        switch self {
        case .disconnected: return "Disconnected"
        case .connecting: return "Connecting..."
        case .connected: return "Connected"
        case .reconnecting: return "Reconnecting..."
        case .error(let msg): return "Error: \(msg)"
        }
    }
    
    var isConnected: Bool {
        if case .connected = self { return true }
        return false
    }
}
