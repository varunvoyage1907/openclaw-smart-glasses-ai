"""
Sarvam AI TTS Plugin for LiveKit Agents
WebSocket Streaming Text-to-Speech for real-time audio delivery
"""

import asyncio
import base64
import json
import logging
from dataclasses import dataclass
from typing import Optional

import numpy as np
import websockets
from livekit import rtc
from livekit.agents import tts

logger = logging.getLogger("sarvam-tts")


@dataclass
class SarvamTTSOptions:
    api_key: str
    model: str = "bulbul:v3"
    voice: str = "aditya"
    language: str = "hi-IN"
    sample_rate: int = 24000
    pace: float = 1.0


class SarvamTTS(tts.TTS):
    """Sarvam AI Text-to-Speech with WebSocket streaming for real-time audio"""
    
    def __init__(
        self,
        *,
        api_key: str,
        model: str = "bulbul:v3",
        voice: str = "aditya",
        language: str = "hi-IN",
        sample_rate: int = 24000,
        pace: float = 1.0,
    ):
        super().__init__(
            capabilities=tts.TTSCapabilities(streaming=True),
            sample_rate=sample_rate,
            num_channels=1,
        )
        self._opts = SarvamTTSOptions(
            api_key=api_key,
            model=model,
            voice=voice,
            language=language,
            sample_rate=sample_rate,
            pace=pace,
        )
    
    async def aclose(self):
        pass
    
    def synthesize(
        self,
        text: str,
        **kwargs,
    ) -> "SarvamStreamingTTS":
        """Create a streaming synthesis for complete text"""
        return SarvamStreamingTTS(
            text=text,
            opts=self._opts,
            streaming_input=False,
        )
    
    def stream(
        self,
        **kwargs,
    ) -> "SarvamStreamingTTS":
        """Create a streaming synthesis for chunked text input"""
        return SarvamStreamingTTS(
            text=None,
            opts=self._opts,
            streaming_input=True,
        )


