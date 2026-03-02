//
//  OpenClawNodeService.swift
//  OpenClawChat
//
//  Connects to OpenClaw as a NODE to register device capabilities (smart glasses camera)
//  This allows OpenClaw's AI to directly call camera.snap to capture images
//
//  Protocol: OpenClaw Gateway WebSocket
//  Role: node
//  Capabilities: camera
//  Commands: camera.snap
//

import Foundation
import CryptoKit
import UIKit

protocol OpenClawNodeDelegate: AnyObject {
    func nodeDidConnect()
    func nodeDidDisconnect(error: Error?)
    func nodeDidReceiveCameraSnapRequest(requestId: String, params: CameraSnapParams)
    func nodeDidFailPairing(error: String)
}

struct CameraSnapParams {
    let facing: String      // "back" or "front"
    let maxWidth: Int
    let quality: Double
    let format: String      // "jpg"
    let delayMs: Int
    
    init(from dict: [String: Any]) {
        self.facing = dict["facing"] as? String ?? "back"
        self.maxWidth = dict["maxWidth"] as? Int ?? 1600
        self.quality = dict["quality"] as? Double ?? 0.9
        self.format = dict["format"] as? String ?? "jpg"
        self.delayMs = dict["delayMs"] as? Int ?? 0
    }
}

class OpenClawNodeService: NSObject, ObservableObject {
    
    static let shared = OpenClawNodeService()
    
    weak var delegate: OpenClawNodeDelegate?
    
    private var webSocket: URLSessionWebSocketTask?
    private var urlSession: URLSession?
    private var baseURL: String = ""
    private var gatewayToken: String = ""
    private var deviceToken: String? = nil  // Issued after successful pairing
    
    @Published private(set) var isConnected = false
    @Published private(set) var isPaired = false
    @Published private(set) var glassesCapabilityEnabled = false
    
    // Device identity (Ed25519 keypair - required by OpenClaw Gateway)
    private var privateKey: Curve25519.Signing.PrivateKey!
    private var deviceId: String = ""
    private var publicKeyBase64URL: String = ""
    
    // Challenge state
    private var pendingNonce: String = ""
    private var pendingTimestamp: Int64 = 0
    
    // Persistence keys
    private let privateKeyKey = "openclaw_node_private_key"
    private let deviceTokenKey = "openclaw_device_token"
    
    // Reconnection
    private var shouldBeConnected = false
    private var reconnectAttempts = 0
    private let maxReconnectAttempts = 10
    private var reconnectTimer: Timer?
    
    // Ping/Pong
    private var pingTimer: Timer?
    private let pingInterval: TimeInterval = 30
    
    private override init() {
        super.init()
        setupDeviceIdentity()
        loadDeviceToken()
    }
    
    // MARK: - Device Identity Setup (Ed25519 - required by OpenClaw)
    
    private func setupDeviceIdentity() {
        // Migration: Clear old P256 key and device token if exists
        let oldKeyKey = "openclaw_node_private_key"
        let ed25519KeyKey = "openclaw_node_ed25519_key"
        
        // Check if we need to migrate from P256 to Ed25519
        if UserDefaults.standard.data(forKey: oldKeyKey) != nil {
            print("OpenClawNode: Migrating from P256 to Ed25519...")
            UserDefaults.standard.removeObject(forKey: oldKeyKey)
            UserDefaults.standard.removeObject(forKey: deviceTokenKey)  // Old token won't work
            UserDefaults.standard.removeObject(forKey: ed25519KeyKey)   // Force new key generation
        }
        
        // Load existing Ed25519 key or generate new one
        if let savedKeyData = UserDefaults.standard.data(forKey: ed25519KeyKey),
           let loadedKey = try? Curve25519.Signing.PrivateKey(rawRepresentation: savedKeyData) {
            privateKey = loadedKey
            print("OpenClawNode: Loaded existing Ed25519 keypair")
        } else {
            // Generate new Ed25519 key
            privateKey = Curve25519.Signing.PrivateKey()
            UserDefaults.standard.set(privateKey.rawRepresentation, forKey: ed25519KeyKey)
            print("OpenClawNode: Generated new Ed25519 keypair")
        }
        
        // Device ID = SHA256 of public key raw bytes (hex encoded)
        let publicKeyData = privateKey.publicKey.rawRepresentation
        let hash = SHA256.hash(data: publicKeyData)
        deviceId = hash.compactMap { String(format: "%02x", $0) }.joined()
        
        // Public key = raw bytes base64url encoded (no padding)
        publicKeyBase64URL = base64URLEncode(publicKeyData)
        
        print("OpenClawNode: Device ID = \(deviceId.prefix(16))...")
        print("OpenClawNode: Using Ed25519 key with v3 signature format")
    }
    
