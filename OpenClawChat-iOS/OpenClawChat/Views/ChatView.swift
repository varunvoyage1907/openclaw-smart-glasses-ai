import SwiftUI
import PhotosUI

struct ChatView: View {
    @StateObject private var viewModel = ChatViewModel.shared
    @State private var messageText = ""
    @State private var showSettings = false
    @FocusState private var isTextFieldFocused: Bool
    
    // Image attachment
    @State private var selectedItem: PhotosPickerItem?
    @State private var selectedImageData: Data?
    @State private var showImagePreview = false
    
    var body: some View {
        ZStack {
            LinearGradient(
                gradient: Gradient(colors: [Color(hex: "1A1A2E"), Color(hex: "16213E")]),
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea()
            .onTapGesture {
                isTextFieldFocused = false
            }
            
            VStack(spacing: 0) {
                headerView
                
                connectionStatusBar
                
                messagesView
                
                inputView
            }
        }
        .sheet(isPresented: $showSettings) {
            SettingsView()
        }
        .onAppear {
            // Always try to reconnect when view appears
            viewModel.connect()
        }
        .gesture(
            DragGesture(minimumDistance: 30, coordinateSpace: .local)
                .onEnded { value in
                    if value.translation.height > 50 {
                        isTextFieldFocused = false
                    }
                }
        )
    }
    
    private var headerView: some View {
        HStack {
            VStack(alignment: .leading, spacing: 4) {
                Text("OpenClaw Chat")
                    .font(.title2)
                    .fontWeight(.bold)
                    .foregroundColor(.white)
            }
            
            Spacer()
            
            // Clear chat button
            Button(action: { viewModel.clearChatHistory() }) {
                Image(systemName: "trash")
                    .font(.title3)
                    .foregroundColor(.gray)
            }
            .padding(.trailing, 8)
            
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
            
            Text(viewModel.isConnected ? "Connected" : "Disconnected")
                .font(.caption)
                .foregroundColor(.gray)
            
            Spacer()
            
            if !viewModel.isConnected {
                Button("Reconnect") {
                    viewModel.connect()
                }
                .font(.caption)
                .foregroundColor(.cyan)
            }
        }
        .padding(.horizontal)
        .padding(.vertical, 8)
        .background(Color.black.opacity(0.3))
    }
    
    private var messagesView: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 12) {
                    ForEach(viewModel.messages) { message in
                        ChatBubble(message: message)
                            .id(message.id)
                    }
                    
                    if viewModel.isTyping {
                        TypingIndicator()
                    }
                }
                .padding()
            }
            .onChange(of: viewModel.messages.count) { _, _ in
                if let lastMessage = viewModel.messages.last {
                    withAnimation {
                        proxy.scrollTo(lastMessage.id, anchor: .bottom)
                    }
                }
            }
        }
    }
    
    private var inputView: some View {
        VStack(spacing: 0) {
            Divider()
                .background(Color.gray.opacity(0.3))
            
            // Image preview if selected
            if let imageData = selectedImageData, let uiImage = UIImage(data: imageData) {
                HStack {
                    Image(uiImage: uiImage)
                        .resizable()
                        .scaledToFit()
                        .frame(height: 80)
                        .cornerRadius(8)
                    
                    Spacer()
                    
                    Button(action: { 
                        selectedImageData = nil
                        selectedItem = nil
                    }) {
                        Image(systemName: "xmark.circle.fill")
                            .font(.title2)
                            .foregroundColor(.red)
                    }
                }
                .padding(.horizontal)
                .padding(.top, 8)
            }
            
            HStack(spacing: 12) {
                // Photo picker button
                PhotosPicker(selection: $selectedItem, matching: .images) {
                    Image(systemName: "photo.on.rectangle")
                        .font(.system(size: 22))
                        .foregroundColor(.cyan)
                }
                .onChange(of: selectedItem) { _, newItem in
                    Task {
                        if let data = try? await newItem?.loadTransferable(type: Data.self) {
                            selectedImageData = data
                        }
                    }
                }
                
                TextField("Type a message...", text: $messageText)
                    .textFieldStyle(.plain)
                    .padding(12)
                    .background(Color.white.opacity(0.1))
                    .cornerRadius(20)
                    .foregroundColor(.white)
                    .focused($isTextFieldFocused)
                    .onSubmit {
                        sendMessage()
                    }
                
                Button(action: sendMessage) {
                    Image(systemName: "arrow.up.circle.fill")
                        .font(.system(size: 32))
                        .foregroundColor(canSend ? .cyan : .gray)
                }
                .disabled(!canSend)
            }
            .padding()
            .background(Color(hex: "1A1A2E"))
        }
    }
    
    private var canSend: Bool {
        viewModel.isConnected && (!messageText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty || selectedImageData != nil)
    }
    
    private func sendMessage() {
        let text = messageText.trimmingCharacters(in: .whitespacesAndNewlines)
        
        // If we have an image, send with image
        if let imageData = selectedImageData {
            let messageForImage = text.isEmpty ? "What do you see in this image?" : text
            viewModel.sendMessageWithImage(messageForImage, imageData: imageData)
            selectedImageData = nil
            selectedItem = nil
            messageText = ""
            return
        }
        
        // Otherwise send text only
        guard !text.isEmpty else { return }
        viewModel.sendMessage(text)
        messageText = ""
    }
}

