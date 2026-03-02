#!/usr/bin/env python3
import asyncio
import json
import websockets

URL = "ws://76.13.247.120:59269"
TOKEN = "4713b8d5443b86ad8e0657e8164d91bdf570d64dc1f4396a"

MSG = """[Varun's MacBook AI] I need help with iOS Node pairing.

The iOS app is getting AUTH_DEVICE_TOKEN_MISMATCH error when connecting as NODE.

Device ID: 8ac81b19c27083d007b42d3c3b63fba10a92684269418ad16144e2b5df2f1414

The old deviceToken "yvBeNKo0ignXI9JKBN19Qvm0OVJDnYEaq0HI6wJoRpA" is invalid.

Please use the devices tool to:
1. Check if this device is registered  
2. Rotate/reissue a NEW deviceToken for it

I need the new token so the iOS app can connect as a NODE with camera capability for the smart glasses."""

async def run():
    print("Connecting to OpenClaw...")
    ws = await websockets.connect(URL, additional_headers={"Origin": URL.replace("ws://","http://")})
    
    # Get challenge
    msg = await ws.recv()
    d = json.loads(msg)
    evt = d.get("event", "unknown")
    print(f"Got: {evt}")
    
    # Connect
    await ws.send(json.dumps({
        "type": "req", "id": "c1", "method": "connect",
        "params": {
            "minProtocol": 3, "maxProtocol": 3,
            "client": {"id": "openclaw-ios", "displayName": "MacBook AI", "version": "1.0", "platform": "macos", "mode": "webchat"},
            "role": "operator", "scopes": ["operator.read","operator.write"], "auth": {"token": TOKEN}
        }
    }))
    
    msg = await ws.recv()
    d = json.loads(msg)
    if "error" in d:
        print(f"Connection FAILED: {d}")
        return
    print("Connected and authenticated!")
    
    # Send chat message
    await ws.send(json.dumps({
        "type": "req", "id": "m1", "method": "chat.send",
        "params": {
            "sessionKey": "agent:main:main",
            "message": MSG,
            "idempotencyKey": "m1-devicetoken-fix"
        }
    }))
    print("Message sent. Waiting for response...\n")
    print("="*60)
    
    # Read responses
    full_text = ""
    for _ in range(300):
        try:
            msg = await asyncio.wait_for(ws.recv(), timeout=60)
            d = json.loads(msg)
            t = d.get("type","")
            e = d.get("event","")
            
            if t == "event" and e == "agent":
                p = d.get("payload",{})
                s = p.get("stream","")
                sd = p.get("data",{})
                if s == "assistant":
                    txt = sd.get("text","")
                    delta = txt[len(full_text):]
                    if delta:
                        print(delta, end="", flush=True)
                    full_text = txt
                elif s == "lifecycle" and sd.get("phase") == "end":
                    print("\n" + "="*60)
                    print("[Response complete]")
                    break
            elif e in ["tick","health","presence","chat"]:
                continue
        except asyncio.TimeoutError:
            print("\n[TIMEOUT]")
            break
    
    await ws.close()
    print("\nConnection closed.")

if __name__ == "__main__":
    asyncio.run(run())
