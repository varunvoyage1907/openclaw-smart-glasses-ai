import Foundation
import AVFoundation
import AudioToolbox

protocol SarvamTTSDelegate: AnyObject {
    func ttsDidConnect()
    func ttsDidDisconnect(error: Error?)
    func ttsDidStartSpeaking()
    func ttsDidFinishSpeaking()
}

/// Sarvam AI Text-to-Speech WebSocket Service
/// TRUE STREAMING with PCM audio - plays each chunk immediately as it arrives
class SarvamTTSService: NSObject {
    
    weak var delegate: SarvamTTSDelegate?
    
    private var webSocket: URLSessionWebSocketTask?
    private var urlSession: URLSession?
    private var isConnected = false
    private var isConfigured = false
    
    private let apiKey: String
    private let voice: String
    private let language: String
    private let pace: Double
    
    // PCM Streaming Audio Engine
    private var audioEngine: AVAudioEngine?
    private var playerNode: AVAudioPlayerNode?
    private var mixerFormat: AVAudioFormat?  // Use mixer's native format
    private var converter: AVAudioConverter?
    
    // Source format from Sarvam (Int16, 24kHz, mono)
    private let sarvamFormat = AVAudioFormat(commonFormat: .pcmFormatInt16, sampleRate: 24000, channels: 1, interleaved: true)!
    
    // State
    private var isBusy = false
    private var hasSentStartEvent = false
    private var synthesisComplete = false
    private var scheduledBuffers = 0
    private var useMP3Fallback = false  // Fallback if PCM fails
    private var audioPlayer: AVAudioPlayer?
    private var audioData = Data()
    
    private let lock = NSLock()
    private var pingTimer: Timer?
    
    // Sentence queue - process one at a time
    private var sentenceQueue: [String] = []
    
    // Connection state management
    private var isConnecting = false
    private var reconnectAttempts = 0
    private var lastRateLimitTime: Date?
    private let maxReconnectAttempts = 5
    private let rateLimitCooldown: TimeInterval = 30  // Wait 30s after rate limit
    
    init(apiKey: String, voice: String = "shubh", language: String = "hi-IN", pace: Double = 1.0) {
        self.apiKey = apiKey
        self.voice = voice
        self.language = language
        self.pace = pace
        super.init()
    }
    
    func connect() {
        // Guard against multiple simultaneous connections
        guard !isConnected && !isConnecting else {
            print("SarvamTTS: Already connected/connecting, skipping")
            return
        }
        
        // Check rate limit cooldown
        if let lastRateLimit = lastRateLimitTime,
           Date().timeIntervalSince(lastRateLimit) < rateLimitCooldown {
            let remaining = rateLimitCooldown - Date().timeIntervalSince(lastRateLimit)
            print("SarvamTTS: Rate limit cooldown, waiting \(Int(remaining))s")
            return
        }
        
        // Check max reconnect attempts
        if reconnectAttempts >= maxReconnectAttempts {
            print("SarvamTTS: Max reconnect attempts reached, giving up")
            return
        }
        
        isConnecting = true
        
        // Use stable bulbul:v3 model
        let url = URL(string: "wss://api.sarvam.ai/text-to-speech/ws?model=bulbul:v3&send_completion_event=true")!
        
        var request = URLRequest(url: url)
        request.setValue(apiKey, forHTTPHeaderField: "Api-Subscription-Key")
        
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 60
        
        urlSession = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        webSocket = urlSession?.webSocketTask(with: request)
        webSocket?.resume()
        
        print("SarvamTTS: Connecting... (attempt \(reconnectAttempts + 1))")
    }
    
