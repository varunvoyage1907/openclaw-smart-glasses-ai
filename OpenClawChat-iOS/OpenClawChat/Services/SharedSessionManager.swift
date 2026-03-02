import Foundation
import Combine

/// SharedSessionManager - Manages a single persistent session for both Chat and Voice
/// Uses ONE LiveKit room name that persists for the app's lifetime
@MainActor
class SharedSessionManager: ObservableObject {
    
    static let shared = SharedSessionManager()
    
    /// The persistent session ID - created once when app starts
    @Published private(set) var sessionId: String
    
    /// Timestamp when session was created
    @Published private(set) var sessionCreatedAt: Date
    
    /// Transcripts from voice calls (separate from main system, for debugging only)
    @Published var voiceTranscripts: [VoiceTranscriptEntry] = []
    
    private init() {
        // Check if we have a saved session ID
        if let savedId = UserDefaults.standard.string(forKey: "persistentSessionId"),
           let savedDate = UserDefaults.standard.object(forKey: "sessionCreatedAt") as? Date {
            // Check if session is less than 24 hours old
            if Date().timeIntervalSince(savedDate) < 24 * 60 * 60 {
                self.sessionId = savedId
                self.sessionCreatedAt = savedDate
                print("SharedSessionManager: Restored session ID = \(savedId)")
                return
            }
        }
        
        // Create new session
        let id = Self.generateSessionId()
        self.sessionId = id
        self.sessionCreatedAt = Date()
        
        // Save to UserDefaults
        UserDefaults.standard.set(id, forKey: "persistentSessionId")
        UserDefaults.standard.set(Date(), forKey: "sessionCreatedAt")
        
        print("SharedSessionManager: New session ID = \(id)")
    }
    
    /// Get the PERSISTENT room name for LiveKit
    /// This stays the same across app launches (for 24h)
    var roomName: String {
        return "session-\(sessionId)"
    }
    
    /// Reset the session (creates a new session ID)
    /// Call this when user explicitly wants to start a fresh conversation
    func resetSession() {
        sessionId = Self.generateSessionId()
        sessionCreatedAt = Date()
        voiceTranscripts.removeAll()
        
        // Save to UserDefaults
        UserDefaults.standard.set(sessionId, forKey: "persistentSessionId")
        UserDefaults.standard.set(Date(), forKey: "sessionCreatedAt")
        
        print("SharedSessionManager: Session reset, new ID = \(sessionId)")
    }
    
    /// Add a voice transcript entry (for debugging purposes only)
    func addVoiceTranscript(text: String, isUser: Bool, isPartial: Bool = false) {
        let entry = VoiceTranscriptEntry(
            text: text,
            isUser: isUser,
            timestamp: Date(),
            isPartial: isPartial
        )
        
        if isPartial, let lastIndex = voiceTranscripts.lastIndex(where: { $0.isUser == isUser && $0.isPartial }) {
            voiceTranscripts[lastIndex] = entry
        } else {
            voiceTranscripts.append(entry)
        }
    }
    
    /// Clear voice transcripts
    func clearVoiceTranscripts() {
        voiceTranscripts.removeAll()
    }
    
    private static func generateSessionId() -> String {
        return UUID().uuidString.prefix(8).uppercased()
    }
}

/// Voice transcript entry for debugging
struct VoiceTranscriptEntry: Identifiable {
    let id = UUID()
    var text: String
    let isUser: Bool
    let timestamp: Date
    var isPartial: Bool
}
