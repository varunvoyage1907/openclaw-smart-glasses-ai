import SwiftUI

struct ContentView: View {
    @State private var hasCompletedOnboarding = UserDefaults.standard.bool(forKey: "hasCompletedOnboarding")
    @State private var selectedTab = 0
    
    var body: some View {
        if hasCompletedOnboarding {
            TabView(selection: $selectedTab) {
                ChatView()
                    .tabItem {
                        Image(systemName: "message.fill")
                        Text("Chat")
                    }
                    .tag(0)
                
                VoiceCallView()
                    .tabItem {
                        Image(systemName: "phone.fill")
                        Text("Voice")
                    }
                    .tag(1)
                
                GlassesView()
                    .tabItem {
                        Image(systemName: "eyeglasses")
                        Text("Glasses")
                    }
                    .tag(2)
            }
            .accentColor(.cyan)
        } else {
            OnboardingView(hasCompletedOnboarding: $hasCompletedOnboarding)
        }
    }
}

struct OnboardingView: View {
    @Binding var hasCompletedOnboarding: Bool
    @State private var currentPage = 0
    @State private var showSettings = false
    
    var body: some View {
        ZStack {
            LinearGradient(
                gradient: Gradient(colors: [Color(hex: "1A1A2E"), Color(hex: "16213E")]),
                startPoint: .top,
                endPoint: .bottom
            )
            .ignoresSafeArea()
            
            VStack(spacing: 40) {
                Spacer()
                
                Image(systemName: "message.circle.fill")
                    .font(.system(size: 100))
                    .foregroundColor(.cyan)
                
                VStack(spacing: 16) {
                    Text("OpenClaw Chat")
                        .font(.largeTitle)
                        .fontWeight(.bold)
                        .foregroundColor(.white)
                    
                    Text("AI-powered chat assistant")
                        .font(.title3)
                        .foregroundColor(.gray)
                }
                
                VStack(alignment: .leading, spacing: 20) {
                    FeatureRow(icon: "message.fill", title: "AI Chat", description: "Chat with AI using text messages")
                    FeatureRow(icon: "phone.fill", title: "Voice Calls", description: "Talk to AI with ultra-low latency")
                    FeatureRow(icon: "eyeglasses", title: "Smart Glasses", description: "Capture AI images from your glasses")
                    FeatureRow(icon: "globe.asia.australia.fill", title: "Indian Languages", description: "Supports Hindi, Tamil, Telugu & more")
                }
                .padding(.horizontal, 40)
                
                Spacer()
                
                VStack(spacing: 16) {
                    Button(action: { showSettings = true }) {
                        Text("Configure Settings")
                            .font(.headline)
                            .foregroundColor(.white)
                            .frame(maxWidth: .infinity)
                            .padding()
                            .background(Color.cyan)
                            .cornerRadius(12)
                    }
                    
                    Button(action: {
                        UserDefaults.standard.set(true, forKey: "hasCompletedOnboarding")
                        hasCompletedOnboarding = true
                    }) {
                        Text("Get Started")
                            .font(.headline)
                            .foregroundColor(.cyan)
                            .frame(maxWidth: .infinity)
                            .padding()
                            .background(Color.cyan.opacity(0.2))
                            .cornerRadius(12)
                    }
                }
                .padding(.horizontal, 40)
                
                Spacer()
                    .frame(height: 40)
            }
        }
        .sheet(isPresented: $showSettings) {
            SettingsView()
        }
    }
}

struct FeatureRow: View {
    let icon: String
    let title: String
    let description: String
    
    var body: some View {
        HStack(spacing: 16) {
            Image(systemName: icon)
                .font(.title2)
                .foregroundColor(.cyan)
                .frame(width: 40)
            
            VStack(alignment: .leading, spacing: 4) {
                Text(title)
                    .font(.headline)
                    .foregroundColor(.white)
                
                Text(description)
                    .font(.subheadline)
                    .foregroundColor(.gray)
            }
        }
    }
}

struct ContentView_Previews: PreviewProvider {
    static var previews: some View {
        ContentView()
    }
}
