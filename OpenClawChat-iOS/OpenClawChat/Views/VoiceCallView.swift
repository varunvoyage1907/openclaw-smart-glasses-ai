import SwiftUI
import AVFoundation
import AudioToolbox
import Combine

struct VoiceCallView: View {
    @StateObject private var viewModel = VoiceCallViewModel()
    @State private var showSettings = false
    @State private var showGlasses = false
    
    var body: some View {
        ZStack {
            LinearGradient(
                gradient: Gradient(colors: [Color(hex: "1A1A2E"), Color(hex: "16213E")]),
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea()
            
            VStack(spacing: 0) {
                headerView
                connectionStatusBar
                
                Spacer()
                
                statusView
                transcriptView
                
                Spacer()
                
                callControlsView
                    .padding(.bottom, 50)
            }
        }
        .sheet(isPresented: $showSettings) {
            SettingsView()
        }
        .sheet(isPresented: $showGlasses) {
            GlassesView()
        }
        .onAppear {
            viewModel.setup()
        }
    }
    
    private var headerView: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text("Voice Call")
                    .font(.title2)
                    .fontWeight(.bold)
                    .foregroundColor(.white)
                
                Text("Talk to AI")
                    .font(.caption)
                    .foregroundColor(.gray)
            }
            
            Spacer()
            
            Button(action: { showGlasses = true }) {
                Image(systemName: "eyeglasses")
                    .font(.title2)
                    .foregroundColor(viewModel.isGlassesConnected ? .cyan : .gray)
            }
            