class SarvamStreamingTTS(tts.ChunkedStream):
    """WebSocket-based streaming TTS with real-time audio chunks"""
    
    def __init__(
        self,
        text: Optional[str],
        opts: SarvamTTSOptions,
        streaming_input: bool = False,
    ):
        super().__init__()
        self._text = text
        self._opts = opts
        self._streaming_input = streaming_input
        
        self._ws: Optional[websockets.WebSocketClientProtocol] = None
        self._audio_queue: asyncio.Queue[Optional[tts.SynthesizedAudio]] = asyncio.Queue()
        self._text_buffer = ""
        self._running = False
        self._task: Optional[asyncio.Task] = None
        self._config_sent = False
        self._request_id = 0
        
        # Streaming parameters - smaller values = faster first audio
        self._min_buffer_size = 5  # Start TTS with just 5 characters
    
    def push_text(self, text: str) -> None:
        """Push text to be synthesized (for streaming input mode)"""
        if not self._streaming_input:
            return
        
        self._text_buffer += text
        
        # Send text immediately for streaming - don't wait for sentence boundaries
        # This gives us the fastest possible time-to-first-audio
        if len(self._text_buffer) >= self._min_buffer_size:
            asyncio.create_task(self._send_text_chunk())
    
    async def _send_text_chunk(self) -> None:
        """Send buffered text to WebSocket"""
        if not self._text_buffer or not self._ws:
            return
        
        text = self._text_buffer
        self._text_buffer = ""
        
        try:
            text_msg = {
                "type": "text",
                "data": {"text": text}
            }
            await self._ws.send(json.dumps(text_msg))
            logger.debug(f"Sent text: {text[:50]}...")
        except Exception as e:
            logger.error(f"Error sending text: {e}")
    
    def flush(self) -> None:
        """Flush any remaining text"""
        if self._text_buffer:
            asyncio.create_task(self._send_text_chunk())
        if self._ws:
            asyncio.create_task(self._send_flush())
    
    async def _send_flush(self) -> None:
        """Send flush command to WebSocket"""
        try:
            if self._ws:
                await self._ws.send(json.dumps({"type": "flush"}))
                logger.debug("Sent flush")
        except Exception as e:
            logger.error(f"Error sending flush: {e}")
    
    def end_input(self) -> None:
        """Signal end of input"""
        self.flush()
    
    async def aclose(self) -> None:
        """Close the stream"""
        self._running = False
        
        if self._ws:
            try:
                await self._ws.close()
            except:
                pass
            self._ws = None
        
        if self._task:
            self._task.cancel()
            try:
                await self._task
            except asyncio.CancelledError:
                pass
        
        # Signal end of audio
        await self._audio_queue.put(None)
    
    def __aiter__(self):
        return self
    
    async def __anext__(self) -> tts.SynthesizedAudio:
        if not self._running:
            await self._start()
        
        audio = await self._audio_queue.get()
        if audio is None:
            raise StopAsyncIteration
        return audio
    
    async def _start(self):
        """Start the WebSocket connection and synthesis"""
        self._running = True
        self._request_id += 1
        
        # Connect to Sarvam WebSocket
        ws_url = f"wss://api.sarvam.ai/text-to-speech/ws?model={self._opts.model}&send_completion_event=true"
        
        headers = {
            "Api-Subscription-Key": self._opts.api_key,
        }
        
        try:
            self._ws = await websockets.connect(
                ws_url,
                extra_headers=headers,
                ping_interval=20,
                ping_timeout=10,
            )
            logger.info(f"Connected to Sarvam TTS WebSocket")
            
            # Send configuration
            config_msg = {
                "type": "config",
                "data": {
                    "target_language_code": self._opts.language,
                    "speaker": self._opts.voice,
                    "pace": self._opts.pace,
                    "speech_sample_rate": str(self._opts.sample_rate),
                    "output_audio_codec": "pcm",  # PCM for lowest latency
                }
            }
            await self._ws.send(json.dumps(config_msg))
            self._config_sent = True
            logger.debug(f"Sent config: voice={self._opts.voice}, rate={self._opts.sample_rate}")
            
            # Start receiving audio in background
            self._task = asyncio.create_task(self._receive_audio())
            
            # If we have complete text (non-streaming mode), send it now
            if self._text and not self._streaming_input:
                text_msg = {
                    "type": "text",
                    "data": {"text": self._text}
                }
                await self._ws.send(json.dumps(text_msg))
                await self._ws.send(json.dumps({"type": "flush"}))
                logger.debug(f"Sent complete text: {len(self._text)} chars")
            
        except Exception as e:
            logger.error(f"Failed to connect to Sarvam TTS: {e}")
            await self._audio_queue.put(None)
    
    async def _receive_audio(self):
        """Receive and process audio chunks from WebSocket"""
        try:
            async for message in self._ws:
                if not self._running:
                    break
                
                try:
                    data = json.loads(message)
                    msg_type = data.get("type")
                    
                    if msg_type == "audio":
                        # Extract and decode audio
                        audio_data = data.get("data", {})
                        audio_b64 = audio_data.get("audio")
                        
                        if audio_b64:
                            audio_bytes = base64.b64decode(audio_b64)
                            
                            # Create audio frame from PCM data
                            frame = rtc.AudioFrame(
                                data=audio_bytes,
                                sample_rate=self._opts.sample_rate,
                                num_channels=1,
                                samples_per_channel=len(audio_bytes) // 2,  # 16-bit samples
                            )
                            
                            audio = tts.SynthesizedAudio(
                                request_id=str(self._request_id),
                                frame=frame,
                            )
                            
                            await self._audio_queue.put(audio)
                            logger.debug(f"Received audio chunk: {len(audio_bytes)} bytes")
                    
                    elif msg_type == "event":
                        event_data = data.get("data", {})
                        event_type = event_data.get("event_type")
                        
                        if event_type == "final":
                            logger.debug("Received final event")
                            break
                    
                    elif msg_type == "error":
                        error_data = data.get("data", {})
                        error_msg = error_data.get("message", "Unknown error")
                        logger.error(f"Sarvam TTS error: {error_msg}")
                        break
                        
                except json.JSONDecodeError:
                    logger.warning(f"Failed to parse message: {message[:100]}")
                    
        except websockets.ConnectionClosed:
            logger.debug("WebSocket connection closed")
        except Exception as e:
            logger.error(f"Error receiving audio: {e}")
        finally:
            self._running = False
            await self._audio_queue.put(None)
