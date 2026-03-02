package com.openclaw.chat.ui

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.openclaw.chat.R
import com.openclaw.chat.databinding.ActivityMainBinding
import com.openclaw.chat.glasses.GlassesManager
import com.openclaw.chat.service.OpenClawService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.util.*
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : AppCompatActivity() {
    
    companion object {
        private const val REQUEST_RECORD_AUDIO = 100
        private const val SAMPLE_RATE = 16000
    }
    
    private lateinit var binding: ActivityMainBinding
    private lateinit var chatAdapter: ChatAdapter
    private val messages = mutableListOf<ChatMessage>()
    
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    
    // OpenClaw WebSocket (TUI session - shared with Telegram)
    private var openClawWebSocket: WebSocket? = null
    private var isConnected = false
    private var isAuthenticated = false
    private var pendingResponse = StringBuilder()
    private var currentTypingIndex = -1
    private var openClawUrl = ""
    private var openClawToken = ""
    private var messageIdCounter = 1
    
    // Settings loaded from preferences
    private var voiceProvider = "sarvam"  // "sarvam" or "elevenlabs"
    
    // Sarvam AI settings
    private var sarvamApiKey = ""
    private var sarvamVoice = "priya"
    private var sarvamLanguage = "hi-IN"
    private var sarvamPace = 1.3f
    
    // ElevenLabs settings
    private var elevenLabsApiKey = ""
    private var elevenLabsModel = "eleven_flash_v2_5"
    private var elevenLabsVoice = "pNInz6obpgDQGcFmaJgB"
    private var elevenLabsStability = 0.5f
    private var elevenLabsSimilarity = 0.75f
    
    // Audio Recording for Sarvam STT
    private var audioRecord: AudioRecord? = null
    private var isRecording = false
    private var recordingJob: Job? = null
    private val audioBuffer = mutableListOf<ByteArray>()
    
    // Bluetooth SCO for glasses microphone - CRITICAL: Must use glasses mic when connected
    private var audioManager: AudioManager? = null
    private var previousAudioMode: Int = AudioManager.MODE_NORMAL
    private var isScoConnected = false
    private var isScoSetupInProgress = false
    private var bluetoothAudioDevice: android.media.AudioDeviceInfo? = null
    private var scoReceiverRegistered = false
    
    // BroadcastReceiver to monitor SCO state changes
    private val scoStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val state = intent?.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1) ?: -1
            android.util.Log.d("OpenClawChat", "🎤 SCO state changed: $state")
            
            when (state) {
                AudioManager.SCO_AUDIO_STATE_CONNECTED -> {
                    android.util.Log.d("OpenClawChat", "✅ SCO CONNECTED - Glasses microphone ACTIVE")
                    isScoConnected = true
                }
                AudioManager.SCO_AUDIO_STATE_CONNECTING -> {
                    android.util.Log.d("OpenClawChat", "🔄 SCO CONNECTING...")
                }
                AudioManager.SCO_AUDIO_STATE_DISCONNECTED -> {
                    android.util.Log.w("OpenClawChat", "❌ SCO DISCONNECTED - Glasses microphone INACTIVE")
                    isScoConnected = false
                }
                AudioManager.SCO_AUDIO_STATE_ERROR -> {
                    android.util.Log.e("OpenClawChat", "❌ SCO ERROR!")
                    isScoConnected = false
                }
            }
        }
    }
    
    // Streaming STT WebSocket
    private var sttWebSocket: WebSocket? = null
    private var isStreamingSTT = false
    private val streamingTranscript = StringBuilder()
    private var useStreamingSTT = true  // Toggle for streaming vs batch STT
    
    // Streaming TTS
    private var useStreamingTTS = true  // Toggle for streaming vs batch TTS
    
    // Sarvam TTS with streaming prefetch
    private var autoSpeak = true
    private val ttsTextQueue = mutableListOf<String>()
    private val ttsAudioQueue = ConcurrentLinkedQueue<File>()
    private var ttsFetchJob: Job? = null
    private var ttsPlayJob: Job? = null
    private var mediaPlayer: MediaPlayer? = null
    private var isTtsSpeaking = false
    private var lastSpokenText = ""
    private var detectedLanguage = "hi-IN"
    
    // Input source tracking
    private var lastInputSource = "Chat"
    
    // Glasses manager
    private lateinit var glassesManager: GlassesManager
    private var glassesConnectedNotified = false
    private var pendingImageData: ByteArray? = null
    
    // Tool-triggered image capture (when OpenClaw calls capture_image tool)
    private var pendingToolCaptureId: String? = null
    
    // Auto image capture setting (loaded from preferences)
    private var autoImageCaptureEnabled = true
    
    // Background service setting (keep app running when closed)
    private var backgroundServiceEnabled = true
    
    // Beep sound player for audio feedback
    private var beepPlayer: MediaPlayer? = null
    
    // HTTP Client for Sarvam API
    private val sarvamClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()
    
    // WebSocket Client for OpenClaw TUI
    private val openClawWsClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.SECONDS)
        .pingInterval(30, TimeUnit.SECONDS)
        .build()
    
    // Conversation history
    private val conversationHistory = mutableListOf<Map<String, String>>()
    private val MAX_HISTORY = 20
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        
        glassesManager = GlassesManager.getInstance(this)
        glassesManager.initialize()
        
        // Initialize AudioManager for Bluetooth SCO
        audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        
        // Register SCO state receiver to monitor Bluetooth audio state
        registerScoReceiver()
        
        loadSarvamSettings()
        loadOpenClawSettings()
        loadChatHistory()  // Load saved chat messages
        setupUI()
        setupGlasses()
        observeGlassesState()
        checkPermissions()
        connectToOpenClaw()  // Connect to WebSocket TUI
    }
    
    private fun loadOpenClawSettings() {
        val prefs = getSharedPreferences("openclaw_config", MODE_PRIVATE)
        openClawUrl = prefs.getString("openclaw_url", "http://76.13.247.120:59269") ?: "http://76.13.247.120:59269"
        openClawToken = prefs.getString("openclaw_token", "") ?: ""
        
        // Remove any path suffix - we need the base URL for WebSocket
        openClawUrl = openClawUrl
            .replace("/v1/chat/completions", "")
            .replace("https://", "http://")
            .trimEnd('/')
        
        android.util.Log.d("OpenClawChat", "OpenClaw URL: $openClawUrl, Token: ${if (openClawToken.isNotEmpty()) "set" else "not set"}")
    }
    
    // ==================== Chat History Persistence ====================
    
    private fun saveChatHistory() {
        try {
            val prefs = getSharedPreferences("openclaw_chat", MODE_PRIVATE)
            val chatArray = JSONArray()
            
            // Only save non-typing messages (completed messages)
            // Limit to last 100 messages to avoid storage issues
            val messagesToSave = messages.filter { !it.isTyping }.takeLast(100)
            
            for (msg in messagesToSave) {
                val msgJson = JSONObject().apply {
                    put("text", msg.text)
                    put("isUser", msg.isUser)
                    put("timestamp", msg.timestamp)
                    put("isError", msg.isError)
                    // Store image as base64 if present (limit to small images)
                    if (msg.imageData != null && msg.imageData.size < 100000) {  // < 100KB
                        put("imageData", Base64.encodeToString(msg.imageData, Base64.NO_WRAP))
                    }
                }
                chatArray.put(msgJson)
            }
            
            prefs.edit()
                .putString("chat_history", chatArray.toString())
                .putLong("chat_saved_at", System.currentTimeMillis())
                .apply()
            
            android.util.Log.d("OpenClawChat", "Saved ${messagesToSave.size} chat messages")
        } catch (e: Exception) {
            android.util.Log.e("OpenClawChat", "Failed to save chat history: ${e.message}")
        }
    }
    
    private fun loadChatHistory() {
        try {
            val prefs = getSharedPreferences("openclaw_chat", MODE_PRIVATE)
            val chatJson = prefs.getString("chat_history", null) ?: return
            
            val chatArray = JSONArray(chatJson)
            messages.clear()
            
            for (i in 0 until chatArray.length()) {
                val msgJson = chatArray.getJSONObject(i)
                val imageDataStr = msgJson.optString("imageData", null)
                val imageData = if (imageDataStr != null && imageDataStr.isNotEmpty()) {
                    Base64.decode(imageDataStr, Base64.NO_WRAP)
                } else null
                
                val msg = ChatMessage(
                    text = msgJson.getString("text"),
                    isUser = msgJson.getBoolean("isUser"),
                    timestamp = msgJson.getLong("timestamp"),
                    isTyping = false,
                    isError = msgJson.optBoolean("isError", false),
                    imageData = imageData
                )
                messages.add(msg)
            }
            
            android.util.Log.d("OpenClawChat", "Loaded ${messages.size} chat messages from history")
        } catch (e: Exception) {
            android.util.Log.e("OpenClawChat", "Failed to load chat history: ${e.message}")
            messages.clear()
        }
    }
    
    fun clearChatHistory() {
        messages.clear()
        chatAdapter.notifyDataSetChanged()
        getSharedPreferences("openclaw_chat", MODE_PRIVATE)
            .edit()
            .remove("chat_history")
            .apply()
        android.util.Log.d("OpenClawChat", "Chat history cleared")
    }
    
    // ==================== OpenClaw WebSocket TUI Connection ====================
    
    private fun connectToOpenClaw() {
        if (openClawUrl.isEmpty()) {
            toast("Please configure OpenClaw URL in Settings")
            return
        }
        
        // Don't connect if already connected
        if (isConnected || isAuthenticated) {
            android.util.Log.d("OpenClawChat", "Already connected, skipping")
            return
        }
        
        // Close any existing connection
        openClawWebSocket?.close(1000, "Reconnecting")
        openClawWebSocket = null
        
        // Convert HTTP URL to WebSocket URL
        val wsUrl = openClawUrl
            .replace("http://", "ws://")
            .replace("https://", "wss://")
        
        android.util.Log.d("OpenClawChat", "Connecting to OpenClaw WebSocket: $wsUrl")
        
        // Add Origin header to match the server's allowed origins
        val httpUrl = openClawUrl.replace("ws://", "http://").replace("wss://", "https://")
        val request = Request.Builder()
            .url(wsUrl)
            .addHeader("Origin", httpUrl)
            .build()
        
        openClawWebSocket = openClawWsClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                android.util.Log.d("OpenClawChat", "OpenClaw WebSocket opened")
                isConnected = true
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                android.util.Log.d("OpenClawChat", "OpenClaw WS: ${text.take(300)}")
                handleOpenClawMessage(text)
            }
            
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                android.util.Log.e("OpenClawChat", "OpenClaw WS error: ${t.message}")
                runOnUiThread {
                    isConnected = false
                    isAuthenticated = false
                    updateConnectionStatus(false)
                    toast("Connection failed: ${t.message}")
                }
                
                // Reconnect after delay
                scope.launch {
                    delay(5000)
                    if (!isConnected) {
                        connectToOpenClaw()
                    }
                }
            }
            
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                android.util.Log.d("OpenClawChat", "OpenClaw WS closed: $reason")
                runOnUiThread {
                    isConnected = false
                    isAuthenticated = false
                    updateConnectionStatus(false)
                }
            }
        })
    }
    
    private fun handleOpenClawMessage(text: String) {
        try {
            val json = JSONObject(text)
            val type = json.optString("type", "")
            val event = json.optString("event", "")
            
            when {
                // Challenge event - send connect request
                event == "connect.challenge" -> {
                    android.util.Log.d("OpenClawChat", "Received challenge, sending connect request")
                    sendConnectRequest()
                }
                
                // Response to our request
                type == "res" -> {
                    val ok = json.optBoolean("ok", false)
                    val payload = json.optJSONObject("payload")
                    
                    if (ok && payload?.optString("type") == "hello-ok") {
                        android.util.Log.d("OpenClawChat", "Authenticated to OpenClaw TUI!")
                        isAuthenticated = true
                        runOnUiThread {
                            updateConnectionStatus(true)
                            toast("Connected to OpenClaw")
                        }
                    } else if (!ok) {
                        val error = json.optJSONObject("error")
                        val errorMsg = error?.optString("message", "Unknown error") ?: "Unknown error"
                        android.util.Log.e("OpenClawChat", "OpenClaw error: $errorMsg")
                        
                        runOnUiThread {
                            if (currentTypingIndex >= 0 && currentTypingIndex < messages.size) {
                                messages[currentTypingIndex] = ChatMessage(
                                    "Error: $errorMsg",
                                    false,
                                    System.currentTimeMillis(),
                                    isError = true
                                )
                                chatAdapter.notifyItemChanged(currentTypingIndex)
                            }
                        }
                    }
                }
                
                // Chat event - AI response
                event == "chat" -> {
                    val payload = json.optJSONObject("payload") ?: return
                    val state = payload.optString("state", "")
                    val message = payload.optJSONObject("message") ?: return
                    val content = message.optJSONArray("content")
                    
                    // Extract text from content array
                    var responseText = ""
                    if (content != null) {
                        for (i in 0 until content.length()) {
                            val item = content.optJSONObject(i)
                            if (item?.optString("type") == "text") {
                                responseText = item.optString("text", "")
                            }
                        }
                    }
                    
                    // Check if OpenClaw is requesting image capture via [CAPTURE_IMAGE] tag
                    if (state == "final" && responseText.contains("[CAPTURE_IMAGE]")) {
                        android.util.Log.d("OpenClawChat", "OpenClaw requested image capture via [CAPTURE_IMAGE] tag")
                        // Remove the tag from displayed text
                        val displayText = responseText.replace("[CAPTURE_IMAGE]", "").trim()
                        responseText = displayText
                        
                        // Trigger image capture
                        if (glassesManager.isConnected()) {
                            handleOpenClawImageCaptureRequest("capture-tag-${System.currentTimeMillis()}")
                        } else {
                            android.util.Log.w("OpenClawChat", "Cannot capture image - glasses not connected")
                        }
                    }
                    
                    runOnUiThread {
                        if (responseText.isNotEmpty() && currentTypingIndex >= 0 && currentTypingIndex < messages.size) {
                            messages[currentTypingIndex] = ChatMessage(
                                responseText,
                                false,
                                System.currentTimeMillis(),
                                isTyping = state != "final"
                            )
                            chatAdapter.notifyItemChanged(currentTypingIndex)
                            scrollToBottom()
                            
                            // Stream TTS as sentences arrive (without the capture tag)
                            if (autoSpeak) {
                                val ttsText = responseText.replace("[CAPTURE_IMAGE]", "").trim()
                                queueNewSentencesForTts(ttsText)
                            }
                        }
                        
                        if (state == "final") {
                            currentTypingIndex = -1
                        }
                    }
                }
                
                // Agent event (thinking, tool calls)
                event == "agent" -> {
                    val payload = json.optJSONObject("payload") ?: return
                    val agentState = payload.optString("state", "")
                    
                    if (agentState == "thinking") {
                        runOnUiThread {
                            if (currentTypingIndex >= 0 && currentTypingIndex < messages.size) {
                                messages[currentTypingIndex] = ChatMessage(
                                    "Thinking...",
                                    false,
                                    System.currentTimeMillis(),
                                    isTyping = true
                                )
                                chatAdapter.notifyItemChanged(currentTypingIndex)
                            }
                        }
                    }
                    
                    // Check for tool calls - OpenClaw may request image capture
                    val toolCalls = payload.optJSONArray("toolCalls")
                    if (toolCalls != null) {
                        for (i in 0 until toolCalls.length()) {
                            val toolCall = toolCalls.optJSONObject(i)
                            val toolName = toolCall?.optString("name", "") ?: ""
                            val toolId = toolCall?.optString("id", "") ?: ""
                            
                            if (toolName == "capture_image" || toolName == "take_photo" || toolName == "see" || toolName == "look") {
                                android.util.Log.d("OpenClawChat", "OpenClaw requested image capture via tool: $toolName (id: $toolId)")
                                handleOpenClawImageCaptureRequest(toolId)
                            }
                        }
                    }
                }
                
                // Tool use event - alternative format for tool calls
                event == "tool_use" || event == "toolUse" -> {
                    val payload = json.optJSONObject("payload") ?: return
                    val toolName = payload.optString("name", "")
                    val toolId = payload.optString("id", "")
                    
                    if (toolName == "capture_image" || toolName == "take_photo" || toolName == "see" || toolName == "look") {
                        android.util.Log.d("OpenClawChat", "OpenClaw tool_use event for image capture: $toolName (id: $toolId)")
                        handleOpenClawImageCaptureRequest(toolId)
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("OpenClawChat", "Parse error: ${e.message}")
        }
    }
    
    private fun sendConnectRequest() {
        val connectMsg = JSONObject().apply {
            put("type", "req")
            put("id", "connect-${messageIdCounter++}")
            put("method", "connect")
            put("params", JSONObject().apply {
                put("minProtocol", 3)
                put("maxProtocol", 3)
                put("client", JSONObject().apply {
                    put("id", "openclaw-android")
                    put("displayName", "OpenClaw Android")
                    put("version", "1.0.0")
                    put("platform", "android")
                    put("mode", "webchat")
                })
                put("role", "operator")
                put("scopes", JSONArray().apply {
                    put("operator.read")
                    put("operator.write")
                })
                put("auth", JSONObject().apply {
                    put("token", openClawToken)
                })
            })
        }
        openClawWebSocket?.send(connectMsg.toString())
    }
    
    private fun loadSarvamSettings() {
        val prefs = getSharedPreferences("openclaw_config", MODE_PRIVATE)
        
        // Load voice provider selection
        voiceProvider = prefs.getString("voice_provider", "sarvam") ?: "sarvam"
        
        // Sarvam AI settings
        sarvamApiKey = prefs.getString("sarvam_api_key", "") ?: ""
        sarvamVoice = prefs.getString("sarvam_voice", "anushka") ?: "anushka"  // v2 default
        sarvamLanguage = "hi-IN"  // Used for text normalization only
        sarvamPace = prefs.getFloat("sarvam_pace", 1.0f)  // v2 range: 0.3-3.0
        
        // ElevenLabs settings
        elevenLabsApiKey = prefs.getString("elevenlabs_api_key", "") ?: ""
        elevenLabsModel = prefs.getString("elevenlabs_model", "eleven_flash_v2_5") ?: "eleven_flash_v2_5"
        elevenLabsVoice = prefs.getString("elevenlabs_voice", "pNInz6obpgDQGcFmaJgB") ?: "pNInz6obpgDQGcFmaJgB"
        elevenLabsStability = prefs.getFloat("elevenlabs_stability", 0.5f)
        elevenLabsSimilarity = prefs.getFloat("elevenlabs_similarity", 0.75f)
        
        // Load auto image capture setting (default: enabled)
        val previousAutoCapture = autoImageCaptureEnabled
        autoImageCaptureEnabled = prefs.getBoolean("auto_image_capture", true)
        
        // Load background service setting (default: enabled)
        backgroundServiceEnabled = prefs.getBoolean("background_service", true)
        
        // Notify OpenClaw if auto-capture setting changed
        if (isAuthenticated && previousAutoCapture != autoImageCaptureEnabled) {
            notifyOpenClawAutoCaptureChanged()
        }
        
        android.util.Log.d("OpenClawChat", "Loaded voice settings: provider=$voiceProvider, sarvamVoice=$sarvamVoice, elevenLabsVoice=$elevenLabsVoice, autoCapture=$autoImageCaptureEnabled")
    }
    
    override fun onResume() {
        super.onResume()
        loadSarvamSettings()
        // Don't reload OpenClaw settings on resume - it causes reconnection issues
        glassesManager.updateContext(this)
        updateGlassesUI()
        
        // Reconnect only if disconnected AND not already authenticated
        if (!isConnected && !isAuthenticated && openClawWebSocket == null) {
            loadOpenClawSettings()
            connectToOpenClaw()
        }
    }
    
    override fun onPause() {
        super.onPause()
        saveChatHistory()  // Save chat when app goes to background
    }
    
    override fun onDestroy() {
        super.onDestroy()
        saveChatHistory()  // Save chat before destroying
        unregisterScoReceiver()
        cleanupBluetoothSco()
        scope.cancel()
        openClawWebSocket?.close(1000, "App closed")
        stopRecording()
        stopSpeaking()
    }
    
    private fun setupUI() {
        // Handle window insets for status bar and navigation bar
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            
            // Add padding to header for status bar
            binding.header.updatePadding(top = insets.top)
            
            // Add padding to input container for navigation bar
            binding.inputContainer.updatePadding(bottom = insets.bottom + 8)
            
            WindowInsetsCompat.CONSUMED
        }
        
        chatAdapter = ChatAdapter(messages)
        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(this@MainActivity).apply {
                stackFromEnd = true
            }
            adapter = chatAdapter
        }
        
        // Scroll to bottom if we have loaded chat history
        if (messages.isNotEmpty()) {
            binding.recyclerView.post {
                scrollToBottom()
            }
        }
        
        binding.btnSend.setOnClickListener {
            lastInputSource = "Chat"
            sendMessage()
        }
        
        // Hold-to-record: press and hold while speaking, release to send
        binding.btnVoice.setOnTouchListener { _, event ->
            when (event.action) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    startRecording()
                    true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    stopRecording()
                    true
                }
                else -> false
            }
        }
        
        binding.etMessage.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                lastInputSource = "Chat"
                sendMessage()
                true
            } else false
        }
        
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        
        binding.btnToggleTts.setOnClickListener {
            autoSpeak = !autoSpeak
            updateTtsButton()
            toast(if (autoSpeak) "Voice output ON" else "Voice output OFF")
        }
        
        binding.btnStopSpeaking.setOnClickListener {
            stopSpeaking()
        }
        
        binding.btnClear.setOnClickListener {
            clearChatHistory()  // This clears messages, adapter, and saved history
            conversationHistory.clear()
            toast("Chat cleared")
        }
        
        updateTtsButton()
        updateConnectionStatus(false)
    }
    
    // HTTP Chat Completions API call
    private fun updateConnectionStatus(connected: Boolean) {
        binding.btnSend.isEnabled = connected
        binding.btnVoice.isEnabled = connected && ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        
        // Update UI to show connection status
        if (connected) {
            binding.tvListening.visibility = View.GONE
        }
    }
    
    private fun startRecording() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) 
            != PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission required")
            return
        }
        
        stopSpeaking()
        
        // Check if glasses are connected
        val isGlassesConnected = glassesManager.connectionState.value == GlassesManager.ConnectionState.CONNECTED
        
        // CRITICAL: If glasses are connected, we MUST use glasses mic - NO FALLBACK to phone mic
        if (isGlassesConnected) {
            android.util.Log.d("OpenClawChat", "=== GLASSES CONNECTED - MUST USE GLASSES MIC ===")
            
            val scoSuccess = setupBluetoothSco()
            
            if (!scoSuccess) {
                // SCO failed - DO NOT record with phone mic, show error instead
                android.util.Log.e("OpenClawChat", "CRITICAL: Cannot use glasses mic - SCO setup failed!")
                toast("Cannot connect to glasses microphone. Please reconnect glasses.")
                return
            }
            
            android.util.Log.d("OpenClawChat", "✅ Glasses mic ready - proceeding with recording")
            
            // Play beep AFTER SCO is connected - confirms glasses mic is active
            playBeepStart()
        }
        
        val bufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        
        // CRITICAL: When glasses connected, ONLY use VOICE_COMMUNICATION (routes to Bluetooth)
        // When glasses NOT connected, use regular MIC
        val audioSource = if (isGlassesConnected) {
            android.util.Log.d("OpenClawChat", "Using VOICE_COMMUNICATION audio source - GLASSES MIC ONLY")
            MediaRecorder.AudioSource.VOICE_COMMUNICATION
        } else {
            android.util.Log.d("OpenClawChat", "Using default MIC audio source (no glasses)")
            MediaRecorder.AudioSource.MIC
        }
        
        try {
            audioRecord = AudioRecord(
                audioSource,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize * 2
            )
            
            // CRITICAL: If glasses connected, explicitly set preferred device to Bluetooth
            if (isGlassesConnected && bluetoothAudioDevice != null) {
                val success = audioRecord?.setPreferredDevice(bluetoothAudioDevice)
                android.util.Log.d("OpenClawChat", "Set preferred device to Bluetooth: $success")
                
                if (success != true) {
                    android.util.Log.w("OpenClawChat", "Failed to set preferred device, but SCO should still route to Bluetooth")
                }
            }
            
            audioBuffer.clear()
            streamingTranscript.clear()
            audioRecord?.startRecording()
            isRecording = true
            
            // Log which device is actually being used
            val routedDevice = audioRecord?.routedDevice
            android.util.Log.d("OpenClawChat", "AudioRecord routed to: ${routedDevice?.productName} (type: ${routedDevice?.type})")
            
            binding.btnVoice.setImageResource(R.drawable.ic_mic_active)
            binding.tvListening.visibility = View.VISIBLE
            binding.tvListening.text = if (isGlassesConnected) "🎤 Listening (Glasses)..." else "🎤 Listening..."
            
            if (useStreamingSTT && sarvamApiKey.isNotEmpty()) {
                // Start streaming STT WebSocket
                startStreamingSTT()
                
                recordingJob = scope.launch(Dispatchers.IO) {
                    // Use smaller chunks for lower latency streaming
                    // 100ms of audio at 16kHz 16-bit mono = 3200 bytes
                    val streamingChunkSize = 3200
                    val buffer = ByteArray(streamingChunkSize)
                    val maxBufferSize = SAMPLE_RATE * 2 * 60 // Max 60 seconds
                    var totalBufferSize = 0
                    
                    try {
                        while (isRecording && isActive) {
                            val recorder = audioRecord ?: break
                            val read = try {
                                recorder.read(buffer, 0, buffer.size)
                            } catch (e: Exception) {
                                android.util.Log.w("OpenClawChat", "AudioRecord read error: ${e.message}")
                                break
                            }
                            
                            if (read > 0) {
                                // Check buffer limit
                                if (totalBufferSize + read > maxBufferSize) {
                                    android.util.Log.w("OpenClawChat", "Audio buffer limit reached, stopping recording")
                                    break
                                }
                                val chunk = buffer.copyOf(read)
                                audioBuffer.add(chunk)
                                totalBufferSize += read
                                // Send audio chunk to WebSocket immediately for ultra-low latency
                                sendAudioChunkToSTT(chunk)
                            } else if (read < 0) {
                                android.util.Log.w("OpenClawChat", "AudioRecord read returned error: $read")
                                break
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("OpenClawChat", "Recording loop error: ${e.message}")
                    }
                }
            } else {
                // Fallback to batch STT
                recordingJob = scope.launch(Dispatchers.IO) {
                    val buffer = ByteArray(bufferSize)
                    val maxBufferSize = SAMPLE_RATE * 2 * 60 // Max 60 seconds
                    var totalBufferSize = 0
                    
                    try {
                        while (isRecording && isActive) {
                            val recorder = audioRecord ?: break
                            val read = try {
                                recorder.read(buffer, 0, buffer.size)
                            } catch (e: Exception) {
                                android.util.Log.w("OpenClawChat", "AudioRecord read error: ${e.message}")
                                break
                            }
                            
                            if (read > 0) {
                                // Check if we're approaching memory limit
                                if (totalBufferSize + read > maxBufferSize) {
                                    android.util.Log.w("OpenClawChat", "Audio buffer limit reached, stopping recording")
                                    break
                                }
                                audioBuffer.add(buffer.copyOf(read))
                                totalBufferSize += read
                            } else if (read < 0) {
                                android.util.Log.w("OpenClawChat", "AudioRecord read returned error: $read")
                                break
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("OpenClawChat", "Recording loop error: ${e.message}")
                    }
                }
            }
        } catch (e: SecurityException) {
            toast("Microphone permission denied")
        }
    }
    
    // ==================== Streaming STT WebSocket ====================
    
    // Track the current utterance transcript (resets on END_SPEECH)
    private val currentUtterance = StringBuilder()
    // Track all finalized utterances (accumulated across pauses)
    private val finalizedTranscripts = mutableListOf<String>()
    // Track when last speech was detected for auto-stop
    private var lastSpeechTimestamp = 0L
    private var speechDetected = false
    
    // Adaptive VAD - noise floor calibration
    private var noiseFloorRMS = 500.0  // Initial estimate, will be calibrated
    private var isCalibrating = false
    private val calibrationSamples = mutableListOf<Double>()
    private var speechThresholdMultiplier = 2.5  // Speech must be 2.5x above noise floor
    
    private fun startStreamingSTT() {
        // Route to the selected voice provider
        android.util.Log.d("OpenClawChat", "Starting STT with provider: $voiceProvider")
        
        if (voiceProvider == "elevenlabs") {
            startElevenLabsStreamingSTT()
        } else {
            startSarvamStreamingSTT()
        }
    }
    
    private fun startSarvamStreamingSTT() {
        if (sarvamApiKey.isEmpty()) return
        
        isStreamingSTT = true
        streamingTranscript.clear()
        currentUtterance.clear()
        finalizedTranscripts.clear()
        speechDetected = false
        lastSpeechTimestamp = System.currentTimeMillis()
        
        // Build WebSocket URL with query parameters
        val wsUrl = "wss://api.sarvam.ai/speech-to-text/ws" +
            "?model=saaras:v3" +
            "&mode=codemix" +
            "&language-code=unknown" +
            "&sample_rate=16000" +
            "&input_audio_codec=pcm_s16le" +
            "&high_vad_sensitivity=true" +
            "&vad_signals=true" +
            "&flush_signal=true"
        
        android.util.Log.d("OpenClawChat", "Starting Sarvam STT: $wsUrl")
        
        val request = Request.Builder()
            .url(wsUrl)
            .addHeader("Api-Subscription-Key", sarvamApiKey)
            .build()
        
        sttWebSocket = sarvamClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                android.util.Log.d("OpenClawChat", "Sarvam STT WebSocket opened")
                isStreamingSTT = true
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                android.util.Log.d("OpenClawChat", "Sarvam STT message: $text")
                try {
                    val json = JSONObject(text)
                    val type = json.optString("type", "")
                    
                    when (type) {
                        "data" -> {
                            val data = json.optJSONObject("data")
                            val transcript = data?.optString("transcript", "") ?: ""
                            val languageCode = data?.optString("language_code", "")
                            
                            if (transcript.isNotEmpty()) {
                                speechDetected = true
                                lastSpeechTimestamp = System.currentTimeMillis()
                                
                                currentUtterance.clear()
                                currentUtterance.append(transcript)
                                
                                if (!languageCode.isNullOrEmpty()) {
                                    detectedLanguage = languageCode
                                }
                                
                                val fullTranscript = buildFullTranscript()
                                streamingTranscript.clear()
                                streamingTranscript.append(fullTranscript)
                                
                                runOnUiThread {
                                    binding.tvListening.text = "🎤 $fullTranscript"
                                }
                            }
                        }
                        "events" -> {
                            val data = json.optJSONObject("data")
                            val signalType = data?.optString("signal_type", "")
                            android.util.Log.d("OpenClawChat", "Sarvam STT event: $signalType")
                            
                            when (signalType) {
                                "START_SPEECH" -> {
                                    speechDetected = true
                                    lastSpeechTimestamp = System.currentTimeMillis()
                                }
                                "END_SPEECH" -> {
                                    if (currentUtterance.isNotEmpty()) {
                                        finalizedTranscripts.add(currentUtterance.toString())
                                        currentUtterance.clear()
                                    }
                                    lastSpeechTimestamp = System.currentTimeMillis()
                                }
                            }
                        }
                        "error" -> {
                            val data = json.optJSONObject("data")
                            val error = data?.optString("error", "Unknown error")
                            android.util.Log.e("OpenClawChat", "Sarvam STT error: $error")
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("OpenClawChat", "Sarvam STT parse error: ${e.message}")
                }
            }
            
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                android.util.Log.e("OpenClawChat", "Sarvam STT WebSocket error: ${t.message}")
                isStreamingSTT = false
            }
            
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                android.util.Log.d("OpenClawChat", "Sarvam STT WebSocket closed: $reason")
                isStreamingSTT = false
            }
        })
    }
    
    private fun startElevenLabsStreamingSTT() {
        if (elevenLabsApiKey.isEmpty()) {
            android.util.Log.w("OpenClawChat", "ElevenLabs API key not set, cannot start STT")
            return
        }
        
        isStreamingSTT = true
        streamingTranscript.clear()
        currentUtterance.clear()
        finalizedTranscripts.clear()
        speechDetected = false
        lastSpeechTimestamp = System.currentTimeMillis()
        
        // ElevenLabs Scribe v2 Realtime STT WebSocket
        // Based on official docs: https://elevenlabs.io/docs/api-reference/speech-to-text/v-1-speech-to-text-realtime
        // - audio_format: pcm_16000 (16kHz PCM 16-bit)
        // - NO language_code: let it auto-detect the language (supports 90+ languages)
        // - include_language_detection: true to get detected language in response
        // - commit_strategy: "vad" for voice activity detection auto-commit
        val wsUrl = "wss://api.elevenlabs.io/v1/speech-to-text/realtime" +
            "?model_id=scribe_v2_realtime" +
            "&audio_format=pcm_16000" +
            "&include_language_detection=true" +
            "&commit_strategy=vad" +
            "&vad_silence_threshold_secs=1.0" +
            "&vad_threshold=0.5" +
            "&min_speech_duration_ms=250" +
            "&min_silence_duration_ms=300"
        
        android.util.Log.d("OpenClawChat", "Starting ElevenLabs STT: $wsUrl")
        
        val request = Request.Builder()
            .url(wsUrl)
            .addHeader("xi-api-key", elevenLabsApiKey)
            .build()
        
        sttWebSocket = sarvamClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                android.util.Log.d("OpenClawChat", "ElevenLabs STT WebSocket opened")
                isStreamingSTT = true
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                android.util.Log.d("OpenClawChat", "ElevenLabs STT message: $text")
                try {
                    val json = JSONObject(text)
                    val messageType = json.optString("message_type", "")
                    
                    when (messageType) {
                        "session_started" -> {
                            val config = json.optJSONObject("config")
                            android.util.Log.d("OpenClawChat", "ElevenLabs STT session started, config: $config")
                        }
                        "partial_transcript" -> {
                            val transcript = json.optString("text", "")
                            if (transcript.isNotEmpty()) {
                                speechDetected = true
                                lastSpeechTimestamp = System.currentTimeMillis()
                                
                                currentUtterance.clear()
                                currentUtterance.append(transcript)
                                
                                val fullTranscript = buildFullTranscript()
                                streamingTranscript.clear()
                                streamingTranscript.append(fullTranscript)
                                
                                runOnUiThread {
                                    binding.tvListening.text = "🎤 $fullTranscript"
                                }
                            }
                        }
                        "committed_transcript" -> {
                            val transcript = json.optString("text", "")
                            if (transcript.isNotEmpty()) {
                                speechDetected = true
                                lastSpeechTimestamp = System.currentTimeMillis()
                                
                                // Finalize this transcript
                                finalizedTranscripts.add(transcript)
                                currentUtterance.clear()
                                
                                val fullTranscript = buildFullTranscript()
                                streamingTranscript.clear()
                                streamingTranscript.append(fullTranscript)
                                
                                runOnUiThread {
                                    binding.tvListening.text = "🎤 $fullTranscript"
                                }
                                
                                android.util.Log.d("OpenClawChat", "ElevenLabs STT committed: $transcript")
                            }
                        }
                        "committed_transcript_with_timestamps" -> {
                            val transcript = json.optString("text", "")
                            if (transcript.isNotEmpty()) {
                                speechDetected = true
                                lastSpeechTimestamp = System.currentTimeMillis()
                                
                                finalizedTranscripts.add(transcript)
                                currentUtterance.clear()
                                
                                val fullTranscript = buildFullTranscript()
                                streamingTranscript.clear()
                                streamingTranscript.append(fullTranscript)
                                
                                runOnUiThread {
                                    binding.tvListening.text = "🎤 $fullTranscript"
                                }
                                
                                android.util.Log.d("OpenClawChat", "ElevenLabs STT committed with timestamps: $transcript")
                            }
                        }
                        "error", "auth_error", "quota_exceeded", "rate_limited", 
                        "input_error", "transcriber_error", "commit_throttled" -> {
                            val error = json.optString("error", "Unknown error")
                            android.util.Log.e("OpenClawChat", "ElevenLabs STT error: $messageType - $error")
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("OpenClawChat", "ElevenLabs STT parse error: ${e.message}")
                }
            }
            
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                android.util.Log.e("OpenClawChat", "ElevenLabs STT WebSocket error: ${t.message}")
                isStreamingSTT = false
            }
            
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                android.util.Log.d("OpenClawChat", "ElevenLabs STT WebSocket closed: $reason")
                isStreamingSTT = false
            }
        })
    }
    
    private fun buildFullTranscript(): String {
        val parts = mutableListOf<String>()
        
        // Add all finalized utterances
        parts.addAll(finalizedTranscripts)
        
        // Add current utterance if any
        if (currentUtterance.isNotEmpty()) {
            parts.add(currentUtterance.toString())
        }
        
        // Join with space
        return parts.joinToString(" ").trim()
    }
    
    private fun sendAudioChunkToSTT(audioData: ByteArray) {
        if (!isStreamingSTT || sttWebSocket == null) return
        
        try {
            val audioBase64 = Base64.encodeToString(audioData, Base64.NO_WRAP)
            
            // Different message format for each provider
            val message = if (voiceProvider == "elevenlabs") {
                // ElevenLabs format: input_audio_chunk
                JSONObject().apply {
                    put("message_type", "input_audio_chunk")
                    put("audio_base_64", audioBase64)
                    put("commit", false)  // VAD will handle commits
                    put("sample_rate", 16000)
                }
            } else {
                // Sarvam format
                JSONObject().apply {
                    put("audio", JSONObject().apply {
                        put("data", audioBase64)
                        put("sample_rate", "16000")
                        put("encoding", "audio/wav")
                    })
                }
            }
            
            val sent = sttWebSocket?.send(message.toString()) ?: false
            if (!sent) {
                android.util.Log.w("OpenClawChat", "Failed to send audio chunk - WebSocket may be closed")
            }
        } catch (e: Exception) {
            android.util.Log.e("OpenClawChat", "Error sending audio chunk: ${e.message}")
        }
    }
    
    private fun stopStreamingSTT(): String {
        // Finalize any remaining current utterance
        if (currentUtterance.isNotEmpty()) {
            finalizedTranscripts.add(currentUtterance.toString())
            currentUtterance.clear()
        }
        
        // Build the full accumulated transcript
        val fullTranscript = buildFullTranscript()
        
        if (sttWebSocket != null) {
            try {
                // Different flush/commit message for each provider
                if (voiceProvider == "elevenlabs") {
                    // ElevenLabs: send a final chunk with commit=true
                    val commitMessage = JSONObject().apply {
                        put("message_type", "input_audio_chunk")
                        put("audio_base_64", "")
                        put("commit", true)
                        put("sample_rate", 16000)
                    }
                    sttWebSocket?.send(commitMessage.toString())
                } else {
                    // Sarvam: send flush signal
                    val flushMessage = JSONObject().apply {
                        put("type", "flush")
                    }
                    sttWebSocket?.send(flushMessage.toString())
                }
                
                // Give it a moment to process
                Thread.sleep(200)
            } catch (e: Exception) {
                android.util.Log.e("OpenClawChat", "Error sending flush/commit: ${e.message}")
            }
            
            sttWebSocket?.close(1000, "Recording complete")
            sttWebSocket = null
        }
        isStreamingSTT = false
        
        // Clear for next recording
        finalizedTranscripts.clear()
        currentUtterance.clear()
        
        return fullTranscript
    }
    
    private fun stopRecording() {
        if (!isRecording) return
        
        isRecording = false
        lastRecordingEndTime = System.currentTimeMillis()  // Set cooldown timer
        
        android.util.Log.d("OpenClawChat", "Stopping recording, setting cooldown timer")
        
        // Cancel recording job first and wait for it to finish
        scope.launch {
            // Cancel the recording job and wait for it to complete
            recordingJob?.cancelAndJoin()
            recordingJob = null
            
            // Now it's safe to stop and release the AudioRecord
            withContext(Dispatchers.Main) {
                try {
                    audioRecord?.stop()
                } catch (e: Exception) {
                    android.util.Log.w("OpenClawChat", "Error stopping AudioRecord: ${e.message}")
                }
                try {
                    audioRecord?.release()
                } catch (e: Exception) {
                    android.util.Log.w("OpenClawChat", "Error releasing AudioRecord: ${e.message}")
                }
                audioRecord = null
                
                // Cleanup Bluetooth SCO after recording stops
                cleanupBluetoothSco()
                
                binding.btnVoice.setImageResource(R.drawable.ic_mic)
                binding.tvListening.text = "Processing..."
            }
            
            // Check if we have enough audio data (at least 0.5 second worth)
            val totalBytes = audioBuffer.sumOf { it.size }
            val minBytesRequired = SAMPLE_RATE * 2 / 2  // 0.5 seconds of audio (16-bit mono)
            
            android.util.Log.d("OpenClawChat", "Audio buffer size: $totalBytes bytes, min required: $minBytesRequired")
            
            if (totalBytes >= minBytesRequired) {
                try {
                    // Get transcript - either from streaming or batch
                    val transcript = if (useStreamingSTT && isStreamingSTT) {
                        stopStreamingSTT()
                    } else {
                        sendToSarvamSTT()
                    }
                    
                    withContext(Dispatchers.Main) {
                        binding.tvListening.visibility = View.GONE
                        
                        if (transcript.isNotEmpty()) {
                            binding.etMessage.setText(transcript)
                            // Keep "Glasses" if it was set, otherwise use "Voice"
                            if (lastInputSource != "Glasses") {
                                lastInputSource = "Voice"
                            }
                            sendMessage()
                        } else {
                            toast("Could not recognize speech")
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.e("OpenClawChat", "STT error: ${e.message}", e)
                    withContext(Dispatchers.Main) {
                        binding.tvListening.visibility = View.GONE
                        toast("Speech recognition error: ${e.message}")
                    }
                }
            } else {
                // Stop streaming STT if it was running
                if (useStreamingSTT) {
                    stopStreamingSTT()
                }
                withContext(Dispatchers.Main) {
                    binding.tvListening.visibility = View.GONE
                    toast("Please hold longer while speaking")
                }
            }
        }
    }
    
    // Bluetooth SCO setup for glasses microphone - CRITICAL for glasses-only mic
    private fun setupBluetoothSco(): Boolean {
        val am = audioManager ?: return false
        
        if (isScoSetupInProgress) {
            android.util.Log.d("OpenClawChat", "SCO setup already in progress")
            return isScoConnected
        }
        
        isScoSetupInProgress = true
        
        try {
            android.util.Log.d("OpenClawChat", "=== SETTING UP BLUETOOTH SCO FOR GLASSES MIC ===")
            
            // Find Bluetooth audio input device
            bluetoothAudioDevice = findBluetoothInputDevice(am)
            if (bluetoothAudioDevice != null) {
                android.util.Log.d("OpenClawChat", "Found Bluetooth input device: ${bluetoothAudioDevice?.productName}")
            } else {
                android.util.Log.w("OpenClawChat", "No Bluetooth input device found!")
            }
            
            // Save previous audio mode
            previousAudioMode = am.mode
            
            // CRITICAL: Set MODE_IN_COMMUNICATION before starting SCO
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            android.util.Log.d("OpenClawChat", "Set audio mode to MODE_IN_COMMUNICATION")
            
            // Check if Bluetooth SCO is available
            if (!am.isBluetoothScoAvailableOffCall) {
                android.util.Log.e("OpenClawChat", "CRITICAL: Bluetooth SCO not available off call!")
                isScoSetupInProgress = false
                return false
            }
            
            android.util.Log.d("OpenClawChat", "Bluetooth SCO available off call: true")
            
            // Check if already connected
            if (am.isBluetoothScoOn) {
                android.util.Log.d("OpenClawChat", "Bluetooth SCO already ON - glasses mic ready!")
                isScoConnected = true
                isScoSetupInProgress = false
                return true
            }
            
            // Start Bluetooth SCO
            android.util.Log.d("OpenClawChat", "Starting Bluetooth SCO connection...")
            am.startBluetoothSco()
            
            // Wait for SCO to connect (up to 3 seconds - critical operation)
            val startTime = System.currentTimeMillis()
            val timeout = 3000L
            while (System.currentTimeMillis() - startTime < timeout) {
                if (am.isBluetoothScoOn) {
                    val elapsed = System.currentTimeMillis() - startTime
                    android.util.Log.d("OpenClawChat", "✅ Bluetooth SCO CONNECTED after ${elapsed}ms - GLASSES MIC ACTIVE!")
                    isScoConnected = true
                    isScoSetupInProgress = false
                    return true
                }
                Thread.sleep(50)
            }
            
            // SCO connection failed
            android.util.Log.e("OpenClawChat", "❌ CRITICAL: Bluetooth SCO connection TIMEOUT after ${timeout}ms!")
            isScoConnected = false
            isScoSetupInProgress = false
            return false
            
        } catch (e: Exception) {
            android.util.Log.e("OpenClawChat", "Error setting up Bluetooth SCO: ${e.message}")
            isScoSetupInProgress = false
            return false
        }
    }
    
    private fun findBluetoothInputDevice(am: AudioManager): android.media.AudioDeviceInfo? {
        val devices = am.getDevices(AudioManager.GET_DEVICES_INPUTS)
        android.util.Log.d("OpenClawChat", "Available input devices: ${devices.size}")
        
        for (device in devices) {
            android.util.Log.d("OpenClawChat", "  - ${device.productName} (type: ${device.type})")
            
            // Look for Bluetooth SCO or BLE headset
            if (device.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                device.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET) {
                android.util.Log.d("OpenClawChat", "✅ Found Bluetooth input device: ${device.productName}")
                return device
            }
        }
        
        android.util.Log.w("OpenClawChat", "No Bluetooth SCO/BLE input device found in device list")
        return null
    }
    
    private fun cleanupBluetoothSco() {
        val am = audioManager ?: return
        
        try {
            android.util.Log.d("OpenClawChat", "=== CLEANING UP BLUETOOTH SCO ===")
            
            // Stop Bluetooth SCO
            if (am.isBluetoothScoOn) {
                android.util.Log.d("OpenClawChat", "Stopping Bluetooth SCO")
                am.stopBluetoothSco()
            }
            
            // Restore previous audio mode
            am.mode = previousAudioMode
            android.util.Log.d("OpenClawChat", "Restored audio mode to $previousAudioMode")
            
            isScoConnected = false
            bluetoothAudioDevice = null
        } catch (e: Exception) {
            android.util.Log.e("OpenClawChat", "Error cleaning up Bluetooth SCO: ${e.message}")
        }
    }
    
    private fun registerScoReceiver() {
        if (scoReceiverRegistered) return
        
        try {
            val filter = IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED)
            registerReceiver(scoStateReceiver, filter)
            scoReceiverRegistered = true
            android.util.Log.d("OpenClawChat", "SCO state receiver registered")
        } catch (e: Exception) {
            android.util.Log.e("OpenClawChat", "Error registering SCO receiver: ${e.message}")
        }
    }
    
    private fun unregisterScoReceiver() {
        if (!scoReceiverRegistered) return
        
        try {
            unregisterReceiver(scoStateReceiver)
            scoReceiverRegistered = false
            android.util.Log.d("OpenClawChat", "SCO state receiver unregistered")
        } catch (e: Exception) {
            android.util.Log.w("OpenClawChat", "Error unregistering SCO receiver: ${e.message}")
        }
    }
    
    // Recording triggered by glasses AI button (single tap, not hold)
    // Uses PEAK-DROP voice activity detection to auto-stop when user stops speaking
    // Works reliably even with background noise by detecting when audio DROPS from speech level
    private var glassesRecordingJob: Job? = null
    private var isGlassesRecording = false
    
    private fun startRecordingFromGlasses() {
        if (isRecording || isGlassesRecording) {
            android.util.Log.d("OpenClawChat", "Already recording, ignoring glasses trigger")
            return
        }
        
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) 
            != PackageManager.PERMISSION_GRANTED) {
            toast("Microphone permission required")
            return
        }
        
        android.util.Log.d("OpenClawChat", "Starting voice recording from glasses with PEAK-DROP VAD")
        
        isGlassesRecording = true
        speechDetected = false
        
        // Start the regular recording (beep will play after SCO connects)
        startRecording()
        
        // Auto-stop with PEAK-DROP VAD
        // This detects when audio level DROPS significantly from a peak (speech ended)
        glassesRecordingJob = scope.launch {
            val maxRecordingTime = 60000L  // 60 seconds max (increased for longer sentences)
            val minSpeechDuration = 500L   // Minimum speech duration to consider valid
            val silenceTimeout = 2500L     // 2.5 seconds of silence = speech ended (increased from 1.2s)
            val startTime = System.currentTimeMillis()
            
            // Track audio levels
            var peakRms = 0.0              // Highest RMS seen (speech level)
            var baselineRms = 0.0          // Running baseline (background level)
            var speechStartTime = 0L       // When speech started
            var dropStartTime = 0L         // When audio started dropping
            var inSpeech = false           // Currently in speech segment
            
            // Smoothing window for stable detection
            val rmsWindow = mutableListOf<Double>()
            val windowSize = 3
            
            // Initial delay to let audio buffer fill
            delay(200)
            
            withContext(Dispatchers.Main) {
                toast("Listening... speak now")
            }
            
            android.util.Log.d("OpenClawChat", "VAD: Starting peak-drop detection")
            
            // Establish initial baseline from first few samples
            repeat(5) {
                delay(50)
                val audio = audioBuffer.lastOrNull()
                if (audio != null) {
                    val rms = calculateRMS(audio)
                    baselineRms = if (baselineRms == 0.0) rms else (baselineRms * 0.7 + rms * 0.3)
                }
            }
            android.util.Log.d("OpenClawChat", "VAD: Initial baseline RMS: $baselineRms")
            
            while (isRecording && isGlassesRecording) {
                delay(80)  // ~12 checks per second
                
                val currentTime = System.currentTimeMillis()
                val elapsedTime = currentTime - startTime
                
                // Check max recording time
                if (elapsedTime > maxRecordingTime) {
                    android.util.Log.d("OpenClawChat", "VAD: Max recording time reached")
                    break
                }
                
                val recentAudio = audioBuffer.lastOrNull() ?: continue
                val currentRms = calculateRMS(recentAudio)
                
                // Add to smoothing window
                rmsWindow.add(currentRms)
                if (rmsWindow.size > windowSize) rmsWindow.removeAt(0)
                val smoothedRms = rmsWindow.average()
                
                // Dynamic threshold: speech is when audio is significantly above baseline
                val speechThreshold = baselineRms * 2.0 + 100  // 2x baseline + minimum
                
                // Detect speech start: audio rises significantly above baseline
                if (smoothedRms > speechThreshold && smoothedRms > peakRms * 0.7) {
                    if (!inSpeech) {
                        inSpeech = true
                        speechStartTime = currentTime
                        android.util.Log.d("OpenClawChat", "VAD: Speech START - RMS: $smoothedRms, threshold: $speechThreshold")
                    }
                    
                    // Update peak if this is louder
                    if (smoothedRms > peakRms) {
                        peakRms = smoothedRms
                    }
                    
                    speechDetected = true
                    lastSpeechTimestamp = currentTime
                    dropStartTime = 0  // Reset drop timer
                }
                // Detect speech end: audio drops significantly from peak
                else if (inSpeech && speechDetected) {
                    // Calculate how much audio has dropped from peak
                    val dropRatio = smoothedRms / peakRms
                    
                    // Audio has dropped to less than 25% of peak = likely speech ended
                    // (Changed from 40% to 25% to be less aggressive)
                    if (dropRatio < 0.25 || smoothedRms < baselineRms * 1.2) {
                        if (dropStartTime == 0L) {
                            dropStartTime = currentTime
                            android.util.Log.d("OpenClawChat", "VAD: Drop detected - RMS: $smoothedRms, peak: $peakRms, ratio: $dropRatio")
                        }
                        
                        val dropDuration = currentTime - dropStartTime
                        val speechDuration = currentTime - speechStartTime
                        
                        // Stop if drop persists AND we had meaningful speech
                        if (dropDuration > silenceTimeout && speechDuration > minSpeechDuration) {
                            android.util.Log.d("OpenClawChat", "VAD: Speech ENDED - drop lasted ${dropDuration}ms, speech was ${speechDuration}ms")
                            break
                        }
                    } else {
                        // Audio recovered - might be continuing speech or new utterance
                        if (dropStartTime != 0L) {
                            android.util.Log.d("OpenClawChat", "VAD: Audio recovered, resetting drop timer")
                        }
                        dropStartTime = 0
                        
                        // Update peak if audio is still high
                        if (smoothedRms > peakRms * 0.8) {
                            peakRms = maxOf(peakRms, smoothedRms)
                            lastSpeechTimestamp = currentTime
                        }
                    }
                }
                
                // Slowly adapt baseline during silence (not during speech)
                if (!inSpeech || (dropStartTime != 0L && currentTime - dropStartTime > 500)) {
                    baselineRms = baselineRms * 0.95 + smoothedRms * 0.05
                }
                
                // Fallback: if we detected speech but nothing for 4 seconds, stop
                if (speechDetected) {
                    val timeSinceLastSpeech = currentTime - lastSpeechTimestamp
                    if (timeSinceLastSpeech > 4000) {
                        android.util.Log.d("OpenClawChat", "VAD: Fallback timeout - no speech for ${timeSinceLastSpeech}ms")
                        break
                    }
                }
                
                // Also check STT transcript - if we got text, that's definitive speech
                if (useStreamingSTT && streamingTranscript.isNotEmpty()) {
                    speechDetected = true
                    lastSpeechTimestamp = currentTime
                    if (!inSpeech) {
                        inSpeech = true
                        speechStartTime = currentTime
                        peakRms = maxOf(peakRms, smoothedRms)
                    }
                }
            }
            
            withContext(Dispatchers.Main) {
                if (isGlassesRecording) {
                    isGlassesRecording = false
                    lastInputSource = "Glasses"  // Mark as glasses input for beep sound
                    stopRecording()
                }
            }
        }
    }
    
    private fun calculateRMS(audioData: ByteArray): Double {
        if (audioData.size < 2) return 0.0
        
        var sum = 0.0
        var count = 0
        for (i in 0 until audioData.size - 1 step 2) {
            // Proper signed 16-bit little-endian conversion
            val low = audioData[i].toInt() and 0xFF
            val high = audioData[i + 1].toInt()  // Keep sign for high byte
            val sample = (high shl 8) or low  // This gives signed 16-bit value
            sum += sample.toDouble() * sample.toDouble()
            count++
        }
        
        return if (count > 0) kotlin.math.sqrt(sum / count) else 0.0
    }
    
    private suspend fun sendToSarvamSTT(): String {
        return withContext(Dispatchers.IO) {
            // Efficiently combine audio chunks without creating intermediate lists
            val totalSize = audioBuffer.sumOf { it.size }
            
            // Limit audio to ~60 seconds max (16kHz * 2 bytes * 60 sec = 1.92MB)
            val maxAudioSize = SAMPLE_RATE * 2 * 60
            val audioData = if (totalSize > maxAudioSize) {
                android.util.Log.w("OpenClawChat", "Audio too long ($totalSize bytes), truncating to $maxAudioSize")
                ByteArray(maxAudioSize).also { result ->
                    var offset = 0
                    for (chunk in audioBuffer) {
                        val copyLen = minOf(chunk.size, maxAudioSize - offset)
                        if (copyLen <= 0) break
                        System.arraycopy(chunk, 0, result, offset, copyLen)
                        offset += copyLen
                    }
                }
            } else {
                ByteArray(totalSize).also { result ->
                    var offset = 0
                    for (chunk in audioBuffer) {
                        System.arraycopy(chunk, 0, result, offset, chunk.size)
                        offset += chunk.size
                    }
                }
            }
            
            val wavFile = createWavFile(audioData)
            
            try {
                val requestBody = MultipartBody.Builder()
                    .setType(MultipartBody.FORM)
                    .addFormDataPart("model", "saaras:v3")
                    .addFormDataPart("with_timestamps", "false")
                    .addFormDataPart(
                        "file", "audio.wav",
                        wavFile.readBytes().toRequestBody("audio/wav".toMediaType())
                    )
                    .build()
                
                if (sarvamApiKey.isEmpty()) {
                    throw Exception("Sarvam API key not set. Go to Settings to add your API key.")
                }
                
                val request = Request.Builder()
                    .url("https://api.sarvam.ai/speech-to-text")
                    .addHeader("api-subscription-key", sarvamApiKey)
                    .post(requestBody)
                    .build()
                
                val response = sarvamClient.newCall(request).execute()
                
                if (response.isSuccessful) {
                    val responseBody = response.body?.string()
                    android.util.Log.d("OpenClawChat", "STT response: $responseBody")
                    val json = JSONObject(responseBody ?: "{}")
                    detectedLanguage = json.optString("language_code", "hi-IN")
                    val transcript = json.optString("transcript", "")
                    android.util.Log.d("OpenClawChat", "Transcript: '$transcript', Language: $detectedLanguage")
                    transcript
                } else {
                    val errorBody = response.body?.string()
                    android.util.Log.e("OpenClawChat", "STT error: ${response.code}, body: $errorBody")
                    ""
                }
            } finally {
                wavFile.delete()
                // Clear audio buffer to free memory
                audioBuffer.clear()
            }
        }
    }
    
    private fun createWavFile(audioData: ByteArray): File {
        val wavFile = File(cacheDir, "recording_${System.currentTimeMillis()}.wav")
        FileOutputStream(wavFile).use { out ->
            val totalDataLen = audioData.size + 36
            val byteRate = SAMPLE_RATE * 2
            
            out.write("RIFF".toByteArray())
            out.write(intToByteArray(totalDataLen))
            out.write("WAVE".toByteArray())
            out.write("fmt ".toByteArray())
            out.write(intToByteArray(16))
            out.write(shortToByteArray(1))
            out.write(shortToByteArray(1))
            out.write(intToByteArray(SAMPLE_RATE))
            out.write(intToByteArray(byteRate))
            out.write(shortToByteArray(2))
            out.write(shortToByteArray(16))
            out.write("data".toByteArray())
            out.write(intToByteArray(audioData.size))
            out.write(audioData)
        }
        return wavFile
    }
    
    private fun intToByteArray(value: Int): ByteArray {
        return byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte(),
            ((value shr 16) and 0xFF).toByte(),
            ((value shr 24) and 0xFF).toByte()
        )
    }
    
    private fun shortToByteArray(value: Int): ByteArray {
        return byteArrayOf(
            (value and 0xFF).toByte(),
            ((value shr 8) and 0xFF).toByte()
        )
    }
    
    private fun sendMessage() {
        val text = binding.etMessage.text.toString().trim()
        if (text.isEmpty()) return
        
        if (!isAuthenticated) {
            toast("Not connected to OpenClaw. Please wait...")
            return
        }
        
        // Auto-capture image if glasses connected and user asks a vision-related question
        // Only if auto-capture is enabled in settings
        if (autoImageCaptureEnabled && pendingImageData == null && glassesManager.isConnected() && isVisionQuery(text)) {
            android.util.Log.d("OpenClawChat", "Vision query detected, auto-capturing from glasses (autoCapture=ON)")
            binding.etMessage.setText(text)  // Keep the text for after capture
            captureImageForQuery(text)
            return
        }
        
        binding.etMessage.setText("")
        
        // Check if we have a pending image
        val hasImage = pendingImageData != null
        val imageData = pendingImageData
        
        // Build the message with source prefix
        val prefixedText = if (hasImage) {
            "[Android:$lastInputSource:IMAGE] $text"
        } else {
            "[Android:$lastInputSource] $text"
        }
        
        // Show user message with image (if present)
        val displayText = if (hasImage) "📷 $text" else text
        val userMessage = ChatMessage(
            text = displayText, 
            isUser = true, 
            timestamp = System.currentTimeMillis(),
            imageData = imageData  // Include image data for display in chat
        )
        messages.add(userMessage)
        chatAdapter.notifyItemInserted(messages.size - 1)
        scrollToBottom()
        
        // Play beep sound to indicate message sent (only for glasses input)
        if (lastInputSource == "Glasses") {
            playBeepSent()
        }
        
        // Show typing indicator
        val typingMessage = ChatMessage("...", false, System.currentTimeMillis(), isTyping = true)
        messages.add(typingMessage)
        currentTypingIndex = messages.size - 1
        chatAdapter.notifyItemInserted(currentTypingIndex)
        scrollToBottom()
        
        // Clear TTS tracking for new response
        queuedSentences.clear()
        
        // Build params for chat.send
        val params = JSONObject().apply {
            put("sessionKey", "agent:main:main")
            put("message", prefixedText)
            put("idempotencyKey", UUID.randomUUID().toString())
            
            // Add attachments array if we have an image
            // OpenClaw chat.send supports: { type?, mimeType, fileName?, content (base64) }
            if (hasImage && imageData != null) {
                val base64Image = Base64.encodeToString(imageData, Base64.NO_WRAP)
                android.util.Log.d("OpenClawChat", "Adding image attachment (${imageData.size} bytes, base64: ${base64Image.length} chars)")
                
                val attachments = JSONArray().apply {
                    put(JSONObject().apply {
                        put("mimeType", "image/jpeg")
                        put("fileName", "glasses_capture.jpg")
                        put("content", base64Image)
                    })
                }
                put("attachments", attachments)
            }
        }
        
        val chatMsg = JSONObject().apply {
            put("type", "req")
            put("id", "chat-${messageIdCounter++}")
            put("method", "chat.send")
            put("params", params)
        }
        
        android.util.Log.d("OpenClawChat", "Sending chat.send: hasImage=$hasImage")
        openClawWebSocket?.send(chatMsg.toString())
        
        // Clear the pending image after sending
        clearPendingImage()
    }
    
    // Send image via HTTP /v1/chat/completions endpoint (OpenAI multimodal format)
    private fun sendImageViaHttp(userText: String, imageData: ByteArray) {
        val base64Image = Base64.encodeToString(imageData, Base64.NO_WRAP)
        android.util.Log.d("OpenClawChat", "Sending image via HTTP API (${imageData.size} bytes)")
        
        scope.launch(Dispatchers.IO) {
            try {
                // Build OpenAI-format multimodal message
                val contentArray = JSONArray().apply {
                    // Image content
                    put(JSONObject().apply {
                        put("type", "image_url")
                        put("image_url", JSONObject().apply {
                            put("url", "data:image/jpeg;base64,$base64Image")
                        })
                    })
                    // Text content
                    put(JSONObject().apply {
                        put("type", "text")
                        put("text", "[Android:$lastInputSource:IMAGE] $userText")
                    })
                }
                
                val messagesArray = JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", contentArray)
                    })
                }
                
                val requestBody = JSONObject().apply {
                    // Use a vision-capable model - claude-3-5-sonnet or claude-3-sonnet
                    put("model", "claude-3-5-sonnet-20241022")
                    put("messages", messagesArray)
                    put("stream", false)  // Non-streaming for simpler parsing
                    put("max_tokens", 1024)
                }
                
                val httpUrl = openClawUrl.replace("ws://", "http://").replace("wss://", "https://")
                val url = "$httpUrl/v1/chat/completions"
                
                android.util.Log.d("OpenClawChat", "HTTP vision request to: $url")
                
                val request = Request.Builder()
                    .url(url)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Authorization", "Bearer $openClawToken")
                    .post(requestBody.toString().toRequestBody("application/json".toMediaType()))
                    .build()
                
                val response = sarvamClient.newCall(request).execute()
                
                android.util.Log.d("OpenClawChat", "HTTP vision response: ${response.code}")
                
                if (response.isSuccessful) {
                    // Parse non-streaming JSON response
                    val responseBody = response.body?.string() ?: ""
                    android.util.Log.d("OpenClawChat", "HTTP response body: ${responseBody.take(500)}")
                    
                    var finalResponse = ""
                    try {
                        val json = JSONObject(responseBody)
                        val choices = json.optJSONArray("choices")
                        if (choices != null && choices.length() > 0) {
                            val message = choices.getJSONObject(0).optJSONObject("message")
                            finalResponse = message?.optString("content", "") ?: ""
                        }
                    } catch (e: Exception) {
                        android.util.Log.e("OpenClawChat", "Failed to parse response: ${e.message}")
                        // Try SSE format as fallback
                        responseBody.split("\n").forEach { line ->
                            if (line.startsWith("data: ") && line != "data: [DONE]") {
                                try {
                                    val jsonStr = line.removePrefix("data: ")
                                    val json = JSONObject(jsonStr)
                                    val choices = json.optJSONArray("choices")
                                    if (choices != null && choices.length() > 0) {
                                        val delta = choices.getJSONObject(0).optJSONObject("delta")
                                        val content = delta?.optString("content", "") ?: ""
                                        if (content.isNotEmpty()) {
                                            finalResponse += content
                                        }
                                    }
                                } catch (e2: Exception) { }
                            }
                        }
                    }
                    
                    android.util.Log.d("OpenClawChat", "Vision response: ${finalResponse.take(100)}...")
                    
                    withContext(Dispatchers.Main) {
                        if (finalResponse.isNotEmpty() && currentTypingIndex >= 0 && currentTypingIndex < messages.size) {
                            messages[currentTypingIndex] = ChatMessage(
                                finalResponse,
                                false,
                                System.currentTimeMillis(),
                                isTyping = false
                            )
                            chatAdapter.notifyItemChanged(currentTypingIndex)
                            scrollToBottom()
                            currentTypingIndex = -1
                            
                            if (autoSpeak) {
                                queueNewSentencesForTts(finalResponse)
                            }
                        }
                    }
                } else {
                    val errorBody = response.body?.string() ?: "Unknown error"
                    android.util.Log.e("OpenClawChat", "HTTP vision error: ${response.code} - $errorBody")
                    
                    withContext(Dispatchers.Main) {
                        if (currentTypingIndex >= 0 && currentTypingIndex < messages.size) {
                            messages[currentTypingIndex] = ChatMessage(
                                "Error: Failed to analyze image (${response.code})",
                                false,
                                System.currentTimeMillis(),
                                isError = true
                            )
                            chatAdapter.notifyItemChanged(currentTypingIndex)
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("OpenClawChat", "HTTP vision exception: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    if (currentTypingIndex >= 0 && currentTypingIndex < messages.size) {
                        messages[currentTypingIndex] = ChatMessage(
                            "Error: ${e.message}",
                            false,
                            System.currentTimeMillis(),
                            isError = true
                        )
                        chatAdapter.notifyItemChanged(currentTypingIndex)
                    }
                }
            }
        }
    }
    
    // Vision-related query patterns for auto-capture
    private val visionQueryPatterns = listOf(
        // English
        "what do you see", "what can you see", "what is this", "what's this",
        "what is that", "what's that", "look at", "can you see", "do you see",
        "capture image", "take a photo", "take a picture", "take picture",
        "analyze this", "identify this", "read this", "what does this say",
        "what does it say", "describe this", "describe what", "show me",
        "in front of me", "looking at", "see this", "see that",
        "what am i looking at", "what am i seeing", "what's in front",
        "recognize this", "tell me what", "what kind of", "what type of",
        // Hindi
        "यह क्या है", "ये क्या है", "देखो", "क्या दिख रहा", "क्या देख सकते",
        "तस्वीर लो", "फोटो लो", "इसे पढ़ो", "क्या लिखा है",
        // Common short phrases
        "what's here", "what is here", "see here", "check this"
    )
    
    private fun isVisionQuery(text: String): Boolean {
        val lowerText = text.lowercase()
        return visionQueryPatterns.any { pattern -> 
            lowerText.contains(pattern.lowercase()) 
        }
    }
    
    // Store pending vision query to send after image capture
    private var pendingVisionQuery: String? = null
    
    private fun captureImageForQuery(pendingQuery: String) {
        if (!glassesManager.isConnected()) {
            toast("Glasses not connected")
            return
        }
        
        toast("Capturing image for your question...")
        
        // Store the query to send after image is received
        pendingVisionQuery = pendingQuery
        
        glassesManager.captureAIPhoto(
            onSuccess = {
                android.util.Log.d("OpenClawChat", "Auto-capture triggered, waiting for image...")
                runOnUiThread {
                    binding.tvListening.text = "📷 Capturing..."
                    binding.tvListening.visibility = View.VISIBLE
                }
            },
            onFail = { error ->
                android.util.Log.e("OpenClawChat", "Auto-capture failed: $error")
                runOnUiThread {
                    binding.tvListening.visibility = View.GONE
                    toast("Capture failed: $error. Sending without image.")
                    // Send the query anyway without image
                    val query = pendingVisionQuery
                    pendingVisionQuery = null
                    if (query != null) {
                        binding.etMessage.setText(query)
                        sendMessage()
                    }
                }
            }
        )
    }
    
    // Handle OpenClaw's request to capture an image via tool call
    private fun handleOpenClawImageCaptureRequest(toolId: String) {
        if (!glassesManager.isConnected()) {
            android.util.Log.e("OpenClawChat", "Tool capture failed: Glasses not connected")
            // Send error response back to OpenClaw
            sendToolResponse(toolId, false, "Smart glasses not connected. Cannot capture image.")
            return
        }
        
        android.util.Log.d("OpenClawChat", "OpenClaw requested image capture, triggering glasses camera...")
        
        runOnUiThread {
            binding.tvListening.text = "📷 AI capturing..."
            binding.tvListening.visibility = View.VISIBLE
        }
        
        // Store the tool ID to send response when image is received
        pendingToolCaptureId = toolId
        
        glassesManager.captureAIPhoto(
            onSuccess = {
                android.util.Log.d("OpenClawChat", "Tool-triggered capture started, waiting for image...")
            },
            onFail = { error ->
                android.util.Log.e("OpenClawChat", "Tool-triggered capture failed: $error")
                pendingToolCaptureId = null
                runOnUiThread {
                    binding.tvListening.visibility = View.GONE
                }
                // Send error response back to OpenClaw
                sendToolResponse(toolId, false, "Failed to capture image: $error")
            }
        )
    }
    
    // Send tool response back to OpenClaw
    private fun sendToolResponse(toolId: String, success: Boolean, result: String) {
        if (!isAuthenticated) return
        
        // Note: The actual tool response format depends on OpenClaw's protocol
        // For now, we send the image directly as a message since that's the working flow
        android.util.Log.d("OpenClawChat", "Tool response for $toolId: success=$success, result=${result.take(100)}")
    }
    
    // Track sentences already queued for TTS to avoid duplicates during streaming
    private val queuedSentences = mutableSetOf<String>()
    // Track how much text we've already queued for TTS
    private var lastQueuedLength = 0
    
    private fun queueNewSentencesForTts(fullText: String) {
        // Split into speakable chunks - sentences OR clause breaks for faster response
        // Use sentence endings AND clause breaks (comma, colon, semicolon) for faster TTS start
        val chunks = fullText.split(Regex("(?<=[.!?।,;:]\\s)"))
        
        var processedLength = 0
        
        for (i in chunks.indices) {
            val chunk = chunks[i].trim()
            processedLength += chunk.length + 1  // +1 for the split character
            
            // Skip empty chunks
            if (chunk.isEmpty()) continue
            
            // Skip chunks we've already queued
            if (queuedSentences.contains(chunk)) continue
            
            // Check if this chunk is "ready" to speak:
            // 1. It ends with punctuation (sentence or clause)
            // 2. OR it's not the last chunk (meaning there's more text after it)
            // 3. OR it's long enough (30+ chars) and we haven't spoken anything yet
            val endsPunctuation = chunk.endsWith(".") || chunk.endsWith("!") || 
                                 chunk.endsWith("?") || chunk.endsWith("।") ||
                                 chunk.endsWith(",") || chunk.endsWith(";") ||
                                 chunk.endsWith(":")
            val isNotLast = i < chunks.size - 1
            val isLongEnoughForFirstChunk = chunk.length >= 30 && queuedSentences.isEmpty()
            
            if (endsPunctuation || isNotLast || isLongEnoughForFirstChunk) {
                queuedSentences.add(chunk)
                synchronized(ttsTextQueue) {
                    ttsTextQueue.add(chunk)
                }
                android.util.Log.d("OpenClawChat", "TTS queued (${chunk.length} chars): ${chunk.take(50)}...")
            }
        }
        
        lastQueuedLength = fullText.length
        
        // Start fetcher and player if not running
        if (ttsFetchJob == null || ttsFetchJob?.isActive != true) {
            startTtsFetching()
        }
        
        if (ttsPlayJob == null || ttsPlayJob?.isActive != true) {
            startTtsPlayback()
        }
    }
    
    private fun speakStreamingChunk(fullText: String) {
        // Clear tracking for new response
        queuedSentences.clear()
        lastQueuedLength = 0
        queueNewSentencesForTts(fullText)
    }
    
    private fun startTtsFetching() {
        ttsFetchJob = scope.launch(Dispatchers.IO) {
            while (coroutineContext.isActive) {
                val sentence = synchronized(ttsTextQueue) {
                    if (ttsTextQueue.isNotEmpty()) ttsTextQueue.removeAt(0) else null
                }
                
                if (sentence != null && sentence != lastSpokenText) {
                    lastSpokenText = sentence
                    
                    if (useStreamingTTS) {
                        // Use streaming TTS for faster first-byte latency
                        val audioFile = fetchStreamingTtsAudio(sentence)
                        if (audioFile != null) {
                            ttsAudioQueue.add(audioFile)
                        }
                    } else {
                        // Fallback to batch TTS
                        val audioFile = fetchTtsAudio(sentence)
                        if (audioFile != null) {
                            ttsAudioQueue.add(audioFile)
                        }
                    }
                } else if (sentence == null) {
                    delay(100)
                }
            }
        }
    }
    
    // ==================== Streaming TTS ====================
    
    private suspend fun fetchStreamingTtsAudio(text: String): File? {
        return withContext(Dispatchers.IO) {
            try {
                val cleanText = text
                    .replace(Regex("```[\\s\\S]*?```"), " code block ")
                    .replace(Regex("`[^`]+`"), "")
                    .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
                    .replace(Regex("\\*([^*]+)\\*"), "$1")
                    .replace(Regex("#+\\s*"), "")
                    .replace(Regex("\\[([^]]+)]\\([^)]+\\)"), "$1")
                    .replace("[CAPTURE_IMAGE]", "")
                    .trim()
                
                if (cleanText.isEmpty() || cleanText.length < 2) return@withContext null
                
                // Route to the selected voice provider
                android.util.Log.d("OpenClawChat", "Streaming TTS using provider: $voiceProvider")
                
                return@withContext if (voiceProvider == "elevenlabs") {
                    fetchElevenLabsStreamingTts(cleanText)
                } else {
                    fetchSarvamStreamingTts(cleanText)
                }
            } catch (e: Exception) {
                android.util.Log.e("OpenClawChat", "Streaming TTS error: ${e.message}")
                return@withContext null
            }
        }
    }
    
    private fun fetchSarvamStreamingTts(cleanText: String): File? {
        if (sarvamApiKey.isEmpty()) {
            android.util.Log.w("OpenClawChat", "Sarvam API key not set, skipping TTS")
            return null
        }
        
        // Use bulbul:v2 - stable model (v3 has server issues)
        val jsonBody = JSONObject().apply {
            put("text", cleanText.take(1500))  // v2 supports up to 1500 chars
            put("target_language_code", "hi-IN")  // For text normalization
            put("speaker", sarvamVoice)  // User selected voice
            put("model", "bulbul:v2")
            put("pace", sarvamPace.toDouble())
            put("enable_preprocessing", true)  // Better code-mixed text handling
            put("speech_sample_rate", 22050)  // v2 default
            put("output_audio_codec", "mp3")
        }
        
        android.util.Log.d("OpenClawChat", "Sarvam Streaming TTS request: ${cleanText.take(50)}...")
        
        val request = Request.Builder()
            .url("https://api.sarvam.ai/text-to-speech/stream")
            .addHeader("api-subscription-key", sarvamApiKey)
            .addHeader("Content-Type", "application/json")
            .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            .build()
        
        val response = sarvamClient.newCall(request).execute()
        
        android.util.Log.d("OpenClawChat", "Sarvam Streaming TTS response code: ${response.code}")
        
        if (response.isSuccessful) {
            val audioFile = File(cacheDir, "tts_stream_${System.currentTimeMillis()}.mp3")
            val outputStream = FileOutputStream(audioFile)
            
            response.body?.byteStream()?.use { inputStream ->
                val buffer = ByteArray(4096)
                var bytesRead: Int
                var totalBytes = 0
                
                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    outputStream.write(buffer, 0, bytesRead)
                    totalBytes += bytesRead
                }
                
                android.util.Log.d("OpenClawChat", "Sarvam Streaming TTS received: $totalBytes bytes")
            }
            
            outputStream.close()
            
            if (audioFile.length() > 100) {
                return audioFile
            } else {
                audioFile.delete()
                android.util.Log.e("OpenClawChat", "Sarvam Streaming TTS file too small")
            }
        } else {
            val errorBody = response.body?.string()
            android.util.Log.e("OpenClawChat", "Sarvam Streaming TTS error: ${response.code} - ${errorBody?.take(200)}")
        }
        return null
    }
    
    private fun fetchElevenLabsStreamingTts(cleanText: String): File? {
        if (elevenLabsApiKey.isEmpty()) {
            android.util.Log.w("OpenClawChat", "ElevenLabs API key not set, skipping TTS")
            return null
        }
        
        val jsonBody = JSONObject().apply {
            put("text", cleanText.take(5000))  // ElevenLabs supports up to 5000 chars
            put("model_id", elevenLabsModel)
            put("voice_settings", JSONObject().apply {
                put("stability", elevenLabsStability.toDouble())
                put("similarity_boost", elevenLabsSimilarity.toDouble())
                put("style", 0.0)
                put("use_speaker_boost", true)
            })
        }
        
        android.util.Log.d("OpenClawChat", "ElevenLabs Streaming TTS: voice=$elevenLabsVoice, model=$elevenLabsModel, text=${cleanText.take(50)}...")
        
        val request = Request.Builder()
            .url("https://api.elevenlabs.io/v1/text-to-speech/$elevenLabsVoice/stream")
            .addHeader("xi-api-key", elevenLabsApiKey)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "audio/mpeg")
            .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            .build()
        
        val response = sarvamClient.newCall(request).execute()
        
        android.util.Log.d("OpenClawChat", "ElevenLabs Streaming TTS response code: ${response.code}")
        
        if (response.isSuccessful) {
            val audioFile = File(cacheDir, "tts_stream_${System.currentTimeMillis()}.mp3")
            val outputStream = FileOutputStream(audioFile)
            
            response.body?.byteStream()?.use { inputStream ->
                val buffer = ByteArray(4096)
                var bytesRead: Int
                var totalBytes = 0
                
                while (inputStream.read(buffer).also { bytesRead = it } != -1) {
                    outputStream.write(buffer, 0, bytesRead)
                    totalBytes += bytesRead
                }
                
                android.util.Log.d("OpenClawChat", "ElevenLabs Streaming TTS received: $totalBytes bytes")
            }
            
            outputStream.close()
            
            if (audioFile.length() > 100) {
                return audioFile
            } else {
                audioFile.delete()
                android.util.Log.e("OpenClawChat", "ElevenLabs Streaming TTS file too small")
            }
        } else {
            val errorBody = response.body?.string()
            android.util.Log.e("OpenClawChat", "ElevenLabs Streaming TTS error: ${response.code} - ${errorBody?.take(200)}")
        }
        return null
    }
    
    private fun startTtsPlayback() {
        ttsPlayJob = scope.launch(Dispatchers.Main) {
            while (coroutineContext.isActive) {
                val audioFile = ttsAudioQueue.poll()
                
                if (audioFile != null) {
                    isTtsSpeaking = true
                    binding.btnStopSpeaking.visibility = View.VISIBLE
                    
                    playAudioFile(audioFile)
                    
                    audioFile.delete()
                } else {
                    if (ttsTextQueue.isEmpty() && ttsAudioQueue.isEmpty()) {
                        isTtsSpeaking = false
                        binding.btnStopSpeaking.visibility = View.GONE
                    }
                    delay(100)
                }
            }
        }
    }
    
    private suspend fun fetchTtsAudio(text: String): File? {
        return withContext(Dispatchers.IO) {
            try {
                val cleanText = text
                    .replace(Regex("```[\\s\\S]*?```"), " code block ")
                    .replace(Regex("`[^`]+`"), "")
                    .replace(Regex("\\*\\*([^*]+)\\*\\*"), "$1")
                    .replace(Regex("\\*([^*]+)\\*"), "$1")
                    .replace(Regex("#+\\s*"), "")
                    .replace(Regex("\\[([^]]+)]\\([^)]+\\)"), "$1")
                    .replace("[CAPTURE_IMAGE]", "")
                    .trim()
                
                if (cleanText.isEmpty() || cleanText.length < 2) return@withContext null
                
                // Route to the selected voice provider
                return@withContext if (voiceProvider == "elevenlabs") {
                    fetchElevenLabsTtsAudio(cleanText)
                } else {
                    fetchSarvamTtsAudio(cleanText)
                }
            } catch (e: Exception) {
                android.util.Log.e("OpenClawChat", "TTS error: ${e.message}")
                null
            }
        }
    }
    
    private fun fetchSarvamTtsAudio(cleanText: String): File? {
        if (sarvamApiKey.isEmpty()) {
            android.util.Log.w("OpenClawChat", "Sarvam API key not set, skipping TTS")
            return null
        }
        
        // Use bulbul:v2 - stable model (v3 has server issues)
        val jsonBody = JSONObject().apply {
            put("text", cleanText.take(1500))  // v2 supports up to 1500 chars
            put("model", "bulbul:v2")
            put("speaker", sarvamVoice)  // User selected voice
            put("target_language_code", "hi-IN")  // For text normalization
            put("pace", sarvamPace.toDouble())  // v2 pace range: 0.3-3.0
            put("enable_preprocessing", true)  // Better code-mixed text handling
            put("speech_sample_rate", 22050)  // v2 default
        }
        
        val request = Request.Builder()
            .url("https://api.sarvam.ai/text-to-speech")
            .addHeader("api-subscription-key", sarvamApiKey)
            .addHeader("Content-Type", "application/json")
            .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            .build()
        
        val response = sarvamClient.newCall(request).execute()
        val responseBody = response.body?.string()
        
        android.util.Log.d("OpenClawChat", "Sarvam TTS response code: ${response.code}")
        
        if (response.isSuccessful && responseBody != null) {
            val json = JSONObject(responseBody)
            val audiosArray = json.optJSONArray("audios")
            
            if (audiosArray != null && audiosArray.length() > 0) {
                val audioBase64 = audiosArray.getString(0)
                val audioBytes = Base64.decode(audioBase64, Base64.DEFAULT)
                val audioFile = File(cacheDir, "tts_${System.currentTimeMillis()}.wav")
                audioFile.writeBytes(audioBytes)
                return audioFile
            } else {
                android.util.Log.e("OpenClawChat", "No audios in Sarvam TTS response")
            }
        } else {
            android.util.Log.e("OpenClawChat", "Sarvam TTS API error: ${response.code} - ${responseBody?.take(200)}")
        }
        return null
    }
    
    private fun fetchElevenLabsTtsAudio(cleanText: String): File? {
        if (elevenLabsApiKey.isEmpty()) {
            android.util.Log.w("OpenClawChat", "ElevenLabs API key not set, skipping TTS")
            return null
        }
        
        val jsonBody = JSONObject().apply {
            put("text", cleanText.take(5000))  // ElevenLabs supports up to 5000 chars
            put("model_id", elevenLabsModel)
            put("voice_settings", JSONObject().apply {
                put("stability", elevenLabsStability.toDouble())
                put("similarity_boost", elevenLabsSimilarity.toDouble())
                put("style", 0.0)
                put("use_speaker_boost", true)
            })
        }
        
        android.util.Log.d("OpenClawChat", "ElevenLabs TTS: voice=$elevenLabsVoice, model=$elevenLabsModel")
        
        val request = Request.Builder()
            .url("https://api.elevenlabs.io/v1/text-to-speech/$elevenLabsVoice")
            .addHeader("xi-api-key", elevenLabsApiKey)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "audio/mpeg")
            .post(jsonBody.toString().toRequestBody("application/json".toMediaType()))
            .build()
        
        val response = sarvamClient.newCall(request).execute()
        
        android.util.Log.d("OpenClawChat", "ElevenLabs TTS response code: ${response.code}")
        
        if (response.isSuccessful) {
            // Response is raw MP3 audio bytes
            val audioFile = File(cacheDir, "tts_${System.currentTimeMillis()}.mp3")
            response.body?.byteStream()?.use { inputStream ->
                java.io.FileOutputStream(audioFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            
            if (audioFile.length() > 100) {
                android.util.Log.d("OpenClawChat", "ElevenLabs TTS audio file: ${audioFile.length()} bytes")
                return audioFile
            } else {
                audioFile.delete()
                android.util.Log.e("OpenClawChat", "ElevenLabs TTS audio file too small")
            }
        } else {
            val errorBody = response.body?.string()
            android.util.Log.e("OpenClawChat", "ElevenLabs TTS API error: ${response.code} - ${errorBody?.take(200)}")
        }
        return null
    }
    
    private suspend fun playAudioFile(file: File) {
        return suspendCancellableCoroutine { continuation ->
            try {
                mediaPlayer?.release()
                mediaPlayer = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .build()
                    )
                    setDataSource(file.absolutePath)
                    prepare()
                    
                    setOnCompletionListener {
                        continuation.resumeWith(Result.success(Unit))
                    }
                    
                    setOnErrorListener { _, _, _ ->
                        continuation.resumeWith(Result.success(Unit))
                        true
                    }
                    
                    start()
                }
                
                continuation.invokeOnCancellation {
                    mediaPlayer?.release()
                    mediaPlayer = null
                }
            } catch (e: Exception) {
                continuation.resumeWith(Result.success(Unit))
            }
        }
    }
    
    private fun stopSpeaking() {
        ttsFetchJob?.cancel()
        ttsPlayJob?.cancel()
        ttsFetchJob = null
        ttsPlayJob = null
        
        mediaPlayer?.stop()
        mediaPlayer?.release()
        mediaPlayer = null
        
        synchronized(ttsTextQueue) { ttsTextQueue.clear() }
        ttsAudioQueue.clear()
        queuedSentences.clear()
        lastSpokenText = ""
        
        isTtsSpeaking = false
        binding.btnStopSpeaking.visibility = View.GONE
    }
    
    // ==================== Beep Sound Feedback ====================
    
    private var toneGenerator: android.media.ToneGenerator? = null
    
    private fun playBeepStart() {
        // Play beep through Bluetooth SCO (glasses speakers) when listening starts
        android.util.Log.d("OpenClawChat", ">>> PLAYING LISTENING START BEEP (via Bluetooth) <<<")
        
        try {
            // Use STREAM_VOICE_CALL to route through Bluetooth SCO to glasses
            val toneGen = android.media.ToneGenerator(
                android.media.AudioManager.STREAM_VOICE_CALL,
                100  // Max volume
            )
            toneGen.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 200)
            
            // Release after tone plays (non-blocking)
            scope.launch {
                delay(250)
                toneGen.release()
                android.util.Log.d("OpenClawChat", "START beep completed")
            }
        } catch (e: Exception) {
            android.util.Log.e("OpenClawChat", "Failed to play start beep: ${e.message}")
        }
    }
    
    private fun playBeepSent() {
        // Play double beep through Bluetooth SCO when message is sent
        android.util.Log.d("OpenClawChat", ">>> PLAYING SENT BEEP (via Bluetooth) <<<")
        
        try {
            // Use STREAM_VOICE_CALL to route through Bluetooth SCO
            val toneGen = android.media.ToneGenerator(
                android.media.AudioManager.STREAM_VOICE_CALL,
                100  // Max volume
            )
            // Two beeps for "sent" confirmation
            toneGen.startTone(android.media.ToneGenerator.TONE_PROP_BEEP2, 150)
            
            scope.launch {
                delay(200)
                toneGen.startTone(android.media.ToneGenerator.TONE_PROP_ACK, 150)
                delay(200)
                toneGen.release()
                android.util.Log.d("OpenClawChat", "SENT beep completed")
            }
        } catch (e: Exception) {
            android.util.Log.e("OpenClawChat", "Failed to play sent beep: ${e.message}")
        }
    }
    
    private fun updateTtsButton() {
        binding.btnToggleTts.setImageResource(
            if (autoSpeak) R.drawable.ic_volume_on else R.drawable.ic_volume_off
        )
    }
    
    private fun scrollToBottom() {
        binding.recyclerView.post {
            if (messages.isNotEmpty()) {
                binding.recyclerView.smoothScrollToPosition(messages.size - 1)
            }
        }
    }
    
    private fun trimHistory() {
        while (conversationHistory.size > MAX_HISTORY) {
            conversationHistory.removeAt(0)
        }
    }
    
    private fun checkPermissions() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) 
            != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.RECORD_AUDIO),
                REQUEST_RECORD_AUDIO
            )
        }
    }
    
    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_RECORD_AUDIO) {
            if (grantResults.isEmpty() || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
                binding.btnVoice.isEnabled = false
                toast("Voice input requires microphone permission")
            } else {
                updateConnectionStatus(isConnected)
            }
        }
    }
    
    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }
    
    // ==================== Glasses Integration ====================
    
    private fun setupGlasses() {
        // Camera button for capturing images from glasses
        binding.btnCamera.setOnClickListener {
            captureImageFromGlasses()
        }
        
        // Remove pending image
        binding.btnRemoveImage.setOnClickListener {
            clearPendingImage()
        }
        
        // Wire up glasses callbacks
        glassesManager.onImageReceived = { imageData ->
            android.util.Log.d("OpenClawChat", "Image received from glasses: ${imageData.size} bytes")
            runOnUiThread {
                // Check if there's a pending vision query to auto-send (user asked "what am I seeing")
                val query = pendingVisionQuery
                // Check if there's a pending tool capture (OpenClaw called capture_image tool)
                val toolId = pendingToolCaptureId
                
                if (query != null) {
                    // User-initiated vision query - send with the query text
                    pendingVisionQuery = null
                    android.util.Log.d("OpenClawChat", "Auto-sending vision query: $query")
                    
                    // Set the image and send
                    pendingImageData = imageData
                    val bitmap = BitmapFactory.decodeByteArray(imageData, 0, imageData.size)
                    if (bitmap != null) {
                        binding.ivCapturedImage.setImageBitmap(bitmap)
                        binding.cardImagePreview.visibility = View.VISIBLE
                    }
                    binding.tvListening.visibility = View.GONE
                    
                    // Send the message with the captured image
                    binding.etMessage.setText(query)
                    sendMessage()
                } else if (toolId != null) {
                    // OpenClaw tool-triggered capture - send image with context message
                    pendingToolCaptureId = null
                    android.util.Log.d("OpenClawChat", "Tool-triggered image capture complete, sending to OpenClaw...")
                    
                    // Set the image and send with a context message
                    pendingImageData = imageData
                    val bitmap = BitmapFactory.decodeByteArray(imageData, 0, imageData.size)
                    if (bitmap != null) {
                        binding.ivCapturedImage.setImageBitmap(bitmap)
                        binding.cardImagePreview.visibility = View.VISIBLE
                    }
                    binding.tvListening.visibility = View.GONE
                    
                    // Send the image with a system context message (not shown as user message)
                    binding.etMessage.setText("[IMAGE_CAPTURED] Here is the image you requested from the glasses camera.")
                    sendMessage()
                } else {
                    // Normal capture - just show the image
                    showCapturedImage(imageData)
                }
            }
        }
        
        glassesManager.onError = { error ->
            runOnUiThread {
                toast("Glasses: $error")
            }
        }
        
        glassesManager.onMicrophoneActivated = {
            android.util.Log.d("OpenClawChat", "Glasses microphone activated callback received")
            runOnUiThread {
                // Only start recording if:
                // 1. Not already recording
                // 2. Connected to OpenClaw
                // 3. Not currently speaking TTS (to avoid interrupting response)
                // 4. Cooldown period has passed (to prevent rapid re-triggers)
                val now = System.currentTimeMillis()
                val cooldownPeriod = 2000L  // 2 second cooldown after last recording
                val timeSinceLastRecording = now - lastRecordingEndTime
                
                if (!isRecording && !isGlassesRecording && isConnected && !isTtsSpeaking && timeSinceLastRecording > cooldownPeriod) {
                    android.util.Log.d("OpenClawChat", "Starting voice recording from glasses AI button")
                    startRecordingFromGlasses()
                } else {
                    android.util.Log.d("OpenClawChat", "Ignoring mic activation - recording=$isRecording, glassesRec=$isGlassesRecording, connected=$isConnected, speaking=$isTtsSpeaking, cooldown=${timeSinceLastRecording}ms")
                }
            }
        }
    }
    
    // Track when last recording ended to prevent rapid re-triggers
    private var lastRecordingEndTime = 0L
    
    private fun observeGlassesState() {
        lifecycleScope.launch {
            glassesManager.connectionState.collectLatest { state ->
                updateGlassesUI()
                
                // Send notification to OpenClaw when glasses connect
                if (state == GlassesManager.ConnectionState.CONNECTED && !glassesConnectedNotified && isConnected) {
                    glassesConnectedNotified = true
                    notifyOpenClawGlassesConnected()
                    
                    // Start foreground service to keep connection alive in background
                    if (backgroundServiceEnabled) {
                        OpenClawService.startService(this@MainActivity)
                    }
                } else if (state == GlassesManager.ConnectionState.DISCONNECTED) {
                    glassesConnectedNotified = false
                    
                    // Stop foreground service when glasses disconnect
                    OpenClawService.stopService(this@MainActivity)
                }
            }
        }
        
        lifecycleScope.launch {
            glassesManager.batteryLevel.collectLatest { battery ->
                updateGlassesUI()
            }
        }
    }
    
    private fun updateGlassesUI() {
        val isGlassesConnected = glassesManager.isConnected()
        val deviceName = glassesManager.connectedDeviceName.value
        val battery = glassesManager.batteryLevel.value
        
        if (isGlassesConnected) {
            binding.glassesIndicator.visibility = View.VISIBLE
            binding.tvGlassesName.text = if (battery > 0) "$deviceName ($battery%)" else deviceName ?: "Glasses"
            binding.viewGlassesIndicator.setBackgroundResource(R.drawable.status_indicator_connected)
            binding.btnCamera.visibility = View.VISIBLE
        } else {
            binding.glassesIndicator.visibility = View.GONE
            binding.btnCamera.visibility = View.GONE
            clearPendingImage()
        }
    }
    
    private fun captureImageFromGlasses() {
        if (!glassesManager.isConnected()) {
            toast("Glasses not connected")
            return
        }
        
        toast("Capturing image...")
        
        glassesManager.captureAIPhoto(
            onSuccess = {
                runOnUiThread {
                    binding.tvListening.text = "📷 Waiting for image..."
                    binding.tvListening.visibility = View.VISIBLE
                }
            },
            onFail = { error ->
                runOnUiThread {
                    binding.tvListening.visibility = View.GONE
                    toast("Capture failed: $error")
                }
            }
        )
    }
    
    private fun showCapturedImage(imageData: ByteArray) {
        pendingImageData = imageData
        binding.tvListening.visibility = View.GONE
        
        val bitmap = BitmapFactory.decodeByteArray(imageData, 0, imageData.size)
        if (bitmap != null) {
            binding.ivCapturedImage.setImageBitmap(bitmap)
            binding.cardImagePreview.visibility = View.VISIBLE
            toast("Image captured! Send a message to analyze it")
        } else {
            toast("Failed to decode image")
            clearPendingImage()
        }
    }
    
    private fun clearPendingImage() {
        pendingImageData = null
        binding.cardImagePreview.visibility = View.GONE
        binding.ivCapturedImage.setImageBitmap(null)
    }
    
    private fun notifyOpenClawGlassesConnected() {
        val deviceName = glassesManager.connectedDeviceName.value ?: "Smart Glasses"
        
        // Show in chat locally
        runOnUiThread {
            val message = ChatMessage("🕶️ Smart glasses '$deviceName' connected", false, System.currentTimeMillis())
            messages.add(message)
            chatAdapter.notifyItemInserted(messages.size - 1)
            scrollToBottom()
        }
        
        // Notify OpenClaw via WebSocket with comprehensive glasses capabilities
        if (isAuthenticated) {
            val glassesCapabilitiesMessage = """
[SYSTEM:NO_REPLY] Smart glasses '$deviceName' connected. 

=== GLASSES CAMERA CAPABILITY ===

You now have access to the user's smart glasses camera. The app can capture images from what the user is seeing.

HOW IMAGE CAPTURE WORKS:
1. AUTOMATIC: When user says vision-related phrases like "what am I seeing", "look at this", "what is this", the app automatically captures and sends an image WITH their message. In this case, you will receive the image attached to their message.

2. MANUAL TOOL: If you need to see something but NO image was attached to the user's message, you can request an image by including this exact tag in your response:
   [CAPTURE_IMAGE]
   
   When you include [CAPTURE_IMAGE] in your response, the app will:
   - Instantly capture a photo from the glasses camera
   - Send it to you automatically
   - You will then see the image and can respond to it

CRITICAL RULES:
- If the user's message ALREADY HAS an image attached, DO NOT use [CAPTURE_IMAGE]. Just analyze the image you received.
- Only use [CAPTURE_IMAGE] when you need visual context but NO image was provided.
- Use [CAPTURE_IMAGE] when the conversation implies you should see something (e.g., user says "check this out" without an image, or you need to verify something visual).

EXAMPLES:
- User sends "what am I seeing?" + image attached → Analyze the image directly, DO NOT use [CAPTURE_IMAGE]
- User sends "is this ripe?" + image attached → Analyze the fruit in the image, DO NOT use [CAPTURE_IMAGE]  
- User sends "can you help me with this?" (no image) → If context suggests visual help needed, respond with "Let me take a look. [CAPTURE_IMAGE]"
- User sends "what color is my shirt?" (no image) → Respond with "Let me see. [CAPTURE_IMAGE]"

OTHER CAPABILITIES:
- VOICE: User can press the AI button on glasses to speak hands-free
- DISPLAY: Your text responses appear on the glasses display
""".trim()
            
            val notifyMsg = JSONObject().apply {
                put("type", "req")
                put("id", "notify-${messageIdCounter++}")
                put("method", "chat.send")
                put("params", JSONObject().apply {
                    put("sessionKey", "agent:main:main")
                    put("message", glassesCapabilitiesMessage)
                    put("idempotencyKey", UUID.randomUUID().toString())
                })
            }
            openClawWebSocket?.send(notifyMsg.toString())
        }
        
        android.util.Log.d("OpenClawChat", "Notified OpenClaw about glasses connection with full capabilities")
    }
    
    private fun notifyOpenClawAutoCaptureChanged() {
        if (!isAuthenticated) return
        
        val message = if (autoImageCaptureEnabled) {
            """
[SYSTEM:NO_REPLY] AUTO-CAPTURE MODE: ON

The app will now automatically capture and attach images when the user asks vision-related questions like "what am I seeing?", "look at this", "what is this?", etc.

When user sends such queries, the image will be attached to their message automatically. Just analyze the attached image directly.

You should only use [CAPTURE_IMAGE] if:
- User's message has NO image attached AND
- The context clearly requires visual information
""".trim()
        } else {
            """
[SYSTEM:NO_REPLY] AUTO-CAPTURE MODE: OFF

The app will NOT automatically capture images anymore. When the user asks vision-related questions like "what am I seeing?", "look at this", etc., NO image will be attached to their message.

IMPORTANT: When user asks ANY vision-related question (what am I seeing, look at this, what is this, etc.), you MUST immediately use [CAPTURE_IMAGE] to capture an image. Do NOT say "no image was attached" or ask them to provide one - just directly capture it.

Example:
- User: "What am I seeing?" → Your response: "Let me see. [CAPTURE_IMAGE]"
- User: "Look at this" → Your response: "[CAPTURE_IMAGE]"
- User: "What is this?" → Your response: "[CAPTURE_IMAGE]"

Be proactive - capture first, then describe what you see once the image arrives.
""".trim()
        }
        
        val notifyMsg = JSONObject().apply {
            put("type", "req")
            put("id", "notify-${messageIdCounter++}")
            put("method", "chat.send")
            put("params", JSONObject().apply {
                put("sessionKey", "agent:main:main")
                put("message", message)
                put("idempotencyKey", UUID.randomUUID().toString())
            })
        }
        openClawWebSocket?.send(notifyMsg.toString())
        
        android.util.Log.d("OpenClawChat", "Notified OpenClaw about auto-capture change: enabled=$autoImageCaptureEnabled")
    }
}

data class ChatMessage(
    val text: String,
    val isUser: Boolean,
    val timestamp: Long,
    val isTyping: Boolean = false,
    val isError: Boolean = false,
    val imageData: ByteArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        other as ChatMessage
        if (text != other.text) return false
        if (isUser != other.isUser) return false
        if (timestamp != other.timestamp) return false
        if (isTyping != other.isTyping) return false
        if (isError != other.isError) return false
        if (imageData != null) {
            if (other.imageData == null) return false
            if (!imageData.contentEquals(other.imageData)) return false
        } else if (other.imageData != null) return false
        return true
    }

    override fun hashCode(): Int {
        var result = text.hashCode()
        result = 31 * result + isUser.hashCode()
        result = 31 * result + timestamp.hashCode()
        result = 31 * result + isTyping.hashCode()
        result = 31 * result + isError.hashCode()
        result = 31 * result + (imageData?.contentHashCode() ?: 0)
        return result
    }
}
