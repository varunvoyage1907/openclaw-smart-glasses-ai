"""
OpenClaw LLM Plugin for LiveKit Agents
Custom LLM implementation using OpenClaw's OpenAI-compatible API
"""

import asyncio
import json
import logging
from dataclasses import dataclass
from typing import AsyncIterable, Optional, List, Any

import aiohttp
from livekit.agents import llm

logger = logging.getLogger("openclaw-llm")


@dataclass
class OpenClawOptions:
    base_url: str
    model: str = "openclaw"
    temperature: float = 0.7
    max_tokens: int = 1024
    system_prompt: str = ""


class OpenClawLLM(llm.LLM):
    """OpenClaw LLM implementation for LiveKit Agents"""
    
    def __init__(
        self,
        *,
        base_url: str = "http://76.13.247.120:59269/v1",
        model: str = "openclaw",
        temperature: float = 0.7,
        max_tokens: int = 1024,
        system_prompt: str = "",
    ):
        super().__init__()
        self._opts = OpenClawOptions(
            base_url=base_url.rstrip('/'),
            model=model,
            temperature=temperature,
            max_tokens=max_tokens,
            system_prompt=system_prompt,
        )
        self._session: Optional[aiohttp.ClientSession] = None
    
    async def _ensure_session(self):
        if self._session is None:
            self._session = aiohttp.ClientSession()
    
    async def aclose(self):
        if self._session:
            await self._session.close()
            self._session = None
    
    def chat(
        self,
        *,
        chat_ctx: llm.ChatContext,
        conn_options: Optional[llm.APIConnectOptions] = None,
        fnc_ctx: Optional[llm.FunctionContext] = None,
        temperature: Optional[float] = None,
        n: Optional[int] = None,
        parallel_tool_calls: Optional[bool] = None,
        tool_choice: Optional[llm.ToolChoice] = None,
    ) -> "OpenClawChatStream":
        return OpenClawChatStream(
            llm=self,
            chat_ctx=chat_ctx,
            opts=self._opts,
            temperature=temperature,
            fnc_ctx=fnc_ctx,
        )


class OpenClawChatStream(llm.LLMStream):
    """Streaming chat implementation for OpenClaw"""
    
    def __init__(
        self,
        llm: OpenClawLLM,
        chat_ctx: llm.ChatContext,
        opts: OpenClawOptions,
        temperature: Optional[float] = None,
        fnc_ctx: Optional[llm.FunctionContext] = None,
    ):
        super().__init__(
            chat_ctx=chat_ctx,
            fnc_ctx=fnc_ctx,
        )
        self._llm = llm
        self._opts = opts
        self._temperature = temperature or opts.temperature
        self._done = False
        self._response_text = ""
    
    def __aiter__(self):
        return self
    
    async def __anext__(self) -> llm.ChatChunk:
        if self._done:
            raise StopAsyncIteration
        
        await self._llm._ensure_session()
        
        # Build messages from chat context
        messages = self._build_messages()
        
        url = f"{self._opts.base_url}/chat/completions"
        
        payload = {
            "model": self._opts.model,
            "messages": messages,
            "temperature": self._temperature,
            "max_tokens": self._opts.max_tokens,
            "stream": True,
        }
        
        try:
            async with self._llm._session.post(url, json=payload) as resp:
                if resp.status != 200:
                    error_text = await resp.text()
                    logger.error(f"OpenClaw error: {resp.status} - {error_text}")
                    self._done = True
                    raise Exception(f"OpenClaw API failed: {resp.status}")
                
                # Process streaming response
                async for line in resp.content:
                    line = line.decode('utf-8').strip()
                    
                    if not line:
                        continue
                    
                    if line.startswith('data: '):
                        data_str = line[6:]
                        
                        if data_str == '[DONE]':
                            self._done = True
                            raise StopAsyncIteration
                        
                        try:
                            data = json.loads(data_str)
                            choices = data.get('choices', [])
                            
                            if choices:
                                delta = choices[0].get('delta', {})
                                content = delta.get('content', '')
                                
                                if content:
                                    self._response_text += content
                                    
                                    return llm.ChatChunk(
                                        choices=[
                                            llm.Choice(
                                                delta=llm.ChoiceDelta(
                                                    role="assistant",
                                                    content=content,
                                                ),
                                                index=0,
                                            )
                                        ],
                                    )
                                    
                        except json.JSONDecodeError:
                            continue
                
                self._done = True
                raise StopAsyncIteration
                
        except StopAsyncIteration:
            raise
        except Exception as e:
            logger.error(f"Error in OpenClaw stream: {e}")
            self._done = True
            raise
    
    def _build_messages(self) -> List[dict]:
        """Build messages list from chat context"""
        messages = []
        
        # Add system prompt if configured
        if self._opts.system_prompt:
            messages.append({
                "role": "system",
                "content": self._opts.system_prompt,
            })
        
        # Add messages from chat context
        for msg in self._chat_ctx.messages:
            if isinstance(msg, llm.ChatMessage):
                role = msg.role
                content = ""
                
                # Handle different content types
                if isinstance(msg.content, str):
                    content = msg.content
                elif isinstance(msg.content, list):
                    # Extract text from content list
                    for item in msg.content:
                        if hasattr(item, 'text'):
                            content += item.text
                        elif isinstance(item, str):
                            content += item
                
                if content:
                    messages.append({
                        "role": role,
                        "content": content,
                    })
        
        return messages
