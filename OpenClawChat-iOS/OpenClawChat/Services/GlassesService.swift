//
//  GlassesService.swift
//  OpenClawChat
//
//  Smart Glasses BLE connection and AI image capture service using QCSDK
//

import Foundation
import CoreBluetooth
import UIKit

// MARK: - Glasses Service Delegate
protocol GlassesServiceDelegate: AnyObject {
    func glassesDidConnect()
    func glassesDidDisconnect()
    func glassesDidReceiveImage(_ imageData: Data)
    func glassesDidFailWithError(_ error: GlassesError)
    func glassesDidUpdateBattery(level: Int, isCharging: Bool)
    func glassesDidDiscoverDevices(_ devices: [GlassesDevice])
    func glassesConnectionStateChanged(_ state: GlassesConnectionState)
}

// MARK: - Glasses Error
enum GlassesError: Error, LocalizedError {
    case bluetoothNotAvailable
    case bluetoothPoweredOff
    case deviceNotFound
    case connectionFailed
    case commandFailed(mode: Int)
    case imageCaptureFailed
    case notConnected
    case sdkNotReady
    
    var errorDescription: String? {
        switch self {
        case .bluetoothNotAvailable:
            return "Bluetooth is not available on this device"
        case .bluetoothPoweredOff:
            return "Please turn on Bluetooth"
        case .deviceNotFound:
            return "No glasses found. Make sure they are powered on"
        case .connectionFailed:
            return "Failed to connect to glasses"
        case .commandFailed(let mode):
            return "Command failed. Device is in mode: \(mode)"
        case .imageCaptureFailed:
            return "Failed to capture image from glasses"
        case .notConnected:
            return "Glasses are not connected"
        case .sdkNotReady:
            return "SDK is not ready. Please reconnect."
        }
    }
}

// MARK: - Glasses Connection State
enum GlassesConnectionState: Int {
    case unknown = 0
    case unbound = 1
    case connecting = 2
    case connected = 3
    case disconnecting = 4
    case disconnected = 5
    
    var description: String {
        switch self {
        case .unknown: return "Unknown"
        case .unbound: return "Not Paired"
        case .connecting: return "Connecting..."
        case .connected: return "Connected"
        case .disconnecting: return "Disconnecting..."
        case .disconnected: return "Disconnected"
        }
    }
}

// MARK: - Glasses Device Model
struct GlassesDevice: Identifiable {
    let id = UUID()
    let peripheral: CBPeripheral
    let name: String
    let macAddress: String
    let rssi: Int
    let isPaired: Bool
}

// MARK: - Glasses Service
class GlassesService: NSObject, ObservableObject {
    
    static let shared = GlassesService()
    
    // MARK: - Published Properties
    @Published var isConnected: Bool = false
    @Published var isScanning: Bool = false
    @Published var connectionState: GlassesConnectionState = .unknown
    @Published var discoveredDevices: [GlassesDevice] = []
    @Published var connectedDeviceName: String = ""
    @Published var batteryLevel: Int = 0
    @Published var isCharging: Bool = false
    @Published var lastCapturedImage: UIImage?
    @Published var isCapturing: Bool = false
    
    // MARK: - Delegate
    weak var delegate: GlassesServiceDelegate?
    
    // MARK: - SDK References
    private var centralManager: QCCentralManager {
        return QCCentralManager.shared()
    }
    
    // MARK: - Private Properties
    private var discoveredPeripherals: [QCBlePeripheral] = []
    private var shouldAutoReconnect = true
    private var reconnectTimer: Timer?
    private var reconnectAttempts = 0
    private let maxReconnectAttempts = 5
    
    private let lastConnectedDeviceKey = "GlassesLastConnectedDevice"
    
    // MARK: - Performance Optimization Properties
    private var captureStartTime: CFAbsoluteTime = 0
    private var isSDKWarmedUp = false
    private let imageProcessingQueue = DispatchQueue(label: "glasses.image.processing", qos: .userInteractive)
    
