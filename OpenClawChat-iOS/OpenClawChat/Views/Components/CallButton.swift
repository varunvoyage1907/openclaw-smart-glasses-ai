import SwiftUI

struct CallButton: View {
    let isActive: Bool
    let isProcessing: Bool
    let action: () -> Void
    
    @State private var pulseAnimation = false
    
    var body: some View {
        Button(action: action) {
            ZStack {
                Circle()
                    .fill(isActive ? Color.red : Color.green)
                    .frame(width: 100, height: 100)
                    .shadow(color: (isActive ? Color.red : Color.green).opacity(0.5), radius: pulseAnimation ? 20 : 10)
                
                if isProcessing {
                    Circle()
                        .stroke(Color.white.opacity(0.3), lineWidth: 4)
                        .frame(width: 110, height: 110)
                        .rotationEffect(.degrees(pulseAnimation ? 360 : 0))
                        .animation(.linear(duration: 1).repeatForever(autoreverses: false), value: pulseAnimation)
                }
                
                Image(systemName: isActive ? "phone.down.fill" : "phone.fill")
                    .font(.system(size: 40))
                    .foregroundColor(.white)
            }
        }
        .buttonStyle(PlainButtonStyle())
        .onAppear {
            pulseAnimation = true
        }
    }
}

struct CallButton_Previews: PreviewProvider {
    static var previews: some View {
        VStack(spacing: 40) {
            CallButton(isActive: false, isProcessing: false) {}
            CallButton(isActive: true, isProcessing: false) {}
            CallButton(isActive: true, isProcessing: true) {}
        }
        .padding()
        .background(Color.black)
    }
}
