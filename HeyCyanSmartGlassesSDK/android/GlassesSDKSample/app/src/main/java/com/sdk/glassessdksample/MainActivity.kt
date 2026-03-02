package com.sdk.glassessdksample

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.XXPermissions
import com.oudmon.ble.base.bluetooth.BleOperateManager
import com.oudmon.ble.base.bluetooth.DeviceManager
import com.oudmon.ble.base.communication.LargeDataHandler
import com.oudmon.ble.base.communication.bigData.resp.GlassesDeviceNotifyListener
import com.oudmon.ble.base.communication.bigData.resp.GlassesDeviceNotifyRsp
import com.sdk.glassessdksample.databinding.AcitivytMainBinding
import com.sdk.glassessdksample.ui.BluetoothUtils
import com.sdk.glassessdksample.ui.DeviceBindActivity
import com.sdk.glassessdksample.ui.hasBluetooth
import com.sdk.glassessdksample.ui.requestAllPermission
import com.sdk.glassessdksample.ui.requestBluetoothPermission
import com.sdk.glassessdksample.ui.requestLocationPermission
import com.sdk.glassessdksample.ui.setOnClickListener
import com.sdk.glassessdksample.ui.startKtxActivity
import com.sdk.glassessdksample.ui.WifiTransferActivity

class MainActivity : AppCompatActivity() {
    private lateinit var binding: AcitivytMainBinding
    private val deviceNotifyListener by lazy { MyDeviceNotifyListener() }
    