            Button(action: { showSettings = true }) {
                Image(systemName: "gearshape.fill")
                    .font(.title2)
                    .foregroundColor(.gray)
            }
        }
        .padding()
    }
    
    private var connectionStatusBar: some View {
        HStack(spacing: 8) {
            Circle()
                .fill(viewModel.isConnected ? Color.green : Color.red)
                .frame(width: 8, height: 8)
            
            Text(viewModel.connectionStatus)
                .font(.caption)
                .foregroundColor(.gray)
            
            Spacer()
            
            // Node pairing status indicator
            if viewModel.isNodePaired {
                HStack(spacing: 4) {
                    Image(systemName: "link.circle.fill")
                        .foregroundColor(.green)
                    Text("Node")
                        .font(.caption2)
                        .foregroundColor(.green)
                }
            }
        }
        .padding(.horizontal)
        .padding(.vertical, 8)
        .background(Color.black.opacity(0.3))
    }
    
    private var statusView: some View {
        VStack(spacing: 16) {
            ZStack {
                if viewModel.isListening || viewModel.isSpeaking {
                    ForEach(0..<3, id: \.self) { index in
                        Circle()
                            .stroke(viewModel.isSpeaking ? Color.green.opacity(0.3) : Color.cyan.opacity(0.3), lineWidth: 2)
                            .frame(width: CGFloat(100 + index * 30), height: CGFloat(100 + index * 30))
                            .scaleEffect(1.1)
                            .animation(
                                .easeInOut(duration: 1.0)
                                .repeatForever(autoreverses: true)
                                .delay(Double(index) * 0.2),
                                value: viewModel.isListening || viewModel.isSpeaking
                            )
                    }
                }
                
                Circle()
                    .fill(
                        viewModel.isSpeaking ? Color.green.opacity(0.3) :
                        viewModel.isListening ? Color.cyan.opacity(0.3) :
                        Color.gray.opacity(0.2)
                    )
                    .frame(width: 100, height: 100)
                
                Image(systemName: viewModel.isSpeaking ? "waveform" : 
                      viewModel.isListening ? "mic.fill" : "mic")
                    .font(.system(size: 40))
                    .foregroundColor(
                        viewModel.isSpeaking ? .green :
                        viewModel.isListening ? .cyan : .gray
                    )
            }
            
            Text(viewModel.statusText)
                .font(.headline)
                .foregroundColor(.white)
            
            if !viewModel.transcript.isEmpty {
                Text(viewModel.transcript)
                    .font(.body)
                    .foregroundColor(.white.opacity(0.8))
                    .padding(.horizontal)
                    .multilineTextAlignment(.center)
            }
            
            if !viewModel.aiResponse.isEmpty {
                Text(viewModel.aiResponse)
                    .font(.body)
                    .foregroundColor(.green.opacity(0.8))
                    .padding(.horizontal)
                    .multilineTextAlignment(.center)
                    .lineLimit(5)
            }
        }
        .padding()
    }
    
    private var transcriptView: some View {
        EmptyView()
    }
    
    private var callControlsView: some View {
        VStack(spacing: 20) {
            // Glasses capture button (only shown when glasses are connected)
            if viewModel.isGlassesConnected {
                Button(action: { viewModel.captureGlassesImage() }) {
                    HStack {
                        if viewModel.isCapturingImage {
                            ProgressView()
                                .progressViewStyle(CircularProgressViewStyle(tint: .white))
                        } else {
                            Image(systemName: "camera.fill")
                        }
                        Text(viewModel.isCapturingImage ? "Capturing..." : "Capture from Glasses")
                    }
                    .font(.headline)
                    .foregroundColor(.white)
                    .padding(.horizontal, 24)
                    .padding(.vertical, 12)
                    .background(viewModel.isCapturingImage ? Color.gray : Color.purple)
                    .cornerRadius(25)
                }
                .disabled(viewModel.isCapturingImage || !viewModel.isInCall)
            }
            
            HStack(spacing: 40) {
                Button(action: { viewModel.toggleMute() }) {
                    VStack(spacing: 8) {
                        Image(systemName: viewModel.isMuted ? "mic.slash.fill" : "mic.fill")
                            .font(.system(size: 24))
                            .foregroundColor(viewModel.isMuted ? .red : .white)
                            .frame(width: 60, height: 60)
                            .background(viewModel.isMuted ? Color.red.opacity(0.2) : Color.white.opacity(0.1))
                            .clipShape(Circle())
                        
                        Text(viewModel.isMuted ? "Unmute" : "Mute")
                            .font(.caption)
                            .foregroundColor(.gray)
                    }
                }
                .disabled(!viewModel.isInCall)
                .opacity(viewModel.isInCall ? 1 : 0.5)
                
                Button(action: { viewModel.toggleCall() }) {
                    Image(systemName: viewModel.isInCall ? "phone.down.fill" : "phone.fill")
                        .font(.system(size: 30))
                        .foregroundColor(.white)
                        .frame(width: 80, height: 80)
                        .background(viewModel.isInCall ? Color.red : Color.green)
                        .clipShape(Circle())
                }
                .disabled(!viewModel.isConnected)
                .opacity(viewModel.isConnected ? 1 : 0.5)
                
                Button(action: { viewModel.toggleSpeaker() }) {
                    VStack(spacing: 8) {
                        Image(systemName: viewModel.isSpeakerOn ? "speaker.wave.3.fill" : "speaker.fill")
                            .font(.system(size: 24))
                            .foregroundColor(viewModel.isSpeakerOn ? .cyan : .white)
                            .frame(width: 60, height: 60)
                            .background(viewModel.isSpeakerOn ? Color.cyan.opacity(0.2) : Color.white.opacity(0.1))
                            .clipShape(Circle())
                        
                        Text(viewModel.isSpeakerOn ? "Speaker" : "Earpiece")
                            .font(.caption)
                            .foregroundColor(.gray)
                    }
                }
                .disabled(!viewModel.isInCall)
                .opacity(viewModel.isInCall ? 1 : 0.5)
            }
        }
    }
}

class VoiceCallViewModel: ObservableObject {
    @Published var isConnected = false
    @Published var isInCall = false
    @Published var isListening = false
    @Published var isSpeaking = false
    @Published var isMuted = false
    @Published var isSpeakerOn = true
    @Published var transcript = ""
    @Published var aiResponse = ""
    @Published var connectionStatus = "Connecting..."
    
