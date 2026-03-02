import Foundation
import AVFoundation

protocol SarvamSTTDelegate: AnyObject {
    func sttDidConnect()
    func sttDidDisconnect(error: Error?)
    func sttDidReceiveTranscript(_ text: String)  // Final transcript (after pause)
    func sttDidReceivePartialTranscript(_ text: String)  // Live transcript while speaking
    func sttDidStartListening()
    func sttDidDetectSpeechStart()  // User started speaking
    func sttDidDetectSpeechEnd()    // User stopped speaking
}

// Default implementation for optional methods
extension SarvamSTTDelegate {
    func sttDidReceivePartialTranscript(_ text: String) {}
}

/// Sarvam AI Speech-to-Text WebSocket Service
/// Ultra-low latency, always-listening STT with VAD
class SarvamSTTService: NSObject {
    
    weak var delegate: SarvamSTTDelegate?
    
    private var webSocket: URLSessionWebSocketTask?
    private var urlSession: URLSession?
    private var isConnected = false
    
    private let apiKey: String
    private let model: String
    private let language: String
    
    // Audio capture
    private var audioEngine: AVAudioEngine?
    private var isRecording = false
    
    // Mute control - when true, we keep recording but don't send audio to server
    // This keeps the audio session alive for background mode
    private var isMuted = false
    
    // Transcript state
    private var currentTranscript = ""
    private var isUserSpeaking = false
    private var waitingForTranscript = false
    
    // Pause tolerance - delay before sending transcript to allow natural pauses
    private var pauseTimer: Timer?
    private let pauseToleranceSeconds: Double = 1.5  // Wait 1.5 seconds after speech end
    private var pendingTranscript: String = ""
    private var accumulatedTranscript: String = ""  // Accumulates across pause-and-continue
    
    // Keep-alive
    private var pingTimer: Timer?
    
    // Connection state management
    private var isConnecting = false
    
    // Audio route change handling
    private var routeChangeObserver: NSObjectProtocol?
    private var interruptionObserver: NSObjectProtocol?
    
    // Health check for detecting silent failures
    private var lastAudioSentTime: Date?
    private var healthCheckTimer: Timer?
    
    // Track if we should be recording (for resuming after interruption)
    private var shouldBeRecording = false
    
    init(apiKey: String, model: String = "saaras:v3", language: String = "unknown") {
        self.apiKey = apiKey
        self.model = model
        self.language = language
        super.init()
        setupAudioObservers()
    }
    
    deinit {
        if let observer = routeChangeObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        if let observer = interruptionObserver {
            NotificationCenter.default.removeObserver(observer)
        }
        healthCheckTimer?.invalidate()
    }
    
    // MARK: - Audio Observers
    
    private func setupAudioObservers() {
        // Route change observer
        routeChangeObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.routeChangeNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            self?.handleAudioRouteChange(notification)
        }
        
