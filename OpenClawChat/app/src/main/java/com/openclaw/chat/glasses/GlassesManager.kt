package com.openclaw.chat.glasses

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import com.oudmon.ble.base.bluetooth.BleOperateManager
import com.oudmon.ble.base.bluetooth.DeviceManager
import com.oudmon.ble.base.communication.LargeDataHandler
import com.oudmon.ble.base.communication.bigData.resp.GlassesDeviceNotifyListener
import com.oudmon.ble.base.communication.bigData.resp.GlassesDeviceNotifyRsp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages connection and communication with smart glasses via BLE.
 * Uses the Oudmon SDK (glasses_sdk.aar)
 * 
 * Image capture flow:
 * 1. Register notification listener
 * 2. Send command to trigger AI photo
 * 3. Wait for 0x02 notification
 * 4. Call getPictureThumbnails() to receive image data in chunks
 * 
 * This is a SINGLETON to ensure callbacks persist across activities.
 */
class GlassesManager private constructor(private var context: Context) {
    
    companion object {
        private const val TAG = "GlassesManager"
        private const val LISTENER_ID = 100
        
        // AI Photo command: 0x02, 0x01, 0x06, thumbnailSize, thumbnailSize, 0x02
        // thumbnailSize: 0-6 (higher = better quality)
        private const val THUMBNAIL_SIZE: Byte = 0x04
        
        @Volatile
        private var instance: GlassesManager? = null
        
        fun getInstance(context: Context): GlassesManager {
            return instance ?: synchronized(this) {
                instance ?: GlassesManager(context.applicationContext).also { 
                    instance = it 
                    Log.d(TAG, "Created GlassesManager singleton instance")
                }
            }
        }
    }
    
    fun updateContext(newContext: Context) {
        this.context = newContext.applicationContext
    }
    
    enum class ConnectionState {
        DISCONNECTED,
        SCANNING,
        CONNECTING,
        CONNECTED
    }
    
    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()
    
    private val _batteryLevel = MutableStateFlow(0)
    val batteryLevel: StateFlow<Int> = _batteryLevel.asStateFlow()
    
    private val _isCharging = MutableStateFlow(false)
    val isCharging: StateFlow<Boolean> = _isCharging.asStateFlow()
    
    private val _connectedDeviceName = MutableStateFlow<String?>(null)
    val connectedDeviceName: StateFlow<String?> = _connectedDeviceName.asStateFlow()
    
