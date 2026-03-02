package com.openclaw.chat.audio

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.*
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sarvam AI Streaming Speech-to-Text
 * 
 * Based on official Sarvam documentation:
 * - Fresh WebSocket connection per session
 * - VAD signals for speech detection
 * - Flush signal for manual control
 * 
 * Enhanced with grace period handling:
 * - When END_SPEECH is received, we wait for a grace period
 * - If START_SPEECH comes within the grace period, we continue listening
 * - This prevents mid-sentence cutoffs during natural pauses
 */
class SarvamStreamingSTT(private val apiKey: String) {
    
    companion object {
        private const val TAG = "SarvamStreamingSTT"
        private const val WS_URL = "wss://api.sarvam.ai/speech-to-text/ws"
        private const val END_SPEECH_GRACE_PERIOD_MS = 2500L  // Wait 2.5s after END_SPEECH before processing (longer for natural pauses)
    }
    
    enum class State {
        IDLE,
        CONNECTING,
        READY,
        LISTENING,
        SPEECH_DETECTED,
        PROCESSING,
        ERROR
    }
    
    private var webSocket: WebSocket? = null
    private val isConnected = AtomicBoolean(false)
    private val isListening = AtomicBoolean(false)
    private var currentState = State.IDLE
    
    // Grace period handling for natural pauses
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var endSpeechGraceJob: Job? = null
    private var speechEndedButWaiting = false
    
    // Pending transcript - wait for grace period before delivering
    private var pendingTranscript = ""
    private var pendingLanguageCode = "unknown"
    private var transcriptDeliveryJob: Job? = null
    
