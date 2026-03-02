#!/usr/bin/env python3
"""
Send a message to OpenClaw through the Voice Relay server
This uses the server's existing authenticated connection

Usage:
    python send_to_openclaw.py "Your message here"
"""

import asyncio
import json
import sys
import websockets

VOICE_RELAY_URL = "ws://76.13.247.120:8765"

async def send_message(message: str):
    """Send message via Voice Relay server to OpenClaw"""
    
    print(f"Connecting to Voice Relay at {VOICE_RELAY_URL}...")
    
    try:
        ws = await asyncio.wait_for(
            websockets.connect(VOICE_RELAY_URL),
            timeout=10
        )
        print("Connected to Voice Relay!")
        
        # Wait for server ready
        while True:
            msg = await asyncio.wait_for(ws.recv(), timeout=5)
            data = json.loads(msg)
            if data.get("type") == "server_ready":
                print("Server ready!")
                break
        
        # Send the message as a transcript (will be forwarded to OpenClaw)
        print(f"\nSending: {message[:100]}...")
        
        await ws.send(json.dumps({
            "type": "transcript",
            "text": f"[Varun's MacBook AI] {message}"
        }))
        
        print("\nOpenClaw response:")
        print("-" * 40)
        
        # Collect response
        full_response = ""
        while True:
            try:
                msg = await asyncio.wait_for(ws.recv(), timeout=30)
                data = json.loads(msg)
                
                msg_type = data.get("type", "")
                
                if msg_type == "text":
                    delta = data.get("delta", "")
                    if delta:
                        print(delta, end="", flush=True)
                        full_response += delta
                        
                elif msg_type == "response_end":
                    print("\n" + "-" * 40)
                    break
                    
                elif msg_type == "audio":
                    # Ignore audio chunks
                    pass
                    
            except asyncio.TimeoutError:
                print("\n[Response timeout]")
                break
                
        await ws.close()
        return full_response
        
    except Exception as e:
        print(f"Error: {e}")
        return None

async def main():
    if len(sys.argv) < 2:
        # Default message explaining the glasses integration
        message = """Hi! I'm Cursor AI assistant helping Varun build the OpenClawChat iOS app.

I need to explain a new feature we're integrating: SMART GLASSES with camera capability.

Here's the architecture:
1. iOS app connects to HeyCyan smart glasses via Bluetooth
2. The glasses have a camera that can capture images on command
3. When the user asks you to "see" or "look at" something, you should trigger the camera

Technical implementation:
- The iOS app will connect to you as a NODE (using node pairing)
- It registers: caps=["camera"], commands=["camera.snap"]  
- When you want to capture an image, call the camera.snap command
- The image will be captured from the glasses and sent back to you

Can you confirm you understand this capability? When a user with connected glasses asks "what do you see?" or "can you look at this?", you should call camera.snap to capture and analyze the image."""
    else:
        message = " ".join(sys.argv[1:])
    
    await send_message(message)

if __name__ == "__main__":
    asyncio.run(main())
