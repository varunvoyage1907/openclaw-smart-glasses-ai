"""
Sarvam TTS WebSocket Client
Handles text-to-speech conversion with streaming audio output
"""

import asyncio
import websockets
import json
import logging
import base64
from typing import Optional
from asyncio import Queue

logger = logging.getLogger(__name__)


class SarvamTTSClient:
    """Client for Sarvam TTS WebSocket API"""
    
    def __init__(self, api_key: str, voice: str = "shubh", language: str = "hi-IN"):
        self.api_key = api_key
        self.voice = voice
        self.language = language
        self.ws: Optional[websockets.WebSocketClientProtocol] = None
        self.is_connected = False
        self.audio_queue: Queue = Queue()
        self.receive_task: Optional[asyncio.Task] = None
        
    async def connect(self):
        """Connect to Sarvam TTS WebSocket"""
        url = "wss://api.sarvam.ai/text-to-speech/ws?model=bulbul:v3-beta&send_completion_event=true"
        
        logger.info(f"Connecting to Sarvam TTS: {url}")
        
        self.ws = await websockets.connect(
            url,
            additional_headers={"Api-Subscription-Key": self.api_key}
        )
        self.is_connected = True
        
        # Send configuration
        config = {
            "type": "config",
            "data": {
                "target_language_code": self.language,
                "speaker": self.voice,
                "pace": 1.0
            }
        }
        await self.ws.send(json.dumps(config))
        logger.info(f"TTS configured: voice={self.voice}, language={self.language}")
        
        # Start receiving audio in background
        self.receive_task = asyncio.create_task(self._receive_loop())
        
    async def disconnect(self):
        """Close connection"""
        self.is_connected = False
        if self.receive_task:
            self.receive_task.cancel()
            try:
                await self.receive_task
            except asyncio.CancelledError:
                pass
        if self.ws:
            await self.ws.close()
            
    async def synthesize(self, text: str):
        """Send text for synthesis"""
        if not self.is_connected:
            logger.error("TTS not connected")
            return
            
        # Send text
        text_msg = {
            "type": "text",
            "data": {"text": text}
        }
        await self.ws.send(json.dumps(text_msg))
        
        # Send flush to trigger synthesis
        await self.ws.send(json.dumps({"type": "flush"}))
        logger.debug(f"TTS synthesize: {text[:40]}...")
        
    async def flush(self):
        """Flush any remaining text"""
        if self.is_connected:
            await self.ws.send(json.dumps({"type": "flush"}))
            
    async def stop(self):
        """Stop current synthesis (for interrupts)"""
        # Clear audio queue
        while not self.audio_queue.empty():
            try:
                self.audio_queue.get_nowait()
            except:
                break
                
    async def get_audio_chunk(self, timeout: float = 0.1) -> Optional[str]:
        """Get next audio chunk from queue (base64 encoded)"""
        try:
            return await asyncio.wait_for(self.audio_queue.get(), timeout=timeout)
        except asyncio.TimeoutError:
            return None
            
    async def _receive_loop(self):
        """Background task to receive audio from TTS"""
        try:
            while self.is_connected:
                try:
                    msg = await asyncio.wait_for(self.ws.recv(), timeout=30.0)
                    data = json.loads(msg)
                    msg_type = data.get("type", "")
                    
                    if msg_type == "audio":
                        audio_data = data.get("data", {})
                        audio_b64 = audio_data.get("audio", "")
                        if audio_b64:
                            await self.audio_queue.put(audio_b64)
                            
                    elif msg_type == "event":
                        event_type = data.get("data", {}).get("event_type", "")
                        if event_type == "final":
                            logger.debug("TTS batch complete")
                            
                    elif msg_type == "error":
                        error_msg = data.get("data", {}).get("message", "Unknown error")
                        logger.error(f"TTS error: {error_msg}")
                        
                except asyncio.TimeoutError:
                    # Send ping to keep connection alive
                    if self.is_connected:
                        await self.ws.send(json.dumps({"type": "ping"}))
                        
        except asyncio.CancelledError:
            pass
        except websockets.exceptions.ConnectionClosed:
            logger.info("TTS connection closed")
            self.is_connected = False
        except Exception as e:
            logger.error(f"TTS receive error: {e}")
            self.is_connected = False
