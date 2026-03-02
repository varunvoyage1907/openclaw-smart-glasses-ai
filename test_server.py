#!/usr/bin/env python3
"""
Test Script for OpenClaw + Sarvam TTS Flow
==========================================
This script tests:
1. Text -> OpenClaw -> Response
2. Response -> Sarvam TTS -> Audio (optional)

Usage:
    python test_server.py "Hello, how are you?"
    
Environment Variables Required:
    OPENCLAW_URL - OpenClaw WebSocket URL (e.g., ws://76.13.247.120:59269)
    OPENCLAW_TOKEN - OpenClaw authentication token
    SARVAM_API_KEY - Sarvam TTS API key (optional, for audio test)
"""

import asyncio
import websockets
import json
import os
import sys
import base64

# Configuration
OPENCLAW_URL = os.getenv("OPENCLAW_URL", "ws://76.13.247.120:59269")
OPENCLAW_TOKEN = os.getenv("OPENCLAW_TOKEN", "")
SARVAM_API_KEY = os.getenv("SARVAM_API_KEY", "")

def print_section(title):
    print(f"\n{'='*60}")
    print(f"  {title}")
    print(f"{'='*60}\n")


async def test_openclaw(text: str):
    """Test sending text to OpenClaw and receiving response"""
    print_section("Testing OpenClaw Connection")
    
    if not OPENCLAW_TOKEN:
        print("ERROR: OPENCLAW_TOKEN not set!")
        print("Set it with: export OPENCLAW_TOKEN='your-token'")
        return None
    
    # Convert URL to WebSocket format
    ws_url = OPENCLAW_URL
    if ws_url.startswith("http://"):
        ws_url = ws_url.replace("http://", "ws://")
    elif ws_url.startswith("https://"):
        ws_url = ws_url.replace("https://", "wss://")
    elif not ws_url.startswith("ws://") and not ws_url.startswith("wss://"):
        ws_url = "ws://" + ws_url
    
    origin = ws_url.replace("ws://", "http://").replace("wss://", "https://")
    
    print(f"Connecting to: {ws_url}")
    print(f"Input text: {text}")
    
    try:
        ws = await websockets.connect(
            ws_url,
            additional_headers={"Origin": origin},
            ping_interval=30,
            ping_timeout=60
        )
        print("✓ Connected to OpenClaw")
        
        # Wait for challenge
        authenticated = False
        while not authenticated:
            msg = await asyncio.wait_for(ws.recv(), timeout=30.0)
            data = json.loads(msg)
            
            if data.get("type") == "event" and data.get("event") == "connect.challenge":
                print("✓ Received challenge, sending auth...")
                
                connect_req = {
                    "type": "req",
                    "id": "connect-1",
                    "method": "connect",
                    "params": {
                        "minProtocol": 3,
                        "maxProtocol": 3,
                        "client": {
                            "id": "openclaw-ios",
                            "displayName": "OpenClaw iOS",
                            "version": "1.0.0",
                            "platform": "ios",
                            "mode": "webchat"
                        },
                        "role": "operator",
                        "scopes": ["operator.read", "operator.write"],
                        "auth": {"token": OPENCLAW_TOKEN}
                    }
                }
                await ws.send(json.dumps(connect_req))
                
            elif data.get("type") == "res" and data.get("id") == "connect-1":
                if "error" in data:
                    print(f"✗ Auth failed: {data['error']}")
                    return None
                print("✓ Authenticated successfully")
                authenticated = True
        
        # Send message
        print_section("Sending Message")
        chat_req = {
            "type": "req",
            "id": "test-1",
            "method": "chat.send",
            "params": {
                "sessionKey": "agent:main:main",
                "message": f"[Test] {text}",
                "idempotencyKey": f"test-{asyncio.get_event_loop().time()}"
            }
        }
        await ws.send(json.dumps(chat_req))
        print(f"✓ Sent: '{text}'")
        
        # Receive streaming response
        print_section("Receiving Response")
        full_response = ""
        complete = False
        
        while not complete:
            try:
                msg = await asyncio.wait_for(ws.recv(), timeout=60.0)
                data = json.loads(msg)
                
                msg_type = data.get("type", "")
                event = data.get("event", "")
                
                if msg_type == "event" and event == "agent":
                    payload = data.get("payload", {})
                    stream = payload.get("stream", "")
                    stream_data = payload.get("data", {})
                    
                    if stream == "assistant":
                        new_text = stream_data.get("text", "")
                        if len(new_text) > len(full_response):
                            delta = new_text[len(full_response):]
                            print(delta, end="", flush=True)
                            full_response = new_text
                            
                    elif stream == "lifecycle":
                        phase = stream_data.get("phase", "")
                        if phase == "end":
                            complete = True
                            
                elif event in ["tick", "health", "presence", "chat"]:
                    # Ignore heartbeat events
                    continue
                    
            except asyncio.TimeoutError:
                print("\n✗ Timeout waiting for response")
                break
        
        print(f"\n\n✓ Response complete ({len(full_response)} chars)")
        await ws.close()
        return full_response
        
    except Exception as e:
        print(f"✗ Error: {e}")
        import traceback
        traceback.print_exc()
        return None


