# ============ MONKEY-PATCH: OpenAI LLM to use OPENAI_API_KEY for custom provider ============
from bolna.llms.openai_llm import OpenAiLLM
from openai import AsyncOpenAI, OpenAI
import httpx
from urllib.parse import urlparse

original_openai_init = OpenAiLLM.__init__

def patched_openai_init(self, max_tokens=100, buffer_size=40, model="gpt-3.5-turbo-16k", temperature=0.1, language="en-US", **kwargs):
    from bolna.llms.llm import BaseLLM
    from bolna.constants import DEFAULT_LANGUAGE_CODE, GPT5_MODEL_PREFIX
    from bolna.enums import ReasoningEffort, Verbosity
    
    # Debug: log what we received
    base_url_val = kwargs.get("base_url")
    logger.info(f"LLM_PATCH DEBUG: all kwargs keys = {list(kwargs.keys())}")
    provider_val = kwargs.get('provider', 'openai')
    logger.info(f"LLM_PATCH: provider={provider_val}, base_url={base_url_val}, model={model}")
    
    BaseLLM.__init__(self, max_tokens, buffer_size)
    self.model = model
    self.custom_tools = kwargs.get("api_tools", None)
    self.language = language
    logger.info(f"API Tools {self.custom_tools}")
    if self.custom_tools is not None:
        self.trigger_function_call = True
        self.api_params = self.custom_tools['tools_params']
        logger.info(f"Function dict {self.api_params}")
        self.tools = self.custom_tools['tools']
    else:
        self.trigger_function_call = False

    self.started_streaming = False
    logger.info(f"Initializing OpenAI LLM with model: {self.model} and maxc tokens {max_tokens}")
    self.max_tokens = max_tokens
    self.temperature = temperature

    max_tokens_key = "max_tokens"
    self.model_args = {}
    if model.startswith(GPT5_MODEL_PREFIX):
        max_tokens_key = "max_completion_tokens"
        self.model_args["reasoning_effort"] = kwargs.get("reasoning_effort", None) or ReasoningEffort.LOW.value
        self.model_args["verbosity"] = kwargs.get("verbosity", None) or Verbosity.LOW.value

    self.model_args.update({max_tokens_key: self.max_tokens, "temperature": self.temperature, "model": self.model})
    self.model_args["service_tier"] = kwargs.get("service_tier", "default")

    limits = httpx.Limits(max_connections=50, max_keepalive_connections=50, keepalive_expiry=30)
    http_client = httpx.AsyncClient(limits=limits, timeout=httpx.Timeout(600.0, connect=10.0), http2=True)

    # FIX: Always use OPENAI_API_KEY as fallback for custom provider
    if provider_val == "custom":
        base_url = base_url_val
        api_key = kwargs.get('llm_key', None) or os.getenv('OPENAI_API_KEY')
        logger.info(f"LLM_PATCH: Creating custom client with base_url={base_url}, api_key={'SET' if api_key else 'NOT SET'}")
        self.async_client = AsyncOpenAI(base_url=base_url, api_key=api_key, http_client=http_client)
    else:
        llm_key = kwargs.get('llm_key', os.getenv('OPENAI_API_KEY'))
        base_url = base_url_val
        if base_url:
            self.async_client = AsyncOpenAI(base_url=base_url, api_key=llm_key, http_client=http_client)
        else:
            self.async_client = AsyncOpenAI(api_key=llm_key, http_client=http_client)
        api_key = llm_key

    # Set llm_host from base_url
    self.llm_host = urlparse(base_url).netloc if base_url else None
    
    # Handle assistant_id if provided
    self.assistant_id = kwargs.get("assistant_id", None)
    if self.assistant_id:
        logger.info(f"Initializing OpenAI assistant with assistant id {self.assistant_id}")
        self.openai = OpenAI(api_key=api_key)
        self.model_args = {"max_completion_tokens": self.max_tokens, "temperature": self.temperature}
        my_assistant = self.openai.beta.assistants.retrieve(self.assistant_id)
        if my_assistant.tools is not None:
            self.tools = [i for i in my_assistant.tools if i.type == "function"]

    self.run_id = kwargs.get("run_id", None) or str(uuid.uuid4())
    self.gave_out_tool_call = False
    self.tool_call_id = None
    self.tool_calls = []
    self.tool_call_name = None
    self.tool_call_arguments = ""
    self.tool_call_index = None
    self.api_key = api_key
    
    # CRITICAL: Initialize responses API - this sets self.use_responses_api
    self._init_responses_api(kwargs.get("use_responses_api", False))

OpenAiLLM.__init__ = patched_openai_init
logger.info("LLM_PATCH: OpenAiLLM __init__ has been monkey-patched to fix custom provider API key")
