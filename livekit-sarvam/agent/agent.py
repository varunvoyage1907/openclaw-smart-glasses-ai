"""
LiveKit Voice Agent with Sarvam AI (STT/TTS) and OpenClaw LLM
A production-ready voice AI agent with true full-duplex audio
"""

import asyncio
import logging
import os
from typing import Optional

from dotenv import load_dotenv
from livekit import rtc
from livekit.agents import (
    AutoSubscribe,
    JobContext,
    JobProcess,
    WorkerOptions,
    cli,
    llm,
)
from livekit.agents.voice import Agent, AgentSession
from livekit.plugins import silero

# Import custom plugins
from sarvam_stt import SarvamSTT
from sarvam_tts import SarvamTTS
from openclaw_llm import OpenClawLLM

load_dotenv()

logger = logging.getLogger("voice-agent")
logger.setLevel(logging.INFO)


# Configuration from environment
SARVAM_API_KEY = os.getenv("SARVAM_API_KEY", "")
OPENCLAW_URL = os.getenv("OPENCLAW_URL", "http://76.13.247.120:59269/v1")
LANGUAGE = os.getenv("LANGUAGE", "hi-IN")  # Hindi-India

# System prompt for the AI assistant
SYSTEM_PROMPT = """You are a helpful AI voice assistant. You speak naturally and conversationally.
Keep your responses concise and to the point since this is a voice conversation.
If you don't understand something, ask for clarification.
You can speak in Hindi and English."""


def prewarm(proc: JobProcess):
    """Prewarm function to load models before accepting jobs"""
    logger.info("Prewarming: Loading VAD model...")
    proc.userdata["vad"] = silero.VAD.load()
    logger.info("Prewarming complete")


class VoiceAgent(Agent):
    """Custom voice agent with Sarvam AI integration"""
    
    def __init__(self):
        # Initialize Sarvam STT with latest model
        stt = SarvamSTT(
            api_key=SARVAM_API_KEY,
            language="unknown",  # Auto-detect language for multilingual support
            model="saaras:v3",   # Latest STT model
            sample_rate=16000,
        )
        
        # Initialize Sarvam TTS with WebSocket streaming
        tts = SarvamTTS(
            api_key=SARVAM_API_KEY,
            language=LANGUAGE,
            model="bulbul:v3",  # Latest model
            voice="aditya",     # Professional male voice
            sample_rate=24000,
            pace=1.0,
        )
        
        # Initialize OpenClaw LLM
        llm_instance = OpenClawLLM(
            base_url=OPENCLAW_URL,
            model="openclaw",
            temperature=0.7,
            max_tokens=512,
            system_prompt=SYSTEM_PROMPT,
        )
        
        super().__init__(
            instructions=SYSTEM_PROMPT,
            stt=stt,
            llm=llm_instance,
            tts=tts,
        )
    
    async def on_enter(self):
        """Called when user joins - agent starts the conversation"""
        logger.info("User joined, starting conversation...")
        # Generate initial greeting
        self.session.generate_reply()


async def entrypoint(ctx: JobContext):
    """Main entrypoint for the voice agent"""
    
    logger.info(f"Connecting to room: {ctx.room.name}")
    
    # Connect to the room
    await ctx.connect(auto_subscribe=AutoSubscribe.AUDIO_ONLY)
    
    logger.info("Connected to room, waiting for participant...")
    
    # Create the voice agent
    agent = VoiceAgent()
    
    # Create optimized AgentSession - no VAD needed as Sarvam handles it
    session = AgentSession(
        turn_detection="stt",  # Let Sarvam STT handle turn detection
        min_endpointing_delay=0.07,  # Account for Sarvam's ~70ms latency
    )
    
    # Start the agent session
    await session.start(
        agent=agent,
        room=ctx.room,
    )
    
    logger.info("Agent session started, listening for user input...")


if __name__ == "__main__":
    cli.run_app(
        WorkerOptions(
            entrypoint_fnc=entrypoint,
            prewarm_fnc=prewarm,
        ),
    )
