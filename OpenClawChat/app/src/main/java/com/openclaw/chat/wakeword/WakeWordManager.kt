package com.openclaw.chat.wakeword

import android.content.Context
import android.util.Log
import ai.picovoice.porcupine.*

/**
 * Wake Word Manager using Picovoice Porcupine
 * 
 * Listens continuously for wake words like "Hey OpenClaw" and triggers a callback
 * when detected. Runs entirely on-device (offline), no API calls needed.
 * 
 * Built-in wake words available: "porcupine", "bumblebee", "alexa", "jarvis", 
 * "picovoice", "terminator", "blueberry", "grapefruit", "grasshopper", "hey google",
 * "hey siri", "ok google", "computer"
 * 
 * For custom wake words like "Hey OpenClaw", you need to create them at:
 * https://console.picovoice.ai/
 */
class WakeWordManager(private val context: Context) {
    
    companion object {
        private const val TAG = "WakeWordManager"
        
        @Volatile
        private var instance: WakeWordManager? = null
        
        fun getInstance(context: Context): WakeWordManager {
            return instance ?: synchronized(this) {
                instance ?: WakeWordManager(context.applicationContext).also { instance = it }
            }
        }
    }
    
    private var porcupineManager: PorcupineManager? = null
    private var isListening = false
    private var accessKey: String = ""
    
    // Callback when wake word is detected
    var onWakeWordDetected: ((String) -> Unit)? = null
    
    // Callback for errors
    var onError: ((String) -> Unit)? = null
    
    // Callback for status changes
    var onStatusChanged: ((Boolean) -> Unit)? = null
    
    /**
     * Initialize with Picovoice access key
     * Get your free key at: https://console.picovoice.ai/
     */
    fun initialize(accessKey: String) {
        this.accessKey = accessKey
        Log.d(TAG, "Initialized with access key: ${accessKey.take(8)}...")
    }
    
    /**
     * Start listening for wake words
     * Uses built-in keywords - for "Hey OpenClaw" you'd need a custom .ppn file
     * 
     * Available built-in keywords:
     * - ALEXA, AMERICANO, BLUEBERRY, BUMBLEBEE, COMPUTER, GRAPEFRUIT, 
     * - GRASSHOPPER, HEY_GOOGLE, HEY_SIRI, JARVIS, OK_GOOGLE, PICOVOICE, 
     * - PORCUPINE, TERMINATOR
     */
    fun startListening(keywords: Array<Porcupine.BuiltInKeyword> = arrayOf(
        Porcupine.BuiltInKeyword.JARVIS,  // Use "Jarvis" as wake word
        Porcupine.BuiltInKeyword.COMPUTER // Or "Computer"
    )) {
        if (accessKey.isEmpty()) {
            val error = "Picovoice access key not set. Get one at console.picovoice.ai"
            Log.e(TAG, error)
            onError?.invoke(error)
            return
        }
        
        if (isListening) {
            Log.d(TAG, "Already listening")
            return
        }
        
        try {
            Log.d(TAG, "Starting wake word detection with keywords: ${keywords.map { it.name }}")
            
            porcupineManager = PorcupineManager.Builder()
                .setAccessKey(accessKey)
                .setKeywords(keywords)
                .setSensitivities(keywords.map { 0.7f }.toFloatArray()) // 0.0 to 1.0, higher = more sensitive
                .build(context) { keywordIndex ->
                    val keyword = keywords.getOrNull(keywordIndex)?.name ?: "Unknown"
                    Log.d(TAG, "🎤 WAKE WORD DETECTED: $keyword")
                    onWakeWordDetected?.invoke(keyword)
                }
            
            porcupineManager?.start()
            isListening = true
            onStatusChanged?.invoke(true)
            Log.d(TAG, "✅ Wake word detection started")
            
        } catch (e: PorcupineException) {
            val error = "Failed to start wake word detection: ${e.message}"
            Log.e(TAG, error, e)
            onError?.invoke(error)
            isListening = false
            onStatusChanged?.invoke(false)
        }
    }
    
    /**
     * Start listening with custom wake word file (.ppn)
     * Create custom wake words at: https://console.picovoice.ai/
     * Place the .ppn file in assets folder
     */
    fun startListeningWithCustomKeyword(keywordPath: String, sensitivity: Float = 0.7f) {
        if (accessKey.isEmpty()) {
            val error = "Picovoice access key not set"
            Log.e(TAG, error)
            onError?.invoke(error)
            return
        }
        
        if (isListening) {
            Log.d(TAG, "Already listening")
            return
        }
        
        try {
            Log.d(TAG, "Starting wake word detection with custom keyword: $keywordPath")
            
            porcupineManager = PorcupineManager.Builder()
                .setAccessKey(accessKey)
                .setKeywordPath(keywordPath)
                .setSensitivity(sensitivity)
                .build(context) { _ ->
                    Log.d(TAG, "🎤 WAKE WORD DETECTED!")
                    onWakeWordDetected?.invoke("custom")
                }
            
            porcupineManager?.start()
            isListening = true
            onStatusChanged?.invoke(true)
            Log.d(TAG, "✅ Custom wake word detection started")
            
        } catch (e: PorcupineException) {
            val error = "Failed to start custom wake word detection: ${e.message}"
            Log.e(TAG, error, e)
            onError?.invoke(error)
            isListening = false
            onStatusChanged?.invoke(false)
        }
    }
    
    /**
     * Stop listening for wake words
     */
    fun stopListening() {
        if (!isListening) {
            return
        }
        
        try {
            porcupineManager?.stop()
            porcupineManager?.delete()
            porcupineManager = null
            isListening = false
            onStatusChanged?.invoke(false)
            Log.d(TAG, "Wake word detection stopped")
        } catch (e: PorcupineException) {
            Log.e(TAG, "Error stopping wake word detection", e)
        }
    }
    
    /**
     * Pause listening temporarily (e.g., while recording for OpenClaw)
     */
    fun pauseListening() {
        try {
            porcupineManager?.stop()
            Log.d(TAG, "Wake word detection paused")
        } catch (e: PorcupineException) {
            Log.e(TAG, "Error pausing wake word detection", e)
        }
    }
    
    /**
     * Resume listening after pause
     */
    fun resumeListening() {
        if (!isListening) {
            return
        }
        
        try {
            porcupineManager?.start()
            Log.d(TAG, "Wake word detection resumed")
        } catch (e: PorcupineException) {
            Log.e(TAG, "Error resuming wake word detection", e)
        }
    }
    
    fun isCurrentlyListening(): Boolean = isListening
    
    /**
     * Clean up resources
     */
    fun destroy() {
        stopListening()
        instance = null
    }
}
