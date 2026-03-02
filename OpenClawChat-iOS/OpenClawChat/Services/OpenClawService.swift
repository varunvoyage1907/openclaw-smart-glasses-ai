import Foundation
import Combine

protocol OpenClawDelegate: AnyObject {
    func openClawDidConnect(_ service: OpenClawService)
    func openClawDidDisconnect(_ service: OpenClawService, error: Error?)
    func openClaw(_ service: OpenClawService, didReceiveResponse text: String, isComplete: Bool)
    func openClaw(_ service: OpenClawService, didEncounterError error: Error)
}

class OpenClawService: NSObject, ObservableObject {
    
    /// Shared singleton instance
    static let shared = OpenClawService()
    
    weak var delegate: OpenClawDelegate?
    
    private var webSocket: WebSocketManager?
    private var baseURL: String = ""
    private var token: String = ""
    
    @Published private(set) var isConnected = false
    @Published private(set) var isAuthenticated = false
    @Published private(set) var currentResponse = ""
    
    private var messageCounter = 0
    private var pendingResponse = ""
    private var waitingForAuth = false
    private var hasCompletedResponse = false
    
    override init() {
        super.init()
    }
    
    func configure(url: String, token: String) {
        self.baseURL = url
        self.token = token
    }
    
    func connect() {
        guard !baseURL.isEmpty else {
            let error = NSError(domain: "OpenClaw", code: -1, userInfo: [NSLocalizedDescriptionKey: "URL not configured"])
            delegate?.openClaw(self, didEncounterError: error)
            return
        }
        
        disconnect()
        
        var wsURL = baseURL
        if wsURL.hasPrefix("http://") {
            wsURL = wsURL.replacingOccurrences(of: "http://", with: "ws://")
        } else if wsURL.hasPrefix("https://") {
            wsURL = wsURL.replacingOccurrences(of: "https://", with: "wss://")
        } else if !wsURL.hasPrefix("ws://") && !wsURL.hasPrefix("wss://") {
            wsURL = "ws://" + wsURL
        }
        
        guard let url = URL(string: wsURL) else {
            let error = NSError(domain: "OpenClaw", code: -2, userInfo: [NSLocalizedDescriptionKey: "Invalid URL"])
            delegate?.openClaw(self, didEncounterError: error)
            return
        }
        
        webSocket = WebSocketManager()
        webSocket?.delegate = self
        
        // Origin must be the http:// version of the WebSocket URL
        var originURL = wsURL
        if originURL.hasPrefix("ws://") {
            originURL = originURL.replacingOccurrences(of: "ws://", with: "http://")
        } else if originURL.hasPrefix("wss://") {
            originURL = originURL.replacingOccurrences(of: "wss://", with: "https://")
        }
        
        let headers = ["Origin": originURL]
        webSocket?.connect(to: url, headers: headers)
        
        print("OpenClaw: Connecting to \(wsURL) with Origin: \(originURL)")
    }
    
    func disconnect() {
        webSocket?.disconnect()
        webSocket = nil
        isConnected = false
        isAuthenticated = false
        waitingForAuth = false
        currentResponse = ""
        pendingResponse = ""
    }
    
    func sendMessage(_ text: String, prefix: String = "[Chat]") {
        guard isConnected && isAuthenticated else {
            print("OpenClaw: Cannot send message - connected=\(isConnected), authenticated=\(isAuthenticated)")
            return
        }
        
        messageCounter += 1
        pendingResponse = ""
        currentResponse = ""
        hasCompletedResponse = false
        
        let message: [String: Any] = [
            "type": "req",
            "id": "chat-\(messageCounter)",
            "method": "chat.send",
            "params": [
                "sessionKey": "agent:main:main",
                "message": "\(prefix) \(text)",
                "idempotencyKey": UUID().uuidString
            ]
        ]
        
        if let jsonData = try? JSONSerialization.data(withJSONObject: message),
           let jsonString = String(data: jsonData, encoding: .utf8) {
            webSocket?.send(text: jsonString)
            print("OpenClaw: Sent message with prefix '\(prefix)': \(text)")
        }
    }
    
    /// Send a message with an image attachment to the AI
    func sendMessageWithImage(_ text: String, imageData: Data, mimeType: String = "image/jpeg", fileName: String = "capture.jpg") {
        guard isConnected && isAuthenticated else {
            print("OpenClaw: Cannot send message with image - connected=\(isConnected), authenticated=\(isAuthenticated)")
            return
        }
        
        messageCounter += 1
        pendingResponse = ""
        currentResponse = ""
        hasCompletedResponse = false
        
        let base64Image = imageData.base64EncodedString()
        
        let attachment: [String: Any] = [
            "type": "image",
            "mimeType": mimeType,
            "fileName": fileName,
            "content": base64Image
        ]
        
        let message: [String: Any] = [
            "type": "req",
            "id": "chat-\(messageCounter)",
            "method": "chat.send",
            "params": [
                "sessionKey": "agent:main:main",
                "message": text,
                "attachments": [attachment],
                "idempotencyKey": UUID().uuidString
            ]
        ]
        
        if let jsonData = try? JSONSerialization.data(withJSONObject: message),
           let jsonString = String(data: jsonData, encoding: .utf8) {
            webSocket?.send(text: jsonString)
            print("OpenClaw: Sent message with image (\(imageData.count) bytes): \(text)")
        }
    }
    