    // BLE keep-alive timer
    private var keepAliveTimer: Timer?
    private var lastCaptureTime: CFAbsoluteTime = 0
    
    // Burst mode - for rapid consecutive captures
    private var burstModeActive = false
    private var burstCaptureCount = 0
    
    // Capture timeout - prevents stuck "Capturing..." state
    private var captureTimeoutTimer: Timer?
    private let captureTimeout: TimeInterval = 15.0  // 15 seconds max wait
    
    // MARK: - Initialization
    private override init() {
        super.init()
        setupSDK()
    }
    
    private func setupSDK() {
        // Set up QCCentralManager delegate
        centralManager.delegate = self
        
        // Set up QCSDKManager delegate for receiving AI image data
        QCSDKManager.shareInstance().delegate = self
        
        print("GlassesSDK: Initialized")
    }
    
    // MARK: - Performance: Pre-warm SDK after connection
    /// Call this after connection to prepare SDK for fast captures
    func prewarmForCapture() {
        guard isConnected else { return }
        
        // Check SDK readiness in background - this "warms" the SDK path
        imageProcessingQueue.async { [weak self] in
            _ = QCSDKCmdCreator.isPeripheralFreeNow()
            DispatchQueue.main.async {
                self?.isSDKWarmedUp = true
            }
        }
        
        // Start keep-alive timer to maintain optimal BLE connection
        startKeepAliveTimer()
    }
    
    /// Check if capture is ready (fast path - no blocking checks)
    var isCaptureReady: Bool {
        return isConnected && !isCapturing && isSDKWarmedUp
    }
    
    // MARK: - BLE Keep-Alive (maintains optimal connection for faster response)
    private func startKeepAliveTimer() {
        keepAliveTimer?.invalidate()
        keepAliveTimer = Timer.scheduledTimer(withTimeInterval: 15.0, repeats: true) { [weak self] _ in
            self?.sendKeepAlive()
        }
    }
    
    private func stopKeepAliveTimer() {
        keepAliveTimer?.invalidate()
        keepAliveTimer = nil
    }
    
    private func sendKeepAlive() {
        guard isConnected, !isCapturing else { return }
        
        // Send voice heartbeat to keep connection optimal
        QCSDKCmdCreator.sendVoiceHeartbeat { _, _ in
            // Heartbeat sent - keeps BLE connection responsive
        }
    }
    
    // MARK: - Burst Mode (optimized for rapid consecutive captures)
    /// Enable burst mode for faster consecutive captures
    func enableBurstMode() {
        burstModeActive = true
        burstCaptureCount = 0
        
        // More aggressive keep-alive in burst mode
        keepAliveTimer?.invalidate()
        keepAliveTimer = Timer.scheduledTimer(withTimeInterval: 5.0, repeats: true) { [weak self] _ in
            self?.sendKeepAlive()
        }
    }
    
    func disableBurstMode() {
        burstModeActive = false
        burstCaptureCount = 0
        
        // Return to normal keep-alive
        if isConnected {
            startKeepAliveTimer()
        }
    }
    
    // MARK: - Public Methods
    
    /// Start scanning for glasses devices
    func startScanning(timeout: TimeInterval = 30.0) {
        print("GlassesSDK: Starting scan...")
        
        // Check Bluetooth state
        let bleState = centralManager.bleState
        print("GlassesSDK: Bluetooth state: \(bleState.rawValue)")
        
        switch bleState {
        case .poweredOn:
            break // Good to go
        case .poweredOff:
            print("GlassesSDK: Bluetooth is powered off")
            delegate?.glassesDidFailWithError(.bluetoothPoweredOff)
            return
        case .unauthorized:
            print("GlassesSDK: Bluetooth unauthorized")
            delegate?.glassesDidFailWithError(.bluetoothNotAvailable)
            return
        case .unsupported:
            print("GlassesSDK: Bluetooth unsupported")
            delegate?.glassesDidFailWithError(.bluetoothNotAvailable)
            return
        case .resetting:
            print("GlassesSDK: Bluetooth resetting, will retry...")
            DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) { [weak self] in
                self?.startScanning(timeout: timeout)
            }
            return
        case .unkown:
            print("GlassesSDK: Bluetooth state unknown, waiting...")
            DispatchQueue.main.asyncAfter(deadline: .now() + 0.5) { [weak self] in
                self?.startScanning(timeout: timeout)
            }
            return
        @unknown default:
            print("GlassesSDK: Unknown state")
            return
        }
        