    // Glasses state
    @Published var isGlassesConnected = false
    @Published var isCapturingImage = false
    
    // Node pairing status
    @Published var isNodePaired = false
    
    // Tool call tracking (for both VoiceRelay and Node paths)
    private var pendingToolCall: String? = nil
    private var pendingNodeRequestId: String? = nil
    
    // STT reconnection tracking (VoiceRelay handles its own reconnection)
    private var sttReconnectAttempt = 0
    
    // Audio route change handling
    private var routeChangeObserver: NSObjectProtocol?
    private var lastRouteChangeTime: Date = .distantPast
    private var lastOutputPortType: String = ""
    
    // Glasses service
    private let glassesService = GlassesService.shared
    
    // OpenClaw Node service (for direct AI tool calls)
    private let nodeService = OpenClawNodeService.shared
    
    // OpenClaw chat service (for sending manual captures to AI)
    private let openClawService = OpenClawService.shared
    
    var statusText: String {
        if isSpeaking {
            return "AI is speaking..."
        } else if isListening {
            return "Listening..."
        } else if isInCall {
            return "Ready"
        } else {
            return "Press call to start"
        }
    }
    
    private let settings = AppSettings.shared
    
    // Voice Relay for server-side TTS (replaces OpenClaw + TTS)
    private var voiceRelayService: VoiceRelayService?
    
    // STT stays on device
    private var sttService: SarvamSTTService?
    
    func setup() {
        AVAudioApplication.requestRecordPermission { granted in
            print("Microphone permission: \(granted)")
        }
        
        // Create Voice Relay service (will connect when call starts)
        voiceRelayService = VoiceRelayService(serverURL: settings.voiceRelayURL)
        voiceRelayService?.delegate = self
        
        // Start connection immediately - service handles auto-reconnect
        voiceRelayService?.startConnection()
        
        // Listen for audio route changes (AirPods connect/disconnect, speaker toggle)
        setupAudioRouteChangeObserver()
        
        // Setup glasses delegate
        glassesService.delegate = self
        
        // Observe glasses connection state
        glassesService.$isConnected
            .receive(on: DispatchQueue.main)
            .assign(to: &$isGlassesConnected)
        
        // Setup OpenClaw Node service for direct AI tool calls
        setupNodeService()
    }
    
    private func setupNodeService() {
        // Configure node service with OpenClaw server
        nodeService.configure(
            url: settings.openClawURL,
            token: settings.openClawToken
        )
        nodeService.delegate = self
        
        // Observe node pairing state
        nodeService.$isPaired
            .receive(on: DispatchQueue.main)
            .assign(to: &$isNodePaired)
        
        // Update glasses state if already connected
        if glassesService.isConnected {
            print("VoiceCall: Glasses already connected")
            nodeService.enableGlassesCapability(true)
        }
        
        // Start node connection - always has camera capability
        // Capture will succeed/fail based on actual glasses connection state
        nodeService.startConnection()
        print("VoiceCall: OpenClaw Node service configured")
    }
    
    func captureGlassesImage() {
        // FAST PATH: Use pre-validated check
        guard glassesService.isCaptureReady else {
            if !isGlassesConnected {
                print("VoiceCall: Glasses not connected")
            } else {
                print("VoiceCall: Capture not ready, using standard path")
                // Fallback to standard capture
                isCapturingImage = true
                glassesService.captureAIImage()
            }
            return
        }
        
        // OPTIMIZED: Set state and trigger immediately
        isCapturingImage = true
        glassesService.captureAIImageFast()
    }
    
    deinit {
        if let observer = routeChangeObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        // Stop VoiceRelay when view is destroyed
        voiceRelayService?.stopConnection()
        // Stop Node service
        nodeService.stopConnection()
    }
    
