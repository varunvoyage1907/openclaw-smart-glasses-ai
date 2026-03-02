# OpenClaw Smart Glasses AI

A complete AI-powered smart glasses solution with iOS app and voice relay server for real-time voice conversations and camera integration with OpenClaw AI.

## 🏗️ Architecture

```
┌──────────────────┐     ┌─────────────────┐     ┌──────────────┐
│   iOS App        │────▶│  Voice Relay    │────▶│  OpenClaw AI │
│  (Smart Glasses) │     │  Server         │     │  Gateway     │
└──────────────────┘     └─────────────────┘     └──────────────┘
        │                        │
        │                        ▼
        │                ┌─────────────────┐
        │                │  Sarvam AI      │
        └───────────────▶│  (STT on device)│
                         │  (TTS on server)│
                         └─────────────────┘
```

## 📱 iOS App (`OpenClawChat-iOS/`)

Full-featured iOS application for:
- **Text Chat**: Real-time messaging with OpenClaw AI
- **Voice Calls**: Ultra-low latency voice conversations using Sarvam AI
- **Smart Glasses**: HeyCyan glasses integration with BLE camera capture
- **Node Pairing**: OpenClaw device registration for AI-triggered camera commands

### Features
- Speech-to-Text (16kHz) via Sarvam AI WebSocket
- Text-to-Speech (24kHz PCM streaming) via Voice Relay server
- Smart glasses camera capture over BLE (~5 second transfer)
- Image attachments in chat
- Full-duplex audio with hardware echo cancellation
- Background call support

### Key Files
- `Services/OpenClawService.swift` - Chat connection (operator role)
- `Services/OpenClawNodeService.swift` - Node pairing (camera commands)
- `Services/VoiceRelayService.swift` - Voice relay with TTS streaming
- `Services/SarvamSTTService.swift` - On-device speech recognition
- `Services/GlassesService.swift` - HeyCyan SDK integration

## 🖥️ Voice Relay Server (`voice-relay/`)

Python WebSocket server that bridges the iOS app to OpenClaw AI with server-side TTS:

```
iOS App ──(transcript)──▶ Voice Relay ──(text)──▶ OpenClaw AI
                                │                      │
                                │◀────(response)───────┘
                                │
                                ▼
                          Sarvam TTS
                                │
iOS App ◀───(24kHz PCM)─────────┘
```

### Running the Server
```bash
cd voice-relay
pip install -r requirements.txt
python server.py
```

Or with Docker:
```bash
cd voice-relay
docker-compose up -d
```

### Server Configuration
- Default port: 8765
- Audio output: 24kHz mono PCM streaming
- Supports tool calls (e.g., `capture_glasses_image`)

## 🕶️ Smart Glasses SDK (`HeyCyanSmartGlassesSDK/`)

Documentation and integration guide for HeyCyan smart glasses (QCSDK framework).

### Supported Features
- BLE connection and pairing
- AI photo capture mode (0x06)
- Voice heartbeat for connection keep-alive
- Battery status

## 🔗 OpenClaw Integration

### Two Connection Modes

1. **Operator Role** (Text Chat)
   - Connects as web chat client
   - Uses `chat.send` method with session key
   - Supports image attachments

2. **Node Role** (Device Pairing)
   - Registers camera capability
   - Receives `camera.snap` commands from AI
   - Ed25519 authentication with v3 signature

### Node Commands
- `camera.snap` - AI requests image capture
- `camera.list` - List available cameras

## 📊 Technical Specs

| Component | Specification |
|-----------|---------------|
| STT Sample Rate | 16kHz mono PCM |
| TTS Sample Rate | 24kHz mono PCM |
| BLE Throughput | ~4-5 KB/s |
| Image Size | ~20-25KB JPEG |
| Capture Latency | ~5 seconds |

## 🚀 Getting Started

### iOS App
1. Open `OpenClawChat-iOS/OpenClawChat.xcodeproj` in Xcode
2. Configure server URLs in Settings
3. Build and run on device (glasses require physical device)

### Voice Relay Server
1. Set environment variables for API keys
2. Run `python voice-relay/server.py`
3. Update iOS app settings with server URL

## 📁 Project Structure

```
├── OpenClawChat-iOS/          # iOS Application
│   └── OpenClawChat/
│       ├── App/               # App entry, lifecycle
│       ├── Models/            # Data models
│       ├── Views/             # SwiftUI views
│       ├── Services/          # Core services
│       └── Utilities/         # Helpers
├── voice-relay/               # Voice Relay Server
│   ├── server.py              # Main WebSocket server
│   ├── openclaw_client.py     # OpenClaw API client
│   └── sarvam_tts_client.py   # Sarvam TTS client
└── HeyCyanSmartGlassesSDK/    # Glasses SDK docs
```

## 📄 License

MIT License
