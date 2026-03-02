#!/usr/bin/env python3
"""
Chat with OpenClaw from terminal
Uses the same protocol as the iOS app

Usage:
    python chat_with_openclaw.py [--token YOUR_TOKEN]

Or set environment variable:
    export OPENCLAW_TOKEN="your_token"
"""

import asyncio
import json
import os
import sys
import argparse
import websockets

OPENCLAW_URL = os.getenv("OPENCLAW_URL", "ws://76.13.247.120:59269")

# Parse command line args
parser = argparse.ArgumentParser(description='Chat with OpenClaw')
parser.add_argument('--token', '-t', help='OpenClaw auth token')
args, _ = parser.parse_known_args()

OPENCLAW_TOKEN = args.token or os.getenv("OPENCLAW_TOKEN", "")

# Chat prefix - identifies this as Varun's MacBook AI assistant
CHAT_PREFIX = "[Varun's MacBook AI]"

class OpenClawChat:
    def __init__(self, url: str, token: str):
        self.url = url
        self.token = token
        self.ws = None
        self.is_authenticated = False
        self.message_counter = 0
        
    async def connect(self):
        """Connect and authenticate with OpenClaw"""
        ws_url = self.url
        if ws_url.startswith("http://"):
            ws_url = ws_url.replace("http://", "ws://")
        elif ws_url.startswith("https://"):
            ws_url = ws_url.replace("https://", "wss://")
        elif not ws_url.startswith("ws://") and not ws_url.startswith("wss://"):
            ws_url = "ws://" + ws_url
            
        origin = ws_url.replace("ws://", "http://").replace("wss://", "https://")
        
        print(f"Connecting to {ws_url}...")
        
        self.ws = await websockets.connect(
            ws_url,
            additional_headers={"Origin": origin},
            ping_interval=30,
            ping_timeout=60
        )
        
        # Wait for challenge and authenticate
        await self._authenticate()
        print("✓ Connected and authenticated!\n")
        
    async def _authenticate(self):
        """Handle challenge-response authentication"""
        while True:
            msg = await self.ws.recv()
            data = json.loads(msg)
            
            event = data.get("event", "")
            msg_type = data.get("type", "")
            
            if msg_type == "event" and event == "connect.challenge":
                print("Received challenge, authenticating...")
                
                connect_req = {
                    "type": "req",
                    "id": "connect-1",
                    "method": "connect",
                    "params": {
                        "minProtocol": 3,
                        "maxProtocol": 3,
                        "client": {
                            "id": "terminal-chat",
                            "displayName": "Varun's MacBook AI",
                            "version": "1.0.0",
                            "platform": "macos",
                            "mode": "webchat"
                        },
                        "role": "operator",
                        "scopes": ["operator.read", "operator.write"],
                        "auth": {"token": self.token}
                    }
                }
                await self.ws.send(json.dumps(connect_req))
                
            elif msg_type == "res" and data.get("id") == "connect-1":
                if "error" in data:
                    error_msg = data["error"].get("message", "Auth failed")
                    raise Exception(f"Authentication failed: {error_msg}")
                    
                self.is_authenticated = True
                return
                
    async def send_message(self, text: str) -> str:
        """Send message and return the complete response"""
        if not self.is_authenticated:
            raise Exception("Not authenticated")
            
        self.message_counter += 1
        msg_id = f"chat-{self.message_counter}"
        
        # Send with prefix
        full_message = f"{CHAT_PREFIX} {text}"
        
        chat_req = {
            "type": "req",
            "id": msg_id,
            "method": "chat.send",
            "params": {
                "sessionKey": "agent:main:main",
                "message": full_message,
                "idempotencyKey": f"{msg_id}-{asyncio.get_event_loop().time()}"
            }
        }
        await self.ws.send(json.dumps(chat_req))
        
        # Collect response
        response_text = ""
        
        while True:
            try:
                msg = await asyncio.wait_for(self.ws.recv(), timeout=60.0)
                data = json.loads(msg)
                
                msg_type = data.get("type", "")
                event = data.get("event", "")
                
                if msg_type == "event" and event == "agent":
                    payload = data.get("payload", {})
                    stream = payload.get("stream", "")
                    stream_data = payload.get("data", {})
                    
                    if stream == "assistant":
                        new_text = stream_data.get("text", "")
                        # Print delta as it streams
                        delta = new_text[len(response_text):]
                        if delta:
                            print(delta, end="", flush=True)
                        response_text = new_text
                        
                    elif stream == "lifecycle":
                        phase = stream_data.get("phase", "")
                        if phase == "end":
                            print()  # New line after response
                            return response_text
                            
                elif event in ["tick", "health", "presence", "chat"]:
                    continue
                    
            except asyncio.TimeoutError:
                print("\n[Response timeout]")
                return response_text
                
    async def disconnect(self):
        if self.ws:
            await self.ws.close()
            
async def main():
    if not OPENCLAW_TOKEN:
        print("Error: OPENCLAW_TOKEN not set!")
        print("Run: export OPENCLAW_TOKEN='your_token'")
        sys.exit(1)
        
    chat = OpenClawChat(OPENCLAW_URL, OPENCLAW_TOKEN)
    
    try:
        await chat.connect()
        
        print("=" * 60)
        print(f"Connected to OpenClaw as: {CHAT_PREFIX}")
        print("Type your messages. Press Ctrl+C to exit.")
        print("=" * 60)
        print()
        
        # Initial message to introduce ourselves and explain the glasses integration
        intro_message = """Hi! I'm Cursor AI assistant helping Varun build an iOS app called OpenClawChat. 

I need to tell you about a new capability we're integrating: SMART GLASSES with camera.

Here's what we're building:
1. The iOS app can connect to smart glasses via Bluetooth
2. The glasses have a camera that can capture images
3. We want YOU (OpenClaw) to be able to trigger image capture when the user asks you to "see" something

We're implementing this using OpenClaw's NODE PAIRING system:
- The iOS app will connect as a NODE (not just operator)
- It will register capabilities: caps=["camera"], commands=["camera.snap"]
- When you want to see something through the user's glasses, you can call the camera.snap command

Do you understand this? Can you confirm that when a node with camera.snap capability connects, you'll be able to call that command to capture images?"""
        
        print(f"You: {intro_message[:100]}...\n")
        print("OpenClaw: ", end="")
        response = await chat.send_message(intro_message)
        print()
        
        # Interactive loop
        while True:
            try:
                user_input = input("\nYou: ").strip()
                if not user_input:
                    continue
                    
                print("\nOpenClaw: ", end="")
                await chat.send_message(user_input)
                
            except EOFError:
                break
                
    except KeyboardInterrupt:
        print("\n\nExiting...")
    except Exception as e:
        print(f"\nError: {e}")
    finally:
        await chat.disconnect()
        
if __name__ == "__main__":
    asyncio.run(main())
