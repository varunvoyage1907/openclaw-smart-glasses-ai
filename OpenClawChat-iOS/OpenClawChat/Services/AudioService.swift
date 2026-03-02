import Foundation
import AVFoundation
import Combine
import Accelerate

protocol AudioServiceDelegate: AnyObject {
    func audioService(_ service: AudioService, didCaptureChunk chunk: AudioChunk)
    func audioService(_ service: AudioService, didUpdateLevel level: Float)
    func audioService(_ service: AudioService, didChangeState state: AudioState)
    func audioService(_ service: AudioService, didEncounterError error: Error)
    func audioService(_ service: AudioService, didDetectSpeech isSpeaking: Bool)
}

extension AudioServiceDelegate {
    func audioService(_ service: AudioService, didDetectSpeech isSpeaking: Bool) {}
}

class AudioService: NSObject, ObservableObject {
    static let shared = AudioService()
    
    weak var delegate: AudioServiceDelegate?
    
    private let audioEngine = AVAudioEngine()
    private var audioPlayer: AVAudioPlayer?
    private var audioQueue: [Data] = []
    private var isPlayingQueue = false
    
    @Published private(set) var state: AudioState = .idle
    @Published private(set) var audioLevel: Float = 0
    @Published private(set) var isAirPodsConnected: Bool = false
    @Published private(set) var isSpeechDetected: Bool = false
    @Published private(set) var isAIPlaying: Bool = false
    
    private let sampleRate: Double = 16000
    private let chunkDurationMs: Double = 100
    private var audioBuffer = Data()
    private let bufferLock = NSLock()
    
    // Voice Activity Detection (VAD) parameters
    private var vadSilenceThreshold: Float = 0.01  // RMS threshold for silence
    private var vadSpeechThreshold: Float = 0.03   // RMS threshold for speech
    private var consecutiveSpeechFrames: Int = 0
    private var consecutiveSilenceFrames: Int = 0
    private let speechFramesRequired: Int = 3      // Frames needed to confirm speech
    private let silenceFramesRequired: Int = 15    // Frames needed to confirm silence (longer to avoid cutting off)
    
    // Audio ducking for echo prevention
    private var duckingFactor: Float = 1.0         // 1.0 = full volume, 0.0 = muted
    private let duckingDuringPlayback: Float = 0.3 // Reduce mic sensitivity during AI playback
    
    private var chunkSize: Int {
        Int(sampleRate * chunkDurationMs / 1000) * 2
    }
    
    private override init() {
        super.init()
        setupNotifications()
        checkAirPodsConnection()
    }
    
    deinit {
        NotificationCenter.default.removeObserver(self)
    }
    
    // MARK: - Audio Session Setup
    
    func setupAudioSession() throws {
        let session = AVAudioSession.sharedInstance()
        
        // Use .voiceChat mode for built-in echo cancellation (AEC) and noise suppression
        // This enables VoiceProcessingIO audio unit which provides hardware-level AEC
        // CRITICAL: Do NOT use .mixWithOthers as it disables AEC
        try session.setCategory(
            .playAndRecord,
            mode: .voiceChat,
            options: [.allowBluetooth, .allowBluetoothA2DP, .defaultToSpeaker]
        )
        
        // Set preferred sample rate - iOS will use closest available
        try session.setPreferredSampleRate(sampleRate)
        
        // Small buffer for low latency (10ms)
        try session.setPreferredIOBufferDuration(0.01)
        
        // Activate session
        try session.setActive(true, options: .notifyOthersOnDeactivation)
        
        checkAirPodsConnection()
        
        print("Audio session configured - Sample rate: \(session.sampleRate), AirPods: \(isAirPodsConnected)")
        print("Audio session mode: \(session.mode.rawValue), category: \(session.category.rawValue)")
    }
    
    // MARK: - Audio Ducking Control
    
    /// Call this when AI starts speaking to reduce mic sensitivity
    func setAIPlaybackActive(_ active: Bool) {
        isAIPlaying = active
        duckingFactor = active ? duckingDuringPlayback : 1.0
        print("AudioService: AI playback \(active ? "started" : "ended"), ducking factor: \(duckingFactor)")
    }
    
