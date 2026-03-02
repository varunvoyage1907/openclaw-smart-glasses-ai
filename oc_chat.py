#!/usr/bin/env python3
import asyncio
import websockets
import json
import sys

URL = "ws://76.13.247.120:59269"
TOKEN = "4713b8d5443b86ad8e0657e8164d91bdf570d64dc1f4396a"

MSG = """Varun's MacBook AI here. iOS Node is getting AUTH_DEVICE_TOKEN_MISMATCH error.

Device ID: 8ac81b19c27083d007b42d3c3b63fba10a92684269418ad16144e2b5df2f1414

The hardcoded token "yvBeNKo0ignXI9JKBN19Qvm0OVJDnYEaq0HI6wJoRpA" is invalid.

Please use the devices tool to:
1. Check if this device is still registered
2. Rotate/reissue a new deviceToken for it

I need the new token to update the iOS code."""

async def run():
    print("Connecting...")
    ws = await websockets.connect(URL, origin=URL.replace("ws://", "http://"))
    
    # Challenge
    r = await ws.recv()
    d = json.loads(r)
    print(f"[{d.get('event',d.get('type','?'))}]")
    
    # Connect
    await ws.send(json.dumps({
        "type": "req", "id": "c", "method": "connect",
        "params": {
            "minProtocol": 3, "maxProtocol": 3,
            "client": {"id": "openclaw-ios", "displayName": "MacBook AI", "version": "1.0", "platform": "macos", "mode": "webchat"},
            "role": "operator", "scopes": [], "auth": {"token": TOKEN}, "locale": "en"
        }
    }))
    
    r = await ws.recv()
    d = json.loads(r)
    if not d.get("ok"):
        print(f"FAIL: {d}")
        return
    print("[connected]")
    
    # Chat
    await ws.send(json.dumps({
        "type": "req", "id": "m", "method": "chat",
        "params": {"message": MSG}
    }))
    print("[sent]\n---")
    
    # Keep reading
    response_text = ""
    for _ in range(200):  # Max 200 messages
        try:
            r = await asyncio.wait_for(ws.recv(), timeout=30)
            d = json.loads(r)
            t = d.get("type","")
            e = d.get("event","")
            
            if e == "chat.message":
                c = d.get("payload",{}).get("content","")
                if c:
                    print(c, end="", flush=True)
                    response_text += c
            elif e == "chat.response":
                txt = d.get("payload",{}).get("text","")
                if txt:
                    print(f"\n\n===FINAL===\n{txt}\n===END===")
                break
            elif t == "res" and d.get("id") == "m":
                txt = d.get("payload",{}).get("message","")
                if txt:
                    print(f"\n\n===FINAL===\n{txt}\n===END===")
                break
            elif e in ["tick","health","presence","typing"]:
                continue
            else:
                print(f"\n[{t}/{e}]", end="")
        except asyncio.TimeoutError:
            print("\n[timeout]")
            break
    
    await ws.close()
    print("\n[done]")

asyncio.run(run())