async def test_sarvam_tts(text: str):
    """Test sending text to Sarvam TTS and receiving audio"""
    print_section("Testing Sarvam TTS")
    
    if not SARVAM_API_KEY:
        print("WARNING: SARVAM_API_KEY not set, skipping TTS test")
        print("Set it with: export SARVAM_API_KEY='your-key'")
        return None
    
    url = "wss://api.sarvam.ai/text-to-speech/ws?model=bulbul:v3&send_completion_event=true"
    print(f"Connecting to: {url}")
    print(f"Text to synthesize: {text[:100]}...")
    
    try:
        ws = await websockets.connect(
            url,
            additional_headers={"Api-Subscription-Key": SARVAM_API_KEY},
            ping_interval=20,
            ping_timeout=30
        )
        print("✓ Connected to Sarvam TTS")
        
        # Send config
        config = {
            "type": "config",
            "data": {
                "target_language_code": "hi-IN",
                "speaker": "shubh"
            }
        }
        await ws.send(json.dumps(config))
        print("✓ Sent config")
        
        # Send text
        text_msg = {"type": "text", "data": {"text": text}}
        await ws.send(json.dumps(text_msg))
        
        # Flush to trigger synthesis
        await ws.send(json.dumps({"type": "flush"}))
        print("✓ Sent text for synthesis")
        
        # Receive audio
        audio_chunks = []
        complete = False
        
        while not complete:
            try:
                msg = await asyncio.wait_for(ws.recv(), timeout=30.0)
                data = json.loads(msg)
                msg_type = data.get("type", "")
                
                if msg_type == "audio":
                    audio_b64 = data.get("data", {}).get("audio", "")
                    if audio_b64:
                        audio_chunks.append(audio_b64)
                        print(f"  Received audio chunk ({len(audio_b64)} bytes base64)")
                        
                elif msg_type == "event":
                    event_type = data.get("data", {}).get("event_type", "")
                    if event_type == "final":
                        complete = True
                        
                elif msg_type == "error":
                    error_msg = data.get("data", {}).get("message", "Unknown")
                    print(f"✗ TTS Error: {error_msg}")
                    break
                    
            except asyncio.TimeoutError:
                print("  Timeout (may be normal if synthesis complete)")
                break
        
        await ws.close()
        
        if audio_chunks:
            # Combine audio chunks and save to file
            all_audio = b""
            for chunk in audio_chunks:
                all_audio += base64.b64decode(chunk)
            
            output_file = "/Users/varunagarwal/ANDRIOD AI/test_output.wav"
            with open(output_file, "wb") as f:
                f.write(all_audio)
            
            print(f"\n✓ Audio saved to: {output_file}")
            print(f"  Total audio size: {len(all_audio)} bytes")
            print(f"  Number of chunks: {len(audio_chunks)}")
            return output_file
        else:
            print("✗ No audio received")
            return None
            
    except Exception as e:
        print(f"✗ Error: {e}")
        import traceback
        traceback.print_exc()
        return None


async def main():
    # Get test text from command line or use default
    if len(sys.argv) > 1:
        test_text = " ".join(sys.argv[1:])
    else:
        test_text = "Hello! How are you today?"
    
    print_section("Server Flow Test")
    print(f"OpenClaw URL: {OPENCLAW_URL}")
    print(f"OpenClaw Token: {'SET' if OPENCLAW_TOKEN else 'NOT SET'}")
    print(f"Sarvam API Key: {'SET' if SARVAM_API_KEY else 'NOT SET'}")
    
    # Test 1: OpenClaw
    response = await test_openclaw(test_text)
    
    if response:
        # Test 2: Sarvam TTS (with response from OpenClaw)
        await test_sarvam_tts(response)
    
    print_section("Test Complete")


if __name__ == "__main__":
    asyncio.run(main())