    // Callbacks
    var onStateChanged: ((State) -> Unit)? = null
    var onSpeechStart: (() -> Unit)? = null
    var onSpeechEnd: (() -> Unit)? = null
    var onTranscript: ((String, String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    var onReady: (() -> Unit)? = null
    
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MINUTES)
        .writeTimeout(10, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    
    private fun setState(newState: State) {
        if (currentState != newState) {
            Log.d(TAG, "State: $currentState -> $newState")
            currentState = newState
            onStateChanged?.invoke(newState)
        }
    }
    
    /**
     * Start a new listening session
     * Creates a fresh WebSocket connection for this session
     */
    fun startSession() {
        if (isConnected.get()) {
            Log.d(TAG, "Session already active")
            return
        }
        
        if (apiKey.isEmpty()) {
            Log.e(TAG, "API key is empty")
            setState(State.ERROR)
            onError?.invoke("Sarvam API key not configured")
            return
        }
        
        setState(State.CONNECTING)
        
        val url = buildString {
            append(WS_URL)
            append("?model=saaras:v3")
            append("&mode=transcribe")
            append("&language-code=unknown")
            append("&sample_rate=16000")
            append("&input_audio_codec=pcm_s16le")
            append("&high_vad_sensitivity=false")  // 1 second silence = better for sentences
            append("&vad_signals=true")
            append("&flush_signal=true")
        }
        
        Log.d(TAG, "🔌 Starting new session...")
        
        val request = Request.Builder()
            .url(url)
            .addHeader("Api-Subscription-Key", apiKey)
            .build()
        
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "✅ Session started!")
                isConnected.set(true)
                isListening.set(true)
                setState(State.LISTENING)
                onReady?.invoke()
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                handleMessage(text)
            }
            
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "❌ Session failed: ${t.message}")
                isConnected.set(false)
                isListening.set(false)
                setState(State.ERROR)
                onError?.invoke("Connection failed: ${t.message}")
            }
            
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "Session closed: $code")
                isConnected.set(false)
                isListening.set(false)
                setState(State.IDLE)
            }
        })
    }
    
    private fun handleMessage(text: String) {
        try {
            val json = JSONObject(text)
            val responseType = json.optString("type", "")
            val data = json.optJSONObject("data")
            
            when (responseType) {
                "events" -> {
                    val signalType = data?.optString("signal_type", "")
                    when (signalType) {
                        "START_SPEECH" -> {
                            Log.d(TAG, "🎤 Speech detected!")
                            
                            // Cancel any pending end-speech grace period
                            if (speechEndedButWaiting) {
                                Log.d(TAG, "🔄 User resumed speaking - cancelling end-speech")
                                endSpeechGraceJob?.cancel()
                                endSpeechGraceJob = null
                                speechEndedButWaiting = false
                            }
                            
                            // CRITICAL: Cancel pending transcript delivery - user is still speaking!
                            if (transcriptDeliveryJob?.isActive == true) {
                                Log.d(TAG, "🔄 User resumed speaking - cancelling transcript delivery, will get updated transcript")
                                transcriptDeliveryJob?.cancel()
                                transcriptDeliveryJob = null
                                // Keep pendingTranscript - it will be updated with new speech
                            }
                            
                            setState(State.SPEECH_DETECTED)
                            onSpeechStart?.invoke()
                        }
                        "END_SPEECH" -> {
                            Log.d(TAG, "🔇 Speech pause detected - waiting ${END_SPEECH_GRACE_PERIOD_MS}ms for continuation...")
                            
                            // Don't immediately trigger end - wait for grace period
                            // User might just be pausing mid-sentence
                            speechEndedButWaiting = true
                            endSpeechGraceJob?.cancel()
                            endSpeechGraceJob = scope.launch {
                                delay(END_SPEECH_GRACE_PERIOD_MS)
                                if (speechEndedButWaiting && isConnected.get()) {
                                    Log.d(TAG, "🔇 Grace period expired - speech truly ended")
                                    speechEndedButWaiting = false
                                    setState(State.PROCESSING)
                                    onSpeechEnd?.invoke()
                                }
                            }
                        }
                    }
                }
                
                "data" -> {
                    val transcript = data?.optString("transcript", "") ?: ""
                    val languageCode = data?.optString("language_code", "unknown") ?: "unknown"
                    
                    Log.d(TAG, "📝 Transcript received: '$transcript', currentState=$currentState")
                    
                    if (transcript.isNotEmpty()) {
                        // Store the pending transcript
                        pendingTranscript = transcript
                        pendingLanguageCode = languageCode
                        
                        // Cancel any existing transcript delivery job
                        transcriptDeliveryJob?.cancel()
                        
                        // Wait for grace period before delivering transcript
                        // This allows more speech to come in and update the transcript
                        transcriptDeliveryJob = scope.launch {
                            Log.d(TAG, "⏳ Waiting ${END_SPEECH_GRACE_PERIOD_MS}ms before delivering transcript...")
                            delay(END_SPEECH_GRACE_PERIOD_MS)
                            
                            // Deliver the transcript after grace period
                            if (isConnected.get() && pendingTranscript.isNotEmpty()) {
                                Log.d(TAG, "✅ Delivering transcript after grace period: '$pendingTranscript'")
                                
                                // Cancel any END_SPEECH grace period too
                                endSpeechGraceJob?.cancel()
                                endSpeechGraceJob = null
                                speechEndedButWaiting = false
                                
                                isListening.set(false)
                                val finalTranscript = pendingTranscript
                                val finalLang = pendingLanguageCode
                                pendingTranscript = ""
                                pendingLanguageCode = "unknown"
                                
                                onTranscript?.invoke(finalTranscript, finalLang)
                            }
                        }
                    }
                }
                
                "error" -> {
                    val errorMsg = data?.optString("message", "") 
                        ?: data?.optString("error", "")
                        ?: "Unknown error"
                    Log.e(TAG, "❌ Error: $errorMsg")
                    
                    // Cancel grace period on error
                    endSpeechGraceJob?.cancel()
                    endSpeechGraceJob = null
                    speechEndedButWaiting = false
                    
                    setState(State.ERROR)
                    onError?.invoke(errorMsg)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Parse error: ${e.message}", e)
        }
    }
    
    /**
     * Send audio data to the current session
     */
    fun sendAudio(audioData: ByteArray) {
        if (!isConnected.get() || !isListening.get() || audioData.isEmpty()) {
            return
        }
        
        try {
            val base64Audio = Base64.encodeToString(audioData, Base64.NO_WRAP)
            
            val audioObject = JSONObject().apply {
                put("data", base64Audio)
                put("sample_rate", "16000")
                put("encoding", "audio/wav")
            }
            
            val message = JSONObject().apply {
                put("audio", audioObject)
            }
            
            webSocket?.send(message.toString())
        } catch (e: Exception) {
            Log.e(TAG, "Send error: ${e.message}", e)
        }
    }
    
    /**
     * Force processing of buffered audio
     */
    fun flush() {
        if (!isConnected.get()) return
        
        try {
            val message = JSONObject().apply {
                put("type", "flush")
            }
            webSocket?.send(message.toString())
            Log.d(TAG, "🔄 Flush sent")
        } catch (e: Exception) {
            Log.e(TAG, "Flush error: ${e.message}", e)
        }
    }
    
    /**
     * End the current session
     */
    fun endSession() {
        Log.d(TAG, "🔌 Ending session...")
        isListening.set(false)
        isConnected.set(false)
        
        // Cancel any pending grace period
        endSpeechGraceJob?.cancel()
        endSpeechGraceJob = null
        speechEndedButWaiting = false
        
        // Cancel any pending transcript delivery
        transcriptDeliveryJob?.cancel()
        transcriptDeliveryJob = null
        pendingTranscript = ""
        pendingLanguageCode = "unknown"
        
        try {
            webSocket?.close(1000, "Session ended")
        } catch (e: Exception) {
            Log.e(TAG, "Close error: ${e.message}", e)
        }
        webSocket = null
        setState(State.IDLE)
    }
    
    fun isReady(): Boolean = isConnected.get() && currentState == State.LISTENING
    fun isActive(): Boolean = isConnected.get()
    fun getState(): State = currentState
}