    /// Convert Data to base64url encoding (no padding, URL-safe characters)
    private func base64URLEncode(_ data: Data) -> String {
        return data.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-")
            .replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }
    
    private func loadDeviceToken() {
        // Load saved deviceToken - this is issued by OpenClaw after pairing approval
        // The token comes in the hello-ok response: payload.auth.deviceToken
        
        let migrationKey = "openclawnode_token_migration_v3"  // Bump version to force fresh pairing
        let didMigrate = UserDefaults.standard.bool(forKey: migrationKey)
        
        // One-time migration: clear old invalid tokens (device was removed from server)
        if !didMigrate {
            let oldToken = UserDefaults.standard.string(forKey: deviceTokenKey)
            if oldToken != nil {
                print("OpenClawNode: Migration - clearing old token to get fresh one from server")
                UserDefaults.standard.removeObject(forKey: deviceTokenKey)
            }
            UserDefaults.standard.set(true, forKey: migrationKey)
            UserDefaults.standard.synchronize()
        }
        
        let savedToken = UserDefaults.standard.string(forKey: deviceTokenKey)
        
        if let token = savedToken, !token.isEmpty {
            deviceToken = token
            print("OpenClawNode: Loaded saved deviceToken: \(token.prefix(8))...")
        } else {
            deviceToken = nil
            print("OpenClawNode: No saved deviceToken - will connect with gateway token")
            print("OpenClawNode: After approval, server will send deviceToken in hello-ok response")
        }
    }
    
    private func saveDeviceToken(_ token: String) {
        deviceToken = token
        UserDefaults.standard.set(token, forKey: deviceTokenKey)
        UserDefaults.standard.synchronize()  // Force immediate save
        print("OpenClawNode: ✓ SAVED deviceToken to persistent storage: \(token.prefix(8))...")
    }
    
    // MARK: - Connection
    
    func configure(url: String, token: String) {
        self.baseURL = url
        self.gatewayToken = token
    }
    
    func startConnection() {
        shouldBeConnected = true
        reconnectAttempts = 0
        connect()
    }
    
    func stopConnection() {
        print("OpenClawNode: Stopping connection")
        shouldBeConnected = false
        reconnectAttempts = 0
        stopAllTimers()
        disconnect()
    }
    
    private func connect() {
        guard shouldBeConnected else {
            print("OpenClawNode: Not connecting - shouldBeConnected is false")
            return
        }
        
        guard !baseURL.isEmpty else {
            print("OpenClawNode: URL not configured")
            return
        }
        
        guard !isConnected else {
            print("OpenClawNode: Already connected")
            return
        }
        
        var wsURL = baseURL
        if wsURL.hasPrefix("http://") {
            wsURL = wsURL.replacingOccurrences(of: "http://", with: "ws://")
        } else if wsURL.hasPrefix("https://") {
            wsURL = wsURL.replacingOccurrences(of: "https://", with: "wss://")
        } else if !wsURL.hasPrefix("ws://") && !wsURL.hasPrefix("wss://") {
            wsURL = "ws://" + wsURL
        }
        
        guard let url = URL(string: wsURL) else {
            print("OpenClawNode: Invalid URL")
            scheduleReconnect()
            return
        }
        
        // Clean up existing connection
        webSocket?.cancel()
        webSocket = nil
        urlSession?.invalidateAndCancel()
        urlSession = nil
        
        let config = URLSessionConfiguration.default
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 300
        
        urlSession = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        
        // Create request with Origin header
        var request = URLRequest(url: url)
        var originURL = wsURL
        if originURL.hasPrefix("ws://") {
            originURL = originURL.replacingOccurrences(of: "ws://", with: "http://")
        } else if originURL.hasPrefix("wss://") {
            originURL = originURL.replacingOccurrences(of: "wss://", with: "https://")
        }
        request.setValue(originURL, forHTTPHeaderField: "Origin")
        
        webSocket = urlSession?.webSocketTask(with: request)
        webSocket?.resume()
        
        print("OpenClawNode: Connecting to \(wsURL) as NODE")
    }
    
