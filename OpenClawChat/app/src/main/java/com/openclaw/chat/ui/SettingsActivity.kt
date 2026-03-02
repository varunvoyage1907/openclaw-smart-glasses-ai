package com.openclaw.chat.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.Build
import android.os.Bundle
import android.util.Base64
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.openclaw.chat.R
import com.openclaw.chat.databinding.ActivitySettingsBinding
import com.openclaw.chat.glasses.GlassesManager
import com.openclaw.chat.wakeword.WakeWordManager
import ai.picovoice.porcupine.Porcupine
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

class SettingsActivity : AppCompatActivity() {
    
    companion object {
        // Bulbul v2 voices - VERIFIED WORKING via API testing
        // Model: bulbul:v2 - Stable model with 7 voices
        // Note: bulbul:v3 is currently returning 500 errors from Sarvam API
        // Parameters supported: pace (0.3-3.0), pitch (-0.75 to 0.75), loudness (0.3-3.0)
        
        val FEMALE_VOICES = listOf(
            "anushka" to "Anushka (Female - Default)",
            "manisha" to "Manisha (Female - Warm)",
            "vidya" to "Vidya (Female - Clear)",
            "arya" to "Arya (Female - Energetic)"
        )
        
        val MALE_VOICES = listOf(
            "abhilash" to "Abhilash (Male - Deep)",
            "karun" to "Karun (Male - Professional)",
            "hitesh" to "Hitesh (Male - Friendly)"
        )
        
        val ALL_VOICES = FEMALE_VOICES + MALE_VOICES
        
        // Supported languages for TTS preprocessing (BCP-47 format)
        // These are used for text normalization
        // The TTS supports code-mixed text (Hindi+English etc.) automatically
        val SUPPORTED_LANGUAGES = listOf(
            "hi-IN",  // Hindi
            "en-IN",  // English (Indian)
            "ta-IN",  // Tamil
            "te-IN",  // Telugu
            "bn-IN",  // Bengali
            "mr-IN",  // Marathi
            "gu-IN",  // Gujarati
            "kn-IN",  // Kannada
            "ml-IN",  // Malayalam
            "pa-IN",  // Punjabi
            "od-IN"   // Odia
        )
        
        // ElevenLabs Models - Most advanced TTS models
        val ELEVENLABS_MODELS = listOf(
            "eleven_flash_v2_5" to "Flash v2.5 (Fastest, Low Latency)",
            "eleven_turbo_v2_5" to "Turbo v2.5 (Fast, High Quality)",
            "eleven_multilingual_v2" to "Multilingual v2 (Best Quality, 29 Languages)",
            "eleven_v3" to "Eleven v3 (Most Expressive, 70+ Languages)"
        )
        
        // ElevenLabs Popular Voices - voice_id to display name
        val ELEVENLABS_VOICES = listOf(
            "pNInz6obpgDQGcFmaJgB" to "Adam (Male, American - Dominant)",
            "EXAVITQu4vr4xnSDxMaL" to "Sarah (Female, American - Confident)",
            "JBFqnCBsd6RMkjVDRZzb" to "George (Male, British - Storyteller)",
            "onwK4e9ZLuTAKqWW03F9" to "Daniel (Male, British - Broadcaster)",
            "Xb7hH8MSUJpSbSDYk0k2" to "Alice (Female, British - Educator)",
            "XrExE9yKIg1WjnnlVkGX" to "Matilda (Female, American - Professional)",
            "cgSgspJ2msm6clMCkdW9" to "Jessica (Female, American - Playful)",
            "CwhRBWXzGAHq8TQ4Fs17" to "Roger (Male, American - Casual)",
            "IKne3meq5aSn9XLyUdCD" to "Charlie (Male, Australian - Energetic)",
            "nPczCjzI2devNBz1zQrb" to "Brian (Male, American - Deep)",
            "pFZP5JQG7iQjIQuC4Bku" to "Lily (Female, British - Actress)",
            "iP95p4xoKVk53GoZ742B" to "Chris (Male, American - Charming)",
            "N2lVS1w4EtoT3dr4eOWO" to "Callum (Male, American - Husky)",
            "TX3LPaxmHKxFdv7VOQHJ" to "Liam (Male, American - Social Media)",
            "SAz9YHcvj6GT2YYXdXww" to "River (Neutral, American - Informative)",
            "iWNf11sz1GrUE4ppxTOL" to "Viraj (Male, Indian - Energetic)",
            "jUjRbhZWoMK4aDciW36V" to "Anika (Female, Indian - Professional)",
            "tVeibrRmkweME2rrFZAs" to "Abhii (Male, Indian - Natural)"
        )
    }
    
