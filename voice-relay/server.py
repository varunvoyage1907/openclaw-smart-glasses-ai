#!/usr/bin/env python3
"""
Voice Relay Server - Server-Side TTS Architecture
=================================================
Flow:
1. iOS connects via WebSocket
2. iOS sends transcript (from device STT)
3. Server forwards to OpenClaw (same protocol as iOS app)
4. Server gets streaming response
5. Server sends text to iOS AND to Sarvam TTS
6. Sarvam TTS streams audio
7. Server forwards audio chunks to iOS
8. iOS plays audio directly

This replicates the exact OpenClaw session that iOS would have,
but adds server-side TTS for ultra-low latency audio.
"""

import asyncio
import websockets
import json
import logging
import os
import base64
import re
import time
from typing import Optional, Dict, Any
from dataclasses import dataclass
from asyncio import Queue


def clean_text_for_tts(text: str) -> str:
    """
    Clean text for TTS by removing emojis, markdown, and other non-speakable content.
    Based on Sarvam AI Cookbook best practices.
    """
    if not text:
        return ""
    
    # Remove markdown (bold, italic, headers)
    cleaned = re.sub(r'\*\*\*(.*?)\*\*\*', r'\1', text)  # ***bold italic***
    cleaned = re.sub(r'\*\*(.*?)\*\*', r'\1', cleaned)   # **bold**
    cleaned = re.sub(r'\*(.*?)\*', r'\1', cleaned)       # *italic*
    cleaned = re.sub(r'^#+\s*', '', cleaned, flags=re.MULTILINE)  # # headers
    cleaned = cleaned.replace('```', '')  # Code blocks
    
    # Remove emojis (comprehensive Unicode ranges)
    emoji_pattern = re.compile("["
        u"\U0001F600-\U0001F64F"  # emoticons
        u"\U0001F300-\U0001F5FF"  # symbols & pictographs
        u"\U0001F680-\U0001F6FF"  # transport & map symbols
        u"\U0001F1E0-\U0001F1FF"  # flags
        u"\u2600-\u26FF"          # misc symbols
        u"\u2700-\u27BF"          # dingbats
        u"\uFE0F"                 # variation selector
        u"\U0001F900-\U0001F9FF"  # supplemental symbols
        u"\U0001FA00-\U0001FA6F"  # chess symbols
        u"\U0001FA70-\U0001FAFF"  # symbols extended
        "]+", flags=re.UNICODE)
    cleaned = emoji_pattern.sub('', cleaned)
    
    # Clean up whitespace
    cleaned = re.sub(r'\s+', ' ', cleaned).strip()
    
    return cleaned

logging.basicConfig(
    level=logging.INFO,
    format='%(asctime)s [%(levelname)s] %(message)s'
)
logger = logging.getLogger(__name__)

# Configuration from environment
OPENCLAW_URL = os.getenv("OPENCLAW_URL", "ws://76.13.247.120:59269")
OPENCLAW_TOKEN = os.getenv("OPENCLAW_TOKEN", "")
SARVAM_API_KEY = os.getenv("SARVAM_API_KEY", "")
VOICE_RELAY_PORT = int(os.getenv("VOICE_RELAY_PORT", "8765"))
SARVAM_VOICE = os.getenv("SARVAM_VOICE", "shubh")
SARVAM_LANGUAGE = os.getenv("SARVAM_LANGUAGE", "hi-IN")


