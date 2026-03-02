import SwiftUI

struct TranscriptView: View {
    let entries: [TranscriptEntry]
    
    var body: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    ForEach(entries) { entry in
                        TranscriptBubble(entry: entry)
                            .id(entry.id)
                    }
                }
                .padding()
            }
            .onChange(of: entries.count) { _, _ in
                if let lastEntry = entries.last {
                    withAnimation {
                        proxy.scrollTo(lastEntry.id, anchor: .bottom)
                    }
                }
            }
        }
    }
}

struct TranscriptBubble: View {
    let entry: TranscriptEntry
    
    var body: some View {
        HStack {
            if entry.isUser {
                Spacer(minLength: 60)
            }
            
            VStack(alignment: entry.isUser ? .trailing : .leading, spacing: 4) {
                Text(entry.isUser ? "You" : "OpenClaw")
                    .font(.caption)
                    .foregroundColor(.gray)
                
                Text(entry.text)
                    .font(.body)
                    .foregroundColor(.white)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(
                        RoundedRectangle(cornerRadius: 16)
                            .fill(entry.isUser ? Color.blue : Color.gray.opacity(0.3))
                    )
                    .opacity(entry.isPartial ? 0.7 : 1.0)
                
                if entry.isPartial {
                    HStack(spacing: 4) {
                        Circle()
                            .fill(Color.cyan)
                            .frame(width: 6, height: 6)
                        Circle()
                            .fill(Color.cyan.opacity(0.6))
                            .frame(width: 6, height: 6)
                        Circle()
                            .fill(Color.cyan.opacity(0.3))
                            .frame(width: 6, height: 6)
                    }
                }
            }
            
            if !entry.isUser {
                Spacer(minLength: 60)
            }
        }
    }
}

struct TranscriptView_Previews: PreviewProvider {
    static var previews: some View {
        TranscriptView(entries: [
            TranscriptEntry(text: "Hello, how can I help you today?", isUser: false),
            TranscriptEntry(text: "What's the weather like?", isUser: true),
            TranscriptEntry(text: "The weather is sunny with a high of 25 degrees...", isUser: false, isPartial: true)
        ])
        .background(Color.black)
    }
}