    private func setupAudioRouteChangeObserver() {
        routeChangeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            self?.handleAudioRouteChange(notification)
        }
    }
    
    private func handleAudioRouteChange(_ notification: Notification) {
        guard let userInfo = notification.userInfo,
              let reasonValue = userInfo[AVAudioSessionRouteChangeReasonKey] as? UInt,
              let reason = AVAudioSession.RouteChangeReason(rawValue: reasonValue) else {
            return
        }
        
        let route = AVAudioSession.sharedInstance().currentRoute
        let currentPortType = route.outputs.first?.portType.rawValue ?? ""
        let outputName = route.outputs.first?.portName ?? "Unknown"
        
        // Only log significant changes to reduce spam
        if reason == .newDeviceAvailable || reason == .oldDeviceUnavailable {
            print("VoiceCall: Audio device changed - reason: \(reason.rawValue), output: \(outputName)")
        }
        
        // Only handle during an active call
        guard isInCall else { return }
        
        // ONLY handle actual device connection/disconnection
        // Ignore categoryChange (3) and override (4) - these cause infinite loops
        switch reason {
        case .newDeviceAvailable, .oldDeviceUnavailable:
            // Check if the port type actually changed (not just a duplicate notification)
            guard currentPortType != lastOutputPortType else {
                print("VoiceCall: Same device, ignoring duplicate notification")
                return
            }
            
            // Debounce - don't restart if we just restarted within 2 seconds
            let timeSinceLastChange = Date().timeIntervalSince(lastRouteChangeTime)
            guard timeSinceLastChange > 2.0 else {
                print("VoiceCall: Debouncing route change (last change \(String(format: "%.1f", timeSinceLastChange))s ago)")
                return
            }
            
            lastRouteChangeTime = Date()
            lastOutputPortType = currentPortType
            
            print("VoiceCall: Device change detected - restarting STT for \(outputName)")
            restartSTTForRouteChange()
            
        default:
            // Ignore all other reasons (categoryChange, override, routeConfigurationChange, etc.)
            break
        }
    }
    
    private func restartSTTForRouteChange() {
        // Don't restart if AI is speaking - it will restart when AI finishes
        guard !isSpeaking else {
            print("VoiceCall: AI speaking, STT will restart when done")
            return
        }
        
        // The SarvamSTTService now handles audio route changes internally,
        // but we ensure it's listening after route change
        
        // If not listening, start recording
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in
            guard let self = self, self.isInCall, !self.isSpeaking else { return }
            
            // Ensure STT is recording
            self.sttService?.startRecording()
            self.isListening = true
            print("VoiceCall: Ensured STT is listening after device change")
        }
    }
    
    func toggleCall() {
        if isInCall {
            endCall()
        } else {
            startCall()
        }
    }
    
    private func startCall() {
        print("VoiceCall: Starting call")
        
        isInCall = true
        transcript = ""
        aiResponse = ""
        
        // PERFORMANCE: Enable burst mode for fast consecutive captures during call
        if isGlassesConnected {
            glassesService.enableBurstMode()
        }
        
        // Ensure VoiceRelay is connected (will auto-reconnect if not)
        if !isConnected {
            print("VoiceCall: VoiceRelay not connected, ensuring connection...")
            voiceRelayService?.startConnection()
        }
        
        // Setup audio session with speaker
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.defaultToSpeaker, .allowBluetooth])
            try session.setActive(true)
            try session.overrideOutputAudioPort(isSpeakerOn ? .speaker : .none)
            
            // Store initial output port to detect actual device changes later
            let route = session.currentRoute
            lastOutputPortType = route.outputs.first?.portType.rawValue ?? ""
            lastRouteChangeTime = Date()
            
            print("Audio session ready, speaker: \(isSpeakerOn)")
        } catch {
            print("Audio session error: \(error)")
        }
        
        // Setup STT (stays on device)
        sttService = SarvamSTTService(apiKey: settings.sarvamAPIKey)
        sttService?.delegate = self
        sttService?.connect()
    }
    
    private func endCall() {
        print("VoiceCall: Ending call")
        isInCall = false
        isListening = false
        isSpeaking = false
        transcript = ""
        aiResponse = ""
        
        // PERFORMANCE: Disable burst mode
        glassesService.disableBurstMode()
        
        // Stop STT
        sttService?.stopRecording()
        sttService?.disconnect()
        sttService = nil
        
        // Stop any playing audio
        voiceRelayService?.stopAudio()
    }
    
    func toggleMute() {
        isMuted.toggle()
        print("VoiceCall: Mute toggled - \(isMuted)")
    }
    
    func toggleSpeaker() {
        isSpeakerOn.toggle()
        
        // Mark that we're intentionally changing the route - ignore notifications for 2 seconds
        lastRouteChangeTime = Date()
        
        do {
            let session = AVAudioSession.sharedInstance()
            try session.overrideOutputAudioPort(isSpeakerOn ? .speaker : .none)
            
            // Update stored port type
            let route = session.currentRoute
            lastOutputPortType = route.outputs.first?.portType.rawValue ?? ""
            
            print("Speaker toggled: \(isSpeakerOn ? "Speaker" : "Earpiece")")
        } catch {
            print("Speaker toggle error: \(error)")
        }
    }
}

