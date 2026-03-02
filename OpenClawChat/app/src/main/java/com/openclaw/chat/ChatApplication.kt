package com.openclaw.chat

import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.openclaw.chat.glasses.GlassesBluetoothReceiver
import com.openclaw.chat.glasses.SystemBluetoothReceiver
import com.oudmon.ble.base.bluetooth.BleAction
import com.oudmon.ble.base.bluetooth.BleBaseControl
import com.oudmon.ble.base.bluetooth.BleOperateManager
import com.oudmon.ble.base.communication.LargeDataHandler

class ChatApplication : Application() {
    
    companion object {
        private const val TAG = "ChatApplication"
        lateinit var instance: ChatApplication
            private set
    }
    
    override fun onCreate() {
        super.onCreate()
        instance = this
        
        // Initialize BLE SDK for glasses
        initBleSDK()
    }
    
    /**
     * Initialize the Oudmon BLE SDK for smart glasses connection.
     * This MUST be done in the Application class before any BLE operations.
     */
    private fun initBleSDK() {
        try {
            Log.d(TAG, "Initializing BLE SDK...")
            
            // Step 1: Initialize LargeDataHandler singleton
            LargeDataHandler.getInstance()
            
            // Step 2: Initialize BleOperateManager with application context
            BleOperateManager.getInstance(this)
            BleOperateManager.getInstance().setApplication(this)
            BleOperateManager.getInstance().init()
            
            // Step 3: Initialize BleBaseControl
            BleBaseControl.getInstance(applicationContext).setmContext(this)
            
            // Step 4: Register the BLE callback receiver with LocalBroadcastManager
            val bleIntentFilter = BleAction.getIntentFilter()
            val glassesBluetoothReceiver = GlassesBluetoothReceiver()
            LocalBroadcastManager.getInstance(applicationContext)
                .registerReceiver(glassesBluetoothReceiver, bleIntentFilter)
            
            // Step 5: Register system-level Bluetooth receiver for state changes
            val deviceFilter = IntentFilter().apply {
                addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                addAction(BluetoothDevice.ACTION_FOUND)
            }
            val systemBluetoothReceiver = SystemBluetoothReceiver()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(systemBluetoothReceiver, deviceFilter, RECEIVER_EXPORTED)
            } else {
                registerReceiver(systemBluetoothReceiver, deviceFilter)
            }
            
            Log.d(TAG, "BLE SDK initialized successfully")
            
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize BLE SDK", e)
        }
    }
}