        isScanning = true
        discoveredDevices.removeAll()
        discoveredPeripherals.removeAll()
        
        // Use SDK's scan method with timeout
        centralManager.scan(withTimeout: Int(timeout))
    }
    
    /// Stop scanning for devices
    func stopScanning() {
        guard isScanning else { return }
        print("GlassesSDK: Stopping scan")
        centralManager.stopScan()
        isScanning = false
    }
    
    /// Connect to a specific glasses device
    func connect(to device: GlassesDevice) {
        stopScanning()
        
        print("GlassesSDK: Connecting to \(device.name)...")
        connectionState = .connecting
        delegate?.glassesConnectionStateChanged(.connecting)
        
        // Save device identifier for auto-reconnect
        UserDefaults.standard.set(device.peripheral.identifier.uuidString, forKey: lastConnectedDeviceKey)
        
        // Connect using SDK with device type Glasses
        centralManager.connect(device.peripheral, deviceType: .glasses)
    }
    
    /// Disconnect from the currently connected glasses
    func disconnect() {
        shouldAutoReconnect = false
        reconnectTimer?.invalidate()
        reconnectTimer = nil
        stopKeepAliveTimer()
        isSDKWarmedUp = false
        burstModeActive = false
        
        print("GlassesSDK: Disconnecting...")
        connectionState = .disconnecting
        delegate?.glassesConnectionStateChanged(.disconnecting)
        
        centralManager.remove()
    }
    
    /// Unbind/forget the glasses (clear saved device)
    func unbind() {
        disconnect()
        UserDefaults.standard.removeObject(forKey: lastConnectedDeviceKey)
        connectionState = .unbound
        delegate?.glassesConnectionStateChanged(.unbound)
    }
    
    /// Attempt to reconnect to the last connected device
    func reconnect() {
        guard let savedUUID = UserDefaults.standard.string(forKey: lastConnectedDeviceKey) else {
            print("GlassesSDK: No saved device to reconnect")
            return
        }
        
        print("GlassesSDK: Attempting to reconnect to saved device: \(savedUUID)")
        
        // Start scanning to find the device
        startScanning()
    }
    
    // MARK: - Glasses Commands
    
    /// Capture an AI image from the glasses camera (OPTIMIZED for speed)
    func captureAIImage() {
        // FAST PATH: Skip checks if pre-validated
        guard isConnected else {
            delegate?.glassesDidFailWithError(.notConnected)
            return
        }
        
        // Start timing for performance measurement
        captureStartTime = CFAbsoluteTimeGetCurrent()
        
        // Set capturing state immediately (no async dispatch needed - already on main)
        isCapturing = true
        
        // Start capture timeout timer
        startCaptureTimeout()
        
        // SDK busy check - only if not pre-warmed
        if !isSDKWarmedUp {
            guard QCSDKCmdCreator.isPeripheralFreeNow() else {
                cancelCaptureTimeout()
                isCapturing = false
                delegate?.glassesDidFailWithError(.sdkNotReady)
                return
            }
        }
        
        // IMMEDIATE SDK CALL - no logging in hot path
        QCSDKCmdCreator.setDeviceMode(.aiPhoto, success: {
            // Command sent successfully - image will arrive via delegate
            // No logging here to save time
        }, fail: { [weak self] currentMode in
            // Failure path - can log here since it's not the hot path
            print("GlassesSDK: AI Photo mode failed. Mode: \(currentMode)")
            DispatchQueue.main.async {
                self?.cancelCaptureTimeout()
                self?.isCapturing = false
                self?.delegate?.glassesDidFailWithError(.commandFailed(mode: Int(currentMode)))
            }
        })
    }
    
    /// FAST capture - assumes all preconditions are met (call isCaptureReady first)
    /// This is the fastest path for repeated captures
    func captureAIImageFast() {
        let startTime = CFAbsoluteTimeGetCurrent()
        captureStartTime = startTime
        isCapturing = true
        
        // Start capture timeout timer
        startCaptureTimeout()
        
        // Track time since last capture (for burst analysis)
        let timeSinceLastCapture = lastCaptureTime > 0 ? (startTime - lastCaptureTime) * 1000 : 0
        lastCaptureTime = startTime
        
        if burstModeActive {
            burstCaptureCount += 1
            print("GlassesSDK: BURST #\(burstCaptureCount) - \(Int(timeSinceLastCapture))ms since last")
        }
        
        // IMMEDIATE command - zero delay
        QCSDKCmdCreator.setDeviceMode(.aiPhoto, success: {
            let cmdTime = (CFAbsoluteTimeGetCurrent() - startTime) * 1000
            print("GlassesSDK: Command sent in \(Int(cmdTime))ms - waiting for image...")
        }, fail: { [weak self] mode in
            DispatchQueue.main.async {
                self?.cancelCaptureTimeout()
                self?.isCapturing = false
                self?.delegate?.glassesDidFailWithError(.commandFailed(mode: Int(mode)))
            }
        })
    }
    
    // MARK: - Capture Timeout (prevents stuck "Capturing..." state)
    
    private func startCaptureTimeout() {
        cancelCaptureTimeout()
        captureTimeoutTimer = Timer.scheduledTimer(withTimeInterval: captureTimeout, repeats: false) { [weak self] _ in
            self?.handleCaptureTimeout()
        }
    }
    
    private func cancelCaptureTimeout() {
        captureTimeoutTimer?.invalidate()
        captureTimeoutTimer = nil
    }
    
    private func handleCaptureTimeout() {
        guard isCapturing else { return }
        
        print("GlassesSDK: ⚠️ Capture timeout after \(Int(captureTimeout))s - resetting state")
        isCapturing = false
        delegate?.glassesDidFailWithError(.imageCaptureFailed)
    }
    
    /// Take a regular photo (not AI)
    func takePhoto() {
        guard isConnected else {
            delegate?.glassesDidFailWithError(.notConnected)
            return
        }
        
        guard QCSDKCmdCreator.isPeripheralFreeNow() else {
            delegate?.glassesDidFailWithError(.sdkNotReady)
            return
        }
        
        print("GlassesSDK: Taking regular photo...")
        QCSDKCmdCreator.setDeviceMode(.photo, success: {
            print("GlassesSDK: Photo mode set")
        }, fail: { mode in
            print("GlassesSDK: Photo mode failed, current: \(mode)")
        })
    }
    
    /// Get battery status from glasses
    func getBatteryStatus() {
        guard isConnected else {
            delegate?.glassesDidFailWithError(.notConnected)
            return
        }
        
        guard QCSDKCmdCreator.isPeripheralFreeNow() else {
            return
        }
        
        print("GlassesSDK: Getting battery status...")
        QCSDKCmdCreator.getDeviceBattery({ [weak self] level, charging in
            print("GlassesSDK: Battery: \(level)%, Charging: \(charging)")
            DispatchQueue.main.async {
                self?.batteryLevel = Int(level)
                self?.isCharging = charging
                self?.delegate?.glassesDidUpdateBattery(level: Int(level), isCharging: charging)
            }
        }, fail: {
            print("GlassesSDK: Failed to get battery status")
        })
    }
    
    // MARK: - Auto-Reconnect
    
    private func scheduleReconnect() {
        guard shouldAutoReconnect, reconnectAttempts < maxReconnectAttempts else {
            print("GlassesSDK: Max reconnect attempts reached")
            return
        }
        
        reconnectAttempts += 1
        let delay = min(Double(reconnectAttempts) * 2.0, 10.0)
        
        print("GlassesSDK: Scheduling reconnect attempt \(reconnectAttempts) in \(delay)s")
        
        reconnectTimer = Timer.scheduledTimer(withTimeInterval: delay, repeats: false) { [weak self] _ in
            self?.reconnect()
        }
    }
}

