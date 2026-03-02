//
//  GlassesView.swift
//  OpenClawChat
//
//  UI for connecting to smart glasses and capturing images
//

import SwiftUI

struct GlassesView: View {
    @StateObject private var viewModel = GlassesViewModel()
    
    var body: some View {
        NavigationStack {
            ZStack {
                LinearGradient(
                    gradient: Gradient(colors: [Color(hex: "1A1A2E"), Color(hex: "16213E")]),
                    startPoint: .top,
                    endPoint: .bottom
                )
                .ignoresSafeArea()
                
                VStack(spacing: 20) {
                    // Connection Status Card
                    connectionStatusCard
                    
                    // Content based on state
                    if viewModel.isConnected {
                        connectedView
                    } else if viewModel.isScanning {
                        scanningView
                    } else {
                        disconnectedView
                    }
                    
                    Spacer()
                }
                .padding()
            }
            .navigationTitle("Smart Glasses")
            .navigationBarTitleDisplayMode(.inline)
        }
    }
    
    // MARK: - Connection Status Card
    private var connectionStatusCard: some View {
        HStack {
            Circle()
                .fill(viewModel.isConnected ? Color.green : Color.red)
                .frame(width: 12, height: 12)
            
            VStack(alignment: .leading) {
                Text(viewModel.connectionState.description)
                    .font(.headline)
                    .foregroundColor(.white)
                
                if viewModel.isConnected {
                    Text(viewModel.connectedDeviceName)
                        .font(.caption)
                        .foregroundColor(.gray)
                }
            }
            
            Spacer()
            
            if viewModel.isConnected {
                // Battery indicator
                HStack(spacing: 4) {
                    Image(systemName: viewModel.isCharging ? "battery.100.bolt" : batteryIcon)
                        .foregroundColor(batteryColor)
                    Text("\(viewModel.batteryLevel)%")
                        .font(.caption)
                        .foregroundColor(.white)
                }
            }
        }
        .padding()
        .background(Color.black.opacity(0.3))
        .cornerRadius(12)
    }
    
    // MARK: - Disconnected View
    private var disconnectedView: some View {
        VStack(spacing: 24) {
            Image(systemName: "eyeglasses")
                .font(.system(size: 60))
                .foregroundColor(.cyan)
            
            Text("No Glasses Connected")
                .font(.title2)
                .fontWeight(.medium)
                .foregroundColor(.white)
            
            Text("Scan to find nearby smart glasses")
                .font(.subheadline)
                .foregroundColor(.gray)
                .multilineTextAlignment(.center)
            
            Button(action: { viewModel.startScanning() }) {
                HStack {
                    Image(systemName: "magnifyingglass")
                    Text("Scan for Glasses")
                }
                .frame(maxWidth: .infinity)
                .padding()
                .background(Color.cyan)
                .foregroundColor(.white)
                .cornerRadius(12)
            }
        }
        .padding()
    }
    
    // MARK: - Scanning View
    private var scanningView: some View {
        VStack(spacing: 20) {
            ProgressView()
                .scaleEffect(1.5)
                .tint(.cyan)
            
            Text("Scanning for devices...")
                .font(.headline)
                .foregroundColor(.white)
            
            Text("Found \(viewModel.discoveredDevices.count) device(s)")
                .font(.caption)
                .foregroundColor(.gray)
            
            // Discovered devices list
            if !viewModel.discoveredDevices.isEmpty {
                ScrollView {
                    VStack(alignment: .leading, spacing: 8) {
                        Text("Tap your glasses to connect")
                            .font(.caption)
                            .foregroundColor(.gray)
                        
                        ForEach(viewModel.discoveredDevices) { device in
                            DeviceRowView(device: device) {
                                viewModel.connect(to: device)
                            }
                        }
                    }
                }
                .frame(maxHeight: 300)
            } else {
                VStack(spacing: 8) {
                    Text("No devices found yet...")
                        .font(.subheadline)
                        .foregroundColor(.gray)
                    
                    Text("Make sure your glasses are:")
                        .font(.caption)
                        .foregroundColor(.gray)
                    
                    VStack(alignment: .leading, spacing: 4) {
                        Label("Powered on", systemImage: "power")
                        Label("In pairing mode", systemImage: "antenna.radiowaves.left.and.right")
                        Label("Near your iPhone", systemImage: "iphone.and.arrow.forward")
                    }
                    .font(.caption)
                    .foregroundColor(.gray)
                }
                .padding()
            }
            
            Button("Stop Scanning") {
                viewModel.stopScanning()
            }
            .foregroundColor(.red)
        }
        .padding()
    }
    
    // MARK: - Connected View
    private var connectedView: some View {
        VStack(spacing: 24) {
            // Captured Image Preview
            if let image = viewModel.lastCapturedImage {
                VStack {
                    Image(uiImage: image)
                        .resizable()
                        .aspectRatio(contentMode: .fit)
                        .frame(maxHeight: 250)
                        .cornerRadius(12)
                        .shadow(radius: 4)
                    
                    Text("Last Captured Image")
                        .font(.caption)
                        .foregroundColor(.gray)
                }
            } else {
                // Placeholder when no image captured
                VStack(spacing: 16) {
                    Image(systemName: "camera.viewfinder")
                        .font(.system(size: 60))
                        .foregroundColor(.cyan.opacity(0.5))
                    
                    Text("Ready to capture")
                        .font(.subheadline)
                        .foregroundColor(.gray)
                }
                .frame(height: 150)
            }
            
            // Capture Button
            Button(action: { viewModel.captureImage() }) {
                HStack {
                    if viewModel.isCapturing {
                        ProgressView()
                            .progressViewStyle(CircularProgressViewStyle(tint: .white))
                    } else {
                        Image(systemName: "camera.fill")
                    }
                    Text(viewModel.isCapturing ? "Capturing..." : "Capture AI Image")
                }
                .frame(maxWidth: .infinity)
                .padding()
                .background(viewModel.isCapturing ? Color.gray : Color.cyan)
                .foregroundColor(.white)
                .cornerRadius(12)
            }
            .disabled(viewModel.isCapturing)
            
            // Disconnect Button
            Button(action: { viewModel.disconnect() }) {
                HStack {
                    Image(systemName: "xmark.circle")
                    Text("Disconnect")
                }
                .frame(maxWidth: .infinity)
                .padding()
                .background(Color.red.opacity(0.2))
                .foregroundColor(.red)
                .cornerRadius(12)
            }
        }
        .padding()
    }
    
