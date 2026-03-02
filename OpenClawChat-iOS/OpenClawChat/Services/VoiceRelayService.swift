import Foundation
import AVFoundation

/// Voice Relay Service - connects to server-side TTS
/// 
/// BULLETPROOF CONNECTION:
/// - Auto-reconnects on any disconnection
/// - Health check timer to detect dead connections
/// - Aggressive ping/pong for early dead socket detection
/// - Handles all network failure scenarios
/// - Proper cleanup when call ends

protocol VoiceRelayDelegate: AnyObject {
    func voiceRelayDidConnect()
    func voiceRelayDidDisconnect(error: Error?)
    func voiceRelayDidReceiveText(_ text: String, delta: String, isComplete: Bool)
    func voiceRelayDidStartSpeaking()
    func voiceRelayDidFinishSpeaking()
    /// Called when TEXT response is complete (response_end received)
    /// Audio may still be playing - use this to unmute STT early
    func voiceRelayTextResponseComplete()
    func voiceRelayDidEncounterError(_ error: Error)
    /// Called when AI requests a tool call (e.g., capture_glasses_image)
    func voiceRelayDidRequestToolCall(_ toolName: String, parameters: [String: Any])
}

class VoiceRelayService: NSObject {
    
    weak var delegate: VoiceRelayDelegate?
    
    private var webSocket: URLSessionWebSocketTask?
    private var urlSession: URLSession?
    private var serverURL: String = ""
    
    // Connection state
    private var isConnected = false
    private var isConnecting = false
    private var isSpeaking = false
    
    // CRITICAL: Track if we SHOULD be connected (user started call)
    // This determines whether to auto-reconnect after disconnection
    private var shouldBeConnected = false
    
    // PCM Streaming Audio Engine
    private var audioEngine: AVAudioEngine?
    private var playerNode: AVAudioPlayerNode?
    private var mixerFormat: AVAudioFormat?
    
    // Sarvam sends 16-bit signed integer PCM at 24kHz mono
    private let sarvamSampleRate: Double = 24000
    
    // State tracking
    private var hasSentStartEvent = false
    private var responseComplete = false
    private var scheduledBuffers = 0
    private let audioLock = NSLock()
    
    // TIMING: Latency measurement
    private var responseStartTime: Date?
    private var firstAudioReceived = false
    
    // Reconnection - AGGRESSIVE
    private var reconnectAttempts = 0
    private let maxReconnectAttempts = 10
    private var reconnectTimer: Timer?
    
    // Health check - detect dead connections early
    private var healthCheckTimer: Timer?
    private var lastPongTime: Date?
    private var pingsSentWithoutPong = 0
    private let maxMissedPongs = 3
    
    // Ping timer - more frequent for early detection
    private var pingTimer: Timer?
    private let pingInterval: TimeInterval = 15
    
    // Audio route change handling
    private var routeChangeObserver: NSObjectProtocol?
    private var interruptionObserver: NSObjectProtocol?
    
    init(serverURL: String) {
        self.serverURL = serverURL
        super.init()
        setupAudioEngine()
        setupAudioNotifications()
    }
    
    deinit {
        stopAllTimers()
        if let observer = routeChangeObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        if let observer = interruptionObserver {
            NotificationCenter.default.removeObserver(observer)
        }
    }
    
    // MARK: - Audio Notifications
    