    func disconnect() {
        stopPlayback()
        
        // Clean up audio engine
        audioEngine?.stop()
        audioEngine = nil
        playerNode = nil
        mixerFormat = nil
        converter = nil
        audioPlayer = nil
        
        pingTimer?.invalidate()
        pingTimer = nil
        isConnected = false
        isConnecting = false
        isConfigured = false
        useMP3Fallback = false
        reconnectAttempts = 0  // Reset on manual disconnect
        webSocket?.cancel(with: .normalClosure, reason: nil)
        webSocket = nil
        urlSession?.invalidateAndCancel()
        urlSession = nil
        print("SarvamTTS: Disconnected")
    }
    
    private func sendConfig() {
        var configData: [String: Any] = [
            "speaker": voice,
            "target_language_code": language
        ]
        
        if useMP3Fallback {
            // MP3 mode - accumulate chunks before playing
            print("SarvamTTS: Using MP3 mode (accumulate chunks)")
        } else {
            // TRY PCM for ultra-low latency streaming
            // PCM chunks are raw samples - no header issues
            configData["output_audio_codec"] = "pcm"
            setupAudioEngine()
            print("SarvamTTS: Using PCM mode for ultra-low latency")
        }
        
        let config: [String: Any] = [
            "type": "config",
            "data": configData
        ]
        
        do {
            let jsonData = try JSONSerialization.data(withJSONObject: config, options: [])
            let jsonString = String(data: jsonData, encoding: .utf8) ?? ""
            print("SarvamTTS: Sending config - \(jsonString)")
            
            webSocket?.send(.string(jsonString)) { [weak self] error in
                if let error = error {
                    print("SarvamTTS: Config send error - \(error)")
                } else {
                    print("SarvamTTS: Config sent successfully")
                    self?.isConfigured = true
                }
            }
        } catch {
            print("SarvamTTS: Config JSON error - \(error)")
        }
    }
    
    private func setupAudioEngine() {
        // Clean up any existing engine
        audioEngine?.stop()
        audioEngine = nil
        playerNode = nil
        converter = nil
        
        audioEngine = AVAudioEngine()
        playerNode = AVAudioPlayerNode()
        
        guard let engine = audioEngine, let player = playerNode else {
            print("SarvamTTS: Failed to create audio components - will use MP3")
            return
        }
        
        // Use the mixer's native format to avoid format conflicts
        let mixer = engine.mainMixerNode
        mixerFormat = mixer.outputFormat(forBus: 0)
        
        guard let format = mixerFormat, format.sampleRate > 0 else {
            print("SarvamTTS: Invalid mixer format - will use MP3")
            return
        }
        
        // Create converter from Sarvam format (Int16 24kHz) to mixer format
        converter = AVAudioConverter(from: sarvamFormat, to: format)
        
        if converter == nil {
            // If direct conversion fails, try Float32 intermediate
            let float32Format = AVAudioFormat(standardFormatWithSampleRate: 24000, channels: 1)!
            converter = AVAudioConverter(from: float32Format, to: format)
            if converter == nil {
                print("SarvamTTS: Cannot create converter - will use MP3")
                return
            }
        }
        
        engine.attach(player)
        engine.connect(player, to: mixer, format: format)
        
        do {
            try engine.start()
            print("SarvamTTS: Audio engine ready (\(Int(format.sampleRate))Hz) - PCM streaming enabled")
        } catch {
            print("SarvamTTS: Engine start error - \(error) - will use MP3")
            audioEngine = nil
            playerNode = nil
            converter = nil
        }
    }
    
    
    private func startPingTimer() {
        pingTimer?.invalidate()
        DispatchQueue.main.async {
            self.pingTimer = Timer.scheduledTimer(withTimeInterval: 15, repeats: true) { [weak self] _ in
                self?.sendPing()
            }
        }
    }
    
    /// Queue a sentence for TTS - processes one at a time
    func speak(_ text: String) {
        let cleanText = removeEmojis(from: text).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !cleanText.isEmpty, cleanText.count > 1 else { return }
        
        lock.lock()
        sentenceQueue.append(cleanText)
        let shouldProcess = !isBusy && isConnected && isConfigured
        lock.unlock()
        
        if shouldProcess {
            processNextSentence()
        }
    }
    