    // MARK: - Helper Properties
    private var batteryIcon: String {
        switch viewModel.batteryLevel {
        case 0..<25: return "battery.25"
        case 25..<50: return "battery.50"
        case 50..<75: return "battery.75"
        default: return "battery.100"
        }
    }
    
    private var batteryColor: Color {
        if viewModel.batteryLevel < 20 {
            return .red
        } else if viewModel.batteryLevel < 50 {
            return .orange
        } else {
            return .green
        }
    }
}

// MARK: - Device Row View
struct DeviceRowView: View {
    let device: GlassesDevice
    let onConnect: () -> Void
    
    var body: some View {
        HStack {
            VStack(alignment: .leading) {
                Text(device.name)
                    .font(.headline)
                
                if !device.macAddress.isEmpty {
                    Text(device.macAddress)
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
            }
            
            Spacer()
            
            // Signal strength indicator
            Image(systemName: signalIcon)
                .foregroundColor(signalColor)
            
            Button("Connect") {
                onConnect()
            }
            .buttonStyle(.borderedProminent)
            .buttonStyle(.automatic)
        }
        .padding()
        .background(Color(.systemBackground))
        .cornerRadius(8)
        .shadow(color: .black.opacity(0.1), radius: 2)
    }
    
    private var signalIcon: String {
        switch device.rssi {
        case -50...0: return "wifi"
        case -70...(-50): return "wifi"
        case -90...(-70): return "wifi.exclamationmark"
        default: return "wifi.slash"
        }
    }
    
    private var signalColor: Color {
        switch device.rssi {
        case -50...0: return .green
        case -70...(-50): return .orange
        default: return .red
        }
    }
}

// MARK: - Glasses View Model
class GlassesViewModel: ObservableObject {
    @Published var isConnected: Bool = false
    @Published var isScanning: Bool = false
    @Published var isCapturing: Bool = false
    @Published var connectionState: GlassesConnectionState = .unknown
    @Published var connectedDeviceName: String = ""
    @Published var batteryLevel: Int = 0
    @Published var isCharging: Bool = false
    @Published var discoveredDevices: [GlassesDevice] = []
    @Published var lastCapturedImage: UIImage?
    @Published var errorMessage: String?
    
    private let glassesService = GlassesService.shared
    
    init() {
        setupBindings()
    }
    
    private func setupBindings() {
        glassesService.delegate = self
        
        // Observe published properties from GlassesService
        glassesService.$isConnected.assign(to: &$isConnected)
        glassesService.$isScanning.assign(to: &$isScanning)
        glassesService.$isCapturing.assign(to: &$isCapturing)
        glassesService.$connectionState.assign(to: &$connectionState)
        glassesService.$connectedDeviceName.assign(to: &$connectedDeviceName)
        glassesService.$batteryLevel.assign(to: &$batteryLevel)
        glassesService.$isCharging.assign(to: &$isCharging)
        glassesService.$discoveredDevices.assign(to: &$discoveredDevices)
        glassesService.$lastCapturedImage.assign(to: &$lastCapturedImage)
    }
    
    func startScanning() {
        glassesService.startScanning()
    }
    
    func stopScanning() {
        glassesService.stopScanning()
    }
    
    func connect(to device: GlassesDevice) {
        glassesService.connect(to: device)
    }
    
    func disconnect() {
        glassesService.disconnect()
    }
    
    func captureImage() {
        // Use fast path if ready, otherwise standard
        if glassesService.isCaptureReady {
            glassesService.captureAIImageFast()
        } else {
            glassesService.captureAIImage()
        }
    }
}

// MARK: - GlassesServiceDelegate
extension GlassesViewModel: GlassesServiceDelegate {
    func glassesDidConnect() {
        print("ViewModel: Glasses connected")
    }
    
    func glassesDidDisconnect() {
        print("ViewModel: Glasses disconnected")
    }
    
    func glassesDidReceiveImage(_ imageData: Data) {
        print("ViewModel: Image received - \(imageData.count) bytes")
        DispatchQueue.main.async { [weak self] in
            self?.isCapturing = false
            if let image = UIImage(data: imageData) {
                self?.lastCapturedImage = image
            }
        }
    }
    
    func glassesDidFailWithError(_ error: GlassesError) {
        print("ViewModel: Error - \(error.localizedDescription)")
        DispatchQueue.main.async { [weak self] in
            self?.isCapturing = false
            self?.errorMessage = error.localizedDescription
        }
    }
    
    func glassesDidUpdateBattery(level: Int, isCharging: Bool) {
        // Already bound via Combine
    }
    
    func glassesDidDiscoverDevices(_ devices: [GlassesDevice]) {
        // Already bound via Combine
    }
    
    func glassesConnectionStateChanged(_ state: GlassesConnectionState) {
        // Already bound via Combine
    }
}

// MARK: - Preview
#Preview {
    GlassesView()
}