// MARK: - Voice Relay Delegate
extension VoiceCallViewModel: VoiceRelayDelegate {
    func voiceRelayDidConnect() {
        DispatchQueue.main.async {
            self.isConnected = true
            self.connectionStatus = "Connected"
            print("VoiceCall: Voice Relay connected")
        }
    }
    
    func voiceRelayDidDisconnect(error: Error?) {
        DispatchQueue.main.async {
            self.isConnected = false
            self.connectionStatus = "Reconnecting..."
            print("VoiceCall: Voice Relay disconnected - service will auto-reconnect")
            // VoiceRelay handles auto-reconnection internally
        }
    }
    
    func voiceRelayDidReceiveText(_ text: String, delta: String, isComplete: Bool) {
        DispatchQueue.main.async {
            if !text.isEmpty {
                self.aiResponse = text
            }
        }
    }
    
    func voiceRelayDidStartSpeaking() {
        DispatchQueue.main.async {
            self.isSpeaking = true
            self.isListening = false
            // Pause STT while AI speaks (echo prevention)
            // Will resume when TEXT response is complete (not audio)
            self.sttService?.pauseRecording()
            print("VoiceCall: AI speaking - STT paused")
        }
    }
    
    func voiceRelayDidFinishSpeaking() {
        DispatchQueue.main.async {
            self.isSpeaking = false
            // Audio playback finished - just update UI state
            // STT was already resumed on text response complete
            print("VoiceCall: AI audio playback finished")
        }
    }
    
    func voiceRelayTextResponseComplete() {
        DispatchQueue.main.async {
            // TEXT response is complete - unmute STT now
            // Audio may still be playing, but user can start speaking
            // This allows user to interrupt or continue conversation
            if self.isInCall {
                self.sttService?.resumeRecording()
                self.isListening = true
            }
            print("VoiceCall: Text response complete - STT resumed (audio may still play)")
        }
    }
    
    func voiceRelayDidEncounterError(_ error: Error) {
        print("VoiceCall: Voice Relay error - \(error)")
    }
    
    func voiceRelayDidRequestToolCall(_ toolName: String, parameters: [String: Any]) {
        print("VoiceCall: AI requested tool call - \(toolName)")
        
        DispatchQueue.main.async {
            switch toolName {
            case "capture_glasses_image":
                // AI wants to capture an image from glasses
                if self.isGlassesConnected {
                    print("VoiceCall: Executing capture_glasses_image tool")
                    self.transcript = "[AI is capturing image from glasses...]"
                    self.pendingToolCall = toolName
                    self.isCapturingImage = true
                    // Use fast path if ready, otherwise standard
                    if self.glassesService.isCaptureReady {
                        self.glassesService.captureAIImageFast()
                    } else {
                        self.glassesService.captureAIImage()
                    }
                } else {
                    // Glasses not connected - send error result
                    print("VoiceCall: Tool call failed - glasses not connected")
                    self.voiceRelayService?.sendToolResult(toolName, result: [
                        "success": false,
                        "error": "Smart glasses are not connected. Please connect the glasses first."
                    ], success: false)
                }
                
            default:
                print("VoiceCall: Unknown tool requested - \(toolName)")
                self.voiceRelayService?.sendToolResult(toolName, result: [
                    "success": false,
                    "error": "Unknown tool: \(toolName)"
                ], success: false)
            }
        }
    }
}

