# Voice Relay Server

Server-side TTS for ultra-low latency voice calls.

## Architecture

```
iPhone → STT (device) → transcript → Voice Relay Server (VPS)
                                            ↓
                                       OpenClaw (LLM)
                                            ↓
                                       Response text
                                            ↓
                                       Sarvam TTS (server)
                                            ↓
                                       Audio chunks (MP3)
                                            ↓
                                       iPhone (plays audio)
```

## Benefits

- **Ultra-low latency**: Server has stable internet, no mobile network variability
- **Reduced device load**: iPhone only handles STT, not TTS
- **Better audio quality**: Server can process full audio without mobile constraints

## Deployment

### 1. Set Environment Variables

Create a `.env` file or set these in your environment:

```bash
# OpenClaw connection (your existing server)
export OPENCLAW_URL="ws://76.13.247.120:59269"
export OPENCLAW_TOKEN="your-token-here"

# Sarvam TTS API
export SARVAM_API_KEY="your-sarvam-api-key"
export SARVAM_VOICE="shubh"
export SARVAM_LANGUAGE="hi-IN"

# Server port
export VOICE_RELAY_PORT="8765"
```

### 2. Deploy with Docker

```bash
# Build and start
docker-compose up -d --build

# Check logs
docker logs -f voice-relay

# Stop
docker-compose down
```

### 3. Deploy without Docker

```bash
# Install dependencies
pip install -r requirements.txt

# Run server
python server.py
```

## iOS Configuration

In the iOS app settings, set:

- **Voice Relay URL**: `ws://your-vps-ip:8765`

The app will:
1. Connect to Voice Relay for voice calls
2. Send transcripts (from device STT)
3. Receive and play audio from server

## Protocol

### iOS → Server Messages

```json
// Send transcript
{"type": "transcript", "text": "Hello, how are you?"}

// Interrupt (user started speaking)
{"type": "interrupt"}

// Ping (keep alive)
{"type": "ping"}

// Configure voice (optional)
{"type": "config", "voice": "shubh", "language": "hi-IN"}
```

### Server → iOS Messages

```json
// Server ready
{"type": "ready"}

// Response starting
{"type": "response_start"}

// Text response (streaming)
{"type": "text", "delta": "Hello", "full": "Hello"}

// Audio chunk (base64 MP3)
{"type": "audio", "data": "base64-encoded-mp3-data"}

// Response complete
{"type": "response_end"}

// Interrupted by server
{"type": "interrupted"}

// Error
{"type": "error", "message": "Error description"}

// Pong (response to ping)
{"type": "pong"}
```

## Troubleshooting

### Connection Issues

1. Check if Voice Relay is running:
   ```bash
   docker logs voice-relay
   ```

2. Verify OpenClaw is accessible:
   ```bash
   curl -v ws://76.13.247.120:59269
   ```

3. Test Sarvam API key:
   ```bash
   curl -X POST https://api.sarvam.ai/text-to-speech \
     -H "Api-Subscription-Key: your-key" \
     -d '{"text": "test"}'
   ```

### Audio Issues

- Ensure Sarvam API key is valid
- Check server logs for TTS errors
- Verify iOS can play MP3 audio

### Latency Issues

- Server should be close to Sarvam API servers
- Check network latency between iPhone and server
- Monitor server CPU/memory usage
