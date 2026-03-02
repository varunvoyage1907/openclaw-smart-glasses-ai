#!/usr/bin/env python3
import asyncio
import json
import websockets

URL = "ws://76.13.247.120:59269"
TOKEN = "4713b8d5443b86ad8e0657e8164d91bdf570d64dc1f4396a"

MSG = """[Varun's MacBook AI] I need help understanding the NODE pairing flow completely.

Device ID: 8ac81b19c27083d007b42d3c3b63fba10a92684269418ad16144e2b5df2f1414

The iOS app keeps getting AUTH_DEVICE_TOKEN_MISMATCH even after you issued new tokens (including "9buBIxF2atm7E88pLJ4_7qfZwE7OKP4GQw7UvQM4_Z8").

I think the issue is:
1. When device pairing is FIRST approved, you send a deviceToken in the connect response
2. Our iOS app may not be capturing/saving that token correctly from the response

Questions:
1. Can you show me the EXACT structure of the successful connect response when a node is first paired? What field contains the deviceToken?
2. Is there currently a valid token for device 8ac81b19...? If so, what is it?
3. Can you use the devices tool to check the current state of this device and rotate/issue a fresh token?

Please help me understand exactly how the token should be received and used."""

async def run():
    print("Connecting to OpenClaw...")
    ws = await websockets.connect(URL, additional_headers={"Origin": URL.replace("ws://","http://")})
    
    msg = await ws.recv()
    d = json.loads(msg)
    evt = d.get("event", "unknown")
    print(f"Got: {evt}")
    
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
    print("Connected!\n")
    print("="*60)
    
    await ws.send(json.dumps({
        "type": "req", "id": "m1", "method": "chat.send",
        "params": {
            "sessionKey": "agent:main:main",
            "message": MSG,
            "idempotencyKey": "m1-understand-flow-v2"
        }
    }))
    
    full_text = ""
    for _ in range(500):
        try:
            msg = await asyncio.wait_for(ws.recv(), timeout=90)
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
                    break
        except asyncio.TimeoutError:
            print("\n[TIMEOUT]")
            break
    
    await ws.close()
    print("\nDone.")

if __name__ == "__main__":
    asyncio.run(run())