// MARK: - STT Delegate
extension VoiceCallViewModel: SarvamSTTDelegate {
    func sttDidConnect() {
        print("VoiceCall: STT connected - starting listening")
        sttReconnectAttempt = 0
        DispatchQueue.main.async {
            if self.isInCall && !self.isSpeaking {
                self.sttService?.startRecording()
                self.isListening = true
            }
        }
    }
    
    func sttDidDisconnect(error: Error?) {
        print("VoiceCall: STT disconnected - \(error?.localizedDescription ?? "no error")")
        DispatchQueue.main.async {
            self.isListening = false
            
            // Always reconnect if in a call - STT should never stay disconnected
            if self.isInCall && !self.isSpeaking {
                let attempt = self.sttReconnectAttempt
                self.sttReconnectAttempt += 1
                
                // Use faster reconnection - 1s, 1s, 2s, 3s, 5s
                let delays: [Double] = [1.0, 1.0, 2.0, 3.0, 5.0]
                let delay = attempt < delays.count ? delays[attempt] : 5.0
                
                if attempt >= 10 {
                    print("VoiceCall: STT reconnect attempt \(attempt + 1) - resetting counter")
                    self.sttReconnectAttempt = 0
                }
                
                print("VoiceCall: STT reconnecting in \(delay)s (attempt \(attempt + 1))")
                
                DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
                    guard let self = self, self.isInCall else { return }
                    
                    // Create new STT service if nil
                    if self.sttService == nil {
                        self.sttService = SarvamSTTService(apiKey: self.settings.sarvamAPIKey)
                        self.sttService?.delegate = self
                    }
                    
                    self.sttService?.connect()
                }
            }
        }
    }
    
    func sttDidReceiveTranscript(_ text: String) {
        // Ignore while AI speaking (echo prevention)
        guard !isSpeaking else {
            print("VoiceCall: Ignoring (AI speaking): \(text)")
            return
        }
        
        guard !isMuted else {
            print("VoiceCall: Ignoring (muted): \(text)")
            return
        }
        
        DispatchQueue.main.async {
            print("VoiceCall: >>> Sending to server: \(text)")
            self.transcript = text
            self.aiResponse = ""
            
            // Beep to confirm
            AudioServicesPlaySystemSound(1113)
            
            // Send transcript to Voice Relay server
            // Server will: forward to OpenClaw -> get response -> TTS -> stream audio back
            self.voiceRelayService?.sendTranscript(text)
        }
    }
    
    func sttDidStartListening() {
        print("VoiceCall: Listening...")
        DispatchQueue.main.async {
            self.isListening = true
        }
    }
    
    func sttDidDetectSpeechStart() {
        print("VoiceCall: User speaking...")
        DispatchQueue.main.async {
            // Don't clear transcript - let it accumulate for live display
            
            // Interrupt AI if speaking (barge-in)
            if self.isSpeaking {
                self.voiceRelayService?.sendInterrupt()
            }
        }
    }
    
    func sttDidDetectSpeechEnd() {
        print("VoiceCall: User stopped speaking")
    }
    
    func sttDidReceivePartialTranscript(_ text: String) {
        // Show live transcript as user speaks
        DispatchQueue.main.async {
            self.transcript = text
        }
    }
}

// MARK: - Glasses Service Delegate
extension VoiceCallViewModel: GlassesServiceDelegate {
    
    func glassesDidConnect() {
        print("VoiceCall: Glasses connected - enabling camera capability")
        
        DispatchQueue.main.async {
            // Enable camera capability on the Node service
            // This tells OpenClaw that we can handle camera.snap commands
            self.nodeService.enableGlassesCapability(true)
            
            // Also notify VoiceRelay server (backup path)
            self.voiceRelayService?.sendGlassesStatus(connected: true)
        }
    }
    
