"""
OpenClaw WebSocket Client
Handles connection, authentication, and streaming responses from OpenClaw LLM
"""

import asyncio
import websockets
import json
import logging
from typing import AsyncIterator, Optional

logger = logging.getLogger(__name__)


class OpenClawClient:
    """Client for OpenClaw WebSocket API"""
    
    def __init__(self, url: str, token: str):
        self.url = url
        self.token = token
        self.ws: Optional[websockets.WebSocketClientProtocol] = None
        self.is_connected = False
        self.is_authenticated = False
        self.message_counter = 0
        
    async def connect(self):
        """Connect and authenticate with OpenClaw"""
        # Convert URL to WebSocket format
        ws_url = self.url
        if ws_url.startswith("http://"):
            ws_url = ws_url.replace("http://", "ws://")
        elif ws_url.startswith("https://"):
            ws_url = ws_url.replace("https://", "wss://")
            
        # Origin header required
        origin = ws_url.replace("ws://", "http://").replace("wss://", "https://")
        
        logger.info(f"Connecting to OpenClaw: {ws_url}")
        
        self.ws = await websockets.connect(
            ws_url,
            additional_headers={"Origin": origin}
        )
        self.is_connected = True
        
        # Wait for challenge and authenticate
        await self._authenticate()
        
    async def _authenticate(self):
        """Handle challenge-response authentication"""
        while True:
            msg = await self.ws.recv()
            data = json.loads(msg)
            
            event = data.get("event", "")
            msg_type = data.get("type", "")
            
            if msg_type == "event" and event == "connect.challenge":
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
                            "displayName": "OpenClaw Voice",
                            "version": "1.0.0",
                            "platform": "ios",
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
                    raise Exception(f"OpenClaw auth failed: {data['error']}")
                self.is_authenticated = True
                logger.info("OpenClaw authenticated")
                return
                
    async def disconnect(self):
        """Close connection"""
        if self.ws:
            await self.ws.close()
        self.is_connected = False
        self.is_authenticated = False
        
    async def send_message(self, text: str, prefix: str = "[Voice]") -> AsyncIterator[dict]:
        """
        Send message and yield streaming response events
        
        Yields:
            {"type": "text", "text": "full accumulated text"}
            {"type": "complete"}
        """
        if not self.is_authenticated:
            raise Exception("Not authenticated with OpenClaw")
            
        self.message_counter += 1
        msg_id = f"voice-{self.message_counter}"
        
        # Send chat message
        chat_req = {
            "type": "req",
            "id": msg_id,
            "method": "chat.send",
            "params": {
                "sessionKey": "agent:main:main",
                "message": f"{prefix} {text}",
                "idempotencyKey": f"{msg_id}-{asyncio.get_event_loop().time()}"
            }
        }
        await self.ws.send(json.dumps(chat_req))
        logger.info(f"Sent message to OpenClaw: {text[:50]}...")
        
        # Stream response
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
                        # Streaming text
                        text = stream_data.get("text", "")
                        yield {"type": "text", "text": text}
                        
                    elif stream == "lifecycle":
                        phase = stream_data.get("phase", "")
                        if phase == "end":
                            yield {"type": "complete"}
                            return
                            
                elif event in ["tick", "health", "presence"]:
                    # Ignore heartbeat events
                    continue
                    
            except asyncio.TimeoutError:
                logger.error("OpenClaw response timeout")
                yield {"type": "complete"}
                return