    private func handleMessage(_ text: String) {
        guard let data = text.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            print("OpenClaw: Failed to parse message")
            return
        }
        
        let type = json["type"] as? String ?? ""
        let event = json["event"] as? String ?? ""
        
        // Handle connect.challenge
        if type == "event" && event == "connect.challenge" {
            print("OpenClaw: Received challenge, sending connect request")
            sendConnectRequest()
            return
        }
        
        // Handle agent events (streaming response)
        if type == "event" && event == "agent" {
            handleAgentEvent(json)
            return
        }
        
        // Handle chat events (final response)
        if type == "event" && event == "chat" {
            handleChatEvent(json)
            return
        }
        
        // Handle response to our requests
        if type == "res" {
            handleResponse(json)
            return
        }
        
        // Ignore tick, health events silently
        if event == "tick" || event == "health" {
            return
        }
        
        print("OpenClaw: Unhandled message type=\(type), event=\(event)")
    }
    
    private func handleResponse(_ json: [String: Any]) {
        let id = json["id"] as? String ?? ""
        
        if id == "connect-1" {
            if let error = json["error"] as? [String: Any] {
                let message = error["message"] as? String ?? "Authentication failed"
                print("OpenClaw: Auth error: \(message)")
                let err = NSError(domain: "OpenClaw", code: -3, userInfo: [NSLocalizedDescriptionKey: message])
                delegate?.openClaw(self, didEncounterError: err)
            } else {
                print("OpenClaw: Authentication successful")
                isAuthenticated = true
                waitingForAuth = false
                delegate?.openClawDidConnect(self)
            }
        } else if let error = json["error"] as? [String: Any] {
            let message = error["message"] as? String ?? "Unknown error"
            print("OpenClaw: Response error: \(message)")
            let err = NSError(domain: "OpenClaw", code: -3, userInfo: [NSLocalizedDescriptionKey: message])
            delegate?.openClaw(self, didEncounterError: err)
        }
    }
    
    private func sendConnectRequest() {
        guard !waitingForAuth && !isAuthenticated else {
            print("OpenClaw: Already waiting for auth or authenticated, skipping connect request")
            return
        }
        
        waitingForAuth = true
        
        let request: [String: Any] = [
            "type": "req",
            "id": "connect-1",
            "method": "connect",
            "params": [
                "minProtocol": 3,
                "maxProtocol": 3,
                "client": [
                    "id": "openclaw-ios",
                    "displayName": "OpenClaw iOS",
                    "version": "1.0.0",
                    "platform": "ios",
                    "mode": "webchat"
                ],
                "role": "operator",
                "scopes": ["operator.read", "operator.write"],
                "auth": [
                    "token": token
                ]
            ]
        ]
        
        if let jsonData = try? JSONSerialization.data(withJSONObject: request),
           let jsonString = String(data: jsonData, encoding: .utf8) {
            print("OpenClaw: Sending connect request")
            webSocket?.send(text: jsonString)
        }
    }
    
    private func handleAgentEvent(_ json: [String: Any]) {
        guard let payload = json["payload"] as? [String: Any],
              let stream = payload["stream"] as? String else { return }
        
        // Handle assistant stream (the actual response text)
        if stream == "assistant" {
            if let dataObj = payload["data"] as? [String: Any],
               let text = dataObj["text"] as? String {
                pendingResponse = text
                currentResponse = text
                delegate?.openClaw(self, didReceiveResponse: text, isComplete: false)
            }
        }
        
        // Handle lifecycle events - mark response complete
        if stream == "lifecycle" {
            if let dataObj = payload["data"] as? [String: Any],
               let phase = dataObj["phase"] as? String {
                if phase == "end" && !pendingResponse.isEmpty && !hasCompletedResponse {
                    print("OpenClaw: Response complete: \(pendingResponse.prefix(100))...")
                    hasCompletedResponse = true
                    delegate?.openClaw(self, didReceiveResponse: pendingResponse, isComplete: true)
                    pendingResponse = ""
                }
            }
        }
    }
    
    private func handleChatEvent(_ json: [String: Any]) {
        // Ignore chat events - we handle everything via agent events
        // This prevents duplicate responses
    }
}

extension OpenClawService: WebSocketDelegate {
    func webSocketDidConnect() {
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.isConnected = true
            print("OpenClaw: WebSocket connected, waiting for challenge...")
        }
    }
    
    func webSocketDidDisconnect(error: Error?) {
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            let wasAuthenticated = self.isAuthenticated
            self.isConnected = false
            self.isAuthenticated = false
            self.waitingForAuth = false
            print("OpenClaw: WebSocket disconnected: \(error?.localizedDescription ?? "no error")")
            if wasAuthenticated || error != nil {
                self.delegate?.openClawDidDisconnect(self, error: error)
            }
        }
    }
    
    func webSocketDidReceiveMessage(_ message: String) {
        DispatchQueue.main.async { [weak self] in
            self?.handleMessage(message)
        }
    }
    
    func webSocketDidReceiveData(_ data: Data) {
        if let text = String(data: data, encoding: .utf8) {
            DispatchQueue.main.async { [weak self] in
                self?.handleMessage(text)
            }
        }
    }
}