class SarvamTTSClient:
    """Sarvam TTS WebSocket client - streams audio for ultra-low latency"""
    
    def __init__(self, api_key: str, voice: str = "shubh", language: str = "hi-IN"):
        self.api_key = api_key
        self.voice = voice
        self.language = language
        self.ws: Optional[websockets.WebSocketClientProtocol] = None
        self.is_connected = False
        self.audio_queue: Queue = Queue()
        self.receive_task: Optional[asyncio.Task] = None
        self.synthesis_complete = asyncio.Event()
        self.pending_synthesis = 0
        
    async def connect(self):
        """Connect to Sarvam TTS WebSocket"""
        # IMPORTANT: Use bulbul:v3-beta (not v3) - speaker "shubh" requires this model
        url = "wss://api.sarvam.ai/text-to-speech/ws?model=bulbul:v3-beta&send_completion_event=true"
        
        logger.info(f"TTS: Connecting to {url}")
        
        try:
            self.ws = await websockets.connect(
                url,
                additional_headers={"Api-Subscription-Key": self.api_key},
                ping_interval=20,
                ping_timeout=30
            )
            self.is_connected = True
            
            # Send configuration - use linear16 (PCM) for ultra-low-latency streaming
            # bulbul:v3-beta: 24000 Hz sample rate, supports temperature, NO pitch/loudness
            config = {
                "type": "config",
                "data": {
                    "target_language_code": self.language,
                    "speaker": self.voice,
                    "output_audio_codec": "linear16",  # Uncompressed PCM for low-latency streaming
                    "speech_sample_rate": 24000,  # Explicit sample rate for v3-beta
                    "min_buffer_size": 30,  # Minimum buffer (30 chars) for fastest start
                    "pace": 1.0  # Normal pace
                }
            }
            await self.ws.send(json.dumps(config))
            logger.info(f"TTS: Configured - voice={self.voice}, language={self.language}, codec=linear16, min_buffer=30")
            
            # Start receiving audio in background
            self.receive_task = asyncio.create_task(self._receive_loop())
            
            # Start keep-alive pings
            self.ping_task = asyncio.create_task(self._ping_loop())
            
        except Exception as e:
            logger.error(f"TTS: Connection failed - {e}")
            self.is_connected = False
            raise
            
    async def disconnect(self):
        """Close TTS connection"""
        self.is_connected = False
        if hasattr(self, 'ping_task') and self.ping_task:
            self.ping_task.cancel()
            try:
                await self.ping_task
            except asyncio.CancelledError:
                pass
        if self.receive_task:
            self.receive_task.cancel()
            try:
                await self.receive_task
            except asyncio.CancelledError:
                pass
        if self.ws:
            await self.ws.close()
        logger.info("TTS: Disconnected")
    
    async def _ping_loop(self):
        """Send periodic pings to keep TTS connection alive"""
        try:
            while self.is_connected and self.ws:
                await asyncio.sleep(15)  # Ping every 15 seconds
                if self.is_connected and self.ws:
                    try:
                        await self.ws.send(json.dumps({"type": "ping"}))
                        logger.debug("TTS: Ping sent")
                    except Exception as e:
                        logger.warning(f"TTS: Ping failed - {e}")
                        self.is_connected = False
                        break
        except asyncio.CancelledError:
            pass
        except Exception as e:
            logger.error(f"TTS: Ping loop error - {e}")
            
    async def ensure_connected(self):
        """Ensure TTS is connected, reconnect if needed"""
        if not self.is_connected or not self.ws:
            logger.info("TTS: Reconnecting...")
            try:
                await self.connect()
                return True
            except Exception as e:
                logger.error(f"TTS: Reconnection failed - {e}")
                return False
        return True
    
    async def synthesize(self, text: str):
        """Send text for synthesis with flush"""
        # Auto-reconnect if disconnected
        if not self.is_connected or not self.ws:
            if not await self.ensure_connected():
                logger.warning("TTS: Cannot synthesize - reconnection failed")
                return
            
        try:
            # Track pending synthesis
            self.pending_synthesis += 1
            self.synthesis_complete.clear()
            
            # Send text
            text_msg = {"type": "text", "data": {"text": text}}
            await self.ws.send(json.dumps(text_msg))
            
            # Send flush to trigger synthesis
            await self.ws.send(json.dumps({"type": "flush"}))
            logger.debug(f"TTS: Synthesizing '{text[:40]}...'")
            
        except websockets.exceptions.ConnectionClosed:
            logger.warning("TTS: Connection lost during synthesis, will reconnect")
            self.is_connected = False
            self.pending_synthesis = max(0, self.pending_synthesis - 1)
            # Try to reconnect and retry
            if await self.ensure_connected():
                await self.synthesize(text)
                
        except Exception as e:
            logger.error(f"TTS: Synthesize error - {e}")
            self.pending_synthesis = max(0, self.pending_synthesis - 1)
    
    async def wait_for_completion(self, timeout: float = 30.0):
        """Wait for all pending synthesis to complete"""
        if self.pending_synthesis <= 0:
            return True
        try:
            await asyncio.wait_for(self.synthesis_complete.wait(), timeout=timeout)
            return True
        except asyncio.TimeoutError:
            logger.warning("TTS: Timeout waiting for synthesis completion")
            return False
            
    async def stop(self):
        """Stop current synthesis and clear queue"""
        while not self.audio_queue.empty():
            try:
                self.audio_queue.get_nowait()
            except:
                break
                
    async def get_audio_chunk(self, timeout: float = 0.05) -> Optional[str]:
        """Get next audio chunk (base64 encoded)"""
        try:
            return await asyncio.wait_for(self.audio_queue.get(), timeout=timeout)
        except asyncio.TimeoutError:
            return None
            
    async def _receive_loop(self):
        """Background task to receive audio from TTS"""
        try:
            while self.is_connected and self.ws:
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
                            self.pending_synthesis = max(0, self.pending_synthesis - 1)
                            logger.info(f"TTS: Synthesis batch complete (pending: {self.pending_synthesis})")
                            if self.pending_synthesis <= 0:
                                self.synthesis_complete.set()
                            
                    elif msg_type == "error":
                        error_msg = data.get("data", {}).get("message", "Unknown")
                        logger.error(f"TTS: Error - {error_msg}")
                        # On error, also decrement pending
                        self.pending_synthesis = max(0, self.pending_synthesis - 1)
                        if self.pending_synthesis <= 0:
                            self.synthesis_complete.set()
                        
                except asyncio.TimeoutError:
                    # Send ping to keep alive
                    if self.is_connected and self.ws:
                        try:
                            await self.ws.send(json.dumps({"type": "ping"}))
                        except:
                            pass
                            
        except asyncio.CancelledError:
            pass
        except websockets.exceptions.ConnectionClosed:
            logger.info("TTS: Connection closed")
            self.is_connected = False
        except Exception as e:
            logger.error(f"TTS: Receive loop error - {e}")
            self.is_connected = False