    // Callbacks
    var onImageReceived: ((ByteArray) -> Unit)? = null
    var onAIPhotoTriggered: (() -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    var onMicrophoneActivated: (() -> Unit)? = null  // Triggered by touchpad gesture on glasses
    var onPauseTriggered: (() -> Unit)? = null       // Triggered by pause gesture
    var onConnected: ((String?) -> Unit)? = null
    var onDisconnected: (() -> Unit)? = null
    
    private var listenerRegistered = false
    
    // Buffer to accumulate image data chunks
    private val imageDataBuffer = mutableListOf<Byte>()
    private var isReceivingImage = false
    
    private val deviceNotifyListener = object : GlassesDeviceNotifyListener() {
        override fun parseData(cmdType: Int, response: GlassesDeviceNotifyRsp) {
            try {
                if (response.loadData == null || response.loadData.size < 7) {
                    return
                }
                
                val eventType = response.loadData[6].toInt() and 0xFF
                
                // Log ALL events with full data for debugging touchpad gestures
                val dataHex = response.loadData.joinToString(" ") { String.format("%02X", it) }
                Log.d(TAG, ">>> GLASSES EVENT: type=0x${String.format("%02X", eventType)}, data=[$dataHex]")
                
                when (eventType) {
                    // Battery status (0x05)
                    0x05 -> {
                        val battery = response.loadData.getOrNull(7)?.toInt()?.and(0xFF) ?: 0
                        val charging = (response.loadData.getOrNull(8)?.toInt()?.and(0xFF) ?: 0) == 1
                        _batteryLevel.value = battery
                        _isCharging.value = charging
                        Log.d(TAG, "Battery: $battery%, Charging: $charging")
                    }
                    
                    // AI Photo notification (0x02) - This is the AI button!
                    0x02 -> {
                        Log.d(TAG, "🤖 AI BUTTON PRESSED (0x02)")
                        
                        // Event 0x02 is the AI Photo notification - NOT for triggering voice input
                        // Voice input is triggered by event 0x03 (the actual AI button press)
                        // This event is sent when image capture completes or AI interaction finishes
                        if (response.loadData.size > 9) {
                            val subType = response.loadData[9].toInt() and 0xFF
                            Log.d(TAG, "AI Photo event subType: 0x${String.format("%02X", subType)}")
                            
                            when (subType) {
                                0x01 -> {
                                    // AI interaction complete - DO NOT trigger voice input
                                    // This is sent after image capture, not for starting voice
                                    Log.d(TAG, "📷 AI interaction complete (subtype 0x01) - NOT triggering voice")
                                }
                                0x02 -> {
                                    // AI photo mode
                                    Log.d(TAG, "📷 AI PHOTO mode triggered")
                                    onAIPhotoTriggered?.invoke()
                                }
                                else -> {
                                    Log.d(TAG, "📷 AI Photo event (unknown subtype $subType) - NOT triggering voice")
                                }
                            }
                        } else {
                            Log.d(TAG, "📷 AI Photo event (no subtype) - NOT triggering voice")
                        }
                        
                        fetchThumbnailNow()
                    }
                    
                    // Microphone/Touchpad activation event (0x03)
                    // This IS the AI button on most glasses models
                    0x03 -> {
                        val micState = response.loadData.getOrNull(7)?.toInt()?.and(0xFF) ?: 0
                        Log.d(TAG, ">>> AI BUTTON (0x03): state=$micState <<<")
                        if (micState == 1) {
                            Log.d(TAG, "🎤 AI BUTTON PRESSED - triggering voice input!")
                            onMicrophoneActivated?.invoke()
                        }
                    }
                    
                    // Pause event (0x0c) - Voice playback pause / touchpad tap
                    // This is NOT the AI button - don't trigger voice input
                    0x0c -> {
                        val pauseState = response.loadData.getOrNull(7)?.toInt()?.and(0xFF) ?: 0
                        Log.d(TAG, "⏸️ PAUSE EVENT: state=$pauseState - NOT triggering voice (pause only)")
                        if (pauseState == 1) {
                            onPauseTriggered?.invoke()
                            // Don't trigger voice input - this is just a pause event
                        }
                    }
                    
                    // Unbind event (0x0d)
                    0x0d -> {
                        val unbindState = response.loadData.getOrNull(7)?.toInt()?.and(0xFF) ?: 0
                        Log.d(TAG, "UNBIND EVENT: state=$unbindState")
                        if (unbindState == 1) {
                            onDeviceDisconnected()
                        }
                    }
                    
                    // Memory low event (0x0e)
                    0x0e -> {
                        Log.w(TAG, "⚠️ MEMORY LOW EVENT")
                    }
                    
                    // Translation pause event (0x10)
                    0x10 -> {
                        Log.d(TAG, "Translation pause event")
                    }
                    
                    // Volume change event (0x12)
                    0x12 -> {
                        if (response.loadData.size >= 20) {
                            val musicVol = response.loadData[10].toInt() and 0xFF
                            Log.d(TAG, "🔊 Volume change: music=$musicVol")
                        }
                    }
                    
                    // Log unknown events but DON'T trigger voice input to avoid false activations
                    else -> {
                        Log.w(TAG, ">>> UNKNOWN EVENT: 0x${String.format("%02X", eventType)} - NOT triggering voice (unknown event)")
                        
                        // Just log potential events for debugging, don't trigger anything
                        if (eventType in listOf(0x01, 0x04, 0x06, 0x07, 0x08, 0x09, 0x0a, 0x0b)) {
                            val state = response.loadData.getOrNull(7)?.toInt()?.and(0xFF) ?: 0
                            Log.d(TAG, "Potential gesture event 0x${String.format("%02X", eventType)}, state=$state - NOT triggering")
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error parsing notification", e)
            }
        }
    }
    
    fun initialize() {
        Log.d(TAG, "Initializing GlassesManager")
        
        if (!listenerRegistered) {
            try {
                try {
                    LargeDataHandler.getInstance().removeOutDeviceListener(LISTENER_ID)
                } catch (e: Exception) { }
                
                LargeDataHandler.getInstance().addOutDeviceListener(LISTENER_ID, deviceNotifyListener)
                listenerRegistered = true
                Log.d(TAG, "Notification listener registered")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to register listener", e)
            }
        }
    }
    
    fun reRegisterListener() {
        listenerRegistered = false
        initialize()
    }
    
    private fun fetchThumbnailNow() {
        Log.d(TAG, "Fetching thumbnail...")
        
        synchronized(imageDataBuffer) {
            if (isReceivingImage && imageDataBuffer.isNotEmpty()) {
                return
            }
            imageDataBuffer.clear()
            isReceivingImage = true
        }
        
        try {
            LargeDataHandler.getInstance().getPictureThumbnails { cmdType, success, data ->
                if (data != null && data.isNotEmpty()) {
                    synchronized(imageDataBuffer) {
                        imageDataBuffer.addAll(data.toList())
                        
                        if (success) {
                            isReceivingImage = false
                            val fullImageData = imageDataBuffer.toByteArray()
                            imageDataBuffer.clear()
                            
                            Log.d(TAG, "Image complete: ${fullImageData.size} bytes")
                            
                            if (fullImageData.size > 100) {
                                // Find JPEG start marker if offset
                                var jpegStartIndex = -1
                                for (i in 0 until minOf(fullImageData.size - 1, 100)) {
                                    if (fullImageData[i] == 0xFF.toByte() && fullImageData[i + 1] == 0xD8.toByte()) {
                                        jpegStartIndex = i
                                        break
                                    }
                                }
                                
                                val finalImageData = if (jpegStartIndex > 0) {
                                    fullImageData.copyOfRange(jpegStartIndex, fullImageData.size)
                                } else {
                                    fullImageData
                                }
                                
                                if (finalImageData.size > 500) {
                                    onImageReceived?.invoke(finalImageData)
                                } else {
                                    onError?.invoke("Invalid image data")
                                }
                            } else {
                                onError?.invoke("Image too small")
                            }
                        }
                    }
                } else if (success) {
                    synchronized(imageDataBuffer) {
                        if (imageDataBuffer.isNotEmpty()) {
                            isReceivingImage = false
                            val fullImageData = imageDataBuffer.toByteArray()
                            imageDataBuffer.clear()
                            
                            if (fullImageData.size > 100) {
                                onImageReceived?.invoke(fullImageData)
                            } else {
                                onError?.invoke("Image too small")
                            }
                        } else {
                            onError?.invoke("No image data received")
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Exception in getPictureThumbnails", e)
            onError?.invoke("Error: ${e.message}")
        }
    }
    
    fun captureAIPhoto(onSuccess: () -> Unit = {}, onFail: (String) -> Unit = {}) {
        Log.d(TAG, "Capturing AI Photo...")
        
        val command = byteArrayOf(
            0x02, 
            0x01, 
            0x06, 
            THUMBNAIL_SIZE, 
            THUMBNAIL_SIZE, 
            0x02
        )
        
        LargeDataHandler.getInstance().glassesControl(command) { cmdType, response ->
            if (response.dataType == 1) {
                when (response.workTypeIng) {
                    1, 6, 7 -> {
                        Log.d(TAG, "Photo command accepted")
                        onSuccess()
                    }
                    2 -> onFail("Glasses recording video")
                    4 -> onFail("Glasses in transfer mode")
                    5 -> onFail("Glasses in OTA mode")
                    8 -> onFail("Glasses recording audio")
                    else -> onSuccess()
                }
            } else {
                onFail("Photo command failed")
            }
        }
    }
    
    fun fetchLatestThumbnail() {
        fetchThumbnailNow()
    }
    
    /**
     * Acknowledge/release the microphone state on glasses.
     * Call this when voice recording is complete to allow the next button press.
     * Command 0x03 with state 0x00 = mic released/done
     */
    fun releaseMicrophone() {
        Log.d(TAG, "🎤 Releasing microphone state on glasses...")
        
        // Send mic release command: 0x03 (mic event type), 0x00 (release state)
        val command = byteArrayOf(
            0x03,  // Mic event type
            0x00   // Release/done state
        )
        
        try {
            LargeDataHandler.getInstance().glassesControl(command) { cmdType, response ->
                Log.d(TAG, "Mic release response: dataType=${response.dataType}, workTypeIng=${response.workTypeIng}")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing microphone: ${e.message}", e)
        }
    }
    
    // Connection management
    fun setScanning(scanning: Boolean) {
        _connectionState.value = if (scanning) ConnectionState.SCANNING else ConnectionState.DISCONNECTED
    }
    
    fun connectToDevice(deviceAddress: String) {
        Log.d(TAG, "Connecting to: $deviceAddress")
        _connectionState.value = ConnectionState.CONNECTING
        DeviceManager.getInstance().deviceAddress = deviceAddress
        BleOperateManager.getInstance().connectDirectly(deviceAddress)
    }
    
    fun onDeviceConnected(deviceName: String?) {
        Log.d(TAG, "Connected to: $deviceName")
        _connectionState.value = ConnectionState.CONNECTED
        _connectedDeviceName.value = deviceName
        
        reRegisterListener()
        syncTime()
        getBatteryStatus()
        
        // CRITICAL: Also establish Classic Bluetooth audio connection (A2DP/HFP)
        // BLE connection alone doesn't enable audio - we need Classic BT for that
        connectClassicBluetoothAudio()
        
        onConnected?.invoke(deviceName)
    }
    
    /**
     * Connect Classic Bluetooth audio profiles (A2DP for speaker, HFP for mic)
     * AND set the glasses as the ACTIVE audio device.
     * This is required for audio to work through the glasses.
     * BLE connection alone only handles data/commands, not audio.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun connectClassicBluetoothAudio() {
        try {
            val deviceAddress = DeviceManager.getInstance().deviceAddress
            if (deviceAddress.isNullOrEmpty()) {
                Log.w(TAG, "No device address for classic BT connection")
                return
            }
            
            Log.d(TAG, "🔊 Attempting Classic Bluetooth audio connection for: $deviceAddress")
            
            val bluetoothAdapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter()
            if (bluetoothAdapter == null) {
                Log.e(TAG, "BluetoothAdapter is null")
                return
            }
            
            val device = bluetoothAdapter.getRemoteDevice(deviceAddress)
            if (device == null) {
                Log.e(TAG, "Could not get BluetoothDevice for $deviceAddress")
                return
            }
            
            // Check if already bonded in system
            val bondedDevice = BleOperateManager.getInstance().getMacSystemBond(deviceAddress)
            if (bondedDevice != null) {
                Log.d(TAG, "✅ Device already bonded in system: ${bondedDevice.name}")
                // Device is bonded - now set it as ACTIVE audio device
                setAsActiveAudioDevice(device)
            } else {
                // Not bonded - need to create bond for audio profiles
                Log.d(TAG, "📱 Device not bonded, initiating Classic BT pairing...")
                BleOperateManager.getInstance().createBondBlueTooth(device)
                Log.d(TAG, "🔗 Initiated Classic BT bonding for audio")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error connecting Classic BT audio: ${e.message}", e)
        }
    }
    
    /**
     * Set the glasses as the ACTIVE audio device for both A2DP (speaker) and HFP (mic).
     * This is crucial - even if profiles are connected, another device might be "active".
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun setAsActiveAudioDevice(device: android.bluetooth.BluetoothDevice) {
        Log.d(TAG, "🔊 Setting ${device.name} as ACTIVE audio device...")
        
        val bluetoothAdapter = android.bluetooth.BluetoothAdapter.getDefaultAdapter() ?: return
        
        // Get A2DP profile proxy to set active device
        bluetoothAdapter.getProfileProxy(
            context,
            object : android.bluetooth.BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: android.bluetooth.BluetoothProfile) {
                    if (profile == android.bluetooth.BluetoothProfile.A2DP) {
                        try {
                            val a2dp = proxy as android.bluetooth.BluetoothA2dp
                            
                            // Check connection state
                            val connectionState = a2dp.getConnectionState(device)
                            Log.d(TAG, "🔊 A2DP connection state for ${device.name}: $connectionState")
                            
                            if (connectionState == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                                // Use reflection to call setActiveDevice (hidden API)
                                try {
                                    val setActiveDeviceMethod = a2dp.javaClass.getMethod("setActiveDevice", android.bluetooth.BluetoothDevice::class.java)
                                    val result = setActiveDeviceMethod.invoke(a2dp, device) as Boolean
                                    Log.d(TAG, "🔊 A2DP setActiveDevice result: $result")
                                } catch (e: Exception) {
                                    Log.w(TAG, "Could not set A2DP active device via reflection: ${e.message}")
                                }
                            } else if (connectionState == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                                // Try to connect A2DP
                                Log.d(TAG, "🔊 A2DP disconnected, attempting to connect...")
                                try {
                                    val connectMethod = a2dp.javaClass.getMethod("connect", android.bluetooth.BluetoothDevice::class.java)
                                    connectMethod.invoke(a2dp, device)
                                    Log.d(TAG, "🔊 A2DP connect() called")
                                } catch (e: Exception) {
                                    Log.w(TAG, "Could not connect A2DP: ${e.message}")
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Error setting A2DP active device: ${e.message}")
                        }
                        bluetoothAdapter.closeProfileProxy(android.bluetooth.BluetoothProfile.A2DP, proxy)
                    }
                }
                
                override fun onServiceDisconnected(profile: Int) {}
            },
            android.bluetooth.BluetoothProfile.A2DP
        )
        
        // Also get Headset profile proxy for HFP (microphone)
        bluetoothAdapter.getProfileProxy(
            context,
            object : android.bluetooth.BluetoothProfile.ServiceListener {
                override fun onServiceConnected(profile: Int, proxy: android.bluetooth.BluetoothProfile) {
                    if (profile == android.bluetooth.BluetoothProfile.HEADSET) {
                        try {
                            val headset = proxy as android.bluetooth.BluetoothHeadset
                            
                            val connectionState = headset.getConnectionState(device)
                            Log.d(TAG, "🎤 HFP connection state for ${device.name}: $connectionState")
                            
                            if (connectionState == android.bluetooth.BluetoothProfile.STATE_CONNECTED) {
                                // Use reflection to call setActiveDevice
                                try {
                                    val setActiveDeviceMethod = headset.javaClass.getMethod("setActiveDevice", android.bluetooth.BluetoothDevice::class.java)
                                    val result = setActiveDeviceMethod.invoke(headset, device) as Boolean
                                    Log.d(TAG, "🎤 HFP setActiveDevice result: $result")
                                } catch (e: Exception) {
                                    Log.w(TAG, "Could not set HFP active device via reflection: ${e.message}")
                                }
                            } else if (connectionState == android.bluetooth.BluetoothProfile.STATE_DISCONNECTED) {
                                // Try to connect HFP
                                Log.d(TAG, "🎤 HFP disconnected, attempting to connect...")
                                try {
                                    val connectMethod = headset.javaClass.getMethod("connect", android.bluetooth.BluetoothDevice::class.java)
                                    connectMethod.invoke(headset, device)
                                    Log.d(TAG, "🎤 HFP connect() called")
                                } catch (e: Exception) {
                                    Log.w(TAG, "Could not connect HFP: ${e.message}")
                                }
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "Error setting HFP active device: ${e.message}")
                        }
                        bluetoothAdapter.closeProfileProxy(android.bluetooth.BluetoothProfile.HEADSET, proxy)
                    }
                }
                
                override fun onServiceDisconnected(profile: Int) {}
            },
            android.bluetooth.BluetoothProfile.HEADSET
        )
    }
    
    /**
     * Manually trigger Classic Bluetooth audio connection
     * Call this if audio isn't working after BLE connection
     */
    fun ensureClassicBluetoothAudio() {
        connectClassicBluetoothAudio()
    }
    
    /**
     * Get the device address for external use
     */
    fun getDeviceAddress(): String? {
        return DeviceManager.getInstance().deviceAddress
    }
    
    fun onDeviceDisconnected() {
        Log.d(TAG, "Disconnected")
        _connectionState.value = ConnectionState.DISCONNECTED
        _connectedDeviceName.value = null
        _batteryLevel.value = 0
        
        onDisconnected?.invoke()
    }
    
    fun disconnect() {
        Log.d(TAG, "Disconnecting...")
        BleOperateManager.getInstance().unBindDevice()
    }
    
    fun isConnected(): Boolean = try {
        BleOperateManager.getInstance().isConnected
    } catch (e: Exception) {
        false
    }
    
    fun syncTime() {
        LargeDataHandler.getInstance().syncTime { _, _ -> 
            Log.d(TAG, "Time synced")
        }
    }
    
    fun getBatteryStatus() {
        LargeDataHandler.getInstance().addBatteryCallBack("openclaw") { _, response ->
            if (response != null) {
                Log.d(TAG, "Battery callback received")
            }
        }
        LargeDataHandler.getInstance().syncBattery()
    }
    
    fun bytesToBitmap(data: ByteArray): Bitmap? {
        return try {
            BitmapFactory.decodeByteArray(data, 0, data.size)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode image", e)
            null
        }
    }
    
    fun cleanup() {
        Log.d(TAG, "Cleanup")
    }
    
    // Device info storage
    data class DeviceInfo(
        val bleFirmwareVersion: String = "",
        val bleHardwareVersion: String = "",
        val wifiFirmwareVersion: String = "",
        val wifiHardwareVersion: String = ""
    )
    
    private val _deviceInfo = MutableStateFlow<DeviceInfo?>(null)
    val deviceInfo: StateFlow<DeviceInfo?> = _deviceInfo.asStateFlow()
    
    /**
     * Get device firmware and hardware version info.
     * This retrieves:
     * - BLE firmware version
     * - BLE hardware version  
     * - WiFi firmware version
     * - WiFi hardware version
     */
    fun getDeviceInfo(onResult: ((DeviceInfo?) -> Unit)? = null) {
        Log.d(TAG, "📱 Fetching device info...")
        
        try {
            LargeDataHandler.getInstance().syncDeviceInfo { _, response ->
                if (response != null) {
                    val info = DeviceInfo(
                        bleFirmwareVersion = response.firmwareVersion ?: "Unknown",
                        bleHardwareVersion = response.hardwareVersion ?: "Unknown",
                        wifiFirmwareVersion = response.wifiFirmwareVersion ?: "Unknown",
                        wifiHardwareVersion = response.wifiHardwareVersion ?: "Unknown"
                    )
                    _deviceInfo.value = info
                    
                    Log.d(TAG, "📱 Device Info Retrieved:")
                    Log.d(TAG, "   BLE Firmware: ${info.bleFirmwareVersion}")
                    Log.d(TAG, "   BLE Hardware: ${info.bleHardwareVersion}")
                    Log.d(TAG, "   WiFi Firmware: ${info.wifiFirmwareVersion}")
                    Log.d(TAG, "   WiFi Hardware: ${info.wifiHardwareVersion}")
                    
                    onResult?.invoke(info)
                } else {
                    Log.e(TAG, "❌ Failed to get device info - null response")
                    onResult?.invoke(null)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ Error getting device info: ${e.message}", e)
            onResult?.invoke(null)
        }
    }
    
    /**
     * Get volume control settings from glasses.
     */
    fun getVolumeControl(onResult: ((VolumeInfo?) -> Unit)? = null) {
        Log.d(TAG, "🔊 Fetching volume control...")
        
        try {
            LargeDataHandler.getInstance().getVolumeControl { _, response ->
                if (response != null) {
                    val info = VolumeInfo(
                        musicMin = response.minVolumeMusic,
                        musicMax = response.maxVolumeMusic,
                        musicCurrent = response.currVolumeMusic,
                        callMin = response.minVolumeCall,
                        callMax = response.maxVolumeCall,
                        callCurrent = response.currVolumeCall,
                        systemMin = response.minVolumeSystem,
                        systemMax = response.maxVolumeSystem,
                        systemCurrent = response.currVolumeSystem,
                        currentMode = response.currVolumeType
                    )
                    
                    Log.d(TAG, "🔊 Volume Info: Music=${info.musicCurrent}/${info.musicMax}, Call=${info.callCurrent}/${info.callMax}")
                    onResult?.invoke(info)
                } else {
                    Log.e(TAG, "❌ Failed to get volume info")
                    onResult?.invoke(null)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ Error getting volume: ${e.message}", e)
            onResult?.invoke(null)
        }
    }
    
    data class VolumeInfo(
        val musicMin: Int = 0,
        val musicMax: Int = 0,
        val musicCurrent: Int = 0,
        val callMin: Int = 0,
        val callMax: Int = 0,
        val callCurrent: Int = 0,
        val systemMin: Int = 0,
        val systemMax: Int = 0,
        val systemCurrent: Int = 0,
        val currentMode: Int = 0
    )
    
    /**
     * Get media count (photos, videos, recordings) stored on glasses.
     */
    fun getMediaCount(onResult: ((MediaCount?) -> Unit)? = null) {
        Log.d(TAG, "📁 Fetching media count...")
        
        try {
            LargeDataHandler.getInstance().glassesControl(byteArrayOf(0x02, 0x04)) { _, response ->
                if (response.dataType == 4) {
                    val count = MediaCount(
                        images = response.imageCount,
                        videos = response.videoCount,
                        recordings = response.recordCount
                    )
                    
                    Log.d(TAG, "📁 Media Count: ${count.images} images, ${count.videos} videos, ${count.recordings} recordings")
                    onResult?.invoke(count)
                } else {
                    Log.e(TAG, "❌ Unexpected response type: ${response.dataType}")
                    onResult?.invoke(null)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "❌ Error getting media count: ${e.message}", e)
            onResult?.invoke(null)
        }
    }
    
    data class MediaCount(
        val images: Int = 0,
        val videos: Int = 0,
        val recordings: Int = 0
    ) {
        val total: Int get() = images + videos + recordings
    }
    
    /**
     * Start video recording on glasses.
     */
    fun startVideoRecording(onResult: ((Boolean, String) -> Unit)? = null) {
        Log.d(TAG, "🎬 Starting video recording...")
        
        val command = byteArrayOf(0x02, 0x01, 0x02)
        LargeDataHandler.getInstance().glassesControl(command) { _, response ->
            if (response.dataType == 1 && response.errorCode == 0) {
                when (response.workTypeIng) {
                    2 -> {
                        Log.d(TAG, "🎬 Video recording started")
                        onResult?.invoke(true, "Recording started")
                    }
                    else -> {
                        val msg = getWorkTypeMessage(response.workTypeIng)
                        Log.w(TAG, "🎬 Cannot start recording: $msg")
                        onResult?.invoke(false, msg)
                    }
                }
            } else {
                onResult?.invoke(false, "Command failed")
            }
        }
    }
    
    /**
     * Stop video recording on glasses.
     */
    fun stopVideoRecording(onResult: ((Boolean, String) -> Unit)? = null) {
        Log.d(TAG, "🎬 Stopping video recording...")
        
        val command = byteArrayOf(0x02, 0x01, 0x03)
        LargeDataHandler.getInstance().glassesControl(command) { _, response ->
            if (response.dataType == 1) {
                Log.d(TAG, "🎬 Video recording stopped")
                onResult?.invoke(true, "Recording stopped")
            } else {
                onResult?.invoke(false, "Command failed")
            }
        }
    }
    
    /**
     * Start audio recording on glasses.
     */
    fun startAudioRecording(onResult: ((Boolean, String) -> Unit)? = null) {
        Log.d(TAG, "🎙️ Starting audio recording...")
        
        val command = byteArrayOf(0x02, 0x01, 0x08)
        LargeDataHandler.getInstance().glassesControl(command) { _, response ->
            if (response.dataType == 1 && response.errorCode == 0) {
                when (response.workTypeIng) {
                    8 -> {
                        Log.d(TAG, "🎙️ Audio recording started")
                        onResult?.invoke(true, "Recording started")
                    }
                    else -> {
                        val msg = getWorkTypeMessage(response.workTypeIng)
                        Log.w(TAG, "🎙️ Cannot start recording: $msg")
                        onResult?.invoke(false, msg)
                    }
                }
            } else {
                onResult?.invoke(false, "Command failed")
            }
        }
    }
    
    /**
     * Stop audio recording on glasses.
     */
    fun stopAudioRecording(onResult: ((Boolean, String) -> Unit)? = null) {
        Log.d(TAG, "🎙️ Stopping audio recording...")
        
        val command = byteArrayOf(0x02, 0x01, 0x0c.toByte())
        LargeDataHandler.getInstance().glassesControl(command) { _, response ->
            if (response.dataType == 1) {
                Log.d(TAG, "🎙️ Audio recording stopped")
                onResult?.invoke(true, "Recording stopped")
            } else {
                onResult?.invoke(false, "Command failed")
            }
        }
    }
    
    /**
     * Take a regular photo (not AI photo).
     */
    fun takePhoto(onResult: ((Boolean, String) -> Unit)? = null) {
        Log.d(TAG, "📷 Taking photo...")
        
        val command = byteArrayOf(0x02, 0x01, 0x01)
        LargeDataHandler.getInstance().glassesControl(command) { _, response ->
            if (response.dataType == 1 && response.errorCode == 0) {
                when (response.workTypeIng) {
                    1, 6 -> {
                        Log.d(TAG, "📷 Photo taken")
                        onResult?.invoke(true, "Photo captured")
                    }
                    else -> {
                        val msg = getWorkTypeMessage(response.workTypeIng)
                        Log.w(TAG, "📷 Cannot take photo: $msg")
                        onResult?.invoke(false, msg)
                    }
                }
            } else {
                onResult?.invoke(false, "Command failed")
            }
        }
    }
    
    private fun getWorkTypeMessage(workType: Int): String {
        return when (workType) {
            1, 6 -> "Photo mode"
            2 -> "Recording video"
            4 -> "Transfer mode"
            5 -> "OTA update mode"
            7 -> "AI dialogue mode"
            8 -> "Recording audio"
            else -> "Unknown mode ($workType)"
        }
    }
}