// MARK: - QCCentralManagerDelegate
extension GlassesService: QCCentralManagerDelegate {
    
    func didState(_ state: QCState) {
        print("GlassesSDK: Device state changed: \(state.rawValue)")
        
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            
            switch state {
            case .unkown:
                self.connectionState = .unknown
                
            case .unbind:
                self.connectionState = .unbound
                self.isConnected = false
                self.connectedDeviceName = ""
                
            case .connecting:
                self.connectionState = .connecting
                
            case .connected:
                self.connectionState = .connected
                self.isConnected = true
                self.reconnectAttempts = 0
                self.shouldAutoReconnect = true
                
                let peripheral = self.centralManager.connectedPeripheral
                self.connectedDeviceName = peripheral.name ?? "Glasses"
                
                self.delegate?.glassesDidConnect()
                
                // PERFORMANCE: Pre-warm SDK immediately after connection
                // This makes the first capture faster
                self.prewarmForCapture()
                
                // Note: Battery check disabled - SDK may have issues with crc16Checksum
                // Uncomment when SDK is fully working:
                // DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) {
                //     self.getBatteryStatus()
                // }
                
            case .disconnecting:
                self.connectionState = .disconnecting
                
            case .disconnected:
                self.connectionState = .disconnected
                self.isConnected = false
                self.connectedDeviceName = ""
                self.delegate?.glassesDidDisconnect()
                
                if self.shouldAutoReconnect {
                    self.scheduleReconnect()
                }
                
            @unknown default:
                break
            }
            
            self.delegate?.glassesConnectionStateChanged(self.connectionState)
        }
    }
    
    func didBluetoothState(_ state: QCBluetoothState) {
        print("GlassesSDK: Bluetooth state: \(state.rawValue)")
        
        DispatchQueue.main.async { [weak self] in
            switch state {
            case .poweredOn:
                // Try to reconnect if we have a saved device
                if UserDefaults.standard.string(forKey: self?.lastConnectedDeviceKey ?? "") != nil {
                    self?.reconnect()
                }
                
            case .poweredOff:
                self?.isConnected = false
                self?.connectionState = .disconnected
                self?.delegate?.glassesDidFailWithError(.bluetoothPoweredOff)
                
            case .unauthorized:
                self?.delegate?.glassesDidFailWithError(.bluetoothNotAvailable)
                
            default:
                break
            }
        }
    }
    
    func didScanPeripherals(_ peripheralArr: [QCBlePeripheral]) {
        print("GlassesSDK: Discovered \(peripheralArr.count) devices")
        
        DispatchQueue.main.async { [weak self] in
            guard let self = self else { return }
            
            self.discoveredPeripherals = peripheralArr
            self.discoveredDevices = peripheralArr.compactMap { blePeripheral -> GlassesDevice? in
                let peripheral = blePeripheral.peripheral
                guard let name = peripheral.name, !name.isEmpty else {
                    return nil
                }
                
                let rssiValue = blePeripheral.rssi.intValue
                print("GlassesSDK: Found: \(name), RSSI: \(rssiValue)")
                
                return GlassesDevice(
                    peripheral: peripheral,
                    name: name,
                    macAddress: blePeripheral.mac,
                    rssi: rssiValue,
                    isPaired: blePeripheral.isPaired
                )
            }
            
            self.delegate?.glassesDidDiscoverDevices(self.discoveredDevices)
        }
    }
    
    func scanPeripheralFinish() {
        print("GlassesSDK: Scan finished")
        
        DispatchQueue.main.async { [weak self] in
            self?.isScanning = false
            
            if self?.discoveredDevices.isEmpty == true {
                print("GlassesSDK: No devices found. Tips:")
                print("  - Ensure glasses are powered on")
                print("  - Put glasses in pairing mode")
                print("  - Keep glasses close to phone")
            }
        }
    }
    
    func didFailConnected(_ peripheral: CBPeripheral, error: Error?) {
        print("GlassesSDK: Connection failed: \(error?.localizedDescription ?? "Unknown")")
        
        DispatchQueue.main.async { [weak self] in
            self?.connectionState = .disconnected
            self?.isConnected = false
            self?.delegate?.glassesDidFailWithError(.connectionFailed)
            self?.delegate?.glassesConnectionStateChanged(.disconnected)
            
            if self?.shouldAutoReconnect == true {
                self?.scheduleReconnect()
            }
        }
    }
}

