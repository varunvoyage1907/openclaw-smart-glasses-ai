#!/usr/bin/env python3
"""
Script to get a fresh device token from OpenClaw for the iOS Node service.
"""
import asyncio
import websockets
import json

OPENCLAW_URL = "ws://76.13.247.120:59269"
OPENCLAW_TOKEN = "4713b8d5443b86ad8e0657e8164d91bdf570d64dc1f4396a"
DEVICE_ID = "8ac81b19c27083d007b42d3c3b63fba10a92684269418ad16144e2b5df2f1414"

async def main():
    print(f"Connecting to OpenClaw at {OPENCLAW_URL}...")
    
    async with websockets.connect(
        OPENCLAW_URL,
        origin=OPENCLAW_URL.replace("ws://", "http://")
    ) as ws:
        # Wait for challenge
        msg = await ws.recv()
        data = json.loads(msg)
        print(f"Received: {data.get('event', data.get('type', 'unknown'))}")
        
        if data.get("event") == "connect.challenge":
            nonce = data["payload"]["nonce"]
            
            # Send connect as operator to chat
            connect_req = {
                "type": "req",
                "id": "connect-1",
                "method": "connect",
                "params": {
                    "minProtocol": 3,
                    "maxProtocol": 3,
                    "client": {
                        "id": "macbook-ai",
                        "displayName": "MacBook AI Token Helper",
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
            
            # Wait for response
            msg = await ws.recv()
            data = json.loads(msg)
            
            if data.get("ok"):
                print("Connected to OpenClaw!")
                
                # Now send a message asking for a new device token
                chat_req = {
                    "type": "req",
                    "id": "chat-1",
                    "method": "chat",
                    "params": {
                        "message": f"""MacBook AI here. I need you to rotate/reissue the device token for the iOS node device.

Device ID: {DEVICE_ID}

The old token is invalid (AUTH_DEVICE_TOKEN_MISMATCH error). Please issue a new deviceToken for this device so it can connect as a NODE with camera capability.

Use the devices tool to rotate the token."""
                    }
                }
                await ws.send(json.dumps(chat_req))
                print("Sent request for new device token...")
                
                # Wait for response (may include tool calls)
                while True:
                    msg = await ws.recv()
                    data = json.loads(msg)
                    
                    # Print response
                    if data.get("type") == "res" and data.get("id") == "chat-1":
                        if "payload" in data and "message" in data["payload"]:
                            print("\n--- OpenClaw Response ---")
                            print(data["payload"]["message"])
                            print("-------------------------\n")
                        break
                    elif data.get("type") == "event":
                        event = data.get("event", "")
                        if event == "chat.message":
                            payload = data.get("payload", {})
                            content = payload.get("content", "")
                            if content:
                                print(f"OpenClaw: {content[:200]}...")
                        elif event == "chat.response":
                            payload = data.get("payload", {})
                            text = payload.get("text", "")
                            if text:
                                print("\n--- OpenClaw Response ---")
                                print(text)
                                print("-------------------------\n")
                            break
                    else:
                        print(f"Received: {data.get('type', 'unknown')} - {data.get('id', '')}")
                        
            else:
                print(f"Connection failed: {data}")

if __name__ == "__main__":
    asyncio.run(main())