    /// Alias for speak
    func streamText(_ text: String, shouldFlush: Bool = false) {
        speak(text)
    }
    
    private func processNextSentence() {
        lock.lock()
        guard !isBusy, !sentenceQueue.isEmpty, isConnected, isConfigured else {
            lock.unlock()
            return
        }
        
        isBusy = true
        let sentence = sentenceQueue.removeFirst()
        hasSentStartEvent = false
        synthesisComplete = false
        scheduledBuffers = 0
        audioData = Data()
        lock.unlock()
        
        print("SarvamTTS: >>> \(sentence.prefix(50))...")
        
        // Send text message (per API docs format)
        let textData: [String: Any] = ["text": sentence]
        let textMsg: [String: Any] = ["type": "text", "data": textData]
        
        do {
            let jsonData = try JSONSerialization.data(withJSONObject: textMsg, options: [])
            let jsonString = String(data: jsonData, encoding: .utf8) ?? ""
            print("SarvamTTS: Sending text - \(jsonString.prefix(100))...")
            
            webSocket?.send(.string(jsonString)) { [weak self] error in
                if let error = error {
                    print("SarvamTTS: Text send error - \(error)")
                    return
                }
                
                // Send flush after text to trigger synthesis
                let flush: [String: Any] = ["type": "flush"]
                if let flushData = try? JSONSerialization.data(withJSONObject: flush, options: []),
                   let flushString = String(data: flushData, encoding: .utf8) {
                    print("SarvamTTS: Sending flush")
                    self?.webSocket?.send(.string(flushString)) { _ in }
                }
            }
        } catch {
            print("SarvamTTS: Text JSON error - \(error)")
            handleSentenceComplete()
        }
    }
    
    private func removeEmojis(from text: String) -> String {
        var result = text
        result = result.replacingOccurrences(of: "**", with: "")
        result = result.replacingOccurrences(of: "*", with: "")
        result = result.replacingOccurrences(of: "#", with: "")
        
        return result.unicodeScalars.filter { scalar in
            let value = scalar.value
            return (value >= 0x0020 && value <= 0x007F) ||
                   (value >= 0x00A0 && value <= 0x00FF) ||
                   (value >= 0x0900 && value <= 0x0D7F)  // All Indic scripts
        }.map { String($0) }.joined()
    }
    
    func stopPlayback() {
        lock.lock()
        sentenceQueue.removeAll()
        isBusy = false
        hasSentStartEvent = false
        synthesisComplete = false
        scheduledBuffers = 0
        audioData = Data()
        lock.unlock()
        
        playerNode?.stop()
        audioPlayer?.stop()
        audioPlayer = nil
    }
    