    func glassesDidDisconnect() {
        print("VoiceCall: Glasses disconnected - disabling camera capability")
        DispatchQueue.main.async {
            self.isCapturingImage = false
            
            // Disable camera capability on the Node service
            self.nodeService.enableGlassesCapability(false)
            
            // Also notify VoiceRelay server (backup path)
            self.voiceRelayService?.sendGlassesStatus(connected: false)
        }
    }
    
    func glassesDidReceiveImage(_ imageData: Data) {
        // OPTIMIZATION: GlassesService already validated the image
        // Skip redundant UIImage creation - send immediately
        
        // Update state immediately (we're already on main queue from GlassesService)
        self.isCapturingImage = false
        
        // FAST PATH: Determine route and send immediately
        // Get dimensions in background only if needed for Node response
        
        if let requestId = self.pendingNodeRequestId {
            // NODE REQUEST: Need dimensions - get them fast
            // Use background queue to not block, but send ASAP
            DispatchQueue.global(qos: .userInteractive).async {
                // Quick dimension extraction (faster than full UIImage decode)
                let (width, height) = self.extractImageDimensions(imageData) ?? (512, 288)
                
                DispatchQueue.main.async {
                    self.nodeService.respondToCameraSnap(
                        requestId: requestId,
                        imageData: imageData,
                        width: width,
                        height: height
                    )
                    self.pendingNodeRequestId = nil
                    self.transcript = "[Image sent to AI]"
                }
            }
        }
        else if self.pendingToolCall == "capture_glasses_image" {
            // VOICERELAY: Send immediately with estimated dimensions
            DispatchQueue.global(qos: .userInteractive).async {
                let (width, height) = self.extractImageDimensions(imageData) ?? (512, 288)
                let base64 = imageData.base64EncodedString()
                
                DispatchQueue.main.async {
                    self.voiceRelayService?.sendToolResult("capture_glasses_image", result: [
                        "success": true,
                        "image_data": base64,
                        "width": width,
                        "height": height
                    ])
                    self.pendingToolCall = nil
                    self.transcript = "[Image sent to AI]"
                }
            }
        } 
        else {
            // MANUAL CAPTURE: Send immediately - no dimensions needed
            self.openClawService.sendMessageWithImage(
                "Here's what I see through my smart glasses. What do you see?",
                imageData: imageData,
                mimeType: "image/jpeg",
                fileName: "glasses-capture.jpg"
            )
            self.transcript = "[Image sent to AI]"
        }
    }
    
    /// Fast image dimension extraction without full decode
    private func extractImageDimensions(_ data: Data) -> (Int, Int)? {
        // Try JPEG SOF marker first (most common)
        if data.count > 2 && data[0] == 0xFF && data[1] == 0xD8 {
            return extractJPEGDimensions(data)
        }
        // Try PNG IHDR
        if data.count > 24 && data[0] == 0x89 && data[1] == 0x50 {
            return extractPNGDimensions(data)
        }
        // Fallback: use UIImage (slower)
        if let image = UIImage(data: data) {
            return (Int(image.size.width), Int(image.size.height))
        }
        return nil
    }
    
    private func extractJPEGDimensions(_ data: Data) -> (Int, Int)? {
        var offset = 2
        while offset < data.count - 8 {
            if data[offset] != 0xFF { break }
            let marker = data[offset + 1]
            
            // SOF markers contain dimensions
            if marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC {
                let height = Int(data[offset + 5]) << 8 | Int(data[offset + 6])
                let width = Int(data[offset + 7]) << 8 | Int(data[offset + 8])
                return (width, height)
            }
            
            // Skip to next marker
            let length = Int(data[offset + 2]) << 8 | Int(data[offset + 3])
            offset += 2 + length
        }
        return nil
    }
    
