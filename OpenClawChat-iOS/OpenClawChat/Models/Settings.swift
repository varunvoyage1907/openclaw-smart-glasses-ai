import Foundation
import SwiftUI

class AppSettings: ObservableObject {
    static let shared = AppSettings()
    
    private let defaults = UserDefaults.standard
    
    // MARK: - OpenClaw Settings (for text chat only)
    @Published var openClawURL: String {
        didSet { defaults.set(openClawURL, forKey: "openClawURL") }
    }
    
    @Published var openClawToken: String {
        didSet { defaults.set(openClawToken, forKey: "openClawToken") }
    }
    
    // MARK: - Voice Relay Settings (for voice calls - server-side TTS)
    @Published var voiceRelayURL: String {
        didSet { defaults.set(voiceRelayURL, forKey: "voiceRelayURL") }
    }
    
    // MARK: - Sarvam AI Settings (STT only - TTS is on server now)
    @Published var sarvamAPIKey: String {
        didSet { defaults.set(sarvamAPIKey, forKey: "sarvamAPIKey") }
    }
    
    @Published var sarvamVoice: SarvamVoice {
        didSet { defaults.set(sarvamVoice.rawValue, forKey: "sarvamVoice") }
    }
    
    @Published var speechPace: Double {
        didSet { defaults.set(speechPace, forKey: "speechPace") }
    }
    
    // MARK: - Audio Settings
    @Published var preferAirPods: Bool {
        didSet { defaults.set(preferAirPods, forKey: "preferAirPods") }
    }
    
    private init() {
        self.openClawURL = defaults.string(forKey: "openClawURL") ?? "ws://76.13.247.120:59269"
        self.openClawToken = defaults.string(forKey: "openClawToken") ?? "4713b8d5443b86ad8e0657e8164d91bdf570d64dc1f4396a"
        self.voiceRelayURL = defaults.string(forKey: "voiceRelayURL") ?? "ws://76.13.247.120:8765"
        self.sarvamAPIKey = defaults.string(forKey: "sarvamAPIKey") ?? "sk_9q0sh4m6_W7uxmVQv695WCWH0C3AH8zO1"
        self.sarvamVoice = SarvamVoice(rawValue: defaults.string(forKey: "sarvamVoice") ?? "shubh") ?? .shubh
        self.speechPace = defaults.double(forKey: "speechPace") != 0 ? defaults.double(forKey: "speechPace") : 1.0
        self.preferAirPods = defaults.object(forKey: "preferAirPods") as? Bool ?? true
    }
    
    func reset() {
        openClawURL = "ws://76.13.247.120:59269"
        openClawToken = "4713b8d5443b86ad8e0657e8164d91bdf570d64dc1f4396a"
        voiceRelayURL = "ws://76.13.247.120:8765"
        sarvamAPIKey = "sk_9q0sh4m6_W7uxmVQv695WCWH0C3AH8zO1"
        sarvamVoice = .shubh
        speechPace = 1.0
        preferAirPods = true
    }
}

enum SarvamVoice: String, CaseIterable, Identifiable {
    // bulbul:v3-beta voices
    case aditya = "aditya"
    case ritu = "ritu"
    case priya = "priya"
    case neha = "neha"
    case rahul = "rahul"
    case pooja = "pooja"
    case rohan = "rohan"
    case simran = "simran"
    case kavya = "kavya"
    case amit = "amit"
    case dev = "dev"
    case ishita = "ishita"
    case shreya = "shreya"
    case ratan = "ratan"
    case varun = "varun"
    case manan = "manan"
    case sumit = "sumit"
    case roopa = "roopa"
    case kabir = "kabir"
    case aayan = "aayan"
    case shubh = "shubh"
    case ashutosh = "ashutosh"
    case advait = "advait"
    case amelia = "amelia"
    case sophia = "sophia"
    
    var id: String { rawValue }
    
    var displayName: String {
        switch self {
        case .aditya: return "Aditya (Male)"
        case .ritu: return "Ritu (Female)"
        case .priya: return "Priya (Female)"
        case .neha: return "Neha (Female)"
        case .rahul: return "Rahul (Male)"
        case .pooja: return "Pooja (Female)"
        case .rohan: return "Rohan (Male)"
        case .simran: return "Simran (Female)"
        case .kavya: return "Kavya (Female)"
        case .amit: return "Amit (Male)"
        case .dev: return "Dev (Male)"
        case .ishita: return "Ishita (Female)"
        case .shreya: return "Shreya (Female)"
        case .ratan: return "Ratan (Male)"
        case .varun: return "Varun (Male)"
        case .manan: return "Manan (Male)"
        case .sumit: return "Sumit (Male)"
        case .roopa: return "Roopa (Female)"
        case .kabir: return "Kabir (Male)"
        case .aayan: return "Aayan (Male)"
        case .shubh: return "Shubh (Male)"
        case .ashutosh: return "Ashutosh (Male)"
        case .advait: return "Advait (Male)"
        case .amelia: return "Amelia (Female, English)"
        case .sophia: return "Sophia (Female, English)"
        }
    }
}