    private func disconnect() {
        print("OpenClawNode: Disconnecting")
        
        stopAllTimers()
        
        webSocket?.cancel(with: .goingAway, reason: nil)
        webSocket = nil
        urlSession?.invalidateAndCancel()
        urlSession = nil
        
        isConnected = false
        isPaired = false
    }
    
    // MARK: - Reconnection
    
    private func scheduleReconnect() {
        guard shouldBeConnected else { return }
        
        guard reconnectAttempts < maxReconnectAttempts else {
            print("OpenClawNode: Max reconnect attempts reached, waiting 10s")
            DispatchQueue.main.asyncAfter(deadline: .now() + 10) { [weak self] in
                guard let self = self, self.shouldBeConnected else { return }
                self.reconnectAttempts = 0
                self.connect()
            }
            return
        }
        
        let delays = [1.0, 1.0, 2.0, 3.0, 5.0, 5.0, 5.0, 10.0, 10.0, 10.0]
        let delay = delays[min(reconnectAttempts, delays.count - 1)]
        
        print("OpenClawNode: Reconnecting in \(delay)s (attempt \(reconnectAttempts + 1))")
        
        reconnectTimer?.invalidate()
        DispatchQueue.main.async { [weak self] in
            self?.reconnectTimer = Timer.scheduledTimer(withTimeInterval: delay, repeats: false) { [weak self] _ in
                guard let self = self, self.shouldBeConnected else { return }
                self.reconnectAttempts += 1
                self.connect()
            }
        }
    }
    
    private func stopAllTimers() {
        pingTimer?.invalidate()
        pingTimer = nil
        reconnectTimer?.invalidate()
        reconnectTimer = nil
    }
    
    // MARK: - Capability Control
    
    /// Track whether glasses are physically connected
    /// The node always declares camera capability, but capture will fail if glasses aren't ready
    func enableGlassesCapability(_ enabled: Bool) {
        glassesCapabilityEnabled = enabled
        print("OpenClawNode: Glasses \(enabled ? "CONNECTED" : "DISCONNECTED") - camera capture \(enabled ? "available" : "will fail")")
    }
    
    // MARK: - Command Response
    
    // Background queue for heavy operations (base64, compression)
    private static let processingQueue = DispatchQueue(label: "openclaw.node.processing", qos: .userInteractive)
    
    /// Respond to camera.snap with captured image (OPTIMIZED)
    /// Uses node.invoke.result REQUEST format (events need req response, not res)
    func respondToCameraSnap(requestId: String, imageData: Data, width: Int, height: Int) {
        guard isConnected else {
            print("OpenClawNode: Cannot respond - not connected")
            return
        }
        
        // OPTIMIZATION: Do heavy work (compression + base64) on background queue
        let capturedDeviceId = self.deviceId  // Capture for closure
        
        Self.processingQueue.async { [weak self] in
            guard let self = self else { return }
            
            // Compress only if needed (>5MB)
            var finalData = imageData
            if imageData.count > 5_000_000 {
                if let image = UIImage(data: imageData),
                   let compressed = image.jpegData(compressionQuality: 0.7) {
                    finalData = compressed
                }
            }
            
            // Base64 encode on background thread (this is slow for large images)
            let base64String = finalData.base64EncodedString()
            let resultId = "result-\(UUID().uuidString.prefix(8))"
            
            // Build request
            let request: [String: Any] = [
                "type": "req",
                "id": resultId,
                "method": "node.invoke.result",
                "params": [
                    "id": requestId,
                    "nodeId": capturedDeviceId,
                    "ok": true,
                    "payload": [
                        "format": "jpg",
                        "base64": base64String,
                        "width": width,
                        "height": height
                    ]
                ]
            ]
            
            // Send on main thread (WebSocket requirement)
            DispatchQueue.main.async {
                self.sendJSON(request)
                print("OpenClawNode: Sent node.invoke.result (\(finalData.count) bytes)")
            }
        }
    }
    