// MARK: - QCSDKManagerDelegate
extension GlassesService: QCSDKManagerDelegate {
    
    func didReceiveAIChatImageData(_ imageData: Data) {
        // Cancel timeout immediately - we got the image
        cancelCaptureTimeout()
        
        // PERFORMANCE: Calculate capture latency
        let captureLatency = (CFAbsoluteTimeGetCurrent() - captureStartTime) * 1000
        print("GlassesSDK: ✅ Image received - \(imageData.count) bytes in \(Int(captureLatency))ms")
        
        // OPTIMIZATION: Process image validation on background queue
        // but notify delegate immediately for the hot path
        imageProcessingQueue.async { [weak self] in
            guard let self = self else { return }
            
            // Quick validation - just check JPEG/PNG magic bytes instead of full UIImage creation
            let isValidImage = self.isValidImageData(imageData)
            
            DispatchQueue.main.async {
                self.isCapturing = false
                
                if isValidImage {
                    // OPTIMIZATION: Create UIImage lazily only if needed for display
                    // Delegate gets raw data immediately
                    self.delegate?.glassesDidReceiveImage(imageData)
                    
                    // Background: Create UIImage for lastCapturedImage (non-blocking)
                    self.imageProcessingQueue.async {
                        if let image = UIImage(data: imageData) {
                            DispatchQueue.main.async {
                                self.lastCapturedImage = image
                            }
                        }
                    }
                } else {
                    print("GlassesSDK: Invalid image data")
                    self.delegate?.glassesDidFailWithError(.imageCaptureFailed)
                }
            }
        }
    }
    
    /// Fast image validation using magic bytes (faster than UIImage creation)
    private func isValidImageData(_ data: Data) -> Bool {
        guard data.count > 8 else { return false }
        
        let bytes = [UInt8](data.prefix(8))
        
        // JPEG: starts with FF D8 FF
        if bytes[0] == 0xFF && bytes[1] == 0xD8 && bytes[2] == 0xFF {
            return true
        }
        
        // PNG: starts with 89 50 4E 47 0D 0A 1A 0A
        if bytes[0] == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E && bytes[3] == 0x47 {
            return true
        }
        
        // Fallback: try UIImage (slower but handles other formats)
        return UIImage(data: data) != nil
    }
    
    func didReceiveDeviceMediaStatistics(_ photoCount: Int, _ videoCount: Int, _ audioCount: Int) {
        print("GlassesSDK: Media stats - Photos: \(photoCount), Videos: \(videoCount), Audio: \(audioCount)")
    }
    
    func didReceiveWiFiUpgradeResult(_ success: Bool) {
        print("GlassesSDK: WiFi upgrade result: \(success)")
    }
}