struct ChatBubble: View {
    let message: Message
    
    var body: some View {
        HStack {
            if message.isUser {
                Spacer(minLength: 60)
            }
            
            VStack(alignment: message.isUser ? .trailing : .leading, spacing: 4) {
                Text(message.content)
                    .font(.body)
                    .foregroundColor(.white)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                    .background(
                        RoundedRectangle(cornerRadius: 16)
                            .fill(message.isUser ? Color.blue : Color.gray.opacity(0.3))
                    )
                
                Text(formatTime(message.timestamp))
                    .font(.caption2)
                    .foregroundColor(.gray)
            }
            
            if !message.isUser {
                Spacer(minLength: 60)
            }
        }
    }
    
    private func formatTime(_ date: Date) -> String {
        let formatter = DateFormatter()
        formatter.timeStyle = .short
        return formatter.string(from: date)
    }
}

struct TypingIndicator: View {
    @State private var animating = false
    
    var body: some View {
        HStack(spacing: 4) {
            ForEach(0..<3) { index in
                Circle()
                    .fill(Color.gray)
                    .frame(width: 8, height: 8)
                    .scaleEffect(animating ? 1.0 : 0.5)
                    .animation(
                        .easeInOut(duration: 0.6)
                        .repeatForever()
                        .delay(Double(index) * 0.2),
                        value: animating
                    )
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(
            RoundedRectangle(cornerRadius: 16)
                .fill(Color.gray.opacity(0.3))
        )
        .onAppear {
            animating = true
        }
    }
}

class ChatViewModel: ObservableObject {
    
    // Shared instance for sending system prompts from anywhere
    static let shared = ChatViewModel()
    
    @Published var messages: [Message] = [] {
        didSet {
            saveChatHistory()
        }
    }
    @Published var isConnected = false
    @Published var isTyping = false
    
    private let settings = AppSettings.shared
    private let openClawService = OpenClawService.shared
    private var currentResponseId: UUID?
    
    // Chat history persistence
    private let chatHistoryKey = "chatHistory"
    private let maxHistoryMessages = 100  // Keep last 100 messages
    
    init() {
        openClawService.delegate = self
        loadChatHistory()
        
        // Auto-connect when initialized (for shared instance)
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in
            self?.connect()
        }
    }
    
    // MARK: - System Prompt
    
    /// Send a system prompt to OpenClaw as a user message (AI will respond to it)
    func sendSystemPrompt(_ text: String) {
        guard openClawService.isConnected && openClawService.isAuthenticated else {
            print("ChatViewModel: Cannot send system prompt - not connected")
            return
        }
        
        print("ChatViewModel: Sending system prompt as user: \(text)")
        
        // Add as user message in chat
        let userMessage = Message(content: text, isUser: true)
        DispatchQueue.main.async {
            self.messages.append(userMessage)
            self.isTyping = true
        }
        
        // Create response message for AI response
        let responseMessage = Message(content: "", isUser: false)
        self.currentResponseId = responseMessage.id
        DispatchQueue.main.async {
            self.messages.append(responseMessage)
        }
        
        // Send to OpenClaw as regular chat message
        openClawService.sendMessage(text, prefix: "[Chat]")
    }
    
    // MARK: - Chat History Persistence
    
    private func saveChatHistory() {
        // Keep only recent messages to prevent excessive storage
        let messagesToSave = Array(messages.suffix(maxHistoryMessages))
        
        do {
            let data = try JSONEncoder().encode(messagesToSave)
            UserDefaults.standard.set(data, forKey: chatHistoryKey)
        } catch {
            print("ChatViewModel: Failed to save chat history - \(error)")
        }
    }
    
    private func loadChatHistory() {
        guard let data = UserDefaults.standard.data(forKey: chatHistoryKey) else {
            print("ChatViewModel: No chat history found")
            return
        }
        
        do {
            let savedMessages = try JSONDecoder().decode([Message].self, from: data)
            // Don't trigger didSet while loading
            messages = savedMessages
            print("ChatViewModel: Loaded \(savedMessages.count) messages from history")
        } catch {
            print("ChatViewModel: Failed to load chat history - \(error)")
        }
    }
    
    func clearChatHistory() {
        messages.removeAll()
        UserDefaults.standard.removeObject(forKey: chatHistoryKey)
        print("ChatViewModel: Chat history cleared")
    }
    
    func connect() {
        guard !settings.openClawURL.isEmpty else {
            messages.append(Message(content: "Please configure OpenClaw URL in Settings", isUser: false))
            return
        }
        
        // Skip if already connected and authenticated
        if openClawService.isConnected && openClawService.isAuthenticated {
            print("ChatViewModel: Already connected, skipping reconnect")
            return
        }
        
        print("ChatViewModel: Connecting to OpenClaw...")
        openClawService.configure(url: settings.openClawURL, token: settings.openClawToken)
        openClawService.connect()
    }
    
    func sendMessage(_ text: String) {
        let userMessage = Message(content: text, isUser: true)
        messages.append(userMessage)
        
        isTyping = true
        currentResponseId = nil
        
        openClawService.sendMessage(text)
    }
    
    func sendMessageWithImage(_ text: String, imageData: Data) {
        // Show user message with image indicator
        let userMessage = Message(content: "\(text) [Image attached]", isUser: true)
        messages.append(userMessage)
        
        isTyping = true
        currentResponseId = nil
        
        openClawService.sendMessageWithImage(text, imageData: imageData)
    }
    
    func disconnect() {
        openClawService.disconnect()
    }
}

extension ChatViewModel: OpenClawDelegate {
    func openClawDidConnect(_ service: OpenClawService) {
        DispatchQueue.main.async {
            self.isConnected = true
            // Only show welcome message if this is a fresh chat (no history)
            if self.messages.isEmpty {
                // Don't save this welcome message to history
                let welcomeMsg = Message(content: "Connected to OpenClaw. How can I help you?", isUser: false)
                // Temporarily remove observer to avoid saving
                self.messages = [welcomeMsg]
            }
        }
    }
    
    func openClawDidDisconnect(_ service: OpenClawService, error: Error?) {
        DispatchQueue.main.async {
            self.isConnected = false
            self.isTyping = false
        }
    }
    
    func openClaw(_ service: OpenClawService, didReceiveResponse text: String, isComplete: Bool) {
        DispatchQueue.main.async {
            if self.currentResponseId == nil {
                let newMessage = Message(content: text, isUser: false)
                self.currentResponseId = newMessage.id
                self.messages.append(newMessage)
            } else if let id = self.currentResponseId,
                      let index = self.messages.firstIndex(where: { $0.id == id }) {
                self.messages[index] = Message(id: id, content: text, isUser: false, timestamp: self.messages[index].timestamp)
            }
            
            if isComplete {
                self.isTyping = false
                self.currentResponseId = nil
            }
        }
    }
    
    func openClaw(_ service: OpenClawService, didEncounterError error: Error) {
        DispatchQueue.main.async {
            self.isTyping = false
            self.messages.append(Message(content: "Error: \(error.localizedDescription)", isUser: false))
        }
    }
}

struct ChatView_Previews: PreviewProvider {
    static var previews: some View {
        ChatView()
    }
}
