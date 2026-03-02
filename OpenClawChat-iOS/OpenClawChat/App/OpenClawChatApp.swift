import SwiftUI
import AVFoundation

@main
struct OpenClawChatApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) var appDelegate
    
    var body: some Scene {
        WindowGroup {
            ContentView()
        }
    }
}

class AppDelegate: NSObject, UIApplicationDelegate {
    
    // Background task identifier for keeping call alive
    private var backgroundTask: UIBackgroundTaskIdentifier = .invalid
    
    func application(_ application: UIApplication, didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey : Any]? = nil) -> Bool {
        do {
            try AudioService.shared.setupAudioSession()
        } catch {
            print("Failed to setup audio session: \(error)")
        }
        
        return true
    }
    
    func applicationDidBecomeActive(_ application: UIApplication) {
        // End background task if any
        endBackgroundTask()
        
        do {
            try AudioService.shared.setupAudioSession()
        } catch {
            print("Failed to reactivate audio session: \(error)")
        }
    }
    
    func applicationWillResignActive(_ application: UIApplication) {
        // App is about to go to background - keep audio session active
        print("App going to background - keeping audio session active")
    }
    
    func applicationDidEnterBackground(_ application: UIApplication) {
        // Start background task to keep the app alive
        beginBackgroundTask()
        
        // Ensure audio session stays active for background audio
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setActive(true, options: [])
            print("Audio session kept active in background")
        } catch {
            print("Failed to keep audio session active: \(error)")
        }
    }
    
    func applicationWillEnterForeground(_ application: UIApplication) {
        // End background task when coming back to foreground
        endBackgroundTask()
    }
    
    // MARK: - Background Task Management
    
    private func beginBackgroundTask() {
        guard backgroundTask == .invalid else { return }
        
        backgroundTask = UIApplication.shared.beginBackgroundTask(withName: "VoiceCall") { [weak self] in
            // Called when background time is about to expire
            print("Background task expiring - but audio should keep us alive")
            self?.endBackgroundTask()
        }
        
        if backgroundTask != .invalid {
            print("Background task started - call will continue in background")
        }
    }
    
    private func endBackgroundTask() {
        guard backgroundTask != .invalid else { return }
        
        UIApplication.shared.endBackgroundTask(backgroundTask)
        backgroundTask = .invalid
        print("Background task ended")
    }
}