    private var isVideoRecording = false
    private var isAudioRecording = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = AcitivytMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        initView()
    }

    private fun showToast(message: String) {
        runOnUiThread {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun isConnected(): Boolean {
        return BleOperateManager.getInstance().isConnected
    }

    private fun checkConnection(): Boolean {
        if (!isConnected()) {
            showToast("Not connected! Please scan and connect first.")
            return false
        }
        return true
    }

    inner class PermissionCallback : OnPermissionCallback {
        override fun onGranted(permissions: MutableList<String>, all: Boolean) {
            if (all) {
                startKtxActivity<DeviceBindActivity>()
            }
        }

        override fun onDenied(permissions: MutableList<String>, never: Boolean) {
            super.onDenied(permissions, never)
            if (never) {
                XXPermissions.startPermissionActivity(this@MainActivity, permissions)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            if (!BluetoothUtils.isEnabledBluetooth(this)) {
                val intent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    if (ActivityCompat.checkSelfPermission(
                            this,
                            Manifest.permission.BLUETOOTH_CONNECT
                        ) != PackageManager.PERMISSION_GRANTED
                    ) {
                        return
                    }
                }
                startActivityForResult(intent, 300)
            }
        } catch (e: Exception) {
            Log.e("MainActivity", "Error enabling Bluetooth", e)
        }
        
        if (!hasBluetooth(this)) {
            requestBluetoothPermission(this, BluetoothPermissionCallback())
        }

        requestAllPermission(this, OnPermissionCallback { _, _ -> })
    }

    inner class BluetoothPermissionCallback : OnPermissionCallback {
        override fun onGranted(permissions: MutableList<String>, all: Boolean) {}

        override fun onDenied(permissions: MutableList<String>, never: Boolean) {
            super.onDenied(permissions, never)
            if (never) {
                XXPermissions.startPermissionActivity(this@MainActivity, permissions)
            }
        }
    }

    private fun initView() {
        setOnClickListener(
            binding.btnScan,
            binding.btnConnect,
            binding.btnDisconnect,
            binding.btnAddListener,
            binding.btnSetTime,
            binding.btnVersion,
            binding.btnCamera,
            binding.btnVideo,
            binding.btnRecord,
            binding.btnThumbnail,
            binding.btnBt,
            binding.btnBattery,
            binding.btnVolume,
            binding.btnMediaCount,
            binding.btnDataDownload
        ) {
            when (this) {
                // 1. SCAN - Open device scan activity
                binding.btnScan -> {
                    showToast("Opening device scanner...")
                    requestLocationPermission(this@MainActivity, PermissionCallback())
                }

                // 2. RECONNECT - Connect to last known device
                binding.btnConnect -> {
                    val deviceAddress = DeviceManager.getInstance().deviceAddress
                    if (deviceAddress.isNullOrEmpty()) {
                        showToast("No device to reconnect. Please scan first.")
                    } else {
                        showToast("Reconnecting to $deviceAddress...")
                        BleOperateManager.getInstance().connectDirectly(deviceAddress)
                    }
                }

                // 3. DISCONNECT - Disconnect from glasses
                binding.btnDisconnect -> {
                    if (isConnected()) {
                        BleOperateManager.getInstance().unBindDevice()
                        showToast("Disconnected from glasses")
                    } else {
                        showToast("Not connected")
                    }
                }

                // 4. REGISTER LISTENER - Add notification listener
                binding.btnAddListener -> {
                    if (!checkConnection()) return@setOnClickListener
                    LargeDataHandler.getInstance().addOutDeviceListener(100, deviceNotifyListener)
                    showToast("Notification listener registered")
                }

                // 5. SYNC TIME - Set glasses time to phone time
                binding.btnSetTime -> {
                    if (!checkConnection()) return@setOnClickListener
                    showToast("Syncing time...")
                    LargeDataHandler.getInstance().syncTime { _, success ->
                        if (success != null) {
                            showToast("Time synced successfully!")
                        } else {
                            showToast("Time sync failed")
                        }
                    }
                }

                // 6. GET VERSION - Get firmware/hardware version info
                binding.btnVersion -> {
                    if (!checkConnection()) return@setOnClickListener
                    showToast("Getting version info...")
                    LargeDataHandler.getInstance().syncDeviceInfo { _, response ->
                        if (response != null) {
                            val info = """
                                BLE Firmware: ${response.firmwareVersion}
                                BLE Hardware: ${response.hardwareVersion}
                                WiFi Firmware: ${response.wifiFirmwareVersion}
                                WiFi Hardware: ${response.wifiHardwareVersion}
                            """.trimIndent()
                            showToast("Version:\n$info")
                            Log.i("Version", info)
                        } else {
                            showToast("Failed to get version info")
                        }
                    }
                }

                // 7. TAKE PHOTO - Capture a photo
                binding.btnCamera -> {
                    if (!checkConnection()) return@setOnClickListener
                    showToast("Taking photo...")
                    LargeDataHandler.getInstance().glassesControl(
                        byteArrayOf(0x02, 0x01, 0x01)
                    ) { _, it ->
                        if (it.dataType == 1 && it.errorCode == 0) {
                            showToast("Photo captured! Mode: ${getWorkTypeMessage(it.workTypeIng)}")
                        } else {
                            showToast("Photo command sent")
                        }
                    }
                }

                // 8. VIDEO RECORDING - Toggle video recording
                binding.btnVideo -> {
                    if (!checkConnection()) return@setOnClickListener
                    isVideoRecording = !isVideoRecording
                    val value = if (isVideoRecording) 0x02 else 0x03
                    val action = if (isVideoRecording) "Starting" else "Stopping"
                    showToast("$action video recording...")
                    
                    LargeDataHandler.getInstance().glassesControl(
                        byteArrayOf(0x02, 0x01, value.toByte())
                    ) { _, it ->
                        if (it.dataType == 1 && it.errorCode == 0) {
                            val status = if (isVideoRecording) "Recording started" else "Recording stopped"
                            showToast("$status - ${getWorkTypeMessage(it.workTypeIng)}")
                        } else {
                            showToast("Video command executed")
                        }
                    }
                }

                // 9. AUDIO RECORDING - Toggle audio recording
                binding.btnRecord -> {
                    if (!checkConnection()) return@setOnClickListener
                    isAudioRecording = !isAudioRecording
                    val value = if (isAudioRecording) 0x08 else 0x0c
                    val action = if (isAudioRecording) "Starting" else "Stopping"
                    showToast("$action audio recording...")
                    
                    LargeDataHandler.getInstance().glassesControl(
                        byteArrayOf(0x02, 0x01, value.toByte())
                    ) { _, it ->
                        if (it.dataType == 1 && it.errorCode == 0) {
                            val status = if (isAudioRecording) "Recording started" else "Recording stopped"
                            showToast("$status - ${getWorkTypeMessage(it.workTypeIng)}")
                        } else {
                            showToast("Audio command executed")
                        }
                    }
                }

                // 10. AI PHOTO - Trigger AI photo recognition
                binding.btnThumbnail -> {
                    if (!checkConnection()) return@setOnClickListener
                    showToast("Triggering AI photo recognition...")
                    val thumbnailSize = 0x02
                    LargeDataHandler.getInstance().glassesControl(
                        byteArrayOf(
                            0x02, 0x01, 0x06,
                            thumbnailSize.toByte(),
                            thumbnailSize.toByte(),
                            0x02
                        )
                    ) { _, it ->
                        if (it.dataType == 1 && it.errorCode == 0) {
                            showToast("AI Photo: ${getWorkTypeMessage(it.workTypeIng)}")
                        } else {
                            showToast("AI photo triggered - waiting for thumbnail")
                        }
                    }
                }

                // 11. BT PAIRING - Start classic Bluetooth scan for audio pairing
                binding.btnBt -> {
                    if (!checkConnection()) return@setOnClickListener
                    showToast("Starting Bluetooth classic scan for audio pairing...")
                    BleOperateManager.getInstance().classicBluetoothStartScan()
                }

                // 12. BATTERY - Get battery level
                binding.btnBattery -> {
                    if (!checkConnection()) return@setOnClickListener
                    showToast("Getting battery level...")
                    LargeDataHandler.getInstance().addBatteryCallBack("init") { _, response ->
                        if (response != null) {
                            showToast("Battery: ${response}%")
                        }
                    }
                    LargeDataHandler.getInstance().syncBattery()
                }

                // 13. VOLUME - Read volume settings
                binding.btnVolume -> {
                    if (!checkConnection()) return@setOnClickListener
                    showToast("Reading volume settings...")
                    LargeDataHandler.getInstance().getVolumeControl { _, response ->
                        if (response != null) {
                            val info = """
                                Music: ${response.currVolumeMusic}/${response.maxVolumeMusic}
                                Call: ${response.currVolumeCall}/${response.maxVolumeCall}
                                System: ${response.currVolumeSystem}/${response.maxVolumeSystem}
                                Mode: ${response.currVolumeType}
                            """.trimIndent()
                            showToast("Volume:\n$info")
                            Log.i("Volume", info)
                        } else {
                            showToast("Failed to get volume info")
                        }
                    }
                }

                // 14. MEDIA COUNT - Get count of photos/videos/recordings on glasses
                binding.btnMediaCount -> {
                    if (!checkConnection()) return@setOnClickListener
                    showToast("Getting media count...")
                    LargeDataHandler.getInstance().glassesControl(byteArrayOf(0x02, 0x04)) { _, it ->
                        if (it.dataType == 4) {
                            val info = """
                                Photos: ${it.imageCount}
                                Videos: ${it.videoCount}
                                Recordings: ${it.recordCount}
                                Total: ${it.imageCount + it.videoCount + it.recordCount}
                            """.trimIndent()
                            showToast("Media Count:\n$info")
                            Log.i("MediaCount", info)
                        } else {
                            showToast("Failed to get media count")
                        }
                    }
                }

                // 15. DATA DOWNLOAD - WiFi P2P download (requires glasses to create hotspot)
                binding.btnDataDownload -> {
                    if (!checkConnection()) return@setOnClickListener
                    showToast("Opening WiFi Transfer...")
                    startKtxActivity<WifiTransferActivity>()
                }
            }
        }
    }

    private fun getWorkTypeMessage(workType: Int): String {
        return when (workType) {
            1, 6 -> "Photo Mode"
            2 -> "Video Recording"
            4 -> "Transfer Mode"
            5 -> "OTA Update Mode"
            7 -> "AI Chat Mode"
            8 -> "Audio Recording"
            else -> "Unknown Mode ($workType)"
        }
    }

    inner class MyDeviceNotifyListener : GlassesDeviceNotifyListener() {

        @RequiresApi(Build.VERSION_CODES.O)
        override fun parseData(cmdType: Int, response: GlassesDeviceNotifyRsp) {
            try {
                when (response.loadData[6].toInt()) {
                    0x05 -> {
                        val battery = response.loadData[7].toInt()
                        val charging = response.loadData[8].toInt() == 1
                        val status = if (charging) "Charging" else "Not charging"
                        showToast("Battery: $battery% ($status)")
                        Log.i("Battery", "Level: $battery%, Charging: $charging")
                    }
                    
                    0x02 -> {
                        if (response.loadData.size > 9 && response.loadData[9].toInt() == 0x02) {
                            showToast("AI Recognition triggered - getting thumbnail...")
                        }
                        LargeDataHandler.getInstance().getPictureThumbnails { _, success, data ->
                            if (success && data != null) {
                                showToast("Thumbnail received: ${data.size} bytes")
                                Log.i("Thumbnail", "Received ${data.size} bytes")
                            }
                        }
                    }

                    0x03 -> {
                        if (response.loadData[7].toInt() == 1) {
                            showToast("Glasses microphone activated - listening...")
                        }
                    }
                    
                    0x04 -> {
                        try {
                            val download = response.loadData[7].toInt()
                            val soc = response.loadData[8].toInt()
                            val nor = response.loadData[9].toInt()
                            showToast("OTA Progress: Download $download%, SOC $soc%, NOR $nor%")
                            Log.i("OTA", "Download: $download%, SOC: $soc%, NOR: $nor%")
                        } catch (e: Exception) {
                            Log.e("OTA", "Error parsing OTA progress", e)
                        }
                    }

                    0x0c -> {
                        if (response.loadData[7].toInt() == 1) {
                            showToast("Glasses triggered pause event")
                        }
                    }

                    0x0d -> {
                        if (response.loadData[7].toInt() == 1) {
                            showToast("Glasses requested unbind")
                        }
                    }
                    
                    0x0e -> {
                        showToast("Warning: Glasses storage is low!")
                    }
                    
                    0x10 -> {
                        showToast("Translation paused")
                    }
                    
                    0x12 -> {
                        val musicVol = response.loadData[10].toInt()
                        val callVol = response.loadData[14].toInt()
                        val sysVol = response.loadData[18].toInt()
                        showToast("Volume changed - Music: $musicVol, Call: $callVol, System: $sysVol")
                    }
                }
            } catch (e: Exception) {
                Log.e("DeviceNotify", "Error parsing notification", e)
            }
        }
    }
}
