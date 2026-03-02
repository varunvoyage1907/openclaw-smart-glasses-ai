import Foundation
import AVFoundation

struct AudioChunk {
    let data: Data
    let timestamp: Date
    let sampleRate: Int
    let channelCount: Int
    
    init(data: Data, timestamp: Date = Date(), sampleRate: Int = 16000, channelCount: Int = 1) {
        self.data = data
        self.timestamp = timestamp
        self.sampleRate = sampleRate
        self.channelCount = channelCount
    }
    
    var base64Encoded: String {
        return data.base64EncodedString()
    }
    
    var durationMs: Double {
        let bytesPerSample = 2
        let totalSamples = data.count / (bytesPerSample * channelCount)
        return Double(totalSamples) / Double(sampleRate) * 1000.0
    }
}

enum AudioState: Equatable {
    case idle
    case recording
    case processing
    case playing
    case error(String)
}
