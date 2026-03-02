#!/usr/bin/env python3
"""Simple OpenClaw chat - sends message and prints all responses."""
import asyncio
import websockets
import json

OPENCLAW_URL = "ws://76.13.247.120:59269"
OPENCLAW_TOKEN = "4713b8d5443b86ad8e0657e8164d91bdf570d64dc1f4396a"

MESSAGE = """Varun's MacBook AI here. I need your help with the iOS Node pairing issue.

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
3. Signs payload with Ed25519 key
4. Sends connect request with auth.deviceToken
5. Server rejects with AUTH_DEVICE_TOKEN_MISMATCH

## Questions
1. Is this device still approved/registered?
2. Can you issue a NEW device token for this device ID?
3. Please use your devices tool to check status and rotate/reissue token."""

async def main():
    print("Connecting to OpenClaw...")
    
    async with websockets.connect(
        OPENCLAW_URL,
        origin=OPENCLAW_URL.replace("ws://", "http://")
    ) as ws:
        # Get challenge
        msg = await ws.recv()
        data = json.loads(msg)
        print(f"Got: {data.get('event', 'unknown')}")
        
        # Connect
        await ws.send(json.dumps({
            "type": "req",
            "id": "c1",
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
                "auth": {"token": OPENCLAW_TOKEN},
                "locale": "en-US"
            }
        }))
        
        msg = await ws.recv()
        data = json.loads(msg)
        if not data.get("ok"):
            print(f"Connect failed: {data}")
            return
        print("Connected!")
        
        # Send message
        await ws.send(json.dumps({
            "type": "req",
            "id": "m1", 
            "method": "chat",
            "params": {"message": MESSAGE}
        }))
        print("Message sent. Waiting for response...\n")
        
        # Read all messages for 60 seconds
        try:
            while True:
                msg = await asyncio.wait_for(ws.recv(), timeout=60)
                data = json.loads(msg)
                
                t = data.get("type", "")
                e = data.get("event", "")
                
                if e == "chat.response":
                    text = data.get("payload", {}).get("text", "")
                    print("\n" + "="*60)
                    print("RESPONSE:")
                    print("="*60)
                    print(text)
                    break
                elif e == "chat.message":
                    content = data.get("payload", {}).get("content", "")
                    if content:
                        print(content, end="", flush=True)
                elif t == "res" and data.get("id") == "m1":
                    text = data.get("payload", {}).get("message", "")
                    if text:
                        print("\n" + "="*60)
                        print("RESPONSE:")
                        print("="*60)
                        print(text)
                    break
                elif e not in ["tick", "health", "presence", "typing"]:
                    pass  # Ignore silently
                    
        except asyncio.TimeoutError:
            print("\nTimeout")

if __name__ == "__main__":
    asyncio.run(main())
