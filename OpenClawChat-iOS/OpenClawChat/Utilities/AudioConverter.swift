import Foundation
import AVFoundation

class AudioConverter {
    static let targetSampleRate: Double = 16000
    static let targetChannels: AVAudioChannelCount = 1
    
    static func convertToInt16PCM(buffer: AVAudioPCMBuffer) -> Data? {
        guard let floatData = buffer.floatChannelData else { return nil }
        
        let frameCount = Int(buffer.frameLength)
        var int16Data = Data(count: frameCount * 2)
        
        int16Data.withUnsafeMutableBytes { rawBufferPointer in
            guard let int16Pointer = rawBufferPointer.bindMemory(to: Int16.self).baseAddress else { return }
            
            for i in 0..<frameCount {
                let floatSample = floatData[0][i]
                let clampedSample = max(-1.0, min(1.0, floatSample))
                int16Pointer[i] = Int16(clampedSample * Float(Int16.max))
            }
        }
        
        return int16Data
    }
    
    static func createPCMFormat(sampleRate: Double = targetSampleRate, channels: AVAudioChannelCount = targetChannels) -> AVAudioFormat? {
        return AVAudioFormat(
            commonFormat: .pcmFormatFloat32,
            sampleRate: sampleRate,
            channels: channels,
            interleaved: false
        )
    }
    
    static func createInt16Format(sampleRate: Double = targetSampleRate, channels: AVAudioChannelCount = targetChannels) -> AVAudioFormat? {
        return AVAudioFormat(
            commonFormat: .pcmFormatInt16,
            sampleRate: sampleRate,
            channels: channels,
            interleaved: true
        )
    }
    
    static func resampleBuffer(_ buffer: AVAudioPCMBuffer, to targetFormat: AVAudioFormat) -> AVAudioPCMBuffer? {
        guard let converter = AVAudioConverter(from: buffer.format, to: targetFormat) else {
            return nil
        }
        
        let ratio = targetFormat.sampleRate / buffer.format.sampleRate
        let outputFrameCapacity = AVAudioFrameCount(Double(buffer.frameLength) * ratio)
        
        guard let outputBuffer = AVAudioPCMBuffer(pcmFormat: targetFormat, frameCapacity: outputFrameCapacity) else {
            return nil
        }
        
        var error: NSError?
        let inputBlock: AVAudioConverterInputBlock = { _, outStatus in
            outStatus.pointee = .haveData
            return buffer
        }
        
        converter.convert(to: outputBuffer, error: &error, withInputFrom: inputBlock)
        
        if let error = error {
            print("Audio conversion error: \(error)")
            return nil
        }
        
        return outputBuffer
    }
    
    static func calculateRMS(from data: Data) -> Float {
        let int16Array = data.withUnsafeBytes { rawBuffer in
            Array(rawBuffer.bindMemory(to: Int16.self))
        }
        
        guard !int16Array.isEmpty else { return 0 }
        
        var sum: Float = 0
        for sample in int16Array {
            let normalized = Float(sample) / Float(Int16.max)
            sum += normalized * normalized
        }
        
        return sqrt(sum / Float(int16Array.count))
    }
}