    private func setupNotifications() {
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleRouteChange),
            name: AVAudioSession.routeChangeNotification,
            object: nil
        )
        
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleInterruption),
            name: AVAudioSession.interruptionNotification,
            object: nil
        )
    }
    
    @objc private func handleRouteChange(notification: Notification) {
        checkAirPodsConnection()
    }
    
    @objc private func handleInterruption(notification: Notification) {
        guard let userInfo = notification.userInfo,
              let typeValue = userInfo[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: typeValue) else {
            return
        }
        
        switch type {
        case .began:
            stopRecording()
        case .ended:
            if let optionsValue = userInfo[AVAudioSessionInterruptionOptionKey] as? UInt {
                let options = AVAudioSession.InterruptionOptions(rawValue: optionsValue)
                if options.contains(.shouldResume) {
                    try? setupAudioSession()
                }
            }
        @unknown default:
            break
        }
    }
    
    private func checkAirPodsConnection() {
        let route = AVAudioSession.sharedInstance().currentRoute
        
        isAirPodsConnected = route.outputs.contains { output in
            output.portType == .bluetoothA2DP ||
            output.portType == .bluetoothHFP ||
            output.portType == .bluetoothLE ||
            output.portName.lowercased().contains("airpod")
        }
        
        print("Audio route check - AirPods connected: \(isAirPodsConnected)")
        for output in route.outputs {
            print("  Output: \(output.portName) (\(output.portType.rawValue))")
        }
    }
    
    // MARK: - Recording (True Full-Duplex - Never Stops)
    
    private var hasTapInstalled = false
    private var startRecordingRetryCount = 0
    private let maxRetries = 3
    
    /// Start continuous recording - this should only be called once per call session
    /// Recording continues even during AI playback (hardware AEC handles echo)
    func startRecording() {
        guard state != .recording else {
            print("AudioService: Already recording (full-duplex mode)")
            return
        }
        
        print("AudioService: Starting CONTINUOUS recording (full-duplex mode)")
        
        do {
            try setupAudioSession()
            
            // Only reset if engine is in bad state
            if audioEngine.isRunning {
                print("AudioService: Engine already running, will reuse")
                state = .recording
                delegate?.audioService(self, didChangeState: .recording)
                return
            }
            
            // Remove existing tap if any
            if hasTapInstalled {
                print("AudioService: Removing existing tap")
                audioEngine.inputNode.removeTap(onBus: 0)
                hasTapInstalled = false
            }
            
            let inputNode = audioEngine.inputNode
            let inputFormat = inputNode.outputFormat(forBus: 0)
            
            print("AudioService: Input format - sampleRate: \(inputFormat.sampleRate), channels: \(inputFormat.channelCount)")
            
            guard let targetFormat = AudioConverter.createPCMFormat() else {
                throw NSError(domain: "AudioService", code: -1, userInfo: [NSLocalizedDescriptionKey: "Failed to create target format"])
            }
            
            guard let converter = AVAudioConverter(from: inputFormat, to: targetFormat) else {
                throw NSError(domain: "AudioService", code: -2, userInfo: [NSLocalizedDescriptionKey: "Failed to create audio converter"])
            }
            
            bufferLock.lock()
            audioBuffer = Data()
            consecutiveSpeechFrames = 0
            consecutiveSilenceFrames = 0
            bufferLock.unlock()
            
            inputNode.installTap(onBus: 0, bufferSize: 1024, format: inputFormat) { [weak self] buffer, _ in
                self?.processAudioBuffer(buffer, converter: converter, targetFormat: targetFormat)
            }
            hasTapInstalled = true
            
            audioEngine.prepare()
            try audioEngine.start()
            
            state = .recording
            startRecordingRetryCount = 0
            delegate?.audioService(self, didChangeState: .recording)
            
            print("AudioService: Continuous recording started successfully")
            
        } catch {
            print("AudioService: Failed to start recording: \(error)")
            
            if hasTapInstalled {
                audioEngine.inputNode.removeTap(onBus: 0)
                hasTapInstalled = false
            }
            
            if startRecordingRetryCount < maxRetries {
                startRecordingRetryCount += 1
                print("AudioService: Retrying (attempt \(startRecordingRetryCount)/\(maxRetries))")
                DispatchQueue.main.asyncAfter(deadline: .now() + 0.3) { [weak self] in
                    self?.startRecording()
                }
            } else {
                startRecordingRetryCount = 0
                state = .error(error.localizedDescription)
                delegate?.audioService(self, didEncounterError: error)
            }
        }
    }
    
    /// Stop recording - only call this when ending the call entirely
    func stopRecording() {
        guard state == .recording else {
            print("AudioService: Not recording, skipping stop")
            return
        }
        
        print("AudioService: Stopping recording (call ended)")
        
        if hasTapInstalled {
            audioEngine.inputNode.removeTap(onBus: 0)
            hasTapInstalled = false
        }
        audioEngine.stop()
        
        bufferLock.lock()
        audioBuffer = Data()
        bufferLock.unlock()
        
        state = .idle
        isSpeechDetected = false
        delegate?.audioService(self, didChangeState: .idle)
        
        print("AudioService: Recording stopped")
    }
    
    private func processAudioBuffer(_ buffer: AVAudioPCMBuffer, converter: AVAudioConverter, targetFormat: AVAudioFormat) {
        let ratio = targetFormat.sampleRate / buffer.format.sampleRate
        let outputFrameCapacity = AVAudioFrameCount(Double(buffer.frameLength) * ratio)
        
        guard let outputBuffer = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: outputFrameCapacity) else {
            return
        }
        
        var error: NSError?
        var inputBufferConsumed = false
        
        let inputBlock: AVAudioConverterInputBlock = { _, outStatus in
            if inputBufferConsumed {
                outStatus.pointee = .noDataNow
                return nil
            }
            inputBufferConsumed = true
            outStatus.pointee = .haveData
            return buffer
        }
        
        converter.convert(to: outputBuffer, error: &error, withInputFrom: inputBlock)
        
        if error != nil {
            return
        }
        
        guard let pcmData = AudioConverter.convertToInt16PCM(buffer: outputBuffer) else {
            return
        }
        
        // Calculate RMS level for the audio
        let rawLevel = AudioConverter.calculateRMS(from: pcmData)
        
        // Apply ducking factor (reduces level during AI playback)
        let adjustedLevel = rawLevel * duckingFactor
        
        // Update audio level on main thread
        DispatchQueue.main.async { [weak self] in
            self?.audioLevel = adjustedLevel
            self?.delegate?.audioService(self!, didUpdateLevel: adjustedLevel)
        }
        
        // Voice Activity Detection (VAD)
        let isSpeechFrame = performVAD(level: rawLevel)
        
        bufferLock.lock()
        audioBuffer.append(pcmData)
        
        while audioBuffer.count >= chunkSize {
            let chunkData = audioBuffer.prefix(chunkSize)
            audioBuffer = audioBuffer.dropFirst(chunkSize)
            
            // Only send audio if:
            // 1. Speech is detected (VAD), OR
            // 2. We're in the "tail" period after speech ended
            // 3. AND we're not in heavy ducking mode (AI speaking)
            let shouldSendAudio = (isSpeechDetected || isSpeechFrame) && duckingFactor > 0.5
            
            if shouldSendAudio {
                let chunk = AudioChunk(data: Data(chunkData))
                
                DispatchQueue.main.async { [weak self] in
                    guard let self = self else { return }
                    self.delegate?.audioService(self, didCaptureChunk: chunk)
                }
            }
        }
        bufferLock.unlock()
    }
    
    /// Simple Voice Activity Detection based on RMS level
    private func performVAD(level: Float) -> Bool {
        let wasSpeaking = isSpeechDetected
        
        if level > vadSpeechThreshold {
            consecutiveSpeechFrames += 1
            consecutiveSilenceFrames = 0
            
            if consecutiveSpeechFrames >= speechFramesRequired && !isSpeechDetected {
                isSpeechDetected = true
                DispatchQueue.main.async { [weak self] in
                    guard let self = self else { return }
                    print("AudioService: VAD - Speech STARTED (level: \(level))")
                    self.delegate?.audioService(self, didDetectSpeech: true)
                }
            }
        } else if level < vadSilenceThreshold {
            consecutiveSilenceFrames += 1
            consecutiveSpeechFrames = 0
            
            if consecutiveSilenceFrames >= silenceFramesRequired && isSpeechDetected {
                isSpeechDetected = false
                DispatchQueue.main.async { [weak self] in
                    guard let self = self else { return }
                    print("AudioService: VAD - Speech ENDED (level: \(level))")
                    self.delegate?.audioService(self, didDetectSpeech: false)
                }
            }
        }
        
        return isSpeechDetected || wasSpeaking
    }
    
    // MARK: - Playback
    
    func playAudio(data: Data) {
        audioQueue.append(data)
        
        if !isPlayingQueue {
            playNextInQueue()
        }
    }
    
    private func playNextInQueue() {
        guard !audioQueue.isEmpty else {
            isPlayingQueue = false
            state = .idle
            delegate?.audioService(self, didChangeState: .idle)
            return
        }
        
        isPlayingQueue = true
        state = .playing
        delegate?.audioService(self, didChangeState: .playing)
        
        let audioData = audioQueue.removeFirst()
        
        do {
            audioPlayer = try AVAudioPlayer(data: audioData)
            audioPlayer?.delegate = self
            audioPlayer?.prepareToPlay()
            audioPlayer?.play()
        } catch {
            print("Failed to play audio: \(error)")
            playNextInQueue()
        }
    }
    
    func stopPlayback() {
        audioPlayer?.stop()
        audioPlayer = nil
        audioQueue.removeAll()
        isPlayingQueue = false
        state = .idle
        delegate?.audioService(self, didChangeState: .idle)
    }
    
    func clearPlaybackQueue() {
        audioQueue.removeAll()
    }
}

extension AudioService: AVAudioPlayerDelegate {
    func audioPlayerDidFinishPlaying(_ player: AVAudioPlayer, successfully flag: Bool) {
        DispatchQueue.main.async { [weak self] in
            self?.playNextInQueue()
        }
    }
    
    func audioPlayerDecodeErrorDidOccur(_ player: AVAudioPlayer, error: Error?) {
        print("Audio decode error: \(error?.localizedDescription ?? "unknown")")
        DispatchQueue.main.async { [weak self] in
            self?.playNextInQueue()
        }
    }
}
