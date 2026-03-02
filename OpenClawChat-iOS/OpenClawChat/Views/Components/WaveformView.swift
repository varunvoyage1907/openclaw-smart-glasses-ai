import SwiftUI

struct WaveformView: View {
    let audioLevel: Float
    let isActive: Bool
    
    @State private var bars: [CGFloat] = Array(repeating: 0.1, count: 20)
    
    var body: some View {
        HStack(spacing: 4) {
            ForEach(0..<bars.count, id: \.self) { index in
                RoundedRectangle(cornerRadius: 2)
                    .fill(barColor(for: index))
                    .frame(width: 6, height: barHeight(for: index))
                    .animation(.easeInOut(duration: 0.1), value: bars[index])
            }
        }
        .frame(height: 60)
        .onChange(of: audioLevel) { _, newLevel in
            updateBars(level: newLevel)
        }
        .onChange(of: isActive) { _, active in
            if !active {
                resetBars()
            }
        }
    }
    
    private func barColor(for index: Int) -> Color {
        if !isActive {
            return Color.gray.opacity(0.3)
        }
        
        let normalizedLevel = CGFloat(audioLevel)
        if normalizedLevel > 0.5 {
            return Color.green
        } else if normalizedLevel > 0.2 {
            return Color.cyan
        } else {
            return Color.cyan.opacity(0.6)
        }
    }
    
    private func barHeight(for index: Int) -> CGFloat {
        let minHeight: CGFloat = 8
        let maxHeight: CGFloat = 60
        return minHeight + (maxHeight - minHeight) * bars[index]
    }
    
    private func updateBars(level: Float) {
        guard isActive else { return }
        
        let normalizedLevel = CGFloat(min(1.0, level * 3))
        
        var newBars = bars
        for i in 0..<newBars.count {
            let randomVariation = CGFloat.random(in: 0.7...1.3)
            let centerDistance = abs(CGFloat(i) - CGFloat(newBars.count) / 2) / CGFloat(newBars.count)
            let centerBoost = 1.0 - centerDistance * 0.5
            
            newBars[i] = max(0.1, min(1.0, normalizedLevel * randomVariation * centerBoost))
        }
        
        withAnimation(.easeInOut(duration: 0.1)) {
            bars = newBars
        }
    }
    
    private func resetBars() {
        withAnimation(.easeInOut(duration: 0.3)) {
            bars = Array(repeating: 0.1, count: bars.count)
        }
    }
}

struct WaveformView_Previews: PreviewProvider {
    static var previews: some View {
        VStack(spacing: 20) {
            WaveformView(audioLevel: 0.0, isActive: false)
            WaveformView(audioLevel: 0.3, isActive: true)
            WaveformView(audioLevel: 0.7, isActive: true)
        }
        .padding()
        .background(Color.black)
    }
}