    private func receiveMessages() {
        webSocket?.receive { [weak self] result in
            guard let self = self else { return }
            switch result {
            case .success(let message):
                self.handleMessage(message)
                self.receiveMessages()
            case .failure(let error):
                print("SarvamTTS: Receive error - \(error)")
                DispatchQueue.main.async {
                    self.delegate?.ttsDidDisconnect(error: error)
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
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = json["type"] as? String else { return }
        
        switch type {
        case "audio":
            if let dataObj = json["data"] as? [String: Any],
               let audioB64 = dataObj["audio"] as? String,
               let chunk = Data(base64Encoded: audioB64) {
                handleAudioChunk(chunk)
            }
        case "event":
            if let dataObj = json["data"] as? [String: Any],
               let eventType = dataObj["event_type"] as? String,
               eventType == "final" {
                handleSynthesisComplete()
            }
        case "error":
            if let dataObj = json["data"] as? [String: Any] {
                let msg = dataObj["message"] as? String ?? "Unknown error"
                let codeValue = dataObj["code"]
                let code: String
                if let intCode = codeValue as? Int {
                    code = String(intCode)
                } else {
                    code = codeValue as? String ?? dataObj["error_code"] as? String ?? ""
                }
                print("SarvamTTS: Error - \(msg) (code: \(code))")
                
                // Handle config validation error (422) - fallback to MP3
                if code == "422" && !useMP3Fallback {
                    print("SarvamTTS: PCM config rejected - falling back to MP3")
                    useMP3Fallback = true
                    // Reconnect with MP3 config
                    disconnect()
                    DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in
                        self?.connect()
                    }
                    return
                }
                
                // Handle rate limit (429)
                if code == "429" || msg.lowercased().contains("rate limit") {
                    print("SarvamTTS: Rate limited - entering cooldown")
                    lastRateLimitTime = Date()
                    reconnectAttempts = maxReconnectAttempts  // Stop reconnecting
                }
                
                handleSentenceComplete()
            } else {
                print("SarvamTTS: Error response - \(json)")
                handleSentenceComplete()
            }
        default:
            print("SarvamTTS: Unknown message type - \(type)")
            break
        }
    }
    
    private func handleAudioChunk(_ chunk: Data) {
        lock.lock()
        let shouldNotify = !hasSentStartEvent
        if shouldNotify { hasSentStartEvent = true }
        let isFallback = useMP3Fallback
        lock.unlock()
        
        // Notify delegate on first chunk - pauses STT immediately
        if shouldNotify {
            DispatchQueue.main.async {
                self.delegate?.ttsDidStartSpeaking()
            }
        }
        
        if isFallback {
            // MP3 mode - ACCUMULATE all chunks, play when complete
            // (MP3 chunks are fragments, not playable individually)
            lock.lock()
            audioData.append(chunk)
            lock.unlock()
            print("SarvamTTS: MP3 chunk received (\(chunk.count) bytes) - total: \(audioData.count) bytes")
        } else {
            // Ensure player node is playing (idempotent - safe to call multiple times)
            if playerNode?.isPlaying == false {
                playerNode?.play()
            }
            // Play PCM chunk immediately - TRUE STREAMING!
            playPCMChunk(chunk)
        }
    }
    
    private func playPCMChunk(_ data: Data) {
        guard let player = playerNode, let outputFormat = mixerFormat else { return }
        
        // Sarvam sends 16-bit signed integer PCM
        let sampleCount = data.count / 2  // 16-bit = 2 bytes per sample
        guard sampleCount > 0 else { return }
        
        // Create input buffer with Sarvam's Int16 format first, then convert to Float32
        let float32Format = AVAudioFormat(standardFormatWithSampleRate: 24000, channels: 1)!
        guard let float32Buffer = AVAudioPCMBuffer(pcmFormat: float32Format, frameCapacity: AVAudioFrameCount(sampleCount)) else { return }
        float32Buffer.frameLength = AVAudioFrameCount(sampleCount)
        
        // Convert Int16 to Float32 (normalize to -1.0...1.0)
        guard let floatData = float32Buffer.floatChannelData?[0] else { return }
        
        data.withUnsafeBytes { rawBuffer in
            let int16Samples = rawBuffer.bindMemory(to: Int16.self)
            for i in 0..<sampleCount {
                floatData[i] = Float(int16Samples[i]) / 32768.0
            }
        }
        
        // Convert to output format if needed
        var bufferToPlay = float32Buffer
        
        if outputFormat.sampleRate != 24000 || outputFormat.channelCount != 1 {
            // Need to convert sample rate/channels
            let outputFrameCapacity = AVAudioFrameCount(Double(sampleCount) * outputFormat.sampleRate / 24000.0) + 100
            
            if let outputBuffer = AVAudioPCMBuffer(pcmFormat: outputFormat, frameCapacity: outputFrameCapacity),
               let conv = AVAudioConverter(from: float32Format, to: outputFormat) {
                
                var error: NSError?
                let inputBlock: AVAudioConverterInputBlock = { _, outStatus in
                    outStatus.pointee = .haveData
                    return float32Buffer
                }
                
                conv.convert(to: outputBuffer, error: &error, withInputFrom: inputBlock)
                
                if error == nil && outputBuffer.frameLength > 0 {
                    bufferToPlay = outputBuffer
                }
            }
        }
        
        lock.lock()
        scheduledBuffers += 1
        lock.unlock()
        
        // Schedule buffer for playback
        player.scheduleBuffer(bufferToPlay) { [weak self] in
            self?.lock.lock()
            self?.scheduledBuffers -= 1
            let remaining = self?.scheduledBuffers ?? 0
            let complete = self?.synthesisComplete ?? false
            self?.lock.unlock()
            
            // Check if all buffers played and synthesis complete
            if remaining == 0 && complete {
                self?.handleSentenceComplete()
            }
        }
    }
    
    private func handleSynthesisComplete() {
        lock.lock()
        synthesisComplete = true
        let remaining = scheduledBuffers
        let isFallback = useMP3Fallback
        let data = audioData
        audioData = Data()
        lock.unlock()
        
        if isFallback {
            // MP3 mode - play accumulated audio now
            if data.count > 0 {
                print("SarvamTTS: Playing accumulated MP3 (\(data.count) bytes)")
                DispatchQueue.main.async {
                    self.playMP3Data(data)
                }
            } else {
                handleSentenceComplete()
            }
        } else {
            print("SarvamTTS: Synthesis complete, \(remaining) buffers pending")
            
            // If no buffers pending, we're done
            if remaining == 0 {
                handleSentenceComplete()
            }
            // Otherwise, buffer completion callback will call handleSentenceComplete
        }
    }
    
    private func playMP3Data(_ data: Data) {
        do {
            audioPlayer = try AVAudioPlayer(data: data)
            audioPlayer?.delegate = self
            audioPlayer?.play()
        } catch {
            print("SarvamTTS: MP3 play error - \(error)")
            handleSentenceComplete()
        }
    }
    
    private func handleSentenceComplete() {
        lock.lock()
        isBusy = false
        let hasMore = !sentenceQueue.isEmpty
        lock.unlock()
        
        // DON'T stop player node between sentences - keeps audio flowing smoothly
        // Only stop when all sentences are done
        
        if hasMore {
            // Process next sentence immediately (no gap)
            processNextSentence()
        } else {
            // All sentences done - now stop player node
            playerNode?.stop()
            DispatchQueue.main.async {
                self.delegate?.ttsDidFinishSpeaking()
            }
        }
    }
    
    func sendPing() {
        guard isConnected else { return }
        let ping: [String: Any] = ["type": "ping"]
        if let jsonData = try? JSONSerialization.data(withJSONObject: ping),
           let jsonString = String(data: jsonData, encoding: .utf8) {
            webSocket?.send(.string(jsonString)) { _ in }
        }
    }
}

extension SarvamTTSService: URLSessionWebSocketDelegate {
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        print("SarvamTTS: Connected")
        isConnected = true
        isConnecting = false
        reconnectAttempts = 0  // Reset on successful connection
        sendConfig()
        receiveMessages()
        startPingTimer()
        DispatchQueue.main.async {
            self.delegate?.ttsDidConnect()
        }
    }
    
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        print("SarvamTTS: Closed (code: \(closeCode.rawValue))")
        isConnected = false
        isConnecting = false
        pingTimer?.invalidate()
        DispatchQueue.main.async {
            self.delegate?.ttsDidDisconnect(error: nil)
        }
    }
}

// MARK: - AVAudioPlayerDelegate (MP3 Fallback)
extension SarvamTTSService: AVAudioPlayerDelegate {
    func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        // MP3 audio finished - move to next sentence
        handleSentenceComplete()
    }
    
    func audioPlayerDecodeErrorDidOccur(_ player: AVAudioPlayer, error: Error?) {
        print("SarvamTTS: Decode error - \(error?.localizedDescription ?? "unknown")")
        handleSentenceComplete()
    }
}

