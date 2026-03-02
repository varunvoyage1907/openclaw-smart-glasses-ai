import Foundation

struct Message: Identifiable, Equatable, Codable {
    let id: UUID
    let content: String
    let isUser: Bool
    let timestamp: Date
    
    init(id: UUID = UUID(), content: String, isUser: Bool, timestamp: Date = Date()) {
        self.id = id
        self.content = content
        self.isUser = isUser
        self.timestamp = timestamp
    }
}

struct TranscriptEntry: Identifiable {
    let id: UUID
    var text: String
    let isUser: Bool
    let timestamp: Date
    var isPartial: Bool
    
    init(id: UUID = UUID(), text: String, isUser: Bool, timestamp: Date = Date(), isPartial: Bool = false) {
        self.id = id
        self.text = text
        self.isUser = isUser
        self.timestamp = timestamp
        self.isPartial = isPartial
    }
}
