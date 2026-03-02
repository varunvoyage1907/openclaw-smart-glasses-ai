package com.sdk.glassessdksample

import android.Manifest
import android.app.Activity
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
import org.greenrobot.eventbus.EventBus

class MainActivity : AppCompatActivity() {
    private lateinit var binding: AcitivytMainBinding
    private val deviceNotifyListener by lazy { MyDeviceNotifyListener() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = AcitivytMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        initView()
    }
    inner class PermissionCallback : OnPermissionCallback {
        override fun onGranted(permissions: MutableList<String>, all: Boolean) {
            if (!all) {

            }else{
                startKtxActivity<DeviceBindActivity>()
            }
        }

        override fun onDenied(permissions: MutableList<String>, never: Boolean) {
            super.onDenied(permissions, never)
            if(never){
                XXPermissions.startPermissionActivity(this@MainActivity, permissions);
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
        }
        if (!hasBluetooth(this)) {
            requestBluetoothPermission(this, BluetoothPermissionCallback())
        }

        requestAllPermission(this, OnPermissionCallback { permissions, all ->  })
    }

    inner class BluetoothPermissionCallback : OnPermissionCallback {
        override fun onGranted(permissions: MutableList<String>, all: Boolean) {
            if (!all) {

            }
        }

        override fun onDenied(permissions: MutableList<String>, never: Boolean) {
            super.onDenied(permissions, never)
            if (never) {
                XXPermissions.startPermissionActivity(this@MainActivity, permissions)
            }
        }

    }

    private fun showToast(message: String) {
        runOnUiThread {
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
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
            binding.btnMediaCount
        ) {
            when (this) {
                binding.btnScan -> {
                    requestLocationPermission(this@MainActivity, PermissionCallback())
                }

                binding.btnConnect -> {
                    val address = DeviceManager.getInstance().deviceAddress
                    if (address.isNullOrEmpty()) {
                        showToast("No device address. Please scan first.")
                    } else {
                        showToast("Connecting to: $address")
                        BleOperateManager.getInstance().connectDirectly(address)
                    }
                }

                binding.btnDisconnect -> {
                    showToast("Disconnecting...")
                    BleOperateManager.getInstance().unBindDevice()
                }

                binding.btnAddListener -> {
                    LargeDataHandler.getInstance().addOutDeviceListener(100, deviceNotifyListener)
                    showToast("Listener registered!")
                }

                binding.btnSetTime -> {
                    val connected = BleOperateManager.getInstance().isConnected
                    Log.i("setTime", "setTime connected=$connected")
                    if (!connected) {
                        showToast("Not connected!")
                        return@setOnClickListener
                    }
                    LargeDataHandler.getInstance().syncTime { _, _ -> 
                        showToast("Time synced!")
                    }
                }

                binding.btnVersion -> {
                    val connected = BleOperateManager.getInstance().isConnected
                    if (!connected) {
                        showToast("Not connected!")
                        return@setOnClickListener
                    }
                    showToast("Getting device info...")
                    LargeDataHandler.getInstance().syncDeviceInfo { _, response ->
                        if (response != null) {
                            // WiFi firmware version
                            val wifiFw = response.wifiFirmwareVersion ?: "N/A"
                            // WiFi hardware version
                            val wifiHw = response.wifiHardwareVersion ?: "N/A"
                            // BLE hardware version
                            val bleHw = response.hardwareVersion ?: "N/A"
                            // BLE firmware version
                            val bleFw = response.firmwareVersion ?: "N/A"
                            
                            val info = "BLE FW: $bleFw\nBLE HW: $bleHw\nWiFi FW: $wifiFw\nWiFi HW: $wifiHw"
                            Log.i("VERSION", info)
                            showToast(info)
                        } else {
                            showToast("Failed to get device info")
                        }
                    }
                }

                binding.btnCamera -> {
                    // Take photo command: 0x02, 0x01, 0x01
                    showToast("Taking photo...")
                    LargeDataHandler.getInstance().glassesControl(
                        byteArrayOf(0x02, 0x01, 0x01)
                    ) { _, it ->
                        if (it.dataType == 1 && it.errorCode == 0) {
                            when (it.workTypeIng) {
                                2 -> showToast("Glasses recording video")
                                4 -> showToast("Glasses in transfer mode")
                                5 -> showToast("Glasses in OTA mode")
                                1, 6 -> showToast("Photo taken!")
                                7 -> showToast("Glasses in AI dialogue mode")
                                8 -> showToast("Glasses recording audio")
                                else -> showToast("Photo mode: ${it.workTypeIng}")
                            }
                        } else {
                            showToast("Photo command sent")
                        }
                    }
                }

                binding.btnVideo -> {
                    // videoStart: true=start recording, false=stop recording
                    val videoStart = true
                    val value = if (videoStart) 0x02 else 0x03
                    showToast(if (videoStart) "Starting video..." else "Stopping video...")
                    LargeDataHandler.getInstance().glassesControl(
                        byteArrayOf(0x02, 0x01, value.toByte())
                    ) { _, it ->
                        if (it.dataType == 1) {
                            if (it.errorCode == 0) {
                                when (it.workTypeIng) {
                                    2 -> showToast("Video recording started!")
                                    4 -> showToast("Glasses in transfer mode")
                                    5 -> showToast("Glasses in OTA mode")
                                    1, 6 -> showToast("Glasses in photo mode")
                                    7 -> showToast("Glasses in AI dialogue mode")
                                    8 -> showToast("Glasses recording audio")
                                    else -> showToast("Mode: ${it.workTypeIng}")
                                }
                            } else {
                                showToast("Video command error: ${it.errorCode}")
                            }
                        }
                    }
                }

                binding.btnRecord -> {
                    // recordStart: true=start recording, false=stop recording
                    val recordStart = true
                    val value = if (recordStart) 0x08 else 0x0c
                    showToast(if (recordStart) "Starting audio recording..." else "Stopping audio recording...")
                    LargeDataHandler.getInstance().glassesControl(
                        byteArrayOf(0x02, 0x01, value.toByte())
                    ) { _, it ->
                        if (it.dataType == 1) {
                            if (it.errorCode == 0) {
                                when (it.workTypeIng) {
                                    2 -> showToast("Glasses recording video")
                                    4 -> showToast("Glasses in transfer mode")
                                    5 -> showToast("Glasses in OTA mode")
                                    1, 6 -> showToast("Glasses in photo mode")
                                    7 -> showToast("Glasses in AI dialogue mode")
                                    8 -> showToast("Audio recording started!")
                                    else -> showToast("Mode: ${it.workTypeIng}")
                                }
                            } else {
                                showToast("Audio command error: ${it.errorCode}")
                            }
                        }
                    }
                }

                binding.btnThumbnail -> {
                    // AI Photo with thumbnail - thumbnailSize: 0..6 (higher = better quality)
                    val thumbnailSize = 0x04
                    showToast("Triggering AI Photo...")
                    LargeDataHandler.getInstance().glassesControl(
                        byteArrayOf(
                            0x02,
                            0x01,
                            0x06,
                            thumbnailSize.toByte(),
                            thumbnailSize.toByte(),
                            0x02
                        )
                    ) { _, it ->
                        if (it.dataType == 1) {
                            if (it.errorCode == 0) {
                                when (it.workTypeIng) {
                                    2 -> showToast("Glasses recording video")
                                    4 -> showToast("Glasses in transfer mode")
                                    5 -> showToast("Glasses in OTA mode")
                                    1, 6 -> showToast("AI Photo triggered!")
                                    7 -> showToast("Glasses in AI dialogue mode")
                                    8 -> showToast("Glasses recording audio")
                                    else -> showToast("Mode: ${it.workTypeIng}")
                                }
                            } else {
                                // AI photo triggered, thumbnail will be reported via notification
                                showToast("AI Photo triggered - waiting for thumbnail...")
                            }
                        }
                    }
                }

                binding.btnBt -> {
                    // Classic Bluetooth scan for audio pairing
                    showToast("Starting Classic BT scan for audio pairing...")
                    BleOperateManager.getInstance().classicBluetoothStartScan()
                }
                
                binding.btnBattery -> {
                    val connected = BleOperateManager.getInstance().isConnected
                    if (!connected) {
                        showToast("Not connected!")
                        return@setOnClickListener
                    }
                    // Add battery callback
                    LargeDataHandler.getInstance().addBatteryCallBack("init") { _, response ->
                        if (response != null) {
                            showToast("Battery callback received")
                        }
                    }
                    // Request battery status
                    showToast("Getting battery...")
                    LargeDataHandler.getInstance().syncBattery()
                }
                
                binding.btnVolume -> {
                    val connected = BleOperateManager.getInstance().isConnected
                    if (!connected) {
                        showToast("Not connected!")
                        return@setOnClickListener
                    }
                    // Read volume control
                    showToast("Getting volume...")
                    LargeDataHandler.getInstance().getVolumeControl { _, response ->
                        if (response != null) {
                            // Music volume: min, max, current
                            val musicVol = "Music: ${response.currVolumeMusic}/${response.maxVolumeMusic}"
                            // Call volume: min, max, current
                            val callVol = "Call: ${response.currVolumeCall}/${response.maxVolumeCall}"
                            // System volume: min, max, current
                            val sysVol = "System: ${response.currVolumeSystem}/${response.maxVolumeSystem}"
                            // Current volume mode
                            val mode = "Mode: ${response.currVolumeType}"
                            
                            showToast("$musicVol\n$callVol\n$sysVol\n$mode")
                        } else {
                            showToast("Failed to get volume")
                        }
                    }
                }
                
                binding.btnMediaCount -> {
                    val connected = BleOperateManager.getInstance().isConnected
                    if (!connected) {
                        showToast("Not connected!")
                        return@setOnClickListener
                    }
                    showToast("Getting media count...")
                    LargeDataHandler.getInstance().glassesControl(byteArrayOf(0x02, 0x04)) { _, it ->
                        if (it.dataType == 4) {
                            val mediaCount = it.imageCount + it.videoCount + it.recordCount
                            val info = "Images: ${it.imageCount}\nVideos: ${it.videoCount}\nRecordings: ${it.recordCount}\nTotal: $mediaCount"
                            showToast(info)
                            if (mediaCount > 0) {
                                Log.i("MEDIA", "Glasses have $mediaCount media files not uploaded")
                            }
                        } else {
                            showToast("Unexpected response: ${it.dataType}")
                        }
                    }
                }
            }
        }
    }

    inner class MyDeviceNotifyListener : GlassesDeviceNotifyListener() {

        @RequiresApi(Build.VERSION_CODES.O)
        override fun parseData(cmdType: Int, response: GlassesDeviceNotifyRsp) {
            when (response.loadData[6].toInt()) {
                // Battery status report (0x05)
                0x05 -> {
                    // Current battery level
                    val battery = response.loadData[7].toInt()
                    // Is charging (1=yes, 0=no)
                    val charging = response.loadData[8].toInt()
                    Log.i("NOTIFY", "Battery: $battery%, Charging: ${charging == 1}")
                    showToast("Battery: $battery%, Charging: ${charging == 1}")
                }
                
                // AI Photo recognition (0x02)
                0x02 -> {
                    if (response.loadData.size > 9 && response.loadData[9].toInt() == 0x02) {
                        // Set recognition intent, e.g. "Help me see what's in front of me"
                        Log.i("NOTIFY", "AI Photo mode triggered")
                    }
                    // Get picture thumbnail
                    LargeDataHandler.getInstance().getPictureThumbnails { cmdType, success, data ->
                        // Save data to path as JPG image
                        if (data != null && data.isNotEmpty()) {
                            Log.i("NOTIFY", "Received thumbnail: ${data.size} bytes")
                            showToast("Received image: ${data.size} bytes")
                        }
                    }
                }

                // Microphone activation (0x03)
                0x03 -> {
                    if (response.loadData[7].toInt() == 1) {
                        // Glasses microphone activated - start speaking
                        Log.i("NOTIFY", "Microphone activated!")
                        showToast("Microphone activated!")
                    }
                }
                
                // OTA upgrade progress (0x04)
                0x04 -> {
                    try {
                        val download = response.loadData[7].toInt()
                        val soc = response.loadData[8].toInt()
                        val nor = response.loadData[9].toInt()
                        // download: firmware download progress, soc: SOC progress, nor: NOR upgrade progress
                        Log.i("NOTIFY", "OTA Progress - Download: $download%, SOC: $soc%, NOR: $nor%")
                        showToast("OTA: Download $download%, SOC $soc%, NOR $nor%")
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }

                // Pause event (0x0c)
                0x0c -> {
                    // Glasses triggered pause event (voice playback)
                    if (response.loadData[7].toInt() == 1) {
                        Log.i("NOTIFY", "Pause event triggered")
                        showToast("Pause triggered")
                    }
                }

                // Unbind event (0x0d)
                0x0d -> {
                    // App unbind event
                    if (response.loadData[7].toInt() == 1) {
                        Log.i("NOTIFY", "Unbind event")
                        showToast("Device unbind event")
                    }
                }
                
                // Low memory event (0x0e)
                0x0e -> {
                    Log.i("NOTIFY", "Low memory warning!")
                    showToast("Glasses: Low memory!")
                }
                
                // Translation pause event (0x10)
                0x10 -> {
                    Log.i("NOTIFY", "Translation pause event")
                }
                
                // Volume change event (0x12)
                0x12 -> {
                    // Music volume
                    val musicMin = response.loadData[8].toInt()
                    val musicMax = response.loadData[9].toInt()
                    val musicCurr = response.loadData[10].toInt()

                    // Call volume
                    val callMin = response.loadData[12].toInt()
                    val callMax = response.loadData[13].toInt()
                    val callCurr = response.loadData[14].toInt()

                    // System volume
                    val sysMin = response.loadData[16].toInt()
                    val sysMax = response.loadData[17].toInt()
                    val sysCurr = response.loadData[18].toInt()

                    // Current volume mode
                    val mode = response.loadData[19].toInt()
                    
                    Log.i("NOTIFY", "Volume changed - Music: $musicCurr, Call: $callCurr, System: $sysCurr, Mode: $mode")
                    showToast("Volume: Music=$musicCurr, Call=$callCurr, Sys=$sysCurr")
                }
                
                else -> {
                    Log.i("NOTIFY", "Unknown event: 0x${String.format("%02X", response.loadData[6].toInt())}")
                }
            }
        }
    }
}