class OpenClawClient:
    """
    OpenClaw WebSocket client - replicates exact iOS protocol
    
    Protocol:
    1. Connect to WebSocket with Origin header
    2. Receive connect.challenge event
    3. Send connect request with token auth
    4. Receive auth response
    5. Send chat.send requests
    6. Receive streaming agent events
    """
    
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
        elif not ws_url.startswith("ws://") and not ws_url.startswith("wss://"):
            ws_url = "ws://" + ws_url
            
        # Origin header - http version of ws url
        origin = ws_url.replace("ws://", "http://").replace("wss://", "https://")
        
        logger.info(f"OpenClaw: Connecting to {ws_url}")
        
        self.ws = await websockets.connect(
            ws_url,
            additional_headers={"Origin": origin},
            ping_interval=30,
            ping_timeout=60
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
                logger.info("OpenClaw: Received challenge, sending auth")
                
                # Send connect request - exactly like iOS
                connect_req = {
                    "type": "req",
                    "id": "connect-1",
                    "method": "connect",
                    "params": {
                        "minProtocol": 3,
                        "maxProtocol": 3,
                        "client": {
                            "id": "openclaw-ios",
                            "displayName": "OpenClaw iOS",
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
                    error_msg = data["error"].get("message", "Auth failed")
                    raise Exception(f"OpenClaw auth failed: {error_msg}")
                    
                self.is_authenticated = True
                logger.info("OpenClaw: Authenticated successfully")
                return
                
    async def disconnect(self):
        """Close connection"""
        if self.ws:
            await self.ws.close()
        self.is_connected = False
        self.is_authenticated = False
        logger.info("OpenClaw: Disconnected")
        
    async def send_message(self, text: str, prefix: str = "[Voice]"):
        """
        Send message and yield streaming response events
        
        Yields:
            {"type": "text", "text": "full accumulated text", "delta": "new text"}
            {"type": "complete"}
        """
        if not self.is_authenticated:
            raise Exception("Not authenticated with OpenClaw")
            
        self.message_counter += 1
        msg_id = f"voice-{self.message_counter}"
        
        # Send chat message - exactly like iOS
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
        logger.info(f"OpenClaw: Sent '{text[:50]}...'")
        
        # Track accumulated response
        accumulated_text = ""
        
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
                        # Streaming text response
                        new_text = stream_data.get("text", "")
                        delta = new_text[len(accumulated_text):]
                        accumulated_text = new_text
                        
                        if delta:
                            yield {
                                "type": "text",
                                "text": accumulated_text,
                                "delta": delta
                            }
                            
                    elif stream == "lifecycle":
                        phase = stream_data.get("phase", "")
                        if phase == "end":
                            logger.info(f"OpenClaw: Response complete ({len(accumulated_text)} chars)")
                            yield {"type": "complete"}
                            return
                            
                elif event in ["tick", "health", "presence", "chat"]:
                    # Ignore heartbeat/status events
                    continue
                    
            except asyncio.TimeoutError:
                logger.error("OpenClaw: Response timeout")
                yield {"type": "complete"}
                return


class VoiceSession:
    """
    Handles a single voice session between iOS and AI services
    
    Flow:
    1. iOS connects
    2. Session connects to OpenClaw + Sarvam TTS
    3. iOS sends transcript
    4. Session forwards to OpenClaw
    5. Session streams response text to TTS AND back to iOS
    6. Session forwards audio chunks to iOS
    """
    
    def __init__(self, websocket, session_id: str):
        self.websocket = websocket
        self.session_id = session_id
        self.openclaw: Optional[OpenClawClient] = None
        self.tts: Optional[SarvamTTSClient] = None
        self.is_active = True
        self.is_speaking = False
        self.audio_forward_task: Optional[asyncio.Task] = None
        self.glasses_connected = False  # Track glasses connection status
        
    async def start(self):
        """Initialize connections"""
        logger.info(f"[{self.session_id}] Starting session")
        
        # Connect to OpenClaw
        self.openclaw = OpenClawClient(OPENCLAW_URL, OPENCLAW_TOKEN)
        await self.openclaw.connect()
        logger.info(f"[{self.session_id}] OpenClaw connected")
        
        # Connect to TTS
        self.tts = SarvamTTSClient(SARVAM_API_KEY, SARVAM_VOICE, SARVAM_LANGUAGE)
        await self.tts.connect()
        logger.info(f"[{self.session_id}] TTS connected")
        
        # Start audio forwarding task
        self.audio_forward_task = asyncio.create_task(self._forward_audio())
        
    async def stop(self):
        """Cleanup"""
        self.is_active = False
        
        if self.audio_forward_task:
            self.audio_forward_task.cancel()
            try:
                await self.audio_forward_task
            except asyncio.CancelledError:
                pass
                
        if self.openclaw:
            await self.openclaw.disconnect()
        if self.tts:
            await self.tts.disconnect()
            
        logger.info(f"[{self.session_id}] Session stopped")
        
    async def handle_system_message(self, text: str):
        """Handle system messages (e.g., glasses connected/disconnected)"""
        logger.info(f"[{self.session_id}] System: {text}")
        
        try:
            # Forward system message to OpenClaw with [System] prefix
            async for event in self.openclaw.send_message(text, prefix="[System]"):
                # We don't TTS system responses, just log them
                if event.get("type") == "complete":
                    break
        except Exception as e:
            logger.error(f"[{self.session_id}] System message error: {e}")
    
    async def handle_image(self, image_data: str, context: str = ""):
        """Handle image from glasses - send to AI for analysis"""
        logger.info(f"[{self.session_id}] Image received (context: {context})")
        
        # Construct message with image for OpenClaw
        # Format: [Image] context + base64 encoded image data
        message = f"{context}\n[IMAGE_DATA:{image_data[:50]}...{len(image_data)} chars]"
        
        # For now, send as a regular message - OpenClaw should handle image analysis
        # In production, you might want to use a vision API
        await self.handle_transcript(f"[Image from glasses camera] {context}")
    
    async def handle_tool_result(self, tool_name: str, result: dict, success: bool):
        """Handle tool result from iOS"""
        logger.info(f"[{self.session_id}] Tool result: {tool_name} success={success}")
        
        if tool_name == "capture_glasses_image" and success:
            # Extract image data and send to AI
            image_data = result.get("image_data", "")
            width = result.get("width", 0)
            height = result.get("height", 0)
            
            if image_data:
                # Send to OpenClaw with image context
                message = f"[Image captured from glasses: {width}x{height}]\n[IMAGE_BASE64:{image_data}]"
                await self.handle_transcript(f"Here's the image I captured from my glasses ({width}x{height} pixels). Please analyze what you see.")
        elif not success:
            error = result.get("error", "Unknown error")
            await self.handle_transcript(f"[Tool error: {tool_name}] {error}")
    
    async def handle_glasses_status(self, connected: bool):
        """Handle glasses connection status change from iOS"""
        self.glasses_connected = connected
        logger.info(f"[{self.session_id}] Glasses status: connected={connected}")
        
        if connected:
            # Send capability notification to OpenClaw
            # This teaches the AI that it can now capture images
            system_prompt = """[SYSTEM CAPABILITY UPDATE] Smart glasses are now connected. You can now see through the user's glasses camera. When the user asks you to:
- Look at something
- See what's in front of them
- Take a photo or picture
- Analyze something visually

Simply respond naturally like "Let me take a photo to see that" or "I'll capture an image to look at that". The system will automatically capture the image and send it to you.

IMPORTANT: When you want to capture an image, include one of these phrases in your response:
- "let me take a photo"
- "let me capture"  
- "I'll take a photo"
- "I'll capture"

Acknowledge this capability briefly and naturally."""
            
            try:
                async for event in self.openclaw.send_message(system_prompt, prefix="[System]"):
                    if event.get("type") == "text":
                        # Stream the acknowledgment response via TTS
                        text = event.get("text", "")
                        delta = event.get("delta", "")
                        if delta:
                            await self._send_to_ios({
                                "type": "text",
                                "text": text,
                                "delta": delta,
                                "complete": False
                            })
                    elif event.get("type") == "complete":
                        await self._send_to_ios({
                            "type": "text",
                            "text": event.get("text", ""),
                            "delta": "",
                            "complete": True
                        })
                        break
            except Exception as e:
                logger.error(f"[{self.session_id}] Glasses status notification error: {e}")
        else:
            # Notify AI that glasses disconnected
            try:
                async for event in self.openclaw.send_message(
                    "[SYSTEM] Smart glasses disconnected. Image capture is no longer available.", 
                    prefix="[System]"
                ):
                    if event.get("type") == "complete":
                        break
            except Exception as e:
                logger.error(f"[{self.session_id}] Glasses disconnect notification error: {e}")
    
    async def handle_transcript(self, text: str):
        """
        Process user transcript:
        1. Send to OpenClaw
        2. Stream response to TTS
        3. Send text to iOS
        4. Audio forwarding happens in background task
        """
        logger.info(f"[{self.session_id}] Transcript: {text}")
        
        # Notify iOS that response is starting
        await self._send_to_ios({"type": "response_start"})
        self.is_speaking = True
        
        # Track sentence extraction for TTS
        sentence_buffer = ""
        
        try:
            # Stream response from OpenClaw
            async for event in self.openclaw.send_message(text):
                if not self.is_active:
                    break
                    
                event_type = event.get("type")
                
                if event_type == "text":
                    full_text = event.get("text", "")
                    delta = event.get("delta", "")
                    
                    # TIMING: Text received from OpenClaw
                    if not hasattr(self, '_first_text_time'):
                        self._first_text_time = time.time()
                        logger.info(f"[{self.session_id}] TIMING: First text at T+0ms")
                    
                    # Check for tool calls in the response (only if glasses are connected)
                    if self.glasses_connected:
                        tool_patterns = [
                            r'\[TOOL_CALL:\s*(\w+)\]',
                            r'\[CAPTURE_IMAGE\]',
                            r'let me (?:take|capture) (?:a )?(?:photo|picture|image)',
                            r'I\'ll (?:take|capture) (?:a )?(?:photo|picture|image)',
                            r'capturing (?:a )?(?:photo|picture|image)',
                        ]
                        
                        for pattern in tool_patterns:
                            match = re.search(pattern, full_text, re.IGNORECASE)
                            if match:
                                tool_name = match.group(1) if match.lastindex else "capture_glasses_image"
                                logger.info(f"[{self.session_id}] Tool call detected: {tool_name} - glasses connected, triggering capture")
                                await self._send_to_ios({
                                    "type": "tool_call",
                                    "tool": "capture_glasses_image",
                                    "parameters": {}
                                })
                                # Remove tool call marker from text
                                full_text = re.sub(pattern, '', full_text, flags=re.IGNORECASE).strip()
                                delta = re.sub(pattern, '', delta, flags=re.IGNORECASE).strip()
                                break
                    
                    # Send text delta to iOS for display
                    if delta:
                        await self._send_to_ios({
                            "type": "text",
                            "delta": delta,
                            "full": full_text
                        })
                    
                    # Extract sentences for TTS
                    sentence_buffer += delta
                    sentences = self._extract_sentences(sentence_buffer)
                    
                    for sentence in sentences:
                        sentence_buffer = sentence_buffer[len(sentence):].lstrip()
                        # Clean text for TTS (remove emojis, markdown, tool markers)
                        clean_sentence = clean_text_for_tts(sentence)
                        # Also remove any tool call markers
                        clean_sentence = re.sub(r'\[TOOL_CALL:\s*\w+\]', '', clean_sentence)
                        clean_sentence = re.sub(r'\[CAPTURE_IMAGE\]', '', clean_sentence)
                        if clean_sentence.strip():
                            tts_start = time.time()
                            elapsed = int((tts_start - self._first_text_time) * 1000)
                            logger.info(f"[{self.session_id}] TIMING: TTS start at T+{elapsed}ms - '{clean_sentence[:30]}...'")
                            await self.tts.synthesize(clean_sentence.strip())
                        
                elif event_type == "complete":
                    # Send remaining buffer to TTS
                    remaining = sentence_buffer.strip()
                    clean_remaining = clean_text_for_tts(remaining)
                    if clean_remaining and any(c.isalpha() for c in clean_remaining):
                        logger.info(f"[{self.session_id}] TTS (final): '{clean_remaining[:40]}...'")
                        await self.tts.synthesize(clean_remaining)
                        
        except Exception as e:
            logger.error(f"[{self.session_id}] Error: {e}")
            await self._send_to_ios({"type": "error", "message": str(e)})
        
        # Wait for TTS to complete synthesis (with timeout)
        logger.info(f"[{self.session_id}] Waiting for TTS completion...")
        await self.tts.wait_for_completion(timeout=30.0)
        
        # Reset timing for next response
        if hasattr(self, '_first_text_time'):
            delattr(self, '_first_text_time')
        
        # Wait for audio queue to drain (give time for forwarding)
        wait_count = 0
        while not self.tts.audio_queue.empty() and wait_count < 100:
            await asyncio.sleep(0.1)
            wait_count += 1
        
        # Small buffer for final chunk forwarding
        await asyncio.sleep(0.3)
        
        self.is_speaking = False
        await self._send_to_ios({"type": "response_end"})
        logger.info(f"[{self.session_id}] Response complete")
        
    def _extract_sentences(self, text: str) -> list:
        """Extract complete sentences for TTS"""
        sentences = []
        enders = '.!?।'
        min_length = 15
        
        while True:
            min_idx = -1
            for ender in enders:
                idx = text.find(ender)
                if idx != -1 and (min_idx == -1 or idx < min_idx):
                    min_idx = idx
                    
            if min_idx == -1 or min_idx < min_length:
                break
                
            # Check if followed by space/newline (sentence boundary)
            if min_idx + 1 < len(text):
                next_char = text[min_idx + 1]
                if next_char not in ' \n\t':
                    # Not a sentence boundary (e.g., "3.14")
                    text = text[min_idx + 1:]
                    continue
                    
            sentence = text[:min_idx + 1].strip()
            text = text[min_idx + 1:].lstrip()
            
            if sentence and any(c.isalpha() for c in sentence):
                sentences.append(sentence)
                
        return sentences
        
    async def _forward_audio(self):
        """Background task: forward TTS audio to iOS"""
        audio_count = 0
        try:
            while self.is_active:
                if self.tts:
                    audio_b64 = await self.tts.get_audio_chunk(timeout=0.02)
                    if audio_b64:
                        audio_count += 1
                        if audio_count == 1:
                            # TIMING: First audio chunk ready to send
                            if hasattr(self, '_first_text_time'):
                                elapsed = int((time.time() - self._first_text_time) * 1000)
                                logger.info(f"[{self.session_id}] TIMING: First audio at T+{elapsed}ms (TEXT→AUDIO latency)")
                            logger.info(f"[{self.session_id}] >>> Audio streaming to iOS started")
                        await self._send_to_ios({
                            "type": "audio",
                            "data": audio_b64
                        })
                else:
                    await asyncio.sleep(0.01)
                    
        except asyncio.CancelledError:
            if audio_count > 0:
                logger.info(f"[{self.session_id}] Audio streaming ended ({audio_count} chunks)")
            # Reset timing for next response
            if hasattr(self, '_first_text_time'):
                delattr(self, '_first_text_time')
        except Exception as e:
            logger.error(f"[{self.session_id}] Audio forward error: {e}")
            
    async def handle_interrupt(self):
        """Handle user interrupt (barge-in)"""
        logger.info(f"[{self.session_id}] Interrupt")
        self.is_speaking = False
        if self.tts:
            await self.tts.stop()
        await self._send_to_ios({"type": "interrupted"})
        
    async def _send_to_ios(self, message: dict):
        """Send message to iOS client"""
        try:
            await self.websocket.send(json.dumps(message))
        except Exception as e:
            logger.error(f"[{self.session_id}] Send error: {e}")


async def handle_client(websocket):
    """Handle incoming iOS connection"""
    
    # Get session ID from path
    path = str(getattr(websocket, 'path', '/'))
    session_id = "session"
    if "?" in path:
        try:
            params = dict(p.split("=") for p in path.split("?")[1].split("&") if "=" in p)
            session_id = params.get("session_id", session_id)
        except:
            pass
            
    logger.info(f"New iOS connection: {session_id}")
    session = VoiceSession(websocket, session_id)
    
    # Track current transcript task so we can cancel on interrupt
    transcript_task: Optional[asyncio.Task] = None
    
    try:
        await session.start()
        
        # Send ready message
        await session._send_to_ios({"type": "ready"})
        
        async for message in websocket:
            try:
                data = json.loads(message)
                msg_type = data.get("type", "")
                
                if msg_type == "transcript":
                    text = data.get("text", "").strip()
                    if text:
                        # Cancel any existing transcript processing
                        if transcript_task and not transcript_task.done():
                            transcript_task.cancel()
                            try:
                                await transcript_task
                            except asyncio.CancelledError:
                                pass
                        
                        # Run transcript handling as background task
                        # This allows the message loop to continue processing pings
                        transcript_task = asyncio.create_task(session.handle_transcript(text))
                
                elif msg_type == "system":
                    # System message (e.g., glasses connected)
                    text = data.get("text", "").strip()
                    if text:
                        asyncio.create_task(session.handle_system_message(text))
                
                elif msg_type == "image":
                    # Image from glasses
                    image_data = data.get("data", "")
                    context = data.get("context", "")
                    if image_data:
                        asyncio.create_task(session.handle_image(image_data, context))
                
                elif msg_type == "tool_result":
                    # Tool result from iOS (e.g., captured image)
                    tool_name = data.get("tool", "")
                    result = data.get("result", {})
                    success = data.get("success", True)
                    asyncio.create_task(session.handle_tool_result(tool_name, result, success))
                
                elif msg_type == "glasses_status":
                    # Glasses connection status from iOS
                    connected = data.get("connected", False)
                    asyncio.create_task(session.handle_glasses_status(connected))
                        
                elif msg_type == "interrupt":
                    # Cancel transcript task if running
                    if transcript_task and not transcript_task.done():
                        transcript_task.cancel()
                        try:
                            await transcript_task
                        except asyncio.CancelledError:
                            pass
                    await session.handle_interrupt()
                    
                elif msg_type == "ping":
                    # Respond to ping immediately - keeps connection alive
                    await session._send_to_ios({"type": "pong"})
                    logger.debug(f"[{session_id}] Pong sent")
                    
                elif msg_type == "config":
                    # Allow iOS to configure voice/language
                    voice = data.get("voice", SARVAM_VOICE)
                    language = data.get("language", SARVAM_LANGUAGE)
                    logger.info(f"[{session_id}] Config: voice={voice}, lang={language}")
                    
            except json.JSONDecodeError:
                logger.error(f"Invalid JSON: {message[:100]}")
                
    except websockets.exceptions.ConnectionClosed:
        logger.info(f"[{session_id}] iOS disconnected")
    except Exception as e:
        logger.error(f"[{session_id}] Session error: {e}")
    finally:
        # Cancel any running transcript task
        if transcript_task and not transcript_task.done():
            transcript_task.cancel()
            try:
                await transcript_task
            except asyncio.CancelledError:
                pass
        await session.stop()


async def main():
    """Start Voice Relay Server"""
    logger.info("=" * 60)
    logger.info("Voice Relay Server - Server-Side TTS")
    logger.info("=" * 60)
    logger.info(f"Port: {VOICE_RELAY_PORT}")
    logger.info(f"OpenClaw: {OPENCLAW_URL}")
    logger.info(f"TTS Voice: {SARVAM_VOICE}")
    logger.info(f"TTS Language: {SARVAM_LANGUAGE}")
    logger.info("=" * 60)
    
    if not OPENCLAW_TOKEN:
        logger.error("OPENCLAW_TOKEN not set!")
        return
    if not SARVAM_API_KEY:
        logger.error("SARVAM_API_KEY not set!")
        return
        
    async with websockets.serve(
        handle_client, 
        "0.0.0.0", 
        VOICE_RELAY_PORT,
        ping_interval=30,
        ping_timeout=60
    ):
        logger.info(f"Server running on ws://0.0.0.0:{VOICE_RELAY_PORT}")
        await asyncio.Future()  # Run forever


if __name__ == "__main__":
    asyncio.run(main())