    private lateinit var binding: ActivitySettingsBinding
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var mediaPlayer: MediaPlayer? = null
    private lateinit var glassesManager: GlassesManager
    
    // Microphone test
    private var testAudioRecord: AudioRecord? = null
    private var isMicTesting = false
    private var micTestJob: Job? = null
    private val audioManager: AudioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }
    
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    
    private var selectedVoice = "anushka"  // Default voice for bulbul:v2
    private var speechPace = 1.0f  // Default pace (v2 range: 0.3-3.0)
    
    // Voice provider selection
    private var voiceProvider = "sarvam"  // "sarvam" or "elevenlabs"
    
    // ElevenLabs settings
    private var elevenLabsApiKey = ""
    private var selectedElevenLabsModel = "eleven_flash_v2_5"
    private var selectedElevenLabsVoice = "pNInz6obpgDQGcFmaJgB"  // Adam
    private var elevenLabsStability = 0.5f
    private var elevenLabsSimilarity = 0.75f
    
    // Wake word settings
    private var wakeWordEnabled = false
    private var selectedWakeWord = "JARVIS"
    
    // Auto image capture setting
    private var autoImageCaptureEnabled = true
    
    // Background service setting
    private var backgroundServiceEnabled = true
    
    // Available wake words from Porcupine
    val WAKE_WORDS = listOf(
        "JARVIS" to "Jarvis",
        "COMPUTER" to "Computer",
        "ALEXA" to "Alexa",
        "HEY_GOOGLE" to "Hey Google",
        "OK_GOOGLE" to "OK Google",
        "HEY_SIRI" to "Hey Siri",
        "PICOVOICE" to "Picovoice",
        "PORCUPINE" to "Porcupine",
        "BUMBLEBEE" to "Bumblebee",
        "BLUEBERRY" to "Blueberry",
        "GRAPEFRUIT" to "Grapefruit",
        "GRASSHOPPER" to "Grasshopper",
        "TERMINATOR" to "Terminator"
    )
    
    private val glassesScanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            updateGlassesUI()
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        
        glassesManager = GlassesManager.getInstance(this)
        
        setupSpinners()
        setupSeekBar()
        loadSettings()
        setupButtons()
        setupGlasses()
        observeGlassesState()
    }
    
    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        mediaPlayer?.release()
        mediaPlayer = null
    }
    
    private fun setupSpinners() {
        // Voice Spinner - bulbul:v3 voices
        val voiceNames = ALL_VOICES.map { it.second }
        val voiceAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, voiceNames)
        voiceAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerVoice.adapter = voiceAdapter
        
        binding.spinnerVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedVoice = ALL_VOICES[position].first
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        
        // Hide language spinner - language is auto-detected from STT
        binding.spinnerLanguage.visibility = View.GONE
        
        // ElevenLabs Model Spinner
        val modelNames = ELEVENLABS_MODELS.map { it.second }
        val modelAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, modelNames)
        modelAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerElevenLabsModel.adapter = modelAdapter
        
        binding.spinnerElevenLabsModel.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedElevenLabsModel = ELEVENLABS_MODELS[position].first
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        
        // ElevenLabs Voice Spinner
        val elevenVoiceNames = ELEVENLABS_VOICES.map { it.second }
        val elevenVoiceAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, elevenVoiceNames)
        elevenVoiceAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerElevenLabsVoice.adapter = elevenVoiceAdapter
        
        binding.spinnerElevenLabsVoice.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedElevenLabsVoice = ELEVENLABS_VOICES[position].first
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        
        // Wake Word Spinner
        val wakeWordNames = WAKE_WORDS.map { it.second }
        val wakeWordAdapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, wakeWordNames)
        wakeWordAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerWakeWord.adapter = wakeWordAdapter
        
        binding.spinnerWakeWord.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedWakeWord = WAKE_WORDS[position].first
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }
    
    private fun setupSeekBar() {
        // SeekBar: 0-15 maps to 0.5x - 2.0x (step of 0.1)
        binding.seekBarPace.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                speechPace = 0.5f + (progress * 0.1f)
                binding.tvPaceValue.text = String.format("%.1fx", speechPace)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        
        // ElevenLabs Stability SeekBar: 0-100 maps to 0.0 - 1.0
        binding.seekBarElevenLabsStability.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                elevenLabsStability = progress / 100f
                binding.tvElevenLabsStability.text = String.format("%.2f", elevenLabsStability)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        
        // ElevenLabs Similarity SeekBar: 0-100 maps to 0.0 - 1.0
        binding.seekBarElevenLabsSimilarity.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                elevenLabsSimilarity = progress / 100f
                binding.tvElevenLabsSimilarity.text = String.format("%.2f", elevenLabsSimilarity)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
    }
    
    private fun loadSettings() {
        val prefs = getSharedPreferences("openclaw_config", MODE_PRIVATE)
        
        // OpenClaw settings
        binding.etOpenClawUrl.setText(
            prefs.getString("openclaw_url", "http://76.13.247.120:59269")
        )
        binding.etOpenClawToken.setText(
            prefs.getString("openclaw_token", "")
        )
        binding.etSystemPrompt.setText(
            prefs.getString("system_prompt", "You are a helpful AI assistant. Be concise and friendly.")
        )
        
        // Sarvam AI settings
        binding.etSarvamApiKey.setText(
            prefs.getString("sarvam_api_key", "")
        )
        
        // Voice selection (bulbul:v2 default is "anushka")
        selectedVoice = prefs.getString("sarvam_voice", "anushka") ?: "anushka"
        val voiceIndex = ALL_VOICES.indexOfFirst { it.first == selectedVoice }
        if (voiceIndex >= 0) {
            binding.spinnerVoice.setSelection(voiceIndex)
        }
        
        // Speech pace (bulbul:v2 range: 0.3-3.0, default 1.0)
        speechPace = prefs.getFloat("sarvam_pace", 1.0f)
        val paceProgress = ((speechPace - 0.5f) / 0.1f).toInt().coerceIn(0, 15)
        binding.seekBarPace.progress = paceProgress
        binding.tvPaceValue.text = String.format("%.1fx", speechPace)
        
        // Voice provider selection
        voiceProvider = prefs.getString("voice_provider", "sarvam") ?: "sarvam"
        if (voiceProvider == "elevenlabs") {
            binding.radioElevenLabs.isChecked = true
            binding.sarvamSection.visibility = View.GONE
            binding.elevenLabsSection.visibility = View.VISIBLE
        } else {
            binding.radioSarvam.isChecked = true
            binding.sarvamSection.visibility = View.VISIBLE
            binding.elevenLabsSection.visibility = View.GONE
        }
        
        // ElevenLabs settings
        elevenLabsApiKey = prefs.getString("elevenlabs_api_key", "") ?: ""
        binding.etElevenLabsApiKey.setText(elevenLabsApiKey)
        
        selectedElevenLabsModel = prefs.getString("elevenlabs_model", "eleven_flash_v2_5") ?: "eleven_flash_v2_5"
        val modelIndex = ELEVENLABS_MODELS.indexOfFirst { it.first == selectedElevenLabsModel }
        if (modelIndex >= 0) {
            binding.spinnerElevenLabsModel.setSelection(modelIndex)
        }
        
        selectedElevenLabsVoice = prefs.getString("elevenlabs_voice", "pNInz6obpgDQGcFmaJgB") ?: "pNInz6obpgDQGcFmaJgB"
        val elevenVoiceIndex = ELEVENLABS_VOICES.indexOfFirst { it.first == selectedElevenLabsVoice }
        if (elevenVoiceIndex >= 0) {
            binding.spinnerElevenLabsVoice.setSelection(elevenVoiceIndex)
        }
        
        elevenLabsStability = prefs.getFloat("elevenlabs_stability", 0.5f)
        binding.seekBarElevenLabsStability.progress = (elevenLabsStability * 100).toInt()
        binding.tvElevenLabsStability.text = String.format("%.2f", elevenLabsStability)
        
        elevenLabsSimilarity = prefs.getFloat("elevenlabs_similarity", 0.75f)
        binding.seekBarElevenLabsSimilarity.progress = (elevenLabsSimilarity * 100).toInt()
        binding.tvElevenLabsSimilarity.text = String.format("%.2f", elevenLabsSimilarity)
        
        // Wake word settings
        wakeWordEnabled = prefs.getBoolean("wake_word_enabled", false)
        binding.switchWakeWord.isChecked = wakeWordEnabled
        
        selectedWakeWord = prefs.getString("wake_word", "JARVIS") ?: "JARVIS"
        val wakeWordIndex = WAKE_WORDS.indexOfFirst { it.first == selectedWakeWord }
        if (wakeWordIndex >= 0) {
            binding.spinnerWakeWord.setSelection(wakeWordIndex)
        }
        
        binding.etPicovoiceKey.setText(prefs.getString("picovoice_key", "") ?: "")
        
        // Auto image capture setting (default: enabled)
        autoImageCaptureEnabled = prefs.getBoolean("auto_image_capture", true)
        binding.switchAutoCapture.isChecked = autoImageCaptureEnabled
        
        // Background service setting (default: enabled)
        backgroundServiceEnabled = prefs.getBoolean("background_service", true)
        binding.switchBackgroundService.isChecked = backgroundServiceEnabled
        
        updateWakeWordStatus()
    }
    
    private fun updateWakeWordStatus() {
        val picovoiceKey = binding.etPicovoiceKey.text.toString().trim()
        
        if (!wakeWordEnabled) {
            binding.tvWakeWordStatus.text = "Wake word disabled"
            binding.viewWakeWordStatus.setBackgroundResource(R.drawable.status_indicator_disconnected)
        } else if (picovoiceKey.isEmpty()) {
            binding.tvWakeWordStatus.text = "Enter Picovoice key to enable"
            binding.viewWakeWordStatus.setBackgroundResource(R.drawable.status_indicator_disconnected)
        } else {
            val wakeWordName = WAKE_WORDS.find { it.first == selectedWakeWord }?.second ?: selectedWakeWord
            binding.tvWakeWordStatus.text = "Ready - say \"$wakeWordName\" to activate"
            binding.viewWakeWordStatus.setBackgroundResource(R.drawable.status_indicator_connected)
        }
    }
    
    private fun setupButtons() {
        binding.btnSave.setOnClickListener {
            saveSettings()
        }
        
        binding.btnBack.setOnClickListener {
            finish()
        }
        
        binding.btnTest.setOnClickListener {
            testConnection()
        }
        
        binding.btnTestVoice.setOnClickListener {
            testVoice()
        }
        
        binding.btnTestElevenLabs.setOnClickListener {
            testElevenLabsVoice()
        }
        
        binding.btnResetPrompt.setOnClickListener {
            binding.etSystemPrompt.setText("You are a helpful AI assistant. Be concise and friendly.")
        }
        
        // Voice provider toggle
        binding.radioGroupVoiceProvider.setOnCheckedChangeListener { _, checkedId ->
            when (checkedId) {
                R.id.radioSarvam -> {
                    voiceProvider = "sarvam"
                    binding.sarvamSection.visibility = View.VISIBLE
                    binding.elevenLabsSection.visibility = View.GONE
                }
                R.id.radioElevenLabs -> {
                    voiceProvider = "elevenlabs"
                    binding.sarvamSection.visibility = View.GONE
                    binding.elevenLabsSection.visibility = View.VISIBLE
                }
            }
        }
        
        // Wake word toggle
        binding.switchWakeWord.setOnCheckedChangeListener { _, isChecked ->
            wakeWordEnabled = isChecked
            updateWakeWordStatus()
        }
        
        // Microphone test button
        binding.btnTestMic.setOnClickListener {
            if (isMicTesting) {
                stopMicTest()
            } else {
                startMicTest()
            }
        }
    }
    
    private fun saveSettings() {
        val url = binding.etOpenClawUrl.text.toString().trim()
        val token = binding.etOpenClawToken.text.toString().trim()
        val systemPrompt = binding.etSystemPrompt.text.toString().trim()
        val sarvamApiKey = binding.etSarvamApiKey.text.toString().trim()
        val picovoiceKey = binding.etPicovoiceKey.text.toString().trim()
        val elevenLabsKey = binding.etElevenLabsApiKey.text.toString().trim()
        
        if (url.isEmpty()) {
            Toast.makeText(this, "OpenClaw URL cannot be empty", Toast.LENGTH_SHORT).show()
            return
        }
        
        // Update auto capture from switch state
        autoImageCaptureEnabled = binding.switchAutoCapture.isChecked
        
        // Update background service from switch state
        backgroundServiceEnabled = binding.switchBackgroundService.isChecked
        
        getSharedPreferences("openclaw_config", MODE_PRIVATE)
            .edit()
            .putString("openclaw_url", url)
            .putString("openclaw_token", token)
            .putString("system_prompt", systemPrompt)
            // Voice provider selection
            .putString("voice_provider", voiceProvider)
            // Sarvam AI settings
            .putString("sarvam_api_key", sarvamApiKey)
            .putString("sarvam_voice", selectedVoice)
            .putFloat("sarvam_pace", speechPace)
            // ElevenLabs settings
            .putString("elevenlabs_api_key", elevenLabsKey)
            .putString("elevenlabs_model", selectedElevenLabsModel)
            .putString("elevenlabs_voice", selectedElevenLabsVoice)
            .putFloat("elevenlabs_stability", elevenLabsStability)
            .putFloat("elevenlabs_similarity", elevenLabsSimilarity)
            // Wake word and other settings
            .putBoolean("wake_word_enabled", wakeWordEnabled)
            .putString("wake_word", selectedWakeWord)
            .putString("picovoice_key", picovoiceKey)
            .putBoolean("auto_image_capture", autoImageCaptureEnabled)
            .putBoolean("background_service", backgroundServiceEnabled)
            .apply()
        
        Toast.makeText(this, "Settings saved!", Toast.LENGTH_SHORT).show()
        finish()
    }
    
    private fun testConnection() {
        val url = binding.etOpenClawUrl.text.toString().trim()
        val token = binding.etOpenClawToken.text.toString().trim()
        
        if (url.isEmpty()) {
            Toast.makeText(this, "Enter URL first", Toast.LENGTH_SHORT).show()
            return
        }
        
        if (token.isEmpty()) {
            Toast.makeText(this, "Enter API token first", Toast.LENGTH_SHORT).show()
            return
        }
        
        binding.tvTestResult.text = "Testing HTTP API connection..."
        binding.btnTest.isEnabled = false
        
        scope.launch {
            try {
                // Ensure URL ends with /v1/chat/completions
                var apiUrl = url.trimEnd('/')
                if (!apiUrl.endsWith("/v1/chat/completions")) {
                    apiUrl = "$apiUrl/v1/chat/completions"
                }
                
                val result = withContext(Dispatchers.IO) {
                    try {
                        // Send a simple test request
                        val testBody = JSONObject().apply {
                            put("model", "claude-3-haiku-20240307")
                            put("messages", org.json.JSONArray().apply {
                                put(JSONObject().apply {
                                    put("role", "user")
                                    put("content", "Hi")
                                })
                            })
                            put("max_tokens", 10)
                        }
                        
                        val request = Request.Builder()
                            .url(apiUrl)
                            .addHeader("Content-Type", "application/json")
                            .addHeader("Authorization", "Bearer $token")
                            .post(testBody.toString().toRequestBody("application/json".toMediaType()))
                            .build()
                        
                        val response = httpClient.newCall(request).execute()
                        val body = response.body?.string() ?: ""
                        Triple(response.code, body, response.isSuccessful)
                    } catch (e: Exception) {
                        Triple(-1, e.message ?: "Connection failed", false)
                    }
                }
                
                binding.tvTestResult.text = when {
                    result.first == 200 -> "✅ API connected successfully!\nEndpoint: $apiUrl"
                    result.first == 401 -> "❌ Invalid API token"
                    result.first == -1 -> "❌ Connection failed:\n${result.second}"
                    else -> "⚠️ Response: ${result.first}\n${result.second.take(200)}"
                }
                
            } catch (e: Exception) {
                binding.tvTestResult.text = "❌ Connection failed:\n${e.message}"
            } finally {
                binding.btnTest.isEnabled = true
            }
        }
    }
    
    private fun testVoice() {
        val apiKey = binding.etSarvamApiKey.text.toString().trim()
        
        if (apiKey.isEmpty()) {
            binding.tvVoiceTestResult.text = "❌ Enter Sarvam AI API key first"
            return
        }
        
        binding.tvVoiceTestResult.text = "🔊 Testing voice with bulbul:v2..."
        binding.btnTestVoice.isEnabled = false
        
        scope.launch {
            try {
                // Multi-language test text (Hindi + English code-mixed)
                // This demonstrates the multi-language capability
                val testText = "Hello! नमस्ते! I am your AI assistant. मैं आपकी मदद के लिए तैयार हूं।"
                
                val audioFile = withContext(Dispatchers.IO) {
                    fetchTtsAudio(apiKey, testText)
                }
                
                if (audioFile != null) {
                    withContext(Dispatchers.Main) {
                        playAudio(audioFile)
                        binding.tvVoiceTestResult.text = "✅ Voice: $selectedVoice | Model: bulbul:v2 | Pace: ${String.format("%.1f", speechPace)}x"
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        binding.tvVoiceTestResult.text = "❌ Failed to generate audio"
                    }
                }
                
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.tvVoiceTestResult.text = "❌ Error: ${e.message}"
                }
            } finally {
                withContext(Dispatchers.Main) {
                    binding.btnTestVoice.isEnabled = true
                }
            }
        }
    }
    
    private fun testElevenLabsVoice() {
        val apiKey = binding.etElevenLabsApiKey.text.toString().trim()
        
        if (apiKey.isEmpty()) {
            binding.tvElevenLabsTestResult.text = "❌ Enter ElevenLabs API key first"
            return
        }
        
        val voiceName = ELEVENLABS_VOICES.find { it.first == selectedElevenLabsVoice }?.second ?: "Unknown"
        val modelName = ELEVENLABS_MODELS.find { it.first == selectedElevenLabsModel }?.second ?: selectedElevenLabsModel
        
        binding.tvElevenLabsTestResult.text = "🔊 Testing ElevenLabs voice..."
        binding.btnTestElevenLabs.isEnabled = false
        
        scope.launch {
            try {
                val testText = "Hello! This is a test of ElevenLabs text to speech. The voice quality is amazing and supports multiple languages."
                
                val audioFile = withContext(Dispatchers.IO) {
                    fetchElevenLabsTtsAudio(apiKey, testText)
                }
                
                if (audioFile != null) {
                    withContext(Dispatchers.Main) {
                        playAudio(audioFile)
                        binding.tvElevenLabsTestResult.text = "✅ Voice: $voiceName\nModel: $modelName\nStability: ${String.format("%.2f", elevenLabsStability)} | Similarity: ${String.format("%.2f", elevenLabsSimilarity)}"
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        binding.tvElevenLabsTestResult.text = "❌ Failed to generate audio"
                    }
                }
                
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    binding.tvElevenLabsTestResult.text = "❌ Error: ${e.message}"
                }
            } finally {
                withContext(Dispatchers.Main) {
                    binding.btnTestElevenLabs.isEnabled = true
                }
            }
        }
    }
    
    private fun fetchElevenLabsTtsAudio(apiKey: String, text: String): File? {
        // ElevenLabs TTS API
        // Endpoint: POST /v1/text-to-speech/{voice_id}
        // Uses streaming response for faster playback
        val json = JSONObject().apply {
            put("text", text)
            put("model_id", selectedElevenLabsModel)
            put("voice_settings", JSONObject().apply {
                put("stability", elevenLabsStability.toDouble())
                put("similarity_boost", elevenLabsSimilarity.toDouble())
                put("style", 0.0)
                put("use_speaker_boost", true)
            })
        }
        
        android.util.Log.d("ElevenLabsTTS", "Request: voice=$selectedElevenLabsVoice, model=$selectedElevenLabsModel")
        
        val request = Request.Builder()
            .url("https://api.elevenlabs.io/v1/text-to-speech/$selectedElevenLabsVoice")
            .addHeader("xi-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "audio/mpeg")
            .post(json.toString().toRequestBody("application/json".toMediaType()))
            .build()
        
        val response = httpClient.newCall(request).execute()
        
        android.util.Log.d("ElevenLabsTTS", "Response code: ${response.code}")
        
        if (response.isSuccessful) {
            // Response is raw MP3 audio bytes
            val audioFile = File(cacheDir, "elevenlabs_test_${System.currentTimeMillis()}.mp3")
            response.body?.byteStream()?.use { inputStream ->
                FileOutputStream(audioFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            
            android.util.Log.d("ElevenLabsTTS", "Audio file size: ${audioFile.length()} bytes")
            
            if (audioFile.length() > 100) {
                return audioFile
            } else {
                audioFile.delete()
                android.util.Log.e("ElevenLabsTTS", "Audio file too small")
            }
        } else {
            val errorBody = response.body?.string()
            android.util.Log.e("ElevenLabsTTS", "API error: ${response.code} - $errorBody")
        }
        
        return null
    }
    
    private fun fetchTtsAudio(apiKey: String, text: String): File? {
        // Bulbul v2 API format - VERIFIED WORKING
        // - text: single string
        // - target_language_code: for text normalization
        // - speaker: voice name (anushka, manisha, vidya, arya, abhilash, karun, hitesh)
        // - model: "bulbul:v2"
        // - pace: 0.3-3.0 (default 1.0)
        // - pitch: -0.75 to 0.75 (default 0.0)
        // - loudness: 0.3-3.0 (default 1.0)
        // - enable_preprocessing: true for code-mixed text
        val json = JSONObject().apply {
            put("text", text)
            put("target_language_code", "hi-IN")  // Used for text normalization
            put("speaker", selectedVoice)
            put("model", "bulbul:v2")
            put("pace", speechPace.toDouble())
            put("enable_preprocessing", true)  // Better handling of mixed-language text
            put("speech_sample_rate", 22050)  // v2 default
        }
        
        android.util.Log.d("SarvamTTS", "Request: ${json.toString()}")
        
        val request = Request.Builder()
            .url("https://api.sarvam.ai/text-to-speech")
            .addHeader("api-subscription-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(json.toString().toRequestBody("application/json".toMediaType()))
            .build()
        
        val response = httpClient.newCall(request).execute()
        val responseBody = response.body?.string()
        
        android.util.Log.d("SarvamTTS", "Response code: ${response.code}")
        android.util.Log.d("SarvamTTS", "Response body: ${responseBody?.take(500)}")
        
        if (response.isSuccessful && responseBody != null) {
            val responseJson = JSONObject(responseBody)
            
            // v2 returns audios as array
            val audiosArray = responseJson.optJSONArray("audios")
            if (audiosArray != null && audiosArray.length() > 0) {
                val audioBase64 = audiosArray.getString(0)
                android.util.Log.d("SarvamTTS", "Audio base64 length: ${audioBase64.length}")
                
                val audioData = Base64.decode(audioBase64, Base64.DEFAULT)
                val audioFile = File(cacheDir, "test_voice_${System.currentTimeMillis()}.wav")
                FileOutputStream(audioFile).use { it.write(audioData) }
                return audioFile
            } else {
                android.util.Log.e("SarvamTTS", "No audios array in response")
            }
        } else {
            android.util.Log.e("SarvamTTS", "API error: ${response.code} - $responseBody")
        }
        
        return null
    }
    
    private fun playAudio(file: File) {
        mediaPlayer?.release()
        mediaPlayer = MediaPlayer().apply {
            setDataSource(file.absolutePath)
            prepare()
            setOnCompletionListener {
                file.delete()
            }
            start()
        }
    }
    
    private fun setupGlasses() {
        binding.btnScanGlasses.setOnClickListener {
            glassesScanLauncher.launch(Intent(this, GlassesScanActivity::class.java))
        }
        
        binding.btnDisconnectGlasses.setOnClickListener {
            glassesManager.disconnect()
            Toast.makeText(this, "Disconnecting from glasses...", Toast.LENGTH_SHORT).show()
        }
        
        updateGlassesUI()
    }
    
    private fun observeGlassesState() {
        lifecycleScope.launch {
            glassesManager.connectionState.collectLatest { state ->
                updateGlassesUI()
            }
        }
        
        lifecycleScope.launch {
            glassesManager.batteryLevel.collectLatest { battery ->
                if (battery > 0 && glassesManager.isConnected()) {
                    binding.tvGlassesBattery.text = "$battery%"
                    binding.tvGlassesBattery.visibility = View.VISIBLE
                } else {
                    binding.tvGlassesBattery.visibility = View.GONE
                }
            }
        }
    }
    
    private fun updateGlassesUI() {
        val isConnected = glassesManager.isConnected()
        val deviceName = glassesManager.connectedDeviceName.value
        
        if (isConnected && deviceName != null) {
            binding.tvGlassesStatus.text = deviceName
            binding.viewGlassesStatus.setBackgroundResource(R.drawable.status_indicator_connected)
            binding.btnScanGlasses.text = "Connected"
            binding.btnScanGlasses.isEnabled = false
            binding.btnDisconnectGlasses.isEnabled = true
            binding.btnDisconnectGlasses.alpha = 1.0f
            binding.tvGlassesInfo.text = "Glasses connected and ready for image capture"
        } else {
            binding.tvGlassesStatus.text = "Not Connected"
            binding.viewGlassesStatus.setBackgroundResource(R.drawable.status_indicator_disconnected)
            binding.btnScanGlasses.text = "Scan"
            binding.btnScanGlasses.isEnabled = true
            binding.btnDisconnectGlasses.isEnabled = false
            binding.btnDisconnectGlasses.alpha = 0.5f
            binding.tvGlassesBattery.visibility = View.GONE
            binding.tvGlassesInfo.text = "Tap Scan to find nearby glasses"
        }
    }
    
    // ==================== Microphone Test Functions ====================
    
    @SuppressLint("MissingPermission")
    private fun startMicTest() {
        isMicTesting = true
        binding.btnTestMic.text = "⏹️ Stop Test"
        binding.tvMicTestResult.text = "Starting microphone test..."
        
        val isGlassesConnected = glassesManager.isConnected()
        
        // Force audio to Bluetooth if glasses connected
        if (isGlassesConnected) {
            forceAudioToBluetoothMic()
        }
        
        // Use 8kHz for Bluetooth SCO (native SCO sample rate) or 16kHz for phone mic
        val sampleRate = if (isGlassesConnected) 8000 else 16000
        val bufferSize = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        
        try {
            // Try different audio sources for better Bluetooth mic capture
            // VOICE_COMMUNICATION applies echo cancellation which can reduce volume
            // MIC is raw input without processing
            val audioSource = if (isGlassesConnected) {
                // Try MIC first for raw unprocessed audio from BT
                MediaRecorder.AudioSource.MIC
            } else {
                MediaRecorder.AudioSource.MIC
            }
            
            testAudioRecord = AudioRecord(
                audioSource,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize * 2
            )
            
            if (testAudioRecord?.state != AudioRecord.STATE_INITIALIZED) {
                binding.tvMicTestResult.text = "❌ Failed to initialize microphone"
                stopMicTest()
                return
            }
            
            // Set preferred device to Bluetooth if glasses connected
            if (isGlassesConnected) {
                val btMicDevice = findBluetoothScoInputDevice()
                if (btMicDevice != null) {
                    testAudioRecord?.setPreferredDevice(btMicDevice)
                }
            }
            
            testAudioRecord?.startRecording()
            
            // Get actual routed device
            val routedDevice = testAudioRecord?.routedDevice
            val deviceName = routedDevice?.productName ?: "Unknown"
            val deviceType = routedDevice?.type ?: -1
            val isBluetoothMic = deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
            
            // Start monitoring audio levels
            micTestJob = scope.launch(Dispatchers.IO) {
                val buffer = ByteArray(bufferSize)
                var maxLevelSeen = 0
                
                while (isMicTesting) {
                    val read = testAudioRecord?.read(buffer, 0, buffer.size) ?: 0
                    if (read > 0) {
                        // Calculate RMS audio level with proper signed 16-bit handling
                        var sum = 0L
                        var maxSample = 0
                        for (i in 0 until read step 2) {
                            if (i + 1 < read) {
                                // Proper signed 16-bit conversion
                                val low = buffer[i].toInt() and 0xFF
                                val high = buffer[i + 1].toInt()
                                val sample = (high shl 8) or low
                                val absSample = kotlin.math.abs(sample)
                                if (absSample > maxSample) maxSample = absSample
                                sum += sample.toLong() * sample.toLong()
                            }
                        }
                        val numSamples = read / 2
                        val rms = kotlin.math.sqrt(sum.toDouble() / numSamples).toInt()
                        
                        // Scale level more sensitively for Bluetooth mic
                        // BT SCO mic typically has lower gain
                        val scaleFactor = if (isBluetoothMic) 20 else 100
                        val level = (rms / scaleFactor).coerceIn(0, 100)
                        if (level > maxLevelSeen) maxLevelSeen = level
                        
                        // Create visual level bar
                        val bars = "█".repeat((level / 5).coerceIn(0, 20))
                        val emptyBars = "░".repeat(20 - (level / 5).coerceIn(0, 20))
                        
                        withContext(Dispatchers.Main) {
                            val micIcon = if (isBluetoothMic) "🎧" else "📱"
                            val micType = if (isBluetoothMic) "GLASSES MIC" else "PHONE MIC"
                            val warning = if (isGlassesConnected && !isBluetoothMic) {
                                "\n\n⚠️ WARNING: Glasses connected but\nusing PHONE microphone!"
                            } else ""
                            
                            binding.tvMicTestResult.text = """
                                |$micIcon $micType
                                |Device: $deviceName
                                |Sample Rate: ${sampleRate}Hz
                                |
                                |Audio Level: $level% (max: $maxLevelSeen%)
                                |[$bars$emptyBars]
                                |Raw RMS: $rms | Peak: $maxSample
                                |
                                |Speak and watch the level move.
                                |Go to another room to verify.$warning
                            """.trimMargin()
                        }
                    }
                    delay(100)
                }
            }
            
        } catch (e: Exception) {
            binding.tvMicTestResult.text = "❌ Error: ${e.message}"
            stopMicTest()
        }
    }
    
    private fun stopMicTest() {
        isMicTesting = false
        micTestJob?.cancel()
        micTestJob = null
        
        try {
            testAudioRecord?.stop()
            testAudioRecord?.release()
        } catch (e: Exception) {}
        testAudioRecord = null
        
        binding.btnTestMic.text = "🎤 Test Microphone"
        binding.tvMicTestResult.text = "Test stopped. Tap to test again."
    }
    
    @SuppressLint("MissingPermission")
    private fun forceAudioToBluetoothMic() {
        audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
        
        @Suppress("DEPRECATION")
        audioManager.isBluetoothScoOn = true
        audioManager.startBluetoothSco()
        
        @Suppress("DEPRECATION")
        audioManager.isSpeakerphoneOn = false
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            audioManager.clearCommunicationDevice()
            val btScoDevice = findBluetoothScoOutputDevice()
            if (btScoDevice != null) {
                audioManager.setCommunicationDevice(btScoDevice)
            }
        }
        
        // Wait for SCO to establish
        Thread.sleep(300)
    }
    
    private fun findBluetoothScoInputDevice(): AudioDeviceInfo? {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
        for (device in devices) {
            if (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return device
            }
        }
        for (device in devices) {
            if (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                return device
            }
        }
        return null
    }
    
    private fun findBluetoothScoOutputDevice(): AudioDeviceInfo? {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        for (device in devices) {
            if (device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return device
            }
        }
        for (device in devices) {
            if (device.type == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                return device
            }
        }
        return null
    }
}
