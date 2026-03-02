import Foundation

protocol WebSocketDelegate: AnyObject {
    func webSocketDidConnect()
    func webSocketDidDisconnect(error: Error?)
    func webSocketDidReceiveMessage(_ message: String)
    func webSocketDidReceiveData(_ data: Data)
}

class WebSocketManager: NSObject {
    private var webSocketTask: URLSessionWebSocketTask?
    private var urlSession: URLSession?
    private var pingTimer: Timer?
    
    weak var delegate: WebSocketDelegate?
    
    private(set) var isConnected = false
    private var url: URL?
    private var headers: [String: String] = [:]
    private var hasNotifiedConnect = false
    
    override init() {
        super.init()
    }
    
    func connect(to url: URL, headers: [String: String] = [:]) {
        self.url = url
        self.headers = headers
        self.hasNotifiedConnect = false
        
        disconnect()
        
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 300
        
        urlSession = URLSession(configuration: config, delegate: self, delegateQueue: .main)
        
        var request = URLRequest(url: url)
        request.timeoutInterval = 30
        
        for (key, value) in headers {
            request.setValue(value, forHTTPHeaderField: key)
        }
        
        webSocketTask = urlSession?.webSocketTask(with: request)
        webSocketTask?.resume()
        
        receiveMessage()
        startPingTimer()
    }
    
    func disconnect() {
        stopPingTimer()
        webSocketTask?.cancel(with: .goingAway, reason: nil)
        webSocketTask = nil
        urlSession?.invalidateAndCancel()
        urlSession = nil
        isConnected = false
        hasNotifiedConnect = false
    }
    
    func send(text: String) {
        guard isConnected else {
            print("WebSocket: Cannot send - not connected")
            return
        }
        
        let message = URLSessionWebSocketTask.Message.string(text)
        webSocketTask?.send(message) { [weak self] error in
            if let error = error {
                print("WebSocket send error: \(error)")
                self?.handleDisconnect(error: error)
            }
        }
    }
    
    func send(data: Data) {
        guard isConnected else { return }
        
        let message = URLSessionWebSocketTask.Message.data(data)
        webSocketTask?.send(message) { [weak self] error in
            if let error = error {
                print("WebSocket send error: \(error)")
                self?.handleDisconnect(error: error)
            }
        }
    }
    
    private func receiveMessage() {
        webSocketTask?.receive { [weak self] result in
            guard let self = self else { return }
            
            switch result {
            case .success(let message):
                switch message {
                case .string(let text):
                    self.delegate?.webSocketDidReceiveMessage(text)
                case .data(let data):
                    self.delegate?.webSocketDidReceiveData(data)
                @unknown default:
                    break
                }
                self.receiveMessage()
                
            case .failure(let error):
                self.handleDisconnect(error: error)
            }
        }
    }
    
    private func startPingTimer() {
        pingTimer = Timer.scheduledTimer(withTimeInterval: 15, repeats: true) { [weak self] _ in
            self?.webSocketTask?.sendPing { error in
                if let error = error {
                    print("Ping error: \(error)")
                }
            }
        }
    }
    
    private func stopPingTimer() {
        pingTimer?.invalidate()
        pingTimer = nil
    }
    
    private func handleDisconnect(error: Error?) {
        guard isConnected else { return }
        isConnected = false
        stopPingTimer()
        delegate?.webSocketDidDisconnect(error: error)
    }
}

extension WebSocketManager: URLSessionWebSocketDelegate {
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didOpenWithProtocol protocol: String?) {
        print("WebSocket: Connection opened")
        isConnected = true
        if !hasNotifiedConnect {
            hasNotifiedConnect = true
            delegate?.webSocketDidConnect()
        }
    }
    
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask, didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        print("WebSocket: Connection closed with code \(closeCode)")
        handleDisconnect(error: nil)
    }
    
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if let error = error {
            print("WebSocket: Task completed with error: \(error)")
            handleDisconnect(error: error)
        }
    }
}