    private func setupAudioNotifications() {
        routeChangeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            self?.handleAudioRouteChange(notification)
        }
        
        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            self?.handleAudioInterruption(notification)
        }
    }
    
    private func handleAudioRouteChange(_ notification: Notification) {
        guard let userInfo = notification.userInfo,
              let reasonValue = userInfo[AVAudioSessionRouteChangeReasonKey] as? UInt,
              let reason = AVAudioSession.RouteChangeReason(rawValue: reasonValue) else {
            return
        }
        
        let route = AVAudioSession.sharedInstance().currentRoute
        let outputName = route.outputs.first?.portName ?? "Unknown"
        
        switch reason {
        case .newDeviceAvailable, .oldDeviceUnavailable:
            print("VoiceRelay: Audio route changed to \(outputName) - restarting audio engine")
            restartAudioEngineForRouteChange()
            
        case .categoryChange, .override:
            if audioEngine?.isRunning == false {
                print("VoiceRelay: Audio engine stopped after \(reason.rawValue) - restarting")
                restartAudioEngineForRouteChange()
            }
            
        default:
            break
        }
    }
    
    private func handleAudioInterruption(_ notification: Notification) {
        guard let userInfo = notification.userInfo,
              let typeValue = userInfo[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: typeValue) else {
            return
        }
        
        switch type {
        case .began:
            print("VoiceRelay: Audio interruption began")
            
        case .ended:
            print("VoiceRelay: Audio interruption ended")
            if let optionsValue = userInfo[AVAudioSessionInterruptionOptionKey] as? UInt {
                let options = AVAudioSession.InterruptionOptions(rawValue: optionsValue)
                if options.contains(.shouldResume) {
                    print("VoiceRelay: Resuming audio engine after interruption")
                    restartAudioEngineForRouteChange()
                }
            }
            
        @unknown default:
            break
        }
    }
    
    private func restartAudioEngineForRouteChange() {
        let wasSpeaking = isSpeaking
        
        playerNode?.stop()
        audioEngine?.stop()
        
        audioLock.lock()
        let wasComplete = responseComplete
        scheduledBuffers = 0
        audioLock.unlock()
        
        if wasSpeaking && wasComplete {
            print("VoiceRelay: Route change during playback - finishing speaking")
            finishSpeaking()
        }
        
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.2) { [weak self] in
            guard let self = self else { return }
            self.setupAudioEngine()
            print("VoiceRelay: Audio engine restarted for route change")
        }
    }
    
    // MARK: - Audio Engine Setup
    
    private lazy var sourceFormat: AVAudioFormat = {
        AVAudioFormat(standardFormatWithSampleRate: sarvamSampleRate, channels: 1)!
    }()
    
    private func setupAudioEngine() {
        audioEngine?.stop()
        audioEngine = nil
        playerNode = nil
        
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setActive(true)
            print("VoiceRelay: Audio session activated")
        } catch {
            print("VoiceRelay: Failed to activate audio session - \(error)")
        }
        
        audioEngine = AVAudioEngine()
        playerNode = AVAudioPlayerNode()
        
        guard let engine = audioEngine, let player = playerNode else {
            print("VoiceRelay: Failed to create audio components")
            return
        }
        
        let mixer = engine.mainMixerNode
        mixerFormat = mixer.outputFormat(forBus: 0)
        
        engine.attach(player)
        engine.connect(player, to: mixer, format: sourceFormat)
        
        do {
            try engine.start()
            print("VoiceRelay: Audio engine started (source: 24kHz mono, output: \(Int(mixerFormat?.sampleRate ?? 0))Hz)")
        } catch {
            print("VoiceRelay: Failed to start audio engine - \(error)")
        }
    }
    
    private func ensureEngineRunning() {
        if audioEngine == nil || playerNode == nil {
            print("VoiceRelay: Audio engine is nil, recreating...")
            setupAudioEngine()
            return
        }
        
        if audioEngine?.isRunning == false {
            do {
                let session = AVAudioSession.sharedInstance()
                try session.setActive(true)
                try audioEngine?.start()
                print("VoiceRelay: Audio engine restarted")
                
                if playerNode?.isPlaying == false {
                    playerNode?.play()
                }
            } catch {
                print("VoiceRelay: Failed to restart engine - \(error), recreating...")
                setupAudioEngine()
            }
        }
    }
    
    // MARK: - Connection Management (BULLETPROOF)
    
    /// Start the connection - call this when user starts a call
    /// Will auto-reconnect on any failures until stopConnection() is called
    func startConnection() {
        shouldBeConnected = true
        reconnectAttempts = 0
        connect()
        startHealthCheckTimer()
    }
    
    /// Stop the connection - call this when user ends the call
    /// Will NOT auto-reconnect after this
    func stopConnection() {
        print("VoiceRelay: Stopping connection (user ended call)")
        shouldBeConnected = false
        reconnectAttempts = 0
        stopAllTimers()
        disconnect()
    }
    
    /// Internal connect - handles the actual WebSocket connection
    func connect() {
        // Don't connect if we shouldn't be connected
        guard shouldBeConnected else {
            print("VoiceRelay: Not connecting - shouldBeConnected is false")
            return
        }
        
        guard !isConnected && !isConnecting else {
            print("VoiceRelay: Already connected/connecting")
            return
        }
        
        isConnecting = true
        
        guard let url = URL(string: serverURL) else {
            print("VoiceRelay: Invalid URL")
            isConnecting = false
            scheduleReconnect()
            return
        }
        
        // Ensure audio engine is ready
        if audioEngine == nil || audioEngine?.isRunning == false {
            setupAudioEngine()
        }
        
        // Clean up any existing session
        webSocket?.cancel()
        webSocket = nil
        urlSession?.invalidateAndCancel()
        urlSession = nil
        
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 300
        config.waitsForConnectivity = true
        
        urlSession = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        webSocket = urlSession?.webSocketTask(with: url)
        webSocket?.resume()
        
        print("VoiceRelay: Connecting to \(serverURL) (attempt \(reconnectAttempts + 1))")
    }
    
    /// Internal disconnect - cleans up WebSocket but doesn't change shouldBeConnected
    private func disconnect() {
        print("VoiceRelay: Disconnecting")
        
        stopAllTimers()
        
        webSocket?.cancel(with: .goingAway, reason: nil)
        webSocket = nil
        urlSession?.invalidateAndCancel()
        urlSession = nil
        
        isConnected = false
        isConnecting = false
        isSpeaking = false
        
        playerNode?.stop()
        
        audioLock.lock()
        hasSentStartEvent = false
        responseComplete = false
        scheduledBuffers = 0
        audioLock.unlock()
    }
    
    // MARK: - Reconnection Logic (AGGRESSIVE)
    
    private func scheduleReconnect() {
        guard shouldBeConnected else {
            print("VoiceRelay: Not reconnecting - shouldBeConnected is false")
            return
        }
        
        guard reconnectAttempts < maxReconnectAttempts else {
            print("VoiceRelay: Max reconnect attempts (\(maxReconnectAttempts)) reached, waiting 10s then trying again")
            DispatchQueue.main.asyncAfter(deadline: .now() + 10) { [weak self] in
                guard let self = self, self.shouldBeConnected else { return }
                self.reconnectAttempts = 0
                self.connect()
            }
            return
        }
        
        // Fast reconnection: 0.5s, 1s, 1s, 2s, 2s, 3s, 3s, 5s, 5s, 5s
        let delays = [0.5, 1.0, 1.0, 2.0, 2.0, 3.0, 3.0, 5.0, 5.0, 5.0]
        let delay = delays[min(reconnectAttempts, delays.count - 1)]
        
        print("VoiceRelay: Reconnecting in \(delay)s (attempt \(reconnectAttempts + 1)/\(maxReconnectAttempts))")
        
        reconnectTimer?.invalidate()
        DispatchQueue.main.async { [weak self] in
            self?.reconnectTimer = Timer.scheduledTimer(withTimeInterval: delay, repeats: false) { [weak self] _ in
                guard let self = self, self.shouldBeConnected else { return }
                self.reconnectAttempts += 1
                self.connect()
            }
        }
    }
    
    // MARK: - Health Check (Early Dead Connection Detection)
    
    private func startHealthCheckTimer() {
        healthCheckTimer?.invalidate()
        DispatchQueue.main.async { [weak self] in
            self?.healthCheckTimer = Timer.scheduledTimer(withTimeInterval: 10, repeats: true) { [weak self] _ in
                self?.performHealthCheck()
            }
        }
    }
    
    private func performHealthCheck() {
        guard shouldBeConnected else { return }
        
        // Check if connection is alive
        if !isConnected && !isConnecting {
            print("VoiceRelay: Health check - not connected, reconnecting...")
            scheduleReconnect()
            return
        }
        
        // Check if we've missed too many pongs
        if pingsSentWithoutPong >= maxMissedPongs {
            print("VoiceRelay: Health check - missed \(pingsSentWithoutPong) pongs, connection may be dead")
            handleConnectionDead()
            return
        }
        
        // Check websocket state
        if webSocket == nil && isConnected {
            print("VoiceRelay: Health check - webSocket is nil but isConnected=true, fixing...")
            isConnected = false
            scheduleReconnect()
        }
    }
    
    private func handleConnectionDead() {
        print("VoiceRelay: Connection appears dead, forcing reconnect...")
        isConnected = false
        isConnecting = false
        pingsSentWithoutPong = 0
        
        webSocket?.cancel()
        webSocket = nil
        
        // IMPORTANT: Reset speaking state if we were mid-response
        // This ensures STT gets unmuted and UI resets
        if isSpeaking {
            print("VoiceRelay: Connection died while speaking - resetting state")
            isSpeaking = false
            playerNode?.stop()
            
            audioLock.lock()
            hasSentStartEvent = false
            responseComplete = false
            scheduledBuffers = 0
            audioLock.unlock()
            
            DispatchQueue.main.async {
                // Call both to ensure STT unmutes and UI resets
                self.delegate?.voiceRelayTextResponseComplete()
                self.delegate?.voiceRelayDidFinishSpeaking()
            }
        }
        
        delegate?.voiceRelayDidDisconnect(error: NSError(domain: "VoiceRelay", code: -1, 
                                                          userInfo: [NSLocalizedDescriptionKey: "Connection timeout"]))
        
        scheduleReconnect()
    }
    
    private func stopAllTimers() {
        pingTimer?.invalidate()
        pingTimer = nil
        healthCheckTimer?.invalidate()
        healthCheckTimer = nil
        reconnectTimer?.invalidate()
        reconnectTimer = nil
    }
    
    // MARK: - Ping/Pong (Connection Heartbeat)
    
    private func startPingTimer() {
        pingTimer?.invalidate()
        lastPongTime = Date()
        pingsSentWithoutPong = 0
        
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.pingTimer = Timer.scheduledTimer(withTimeInterval: self.pingInterval, repeats: true) { [weak self] _ in
                self?.sendPing()
            }
        }
    }
    
    private func sendPing() {
        guard isConnected, webSocket != nil else { return }
        
        pingsSentWithoutPong += 1
        sendJSON(["type": "ping"])
    }
    
    private func handlePong() {
        lastPongTime = Date()
        pingsSentWithoutPong = 0
    }
    
    // MARK: - Messaging
    
    func sendTranscript(_ text: String) {
        guard isConnected, webSocket != nil else {
            print("VoiceRelay: Not connected, cannot send transcript")
            
            // Try to reconnect if we should be connected
            if shouldBeConnected {
                if isConnected && webSocket == nil {
                    print("VoiceRelay: Socket was nil but isConnected was true - reconnecting")
                    isConnected = false
                }
                scheduleReconnect()
            }
            return
        }
        
        let message: [String: Any] = [
            "type": "transcript",
            "text": text
        ]
        
        sendJSON(message)
        print("VoiceRelay: Sent transcript: \(text.prefix(50))...")
    }
    
    /// Send a system message to the AI (for glasses connection notifications, etc.)
    func sendSystemMessage(_ text: String) {
        guard isConnected, webSocket != nil else {
            print("VoiceRelay: Not connected, cannot send system message")
            return
        }
        
        let message: [String: Any] = [
            "type": "system",
            "text": text
        ]
        
        sendJSON(message)
        print("VoiceRelay: Sent system message: \(text)")
    }
    
    /// Notify server about glasses connection status
    func sendGlassesStatus(connected: Bool) {
        guard isConnected, webSocket != nil else {
            print("VoiceRelay: Not connected, cannot send glasses status")
            return
        }
        
        let message: [String: Any] = [
            "type": "glasses_status",
            "connected": connected
        ]
        
        sendJSON(message)
        print("VoiceRelay: Sent glasses status: connected=\(connected)")
    }
    
    /// Send image data to the AI (base64 encoded)
    func sendImage(_ imageData: Data, context: String = "") {
        guard isConnected, webSocket != nil else {
            print("VoiceRelay: Not connected, cannot send image")
            return
        }
        
        let base64Image = imageData.base64EncodedString()
        
        let message: [String: Any] = [
            "type": "image",
            "data": base64Image,
            "context": context
        ]
        
        sendJSON(message)
        print("VoiceRelay: Sent image (\(imageData.count) bytes, context: \(context))")
    }
    
    /// Send tool result back to the AI
    func sendToolResult(_ toolName: String, result: Any, success: Bool = true) {
        guard isConnected, webSocket != nil else {
            print("VoiceRelay: Not connected, cannot send tool result")
            return
        }
        
        let message: [String: Any] = [
            "type": "tool_result",
            "tool": toolName,
            "success": success,
            "result": result
        ]
        
        sendJSON(message)
        print("VoiceRelay: Sent tool result for \(toolName): success=\(success)")
    }
    
    func sendInterrupt() {
        guard isConnected else { return }
        
        stopAudio()
        sendJSON(["type": "interrupt"])
        print("VoiceRelay: Sent interrupt")
    }
    
    func stopAudio() {
        playerNode?.stop()
        
        audioLock.lock()
        hasSentStartEvent = false
        responseComplete = false
        scheduledBuffers = 0
        audioLock.unlock()
        
        if isSpeaking {
            isSpeaking = false
            DispatchQueue.main.async {
                self.delegate?.voiceRelayDidFinishSpeaking()
            }
        }
    }
    
    // MARK: - Private
    
    private func sendJSON(_ dict: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: dict),
              let text = String(data: data, encoding: .utf8) else { return }
        
        webSocket?.send(.string(text)) { [weak self] error in
            if let error = error {
                print("VoiceRelay: Send error - \(error)")
                self?.handleDisconnect(error: error)
            }
        }
    }
    
    private func startReceiving() {
        webSocket?.receive { [weak self] result in
            guard let self = self else { return }
            
            switch result {
            case .success(let message):
                self.handleMessage(message)
                if self.isConnected {
                    self.startReceiving()
                }
                
            case .failure(let error):
                print("VoiceRelay: Receive error - \(error)")
                self.handleDisconnect(error: error)
            }
        }
    }
    
    private func handleMessage(_ message: URLSessionWebSocketTask.Message) {
        switch message {
        case .string(let text):
            guard let data = text.data(using: .utf8),
                  let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let type = json["type"] as? String else { return }
            
            switch type {
            case "ready":
                print("VoiceRelay: Server ready")
                
            case "text":
                let fullText = json["full"] as? String ?? ""
                let delta = json["delta"] as? String ?? ""
                
                DispatchQueue.main.async {
                    self.delegate?.voiceRelayDidReceiveText(fullText, delta: delta, isComplete: false)
                }
                
            case "audio":
                if let audioB64 = json["data"] as? String,
                   let chunk = Data(base64Encoded: audioB64) {
                    handleAudioChunk(chunk)
                }
                
            case "response_start":
                print("VoiceRelay: Response starting")
                
                // INTERRUPT: Stop any currently playing audio from previous response
                if isSpeaking {
                    print("VoiceRelay: Interrupting previous response audio")
                    playerNode?.stop()
                    // Don't call finishSpeaking() - we're starting a new one immediately
                }
                
                isSpeaking = true
                
                responseStartTime = Date()
                firstAudioReceived = false
                
                audioLock.lock()
                hasSentStartEvent = false
                responseComplete = false
                scheduledBuffers = 0
                audioLock.unlock()
                
                do {
                    let session = AVAudioSession.sharedInstance()
                    try session.setActive(true)
                } catch {
                    print("VoiceRelay: Audio session error - \(error)")
                }
                
                ensureEngineRunning()
                
                DispatchQueue.main.async {
                    self.delegate?.voiceRelayDidStartSpeaking()
                }
                
            case "response_end":
                print("VoiceRelay: Response ended (text complete, audio may still be playing)")
                
                audioLock.lock()
                responseComplete = true
                let buffersRemaining = scheduledBuffers
                audioLock.unlock()
                
                if buffersRemaining == 0 {
                    finishSpeaking()
                }
                
                DispatchQueue.main.async {
                    self.delegate?.voiceRelayDidReceiveText("", delta: "", isComplete: true)
                    // Notify that TEXT response is complete - unmute STT now
                    // Audio may still be playing, but user can start speaking
                    self.delegate?.voiceRelayTextResponseComplete()
                }
                
            case "interrupted":
                print("VoiceRelay: Interrupted by server")
                stopAudio()
                
            case "error":
                let errorMsg = json["message"] as? String ?? "Unknown error"
                print("VoiceRelay: Server error - \(errorMsg)")
                let error = NSError(domain: "VoiceRelay", code: -1, 
                                   userInfo: [NSLocalizedDescriptionKey: errorMsg])
                DispatchQueue.main.async {
                    self.delegate?.voiceRelayDidEncounterError(error)
                }
                
            case "pong":
                handlePong()
                
            case "tool_call":
                // AI is requesting a tool call (e.g., capture_glasses_image)
                let toolName = json["tool"] as? String ?? ""
                let parameters = json["parameters"] as? [String: Any] ?? [:]
                print("VoiceRelay: Tool call received - \(toolName)")
                
                DispatchQueue.main.async {
                    self.delegate?.voiceRelayDidRequestToolCall(toolName, parameters: parameters)
                }
                
            default:
                print("VoiceRelay: Unknown message type: \(type)")
            }
            
        case .data(let data):
            handleAudioChunk(data)
            
        @unknown default:
            break
        }
    }
    
    // MARK: - PCM Audio Streaming
    
    private func handleAudioChunk(_ chunk: Data) {
        audioLock.lock()
        let shouldNotify = !hasSentStartEvent
        if shouldNotify { hasSentStartEvent = true }
        audioLock.unlock()
        
        if !firstAudioReceived {
            firstAudioReceived = true
            if let startTime = responseStartTime {
                let latencyMs = Int(Date().timeIntervalSince(startTime) * 1000)
                print("VoiceRelay: TIMING - First audio at T+\(latencyMs)ms (response_start → audio)")
            }
            print("VoiceRelay: First audio chunk - streaming started")
        }
        
        ensureEngineRunning()
        
        if playerNode?.isPlaying == false {
            playerNode?.play()
            print("VoiceRelay: Player node started")
        }
        
        playPCMChunk(chunk)
        
        print("VoiceRelay: Audio chunk (\(chunk.count) bytes) -> streaming")
    }
    
    private func playPCMChunk(_ data: Data) {
        guard let player = playerNode else {
            print("VoiceRelay: Audio engine not ready")
            return
        }
        
        let sampleCount = data.count / 2
        guard sampleCount > 0 else { return }
        
        guard let pcmBuffer = AVAudioPCMBuffer(pcmFormat: sourceFormat, frameCapacity: AVAudioFrameCount(sampleCount)) else {
            print("VoiceRelay: Failed to create buffer")
            return
        }
        pcmBuffer.frameLength = AVAudioFrameCount(sampleCount)
        
        guard let floatData = pcmBuffer.floatChannelData?[0] else { return }
        
        data.withUnsafeBytes { rawBuffer in
            let int16Samples = rawBuffer.bindMemory(to: Int16.self)
            for i in 0..<sampleCount {
                floatData[i] = Float(int16Samples[i]) / 32768.0
            }
        }
        
        audioLock.lock()
        scheduledBuffers += 1
        audioLock.unlock()
        
        player.scheduleBuffer(pcmBuffer) { [weak self] in
            guard let self = self else { return }
            
            self.audioLock.lock()
            self.scheduledBuffers -= 1
            let remaining = self.scheduledBuffers
            let isComplete = self.responseComplete
            self.audioLock.unlock()
            
            if isComplete && remaining == 0 {
                DispatchQueue.main.async {
                    self.finishSpeaking()
                }
            }
        }
    }
    
    private func finishSpeaking() {
        guard isSpeaking else { return }
        isSpeaking = false
        print("VoiceRelay: Audio playback finished")
        delegate?.voiceRelayDidFinishSpeaking()
    }
    
    private func handleDisconnect(error: Error?) {
        let wasConnected = isConnected
        let wasSpeaking = isSpeaking
        
        isConnected = false
        isConnecting = false
        
        pingTimer?.invalidate()
        pingTimer = nil
        
        webSocket = nil
        
        // IMPORTANT: Reset speaking state if we were mid-response
        // This ensures STT gets unmuted and UI resets
        if wasSpeaking {
            print("VoiceRelay: Disconnected while speaking - resetting state")
            isSpeaking = false
            playerNode?.stop()
            
            audioLock.lock()
            hasSentStartEvent = false
            responseComplete = false
            scheduledBuffers = 0
            audioLock.unlock()
            
            DispatchQueue.main.async {
                // Call both to ensure STT unmutes and UI resets
                self.delegate?.voiceRelayTextResponseComplete()
                self.delegate?.voiceRelayDidFinishSpeaking()
            }
        }
        
        if wasConnected {
            print("VoiceRelay: Disconnected - wasConnected=true, shouldBeConnected=\(shouldBeConnected)")
            DispatchQueue.main.async {
                self.delegate?.voiceRelayDidDisconnect(error: error)
            }
        }
        
        // AUTO-RECONNECT if we should be connected
        if shouldBeConnected {
            scheduleReconnect()
        }
    }
}

// MARK: - URLSessionWebSocketDelegate

extension VoiceRelayService: URLSessionWebSocketDelegate {
    
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, 
                    didOpenWithProtocol protocol: String?) {
        print("VoiceRelay: Connected successfully")
        isConnected = true
        isConnecting = false
        reconnectAttempts = 0
        pingsSentWithoutPong = 0
        
        startReceiving()
        startPingTimer()
        
        DispatchQueue.main.async {
            self.delegate?.voiceRelayDidConnect()
        }
    }
    
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, 
                    didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        print("VoiceRelay: WebSocket closed (code: \(closeCode.rawValue))")
        handleDisconnect(error: nil)
    }
    
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if let error = error {
            print("VoiceRelay: URLSession task failed - \(error.localizedDescription)")
            handleDisconnect(error: error)
        }
    }
}