    /// Respond to camera.snap with error
    func respondToCameraSnapError(requestId: String, error: String) {
        guard isConnected else { return }
        
        // IMPORTANT: Events require a REQUEST with node.invoke.result, NOT a response frame
        let resultId = "result-\(UUID().uuidString)"
        let request: [String: Any] = [
            "type": "req",
            "id": resultId,
            "method": "node.invoke.result",
            "params": [
                "id": requestId,
                "nodeId": deviceId,
                "ok": false,
                "error": [
                    "code": "CAPTURE_FAILED",
                    "message": error
                ]
            ]
        ]
        
        sendJSON(request)
        print("OpenClawNode: Sent node.invoke.result error: \(error)")
    }
    
    // MARK: - Message Receiving
    
    private func startReceiving() {
        webSocket?.receive { [weak self] result in
            guard let self = self else { return }
            
            switch result {
            case .success(let message):
                switch message {
                case .string(let text):
                    self.handleMessage(text)
                case .data(let data):
                    if let text = String(data: data, encoding: .utf8) {
                        self.handleMessage(text)
                    }
                @unknown default:
                    break
                }
                
                if self.isConnected {
                    self.startReceiving()
                }
                
            case .failure(let error):
                print("OpenClawNode: Receive error - \(error)")
                self.handleDisconnect(error: error)
            }
        }
    }
    
    private func handleMessage(_ text: String) {
        guard let data = text.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            print("OpenClawNode: Failed to parse message")
            return
        }
        
        let type = json["type"] as? String ?? ""
        let event = json["event"] as? String ?? ""
        let method = json["method"] as? String ?? ""
        
        // DEBUG: Log ALL incoming messages (except tick/health)
        if event != "tick" && event != "health" && event != "presence" {
            print("OpenClawNode: >>> MESSAGE - type=\(type), event=\(event), method=\(method)")
            if type == "req" {
                print("OpenClawNode: >>> FULL REQUEST: \(json)")
            }
        }
        
        // Handle connect.challenge
        if type == "event" && event == "connect.challenge" {
            print("OpenClawNode: Received challenge")
            handleChallenge(json)
            return
        }
        
        // Handle response to our connect request
        if type == "res" {
            handleResponse(json)
            return
        }
        
        // Handle incoming node.invoke (camera.snap from AI)
        // Can come as type=req method=node.invoke OR type=event event=node.invoke.request
        if type == "req" && method == "node.invoke" {
            print("OpenClawNode: >>> HANDLING node.invoke (req)!")
            handleNodeInvoke(json)
            return
        }
        
        // Alternative format: event-based node.invoke.request
        if type == "event" && event == "node.invoke.request" {
            print("OpenClawNode: >>> HANDLING node.invoke.request (event)!")
            print("OpenClawNode: >>> Full payload: \(json)")
            handleNodeInvokeEvent(json)
            return
        }
        
        // Ignore tick, health, presence events
        if ["tick", "health", "presence"].contains(event) {
            return
        }
        
        // Ignore other events silently
        if type == "event" {
            return
        }
        