    private func extractPNGDimensions(_ data: Data) -> (Int, Int)? {
        // PNG IHDR is at offset 16-23 (width at 16, height at 20)
        guard data.count >= 24 else { return nil }
        let width = Int(data[16]) << 24 | Int(data[17]) << 16 | Int(data[18]) << 8 | Int(data[19])
        let height = Int(data[20]) << 24 | Int(data[21]) << 16 | Int(data[22]) << 8 | Int(data[23])
        return (width, height)
    }
    
    func glassesDidFailWithError(_ error: GlassesError) {
        print("VoiceCall: Glasses error - \(error.localizedDescription)")
        DispatchQueue.main.async {
            self.isCapturingImage = false
            
            // Check if this was a NODE request
            if let requestId = self.pendingNodeRequestId {
                self.nodeService.respondToCameraSnapError(requestId: requestId, error: error.localizedDescription)
                self.pendingNodeRequestId = nil
            }
            // Check if this was a VoiceRelay tool call
            else if self.pendingToolCall == "capture_glasses_image" {
                self.voiceRelayService?.sendToolResult("capture_glasses_image", result: [
                    "success": false,
                    "error": error.localizedDescription
                ], success: false)
                self.pendingToolCall = nil
            }
        }
    }
    
    func glassesDidUpdateBattery(level: Int, isCharging: Bool) {
        // Glasses battery update - could show in UI if needed
    }
    
    func glassesDidDiscoverDevices(_ devices: [GlassesDevice]) {
        // Discovery handled in GlassesView
    }
    
    func glassesConnectionStateChanged(_ state: GlassesConnectionState) {
        // State changes handled via @Published binding
    }
}

// MARK: - OpenClaw Node Delegate
extension VoiceCallViewModel: OpenClawNodeDelegate {
    
    func nodeDidConnect() {
        print("VoiceCall: OpenClaw Node connected and paired!")
        DispatchQueue.main.async {
            // If glasses are already connected, enable the capability
            if self.isGlassesConnected {
                self.nodeService.enableGlassesCapability(true)
            }
        }
    }
    
    func nodeDidDisconnect(error: Error?) {
        print("VoiceCall: OpenClaw Node disconnected: \(error?.localizedDescription ?? "no error")")
    }
    
    func nodeDidReceiveCameraSnapRequest(requestId: String, params: CameraSnapParams) {
        print("VoiceCall: *** OpenClaw AI requested camera.snap! ***")
        print("VoiceCall: Request ID: \(requestId), facing: \(params.facing), quality: \(params.quality)")
        
        DispatchQueue.main.async {
            // Store the request ID for the response
            self.pendingNodeRequestId = requestId
            
            // Check if glasses are connected
            guard self.isGlassesConnected else {
                print("VoiceCall: Glasses not connected - sending error response")
                self.nodeService.respondToCameraSnapError(
                    requestId: requestId,
                    error: "Smart glasses are not connected"
                )
                self.pendingNodeRequestId = nil
                return
            }
            
            // Trigger the capture - use fast path if ready
            print("VoiceCall: Triggering glasses capture...")
            self.transcript = "[AI requested photo - capturing from glasses...]"
            self.isCapturingImage = true
            if self.glassesService.isCaptureReady {
                self.glassesService.captureAIImageFast()
            } else {
                self.glassesService.captureAIImage()
            }
        }
    }
    
    func nodeDidFailPairing(error: String) {
        print("VoiceCall: Node pairing failed: \(error)")
        
        // If pairing required, show instructions
        if error.contains("NOT_PAIRED") || error.contains("PAIR") {
            print("VoiceCall: ⚠️ PAIRING REQUIRED")
            print("VoiceCall: Device needs approval from OpenClaw admin")
            print("VoiceCall: Run 'openclaw devices approve' on the server")
            
            DispatchQueue.main.async {
                self.transcript = "[Node pairing required - waiting for admin approval]"
            }
        }
    }
}


struct VoiceCallView_Previews: PreviewProvider {
    static var previews: some View {
        VoiceCallView()
    }
}
