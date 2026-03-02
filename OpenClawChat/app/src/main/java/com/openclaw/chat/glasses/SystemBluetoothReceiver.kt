package com.openclaw.chat.glasses

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.oudmon.ble.base.bluetooth.BleOperateManager
import com.oudmon.ble.base.bluetooth.DeviceManager
import org.greenrobot.eventbus.EventBus

/**
 * System-level Bluetooth receiver for handling Bluetooth state changes
 * and ACL connection/disconnection events.
 */
class SystemBluetoothReceiver : BroadcastReceiver() {
    
    companion object {
        private const val TAG = "SystemBluetoothReceiver"
    }
    
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            BluetoothAdapter.ACTION_STATE_CHANGED -> {
                val connectState = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)
                if (connectState == BluetoothAdapter.STATE_OFF) {
                    Log.d(TAG, "Bluetooth turned OFF")
                    BleOperateManager.getInstance().setBluetoothTurnOff(false)
                    BleOperateManager.getInstance().disconnect()
                    EventBus.getDefault().post(BluetoothEvent(false))
                } else if (connectState == BluetoothAdapter.STATE_ON) {
                    Log.d(TAG, "Bluetooth turned ON")
                    BleOperateManager.getInstance().setBluetoothTurnOff(true)
                    
                    // Try to reconnect to last known device
                    val lastAddress = DeviceManager.getInstance().deviceAddress
                    if (!lastAddress.isNullOrEmpty()) {
                        Log.d(TAG, "Attempting to reconnect to: $lastAddress")
                        BleOperateManager.getInstance().reConnectMac = lastAddress
                        BleOperateManager.getInstance().connectDirectly(lastAddress)
                    }
                }
            }
            
            BluetoothDevice.ACTION_BOND_STATE_CHANGED -> {
                Log.d(TAG, "Bond state changed")
            }
            
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                Log.d(TAG, "ACL Connected")
            }
            
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                Log.d(TAG, "ACL Disconnected")
            }
            
            BluetoothDevice.ACTION_FOUND -> {
                val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                if (device != null) {
                    Log.d(TAG, "Device found: ${device.name} (${device.address})")
                    BleOperateManager.getInstance().createBondBluetoothJieLi(device)
                }
            }
        }
    }
}