        // Interruption observer (phone calls, Siri, other apps)
        interruptionObserver = NotificationCenter.default.addObserver(
            forName: AVAudioSession.interruptionNotification,
            object: nil,
            queue: .main
        ) { [weak self] notification in
            self?.handleAudioInterruption(notification)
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
            print("SarvamSTT: Audio interruption began")
            // Don't stop recording state - we'll resume when interruption ends
            // The audio engine will be stopped by iOS but we keep our state
            
        case .ended:
            print("SarvamSTT: Audio interruption ended")
            
            // Check if we should resume
            if let optionsValue = userInfo[AVAudioSessionInterruptionOptionKey] as? UInt {
                let options = AVAudioSession.InterruptionOptions(rawValue: optionsValue)
                if options.contains(.shouldResume) {
                    print("SarvamSTT: Resuming recording after interruption")
                    resumeAfterInterruption()
                }
            } else {
                // No options provided, try to resume anyway if we should be recording
                if shouldBeRecording {
                    print("SarvamSTT: Attempting to resume recording")
                    resumeAfterInterruption()
                }
            }
            
        @unknown default:
            break
        }
    }
    
    private func resumeAfterInterruption() {
        guard isConnected else {
            print("SarvamSTT: Not connected, will reconnect")
            connect()
            return
        }
        
        // Reactivate audio session
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setActive(true, options: [])
        } catch {
            print("SarvamSTT: Failed to reactivate audio session: \(error)")
        }
        
        // Restart recording if we should be recording
        if shouldBeRecording || isRecording {
            restartAudioCapture()
        }
    }
    
    private func handleAudioRouteChange(_ notification: Notification) {
        guard let userInfo = notification.userInfo,
              let reasonValue = userInfo[AVAudioSessionRouteChangeReasonKey] as? UInt,
              let reason = AVAudioSession.RouteChangeReason(rawValue: reasonValue) else {
            return
        }
        
        // Only handle actual device changes that affect recording
        switch reason {
        case .newDeviceAvailable, .oldDeviceUnavailable:
            print("SarvamSTT: Audio route changed - restarting audio capture")
            
            // If we were recording, restart the audio engine
            if isRecording {
                restartAudioCapture()
            }
            
        case .categoryChange:
            // Category changes can disrupt recording - check and restart if needed
            if isRecording && audioEngine?.isRunning == false {
                print("SarvamSTT: Audio engine stopped after category change - restarting")
                restartAudioCapture()
            }
            
        default:
            break
        }
    }
    
    /// Restart audio capture without disconnecting WebSocket
    private func restartAudioCapture() {
        guard isConnected else { return }
        
        // Stop current recording
        audioEngine?.inputNode.removeTap(onBus: 0)
        audioEngine?.stop()
        audioEngine = nil
        
        // Brief delay for audio system to stabilize
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
            guard let self = self, self.isConnected else { return }
            
            // Mark as not recording so startRecording will work
            self.isRecording = false
            self.startRecording()
            
            print("SarvamSTT: Audio capture restarted after route change")
        }
    }
    
    func connect() {
        guard !isConnected && !isConnecting else {
            print("SarvamSTT: Already connected/connecting, skipping")
            return
        }
        
        isConnecting = true
        
        // Build URL with OPTIMAL settings for ULTRA-LOW LATENCY
        var urlComponents = URLComponents(string: "wss://api.sarvam.ai/speech-to-text/ws")!
        urlComponents.queryItems = [
            URLQueryItem(name: "model", value: model),
            URLQueryItem(name: "language-code", value: language),
            URLQueryItem(name: "mode", value: "transcribe"),
            URLQueryItem(name: "sample_rate", value: "16000"),
            URLQueryItem(name: "input_audio_codec", value: "pcm_s16le"),  // Raw PCM - most efficient
            URLQueryItem(name: "vad_signals", value: "true"),             // Get START_SPEECH/END_SPEECH
            URLQueryItem(name: "high_vad_sensitivity", value: "true"),    // Better detection in noise
            URLQueryItem(name: "flush_signal", value: "true")             // Enable manual flush if needed
        ]
        
        guard let url = urlComponents.url else {
            print("SarvamSTT: Invalid URL")
            return
        }
        
        var request = URLRequest(url: url)
        request.setValue(apiKey, forHTTPHeaderField: "Api-Subscription-Key")
        
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 300
        
        urlSession = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        webSocket = urlSession?.webSocketTask(with: request)
        webSocket?.resume()
        
        print("SarvamSTT: Connecting...")
    }
    
    func disconnect() {
        stopRecording()
        pingTimer?.invalidate()
        pingTimer = nil
        healthCheckTimer?.invalidate()
        healthCheckTimer = nil
        isConnected = false
        isConnecting = false
        webSocket?.cancel(with: .normalClosure, reason: nil)
        webSocket = nil
        urlSession?.invalidateAndCancel()
        urlSession = nil
        print("SarvamSTT: Disconnected")
    }
    
    private func startPingTimer() {
        pingTimer?.invalidate()
        DispatchQueue.main.async {
            self.pingTimer = Timer.scheduledTimer(withTimeInterval: 20, repeats: true) { [weak self] _ in
                self?.sendPing()
            }
        }
    }
    
    private func sendPing() {
        guard isConnected, !isRecording else { return }  // Only ping when not recording
        
        // Send an empty audio frame to keep connection alive
        let emptyPCM = Data(count: 320)  // 10ms of silence at 16kHz
        sendRawPCM(emptyPCM)
    }
    
    func startRecording() {
        // Mark that we want to be recording (for resuming after interruptions)
        shouldBeRecording = true
        isMuted = false  // Ensure we're not muted
        
        guard isConnected else {
            print("SarvamSTT: Not connected - attempting to connect first")
            // Auto-connect if not connected
            connect()
            return
        }
        
        guard !isRecording else { return }
        
        do {
            // Ensure audio session is properly configured for background
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.allowBluetooth, .allowBluetoothA2DP, .defaultToSpeaker])
            try session.setActive(true, options: [])
            
            audioEngine = AVAudioEngine()
            guard let engine = audioEngine else { return }
            
            let inputNode = engine.inputNode
            let inputFormat = inputNode.outputFormat(forBus: 0)
            
            // Validate input format
            guard inputFormat.sampleRate > 0 && inputFormat.channelCount > 0 else {
                print("SarvamSTT: Invalid input format - sampleRate: \(inputFormat.sampleRate), channels: \(inputFormat.channelCount)")
                // Retry after a delay
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in
                    self?.startRecording()
                }
                return
            }
            
            // Target: 16kHz, mono, 16-bit PCM
            guard let targetFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 16000, channels: 1, interleaved: true) else {
                print("SarvamSTT: Failed to create format")
                return
            }
            
            // Small buffer for low latency (1024 samples = 64ms at 16kHz)
            inputNode.installTap(onBus: 0, bufferSize: 1024, format: inputFormat) { [weak self] buffer, _ in
                self?.processAudioBuffer(buffer, from: inputFormat, to: targetFormat)
            }
            
            try engine.start()
            isRecording = true
            currentTranscript = ""
            lastAudioSentTime = Date()
            
            // Start health check timer
            startHealthCheckTimer()
            
            print("SarvamSTT: Recording started")
            DispatchQueue.main.async {
                self.delegate?.sttDidStartListening()
            }
            
        } catch {
            print("SarvamSTT: Failed to start recording: \(error)")
            
            // Clean up
            audioEngine?.inputNode.removeTap(onBus: 0)
            audioEngine?.stop()
            audioEngine = nil
            
            // Retry after delay
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in
                guard let self = self, self.isConnected else { return }
                print("SarvamSTT: Retrying recording start...")
                self.startRecording()
            }
        }
    }
    
    // MARK: - Health Check
    
    private func startHealthCheckTimer() {
        healthCheckTimer?.invalidate()
        healthCheckTimer = Timer.scheduledTimer(withTimeInterval: 5.0, repeats: true) { [weak self] _ in
            self?.performHealthCheck()
        }
    }
    
    private func performHealthCheck() {
        guard isRecording else { return }
        
        // Check if audio engine is still running
        if audioEngine?.isRunning == false {
            print("SarvamSTT: Health check - Audio engine stopped, restarting...")
            restartAudioCapture()
            return
        }
        
        // Check if we're still connected
        if !isConnected {
            print("SarvamSTT: Health check - Not connected, reconnecting...")
            isRecording = false
            connect()
            return
        }
    }
    
    func stopRecording() {
        // Mark that we don't want to be recording anymore
        shouldBeRecording = false
        
        guard isRecording else { return }
        
        // Cancel timers
        pauseTimer?.invalidate()
        pauseTimer = nil
        healthCheckTimer?.invalidate()
        healthCheckTimer = nil
        
        // Clear all transcript state
        pendingTranscript = ""
        accumulatedTranscript = ""
        currentTranscript = ""
        
        audioEngine?.inputNode.removeTap(onBus: 0)
        audioEngine?.stop()
        audioEngine = nil
        isRecording = false
        
        print("SarvamSTT: Recording stopped")
    }
    
    /// Pause/mute recording temporarily (e.g., during AI speech)
    /// IMPORTANT: This does NOT stop the audio engine - it keeps running for background mode
    /// We just stop sending audio to the server
    func pauseRecording() {
        isMuted = true
        
        // Cancel any pending transcript timer
        pauseTimer?.invalidate()
        pauseTimer = nil
        
        print("SarvamSTT: Recording muted (audio engine still running for background)")
    }
    
    /// Resume sending audio after pause
    func resumeRecording() {
        isMuted = false
        print("SarvamSTT: Recording unmuted")
        
        // If not actually recording, start it
        if !isRecording && isConnected {
            startRecording()
        }
    }
    
    /// Force immediate processing of buffered audio - useful when you need instant results
    func flush() {
        guard isConnected else { return }
        
        let flushMsg: [String: Any] = ["type": "flush"]
        
        if let jsonData = try? JSONSerialization.data(withJSONObject: flushMsg),
           let jsonString = String(data: jsonData, encoding: .utf8) {
            webSocket?.send(.string(jsonString)) { error in
                if let error = error {
                    print("SarvamSTT: Flush error - \(error)")
                } else {
                    print("SarvamSTT: Flush sent")
                }
            }
        }
    }
    
    private func processAudioBuffer(_ buffer: AVAudioPCMBuffer, from inputFormat: AVAudioFormat, to targetFormat: AVAudioFormat) {
        guard let converter = AVAudioConverter(from: inputFormat, to: targetFormat) else { return }
        
        let ratio = targetFormat.sampleRate / inputFormat.sampleRate
        let outputFrameCapacity = AVAudioFrameCount(Double(buffer.frameLength) * ratio)
        
        guard let outputBuffer = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: outputFrameCapacity) else { return }
        
        var error: NSError?
        let status = converter.convert(to: outputBuffer, error: &error) { _, outStatus in
            outStatus.pointee = .haveData
            return buffer
        }
        
        if status == .haveData, let int16Data = outputBuffer.int16ChannelData {
            let frameCount = Int(outputBuffer.frameLength)
            let pcmData = Data(bytes: int16Data[0], count: frameCount * 2)
            sendRawPCM(pcmData)
        }
    }
    
    /// Send raw PCM audio data - exact WebSocket format from API spec
    /// audio must be an AudioData object with data, sample_rate, encoding fields
    private func sendRawPCM(_ pcmData: Data) {
        guard isConnected, webSocket != nil else { return }
        
        // Don't send audio if muted (but keep recording for background mode)
        guard !isMuted else { return }
        
        let base64Audio = pcmData.base64EncodedString()
        
        // Exact format from AsyncAPI spec:
        // { "audio": { "data": base64, "sample_rate": "16000", "encoding": "audio/wav" } }
        // Note: sample_rate is a STRING enum ("16000", "22050", "24000"), not integer
        // Note: encoding is always "audio/wav" in the message (input_audio_codec in URL handles the actual format)
        let message: [String: Any] = [
            "audio": [
                "data": base64Audio,
                "sample_rate": "16000",
                "encoding": "audio/wav"
            ]
        ]
        
        if let jsonData = try? JSONSerialization.data(withJSONObject: message),
           let jsonString = String(data: jsonData, encoding: .utf8) {
            webSocket?.send(.string(jsonString)) { error in
                if let error = error {
                    print("SarvamSTT: Send error - \(error)")
                }
            }
        }
    }
    
    private func receiveMessages() {
        webSocket?.receive { [weak self] result in
            guard let self = self else { return }
            
            switch result {
            case .success(let message):
                self.handleMessage(message)
                self.receiveMessages()
                
            case .failure(let error):
                print("SarvamSTT: Receive error - \(error)")
                
                // Reset connection state so reconnection is possible
                self.isConnected = false
                self.isConnecting = false
                self.pingTimer?.invalidate()
                self.pingTimer = nil
                
                // Stop recording to prevent sending to dead socket
                self.stopRecording()
                
                DispatchQueue.main.async {
                    self.delegate?.sttDidDisconnect(error: error)
                }
            }
        }
    }
    
    private func handleMessage(_ message: URLSessionWebSocketTask.Message) {
        switch message {
        case .string(let text):
            parseMessage(text)
        case .data(let data):
            if let text = String(data: data, encoding: .utf8) {
                parseMessage(text)
            }
        @unknown default:
            break
        }
    }
    
    private func parseMessage(_ text: String) {
        guard let data = text.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return
        }
        
        let type = json["type"] as? String ?? ""
        
        switch type {
        case "data":
            // Transcription result
            if let dataObj = json["data"] as? [String: Any],
               let transcript = dataObj["transcript"] as? String {
                currentTranscript = transcript
                print("SarvamSTT: \(transcript)")
                
                // Show live transcript to user (partial/real-time)
                let liveText = transcript.trimmingCharacters(in: .whitespacesAndNewlines)
                if !liveText.isEmpty {
                    // If we have accumulated text, show accumulated + current
                    let displayText = accumulatedTranscript.isEmpty ? liveText : accumulatedTranscript + " " + liveText
                    DispatchQueue.main.async {
                        self.delegate?.sttDidReceivePartialTranscript(displayText)
                    }
                }
                
                // If waiting for transcript (after END_SPEECH), accumulate it
                if waitingForTranscript && !isUserSpeaking {
                    let finalTranscript = transcript.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !finalTranscript.isEmpty {
                        // Accumulate the transcript
                        if accumulatedTranscript.isEmpty {
                            accumulatedTranscript = finalTranscript
                        } else if !accumulatedTranscript.contains(finalTranscript) {
                            // Only append if it's new content (avoid duplicates)
                            accumulatedTranscript += " " + finalTranscript
                        }
                        pendingTranscript = accumulatedTranscript
                        
                        print("SarvamSTT: Accumulated (late arrival): '\(accumulatedTranscript)'")
                        
                        // Restart pause timer to give user more time
                        startPauseTimer()
                    }
                }
            }
            
        case "events":
            // VAD events
            if let dataObj = json["data"] as? [String: Any],
               let signalType = dataObj["signal_type"] as? String {
                
                if signalType == "START_SPEECH" {
                    print("SarvamSTT: >>> SPEECH START")
                    
                    // Cancel any pending pause timer - user is continuing to speak
                    pauseTimer?.invalidate()
                    pauseTimer = nil
                    
                    // If we had accumulated transcript, user is continuing after a pause
                    if !accumulatedTranscript.isEmpty {
                        print("SarvamSTT: User continued after pause, accumulated: '\(accumulatedTranscript)'")
                    }
                    
                    isUserSpeaking = true
                    waitingForTranscript = false
                    currentTranscript = ""  // Reset for new segment
                    DispatchQueue.main.async {
                        self.delegate?.sttDidDetectSpeechStart()
                    }
                    
                } else if signalType == "END_SPEECH" {
                    isUserSpeaking = false
                    waitingForTranscript = true
                    
                    // Accumulate current transcript to the accumulated one
                    let transcript = currentTranscript.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !transcript.isEmpty {
                        if accumulatedTranscript.isEmpty {
                            accumulatedTranscript = transcript
                        } else {
                            accumulatedTranscript += " " + transcript
                        }
                        pendingTranscript = accumulatedTranscript
                    }
                    
                    print("SarvamSTT: <<< SPEECH END (accumulated: '\(accumulatedTranscript)')")
                    
                    DispatchQueue.main.async {
                        self.delegate?.sttDidDetectSpeechEnd()
                    }
                    
                    // Start pause timer - will send after delay if user doesn't continue
                    startPauseTimer()
                }
            }
            
        case "error":
            if let dataObj = json["data"] as? [String: Any] {
                let errorMsg = dataObj["error"] as? String ?? dataObj["message"] as? String ?? "Unknown"
                print("SarvamSTT: Error - \(errorMsg)")
            }
        
        // Also handle documented message types (per API docs)
        case "speech_start":
            print("SarvamSTT: >>> SPEECH START (direct)")
            
            // Cancel any pending pause timer
            pauseTimer?.invalidate()
            pauseTimer = nil
            
            if !accumulatedTranscript.isEmpty {
                print("SarvamSTT: User continued after pause, accumulated: '\(accumulatedTranscript)'")
            }
            
            isUserSpeaking = true
            waitingForTranscript = false
            currentTranscript = ""
            DispatchQueue.main.async {
                self.delegate?.sttDidDetectSpeechStart()
            }
            
        case "speech_end":
            isUserSpeaking = false
            waitingForTranscript = true
            
            // Accumulate current transcript
            let transcript = currentTranscript.trimmingCharacters(in: .whitespacesAndNewlines)
            if !transcript.isEmpty {
                if accumulatedTranscript.isEmpty {
                    accumulatedTranscript = transcript
                } else {
                    accumulatedTranscript += " " + transcript
                }
                pendingTranscript = accumulatedTranscript
            }
            
            print("SarvamSTT: <<< SPEECH END (direct, accumulated: '\(accumulatedTranscript)')")
            
            DispatchQueue.main.async {
                self.delegate?.sttDidDetectSpeechEnd()
            }
            
            // Start pause timer
            startPauseTimer()
            
        case "transcript":
            // Direct transcript message type (per docs)
            if let text = json["text"] as? String {
                currentTranscript = text
                print("SarvamSTT: \(text)")
                
                if waitingForTranscript && !isUserSpeaking {
                    let finalTranscript = text.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !finalTranscript.isEmpty {
                        // Accumulate the transcript
                        if accumulatedTranscript.isEmpty {
                            accumulatedTranscript = finalTranscript
                        } else if !accumulatedTranscript.contains(finalTranscript) {
                            accumulatedTranscript += " " + finalTranscript
                        }
                        pendingTranscript = accumulatedTranscript
                        
                        print("SarvamSTT: Accumulated (transcript msg): '\(accumulatedTranscript)'")
                        
                        // Restart pause timer
                        startPauseTimer()
                    }
                }
            }
            
        default:
            break
        }
    }
    
    // MARK: - Pause Tolerance
    
    /// Start a timer that sends the transcript after a delay, allowing natural pauses
    private func startPauseTimer() {
        // Must run on main thread for timer to fire properly
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            
            // Cancel existing timer
            self.pauseTimer?.invalidate()
            
            print("SarvamSTT: Pause timer started (\(self.pauseToleranceSeconds)s)")
            
            self.pauseTimer = Timer.scheduledTimer(withTimeInterval: self.pauseToleranceSeconds, repeats: false) { [weak self] _ in
                self?.sendPendingTranscript()
            }
        }
    }
    
    /// Send the accumulated transcript after pause timer fires
    private func sendPendingTranscript() {
        pauseTimer?.invalidate()
        pauseTimer = nil
        
        let transcript = pendingTranscript.trimmingCharacters(in: .whitespacesAndNewlines)
        
        guard !transcript.isEmpty else {
            print("SarvamSTT: No transcript to send")
            // Clear accumulated anyway
            accumulatedTranscript = ""
            return
        }
        
        // Only send if user is still not speaking
        guard !isUserSpeaking else {
            print("SarvamSTT: User speaking again, not sending")
            return
        }
        
        print("SarvamSTT: >>> SENDING (after pause): \(transcript)")
        
        waitingForTranscript = false
        pendingTranscript = ""
        currentTranscript = ""
        accumulatedTranscript = ""  // Clear for next utterance
        
        DispatchQueue.main.async {
            self.delegate?.sttDidReceiveTranscript(transcript)
        }
    }
}

extension SarvamSTTService: URLSessionWebSocketDelegate {
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        print("SarvamSTT: Connected")
        isConnected = true
        isConnecting = false
        receiveMessages()
        startPingTimer()
        DispatchQueue.main.async {
            self.delegate?.sttDidConnect()
        }
    }
    
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        print("SarvamSTT: Closed (code: \(closeCode.rawValue))")
        isConnected = false
        isConnecting = false
        pingTimer?.invalidate()
        DispatchQueue.main.async {
            self.delegate?.sttDidDisconnect(error: nil)
        }
    }
}