        print("OpenClawNode: Unhandled message type=\(type), event=\(event), method=\(method)")
    }
    
    private func handleChallenge(_ json: [String: Any]) {
        guard let payload = json["payload"] as? [String: Any],
              let nonce = payload["nonce"] as? String,
              let ts = payload["ts"] as? Int64 else {
            print("OpenClawNode: Invalid challenge payload")
            return
        }
        
        pendingNonce = nonce
        pendingTimestamp = ts
        
        sendConnectRequest()
    }
    
    private func sendConnectRequest() {
        let signedAt = Int64(Date().timeIntervalSince1970 * 1000)
        
        // Build v3 signature payload (pipe-separated):
        // v3|{deviceId}|{clientId}|{clientMode}|{role}|{scopes}|{signedAtMs}|{token}|{nonce}|{platform}|{deviceFamily}
        // IMPORTANT: These values must EXACTLY match what's in the connect params!
        let clientId = "openclaw-ios"
        let clientMode = "node"
        let role = "node"
        let scopes = ""  // Empty string for no scopes (matches empty array)
        // Token in signature must match auth - use deviceToken if available, otherwise gateway token
        let signatureToken = deviceToken ?? gatewayToken
        let platform = "ios"
        let deviceFamily = "iphone"  // Must also be in client params!
        
        let signaturePayload = "v3|\(deviceId)|\(clientId)|\(clientMode)|\(role)|\(scopes)|\(signedAt)|\(signatureToken)|\(pendingNonce)|\(platform)|\(deviceFamily)"
        let signature = sign(payload: signaturePayload)
        
        let authMethod = deviceToken != nil ? "deviceToken" : "gatewayToken"
        print("OpenClawNode: Using \(authMethod) for auth")
        print("OpenClawNode: Signing payload: v3|\(deviceId.prefix(8))...|\(clientId)|\(clientMode)|\(role)||\(signedAt)|[token]|\(pendingNonce.prefix(8))...|\(platform)|\(deviceFamily)")
        
        // Always declare camera capability - we'll handle glasses availability at capture time
        let caps: [String] = ["camera"]
        let commands: [String] = ["camera.snap", "camera.list"]
        let permissions: [String: Bool] = ["camera.capture": true]
        
        // DEBUG: Log what we're sending
        print("OpenClawNode: DEBUG - caps: \(caps)")
        print("OpenClawNode: DEBUG - commands: \(commands)")
        print("OpenClawNode: DEBUG - permissions: \(permissions)")
        
        let request: [String: Any] = [
            "type": "req",
            "id": "connect-node-1",
            "method": "connect",
            "params": [
                "minProtocol": 3,
                "maxProtocol": 3,
                "client": [
                    "id": clientId,
                    "displayName": "OpenClaw iOS (Glasses)",
                    "version": "1.0.0",
                    "platform": platform,
                    "mode": clientMode,
                    "deviceFamily": deviceFamily  // MUST be included for v3 signature!
                ],
                "role": role,
                "scopes": [] as [String],
                "caps": caps,
                "commands": commands,
                "permissions": permissions,
                "auth": deviceToken != nil ? [
                    "deviceToken": deviceToken!
                ] : [
                    "token": gatewayToken
                ],
                "locale": "en-US",
                "userAgent": "openclaw-ios/1.0.0",
                "device": [
                    "id": deviceId,
                    "publicKey": publicKeyBase64URL,
                    "signature": signature,
                    "signedAt": signedAt,
                    "nonce": pendingNonce
                ]
            ]
        ]
        
        sendJSON(request)
        if deviceToken != nil {
            print("OpenClawNode: Sent connect request with EXISTING deviceToken")
        } else {
            print("OpenClawNode: Sent connect request for FRESH PAIRING (using gateway token)")
            print("OpenClawNode: Waiting for OpenClaw to approve and issue deviceToken...")
        }
    }
    
    /// Sign payload using Ed25519, return base64url encoded signature
    private func sign(payload: String) -> String {
        let payloadData = Data(payload.utf8)
        
        do {
            let signature = try privateKey.signature(for: payloadData)
            // Return base64url encoded (no padding, URL-safe)
            return base64URLEncode(signature)
        } catch {
            print("OpenClawNode: Signing error: \(error)")
            return ""
        }
    }
    
    private func handleResponse(_ json: [String: Any]) {
        let id = json["id"] as? String ?? ""
        let ok = json["ok"] as? Bool ?? false
        
        print("OpenClawNode: Response received - id=\(id), ok=\(ok)")
        
        if id == "connect-node-1" {
            if let error = json["error"] as? [String: Any] {
                let message = error["message"] as? String ?? "Connection failed"
                let details = error["details"] as? [String: Any]
                let code = details?["code"] as? String ?? error["code"] as? String ?? ""
                print("OpenClawNode: Connection error: \(message) (code: \(code))")
                
                DispatchQueue.main.async {
                    self.delegate?.nodeDidFailPairing(error: "\(message) (\(code))")
                }
                
                // If not paired, need approval - keep retrying until approved
                if code.contains("PAIR") || code.contains("IDENTITY") || code.contains("NOT_PAIRED") {
                    print("OpenClawNode: ⚠️ PAIRING REQUIRED - waiting for approval")
                    print("OpenClawNode: Device ID: \(deviceId)")
                    print("OpenClawNode: Will retry in 5 seconds...")
                    
                    // Keep retrying - when admin approves, next connect will succeed
                    // with hello-ok containing deviceToken
                    DispatchQueue.main.asyncAfter(deadline: .now() + 5.0) { [weak self] in
                        guard let self = self else { return }
                        print("OpenClawNode: Retrying connection (waiting for pairing approval)...")
                        self.connect()
                    }
                }
                
            } else if ok {
                print("OpenClawNode: ✓ Connected and paired as NODE!")
                print("OpenClawNode: Camera capability: \(glassesCapabilityEnabled)")
                
                // Check for device token in hello-ok response
                // Structure: payload.auth.deviceToken
                if let payload = json["payload"] as? [String: Any] {
                    print("OpenClawNode: Got payload type: \(payload["type"] ?? "unknown")")
                    
                    if let auth = payload["auth"] as? [String: Any] {
                        print("OpenClawNode: Auth role: \(auth["role"] ?? "?")")
                        
                        if let newDeviceToken = auth["deviceToken"] as? String {
                            print("OpenClawNode: ✓ Received NEW deviceToken from server!")
                            print("OpenClawNode: Token prefix: \(String(newDeviceToken.prefix(8)))...")
                            saveDeviceToken(newDeviceToken)
                            deviceToken = newDeviceToken
                        } else {
                            print("OpenClawNode: No deviceToken in auth response")
                        }
                    } else {
                        print("OpenClawNode: No auth in payload")
                    }
                } else {
                    print("OpenClawNode: No payload in response")
                }
                
                DispatchQueue.main.async {
                    self.isPaired = true
                    self.delegate?.nodeDidConnect()
                }
                
                // Start ping timer for keepalive
                startPingTimer()
            } else {
                print("OpenClawNode: Unexpected response: \(json)")
            }
        } else {
            print("OpenClawNode: Response for id=\(id): \(json)")
        }
    }
    
    // Handle event-based node.invoke.request (payload format)
    private func handleNodeInvokeEvent(_ json: [String: Any]) {
        // Event format: { type: "event", event: "node.invoke.request", payload: { id, command, params } }
        guard let payload = json["payload"] as? [String: Any] else {
            print("OpenClawNode: Invalid node.invoke.request - no payload")
            print("OpenClawNode: Trying top-level keys...")
            // Maybe the data is at top level?
            handleNodeInvoke(json)
            return
        }
        
        guard let id = payload["id"] as? String,
              let command = payload["command"] as? String else {
            print("OpenClawNode: Invalid node.invoke.request payload - missing id or command")
            print("OpenClawNode: Payload keys: \(payload.keys)")
            return
        }
        
        let commandParams = payload["params"] as? [String: Any] ?? [:]
        
        print("OpenClawNode: *** Received EVENT command: \(command) (id=\(id)) ***")
        
        switch command {
        case "camera.snap":
            let snapParams = CameraSnapParams(from: commandParams)
            print("OpenClawNode: camera.snap request - facing=\(snapParams.facing), quality=\(snapParams.quality)")
            DispatchQueue.main.async {
                self.delegate?.nodeDidReceiveCameraSnapRequest(requestId: id, params: snapParams)
            }
            
        case "camera.list":
            let response: [String: Any] = [
                "type": "res",
                "id": id,
                "ok": true,
                "payload": [
                    "cameras": [
                        ["id": "glasses", "label": "Smart Glasses Camera", "facing": "back"]
                    ]
                ]
            ]
            sendJSON(response)
            print("OpenClawNode: Sent camera.list response")
            
        default:
            print("OpenClawNode: Unknown command: \(command)")
            let response: [String: Any] = [
                "type": "res",
                "id": id,
                "ok": false,
                "error": ["code": "UNKNOWN_COMMAND", "message": "Unknown command: \(command)"]
            ]
            sendJSON(response)
        }
    }
    
    private func handleNodeInvoke(_ json: [String: Any]) {
        guard let id = json["id"] as? String,
              let params = json["params"] as? [String: Any],
              let command = params["command"] as? String else {
            print("OpenClawNode: Invalid node.invoke")
            return
        }
        
        let commandParams = params["params"] as? [String: Any] ?? [:]
        
        print("OpenClawNode: *** Received command: \(command) ***")
        
        switch command {
        case "camera.snap":
            // AI wants to capture an image
            let snapParams = CameraSnapParams(from: commandParams)
            print("OpenClawNode: camera.snap request - facing=\(snapParams.facing), quality=\(snapParams.quality)")
            DispatchQueue.main.async {
                self.delegate?.nodeDidReceiveCameraSnapRequest(requestId: id, params: snapParams)
            }
            
        case "camera.list":
            // Return list of available cameras (glasses camera)
            let response: [String: Any] = [
                "type": "res",
                "id": id,
                "ok": true,
                "payload": [
                    "cameras": [
                        [
                            "id": "glasses",
                            "label": "Smart Glasses Camera",
                            "facing": "back"
                        ]
                    ]
                ]
            ]
            sendJSON(response)
            print("OpenClawNode: Sent camera.list response")
            
        default:
            // Unknown command
            let response: [String: Any] = [
                "type": "res",
                "id": id,
                "ok": false,
                "error": [
                    "code": "UNKNOWN_COMMAND",
                    "message": "Unknown command: \(command)"
                ]
            ]
            sendJSON(response)
            print("OpenClawNode: Unknown command: \(command)")
        }
    }
    
    // MARK: - Ping/Pong
    
    private func startPingTimer() {
        pingTimer?.invalidate()
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            self.pingTimer = Timer.scheduledTimer(withTimeInterval: self.pingInterval, repeats: true) { [weak self] _ in
                self?.sendPing()
            }
        }
    }
    
    private func sendPing() {
        guard isConnected else { return }
        sendJSON(["type": "ping"])
    }
    
    // MARK: - Send
    
    private func sendJSON(_ dict: [String: Any]) {
        guard let jsonData = try? JSONSerialization.data(withJSONObject: dict),
              let jsonString = String(data: jsonData, encoding: .utf8) else {
            print("OpenClawNode: ERROR - Failed to serialize JSON: \(dict)")
            return
        }
        
        // Debug: Log the EXACT JSON being sent (truncate large payloads)
        let logString = jsonString.count > 500 ? String(jsonString.prefix(500)) + "...(truncated)" : jsonString
        let messageType = dict["type"] as? String ?? "unknown"
        if messageType != "ping" {
            print("OpenClawNode: SENDING >>> \(logString)")
        }
        
        webSocket?.send(.string(jsonString)) { [weak self] error in
            if let error = error {
                print("OpenClawNode: Send error - \(error)")
                self?.handleDisconnect(error: error)
            }
        }
    }
    
    // MARK: - Disconnect Handling
    
    private func handleDisconnect(error: Error?) {
        let wasConnected = isConnected
        
        isConnected = false
        isPaired = false
        
        stopAllTimers()
        
        webSocket = nil
        
        if wasConnected {
            print("OpenClawNode: Disconnected: \(error?.localizedDescription ?? "no error")")
            DispatchQueue.main.async {
                self.delegate?.nodeDidDisconnect(error: error)
            }
        }
        
        // Auto-reconnect if we should be connected
        if shouldBeConnected {
            scheduleReconnect()
        }
    }
}

// MARK: - URLSessionWebSocketDelegate

extension OpenClawNodeService: URLSessionWebSocketDelegate {
    
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask,
                    didOpenWithProtocol protocol: String?) {
        print("OpenClawNode: WebSocket connected, waiting for challenge...")
        DispatchQueue.main.async {
            self.isConnected = true
        }
        reconnectAttempts = 0
        startReceiving()
    }
    
    func urlSession(_ session: URLSession, webSocketTask: URLSessionWebSocketTask,
                    didCloseWith closeCode: URLSessionWebSocketTask.CloseCode, reason: Data?) {
        print("OpenClawNode: WebSocket closed (code: \(closeCode.rawValue))")
        handleDisconnect(error: nil)
    }
    
    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        if let error = error {
            print("OpenClawNode: URLSession task failed - \(error.localizedDescription)")
            handleDisconnect(error: error)
        }
    }
}
