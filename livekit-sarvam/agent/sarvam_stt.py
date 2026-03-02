"""
Sarvam AI STT Plugin for LiveKit Agents
Custom Speech-to-Text implementation using Sarvam's WebSocket API
"""

import asyncio
import base64
import json
import logging
import struct
import wave
import io
from dataclasses import dataclass
from typing import AsyncIterable, Optional

import websockets
from livekit import rtc
from livekit.agents import stt, utils

logger = logging.getLogger("sarvam-stt")


@dataclass
class SarvamSTTOptions:
    api_key: str
    language: str = "unknown"  # Auto-detect language
    model: str = "saaras:v3"   # Latest model
    sample_rate: int = 16000


class SarvamSTT(stt.STT):
    """Sarvam AI Speech-to-Text implementation for LiveKit Agents"""
    
    def __init__(
        self,
        *,
        api_key: str,
        language: str = "unknown",
        model: str = "saaras:v3",
        sample_rate: int = 16000,
    ):
        super().__init__(
            capabilities=stt.STTCapabilities(
                streaming=True,
                interim_results=True,
            )
        )
        self._opts = SarvamSTTOptions(
            api_key=api_key,
            language=language,
            model=model,
            sample_rate=sample_rate,
        )
    
    def stream(
        self,
        *,
        language: Optional[str] = None,
    ) -> "SarvamSTTStream":
        return SarvamSTTStream(
            opts=self._opts,
            language=language or self._opts.language,
        )


class SarvamSTTStream(stt.SpeechStream):
    """Streaming STT implementation using Sarvam's WebSocket API"""
    
    def __init__(
        self,
        opts: SarvamSTTOptions,
        language: str,
    ):
        super().__init__()
        self._opts = opts
        self._language = language
        self._ws: Optional[websockets.WebSocketClientProtocol] = None
        self._audio_queue: asyncio.Queue[Optional[rtc.AudioFrame]] = asyncio.Queue()
        self._event_queue: asyncio.Queue[Optional[stt.SpeechEvent]] = asyncio.Queue()
        self._running = False
        self._tasks: list[asyncio.Task] = []
        
    async def _connect(self):
        """Connect to Sarvam STT WebSocket"""
        url = "wss://api.sarvam.ai/speech-to-text-translate/streaming"
        
        headers = {
            "api-subscription-key": self._opts.api_key,
        }
        
        try:
            self._ws = await websockets.connect(
                url,
                additional_headers=headers,
                ping_interval=20,
                ping_timeout=10,
            )
            
            # Send initial configuration
            config = {
                "config": {
                    "language_code": self._language,
                    "model": self._opts.model,
                    "sample_rate": self._opts.sample_rate,
                    "encoding": "linear16",
                }
            }
            await self._ws.send(json.dumps(config))
            logger.info(f"Sarvam STT connected with language: {self._language}")
            
        except Exception as e:
            logger.error(f"Failed to connect to Sarvam STT: {e}")
            raise
    
    def push_frame(self, frame: rtc.AudioFrame) -> None:
        """Push audio frame to be transcribed"""
        self._audio_queue.put_nowait(frame)
    
    async def aclose(self) -> None:
        """Close the stream"""
        self._running = False
        self._audio_queue.put_nowait(None)
        
        for task in self._tasks:
            task.cancel()
            try:
                await task
            except asyncio.CancelledError:
                pass
        
        if self._ws:
            await self._ws.close()
            self._ws = None
    
    def __aiter__(self):
        return self
    
    async def __anext__(self) -> stt.SpeechEvent:
        if not self._running:
            await self._start()
        
        event = await self._event_queue.get()
        if event is None:
            raise StopAsyncIteration
        return event
    
    async def _start(self):
        """Start the streaming tasks"""
        self._running = True
        await self._connect()
        
        # Start sender and receiver tasks
        self._tasks = [
            asyncio.create_task(self._send_audio()),
            asyncio.create_task(self._receive_transcripts()),
        ]
    
    async def _send_audio(self):
        """Send audio frames to Sarvam"""
        try:
            while self._running:
                frame = await self._audio_queue.get()
                if frame is None:
                    break
                
                if self._ws and self._ws.open:
                    # Convert audio frame to WAV format for Sarvam
                    wav_data = self._frame_to_wav(frame)
                    audio_b64 = base64.b64encode(wav_data).decode('utf-8')
                    
                    message = {
                        "audio": {
                            "data": audio_b64
                        }
                    }
                    await self._ws.send(json.dumps(message))
                    
        except asyncio.CancelledError:
            pass
        except Exception as e:
            logger.error(f"Error sending audio to Sarvam: {e}")
    
    async def _receive_transcripts(self):
        """Receive transcription results from Sarvam"""
        try:
            while self._running and self._ws:
                try:
                    message = await asyncio.wait_for(
                        self._ws.recv(),
                        timeout=30.0
                    )
                    data = json.loads(message)
                    
                    # Handle different event types from Sarvam
                    if "type" in data:
                        event_type = data["type"]
                        
                        if event_type == "START_SPEECH":
                            event = stt.SpeechEvent(
                                type=stt.SpeechEventType.START_OF_SPEECH,
                            )
                            await self._event_queue.put(event)
                            logger.debug("Speech started")
                            
                        elif event_type == "END_SPEECH":
                            event = stt.SpeechEvent(
                                type=stt.SpeechEventType.END_OF_SPEECH,
                            )
                            await self._event_queue.put(event)
                            logger.debug("Speech ended")
                            
                        elif event_type == "transcript":
                            transcript = data.get("transcript", "")
                            is_final = data.get("is_final", False)
                            
                            if transcript:
                                event = stt.SpeechEvent(
                                    type=stt.SpeechEventType.FINAL_TRANSCRIPT if is_final else stt.SpeechEventType.INTERIM_TRANSCRIPT,
                                    alternatives=[
                                        stt.SpeechData(
                                            text=transcript,
                                            language=self._language,
                                        )
                                    ],
                                )
                                await self._event_queue.put(event)
                                logger.info(f"Transcript ({'final' if is_final else 'interim'}): {transcript}")
                    
                    # Also check for direct transcript field
                    elif "transcript" in data:
                        transcript = data["transcript"]
                        is_final = data.get("is_final", True)
                        
                        if transcript:
                            event = stt.SpeechEvent(
                                type=stt.SpeechEventType.FINAL_TRANSCRIPT if is_final else stt.SpeechEventType.INTERIM_TRANSCRIPT,
                                alternatives=[
                                    stt.SpeechData(
                                        text=transcript,
                                        language=self._language,
                                    )
                                ],
                            )
                            await self._event_queue.put(event)
                            logger.info(f"Transcript: {transcript}")
                            
                except asyncio.TimeoutError:
                    continue
                except websockets.exceptions.ConnectionClosed:
                    logger.warning("Sarvam STT connection closed")
                    break
                    
        except asyncio.CancelledError:
            pass
        except Exception as e:
            logger.error(f"Error receiving from Sarvam: {e}")
        finally:
            await self._event_queue.put(None)
    
    def _frame_to_wav(self, frame: rtc.AudioFrame) -> bytes:
        """Convert LiveKit AudioFrame to WAV bytes"""
        # Get raw PCM data from frame
        pcm_data = frame.data.tobytes()
        
        # Create WAV header
        buffer = io.BytesIO()
        with wave.open(buffer, 'wb') as wav:
            wav.setnchannels(frame.num_channels)
            wav.setsampwidth(2)  # 16-bit
            wav.setframerate(frame.sample_rate)
            wav.writeframes(pcm_data)
        
        return buffer.getvalue()
