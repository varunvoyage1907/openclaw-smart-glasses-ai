# LiveKit + Sarvam AI Voice Assistant

A production-ready, real-time voice AI system using:
- **LiveKit** - WebRTC infrastructure for true full-duplex audio
- **Sarvam AI** - Indian language STT/TTS (Hindi, English, etc.)
- **OpenClaw** - Your custom LLM
- **iOS App** - Native Swift/SwiftUI client

## Architecture

```
┌─────────────────┐     WebRTC      ┌─────────────────┐
│   iOS App       │◄───────────────►│  LiveKit Server │
│  (Swift/SwiftUI)│                 │    (WebRTC SFU) │
└─────────────────┘                 └────────┬────────┘
                                             │
                                             │ Internal
                                             │
                                    ┌────────▼────────┐
                                    │  LiveKit Agent  │
                                    │    (Python)     │
                                    └────────┬────────┘
                                             │
                    ┌────────────────────────┼────────────────────────┐
                    │                        │                        │
           ┌────────▼────────┐     ┌────────▼────────┐     ┌────────▼────────┐
           │   Sarvam STT    │     │   OpenClaw LLM  │     │   Sarvam TTS    │
           │   (WebSocket)   │     │   (HTTP/Stream) │     │     (REST)      │
           └─────────────────┘     └─────────────────┘     └─────────────────┘
```

## Why LiveKit over Raw WebSocket?

| Feature | Raw WebSocket (Bolna) | LiveKit |
|---------|----------------------|---------|
| Echo Cancellation | Manual (stop/start) | Hardware AEC via WebRTC |
| Full Duplex | Simulated | True simultaneous audio |
| Network Handling | Manual | Automatic adaptation |
| Jitter Buffer | None | Built-in |
| NAT Traversal | Complex | Automatic (TURN/STUN) |
| Audio Quality | Variable | Opus codec, adaptive |

## Quick Start

### 1. Prerequisites

- Docker & Docker Compose
- Sarvam AI API key (get from [sarvam.ai](https://sarvam.ai))
- Xcode 15+ (for iOS app)

### 2. Configure Environment

```bash
cd livekit-sarvam

# Edit .env file with your Sarvam API key
nano .env
```

Set your Sarvam API key:
```
SARVAM_API_KEY=your_actual_sarvam_api_key
```

### 3. Deploy Server (on your VPS)

```bash
# SSH to your VPS
ssh root@76.13.247.120

# Clone or copy the livekit-sarvam folder
cd /root/livekit-sarvam

# Start all services
docker-compose up -d

# Check logs
docker-compose logs -f
```

### 4. Build iOS App

1. Open the iOS project in Xcode:
```bash
cd ios-app/LiveKitVoice
open LiveKitVoice.xcodeproj
```

2. Add LiveKit SDK via Swift Package Manager:
   - File → Add Package Dependencies
   - URL: `https://github.com/livekit/client-sdk-swift.git`
   - Version: 2.5.0+

3. Update the server URL in `LiveKitVoiceApp.swift`:
```swift
.environment(\.liveKitURL, "ws://YOUR_VPS_IP:7880")
```

4. Build and run on your device

## Project Structure

```
livekit-sarvam/
├── agent/                    # Python LiveKit Agent
│   ├── agent.py             # Main agent entry point
│   ├── sarvam_stt.py        # Custom Sarvam STT plugin
│   ├── sarvam_tts.py        # Custom Sarvam TTS plugin
│   ├── openclaw_llm.py      # Custom OpenClaw LLM plugin
│   ├── requirements.txt
│   └── Dockerfile
├── config/
│   └── livekit.yaml         # LiveKit server config
├── ios-app/
│   └── LiveKitVoice/        # iOS SwiftUI app
│       ├── Services/
│       │   ├── VoiceSession.swift
│       │   └── TokenService.swift
│       └── Views/
│           └── ContentView.swift
├── docker-compose.yml
├── .env
└── README.md
```

## Configuration

### Sarvam AI Settings

In `agent/agent.py`:
```python
# STT Configuration
stt = SarvamSTT(
    api_key=SARVAM_API_KEY,
    language="hi-IN",        # Hindi-India
    model="saarika:v2",
    sample_rate=16000,
)

# TTS Configuration  
tts = SarvamTTS(
    api_key=SARVAM_API_KEY,
    language="hi-IN",
    model="bulbul:v1",
    voice="meera",           # Options: meera, pavithra, maitreyi
    sample_rate=24000,
)
```

### Supported Languages

| Language | Code |
|----------|------|
| Hindi | hi-IN |
| English (India) | en-IN |
| Bengali | bn-IN |
| Gujarati | gu-IN |
| Kannada | kn-IN |
| Malayalam | ml-IN |
| Marathi | mr-IN |
| Odia | od-IN |
| Punjabi | pa-IN |
| Tamil | ta-IN |
| Telugu | te-IN |

## Troubleshooting

### Agent not connecting
```bash
# Check agent logs
docker-compose logs agent

# Verify LiveKit server is running
docker-compose logs livekit
```

### iOS app can't connect
1. Ensure your VPS firewall allows ports 7880, 7881, 7882
2. Check the server URL in the iOS app
3. Verify the API key/secret match

### No audio from Sarvam
1. Verify your Sarvam API key is valid
2. Check the language code matches your speech
3. Look for errors in agent logs

## Production Deployment

For production, you should:

1. **Use HTTPS/WSS**: Configure TLS certificates
2. **Token Server**: Move token generation to a secure backend
3. **TURN Server**: Add TURN server for NAT traversal
4. **Monitoring**: Add logging and metrics

Example production `livekit.yaml`:
```yaml
port: 7880
rtc:
  port_range_start: 50000
  port_range_end: 60000
  use_external_ip: true

keys:
  your_production_key: your_production_secret

turn:
  enabled: true
  domain: your-domain.com
  tls_port: 5349
```

## License

MIT License
