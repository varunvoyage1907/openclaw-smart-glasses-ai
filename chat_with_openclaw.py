#!/usr/bin/env python3
"""
Chat with OpenClaw to diagnose and fix the device token mismatch issue.
"""
import asyncio
import websockets
import json
import sys

OPENCLAW_URL = "ws://76.13.247.120:59269"
OPENCLAW_TOKEN = "4713b8d5443b86ad8e0657e8164d91bdf570d64dc1f4396a"

async def chat_with_openclaw(message: str):
    """Send a message to OpenClaw and get response."""
    
    print(f"Connecting to OpenClaw...")
    
    try:
        async with websockets.connect(
            OPENCLAW_URL,
            origin=OPENCLAW_URL.replace("ws://", "http://"),
            close_timeout=5
        ) as ws:
            # Wait for challenge
            msg = await asyncio.wait_for(ws.recv(), timeout=10)
            data = json.loads(msg)
            
            if data.get("event") != "connect.challenge":
                print(f"Expected challenge, got: {data}")
                return
            
            nonce = data["payload"]["nonce"]
            print(f"Received challenge...")
            
            # Send connect request
            connect_req = {
                "type": "req",
                "id": "connect-1",
                "method": "connect",
                "params": {
                    "minProtocol": 3,
                    "maxProtocol": 3,
                    "client": {
                        "id": "openclaw-ios",
                        "displayName": "Varun's MacBook AI",
                        "version": "1.0.0",
                        "platform": "macos",
                        "mode": "webchat"
                    },
                    "role": "operator",
                    "scopes": [],
                    "auth": {
                        "token": OPENCLAW_TOKEN
                    },
                    "locale": "en-US"
                }
            }
            await ws.send(json.dumps(connect_req))
            
            # Wait for connect response
            msg = await asyncio.wait_for(ws.recv(), timeout=10)
            data = json.loads(msg)
            
            if not data.get("ok"):
                print(f"Connection failed: {data.get('error', data)}")
                return
            
            print("Connected to OpenClaw!")
            
            # Send chat message
            chat_req = {
                "type": "req",
                "id": "chat-1",
                "method": "chat",
                "params": {
                    "message": message
                }
            }
            await ws.send(json.dumps(chat_req))
            print("Sent message, waiting for response...\n")
            
            # Collect response
            full_response = ""
            while True:
                try:
                    msg = await asyncio.wait_for(ws.recv(), timeout=60)
                    data = json.loads(msg)
                    
                    msg_type = data.get("type", "")
                    event = data.get("event", "")
                    
                    # Chat response event
                    if msg_type == "event" and event == "chat.response":
                        payload = data.get("payload", {})
                        text = payload.get("text", "")
                        if text:
                            full_response = text
                            print("=" * 60)
                            print("OPENCLAW RESPONSE:")
                            print("=" * 60)
                            print(text)
                            print("=" * 60)
                        break
                    
                    # Streaming message chunks
                    elif msg_type == "event" and event == "chat.message":
                        payload = data.get("payload", {})
                        content = payload.get("content", "")
                        if content:
                            print(content, end="", flush=True)
                            full_response += content
                    
                    # Final response
                    elif msg_type == "res" and data.get("id") == "chat-1":
                        payload = data.get("payload", {})
                        if "message" in payload:
                            full_response = payload["message"]
                            print("\n" + "=" * 60)
                            print("OPENCLAW RESPONSE:")
                            print("=" * 60)
                            print(full_response)
                            print("=" * 60)
                        break
                    
                    # Skip other events
                    elif event in ["tick", "health", "presence", "typing"]:
                        continue
                    
                except asyncio.TimeoutError:
                    print("\nTimeout waiting for response")
                    break
            
            return full_response
            
    except Exception as e:
        print(f"Error: {e}")
        return None

async def main():
    # The full context message explaining the issue
    message = """Varun's MacBook AI here. I need your help with the iOS Node pairing issue.

## Current Error
The iOS app is getting this error when trying to connect as a NODE:
```
OpenClawNode: Connection error: unauthorized: device token mismatch (rotate/reissue device token) (code: AUTH_DEVICE_TOKEN_MISMATCH)
```

## Device Info
- Device ID: `8ac81b19c27083d007b42d3c3b63fba10a92684269418ad16144e2b5df2f1414`
- Using Ed25519 keypair for signing
- v3 signature format
- Client ID: `openclaw-ios`

## What's Happening
1. iOS app connects to Gateway WebSocket
2. Receives challenge with nonce
3. Signs payload: `v3|{deviceId}|openclaw-ios|node|node||{signedAt}|{deviceToken}|{nonce}|ios|iphone`
4. Sends connect request with:
   - role: "node"
   - caps: ["camera"]
   - commands: ["camera.snap", "camera.list"]
   - auth.deviceToken: the stored token
5. Server rejects with AUTH_DEVICE_TOKEN_MISMATCH

## The Code (OpenClawNodeService.swift)
The iOS app has a hardcoded fallback token that was previously issued:
```swift
if deviceToken == nil && deviceId.hasPrefix("8ac81b19c27083d0") {
    deviceToken = "yvBeNKo0ignXI9JKBN19Qvm0OVJDnYEaq0HI6wJoRpA"
}
```

## Questions
1. Is this device still approved/registered on your end?
2. Can you issue a NEW device token for device ID `8ac81b19c27083d0...`?
3. What's the correct way to handle token rotation - should the iOS app request a new token somehow?

Please use your `devices` or `nodes` tool to check the status and rotate/reissue a token if needed."""

    await chat_with_openclaw(message)

if __name__ == "__main__":
    asyncio.run(main())
