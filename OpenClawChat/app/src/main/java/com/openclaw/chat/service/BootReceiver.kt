package com.openclaw.chat.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

class BootReceiver : BroadcastReceiver() {
    
    companion object {
        private const val TAG = "BootReceiver"
    }
    
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            Log.d(TAG, "Device booted, checking if service should start...")
            
            // Check if background service was enabled
            val prefs = context.getSharedPreferences("openclaw_config", Context.MODE_PRIVATE)
            val backgroundServiceEnabled = prefs.getBoolean("background_service", true)
            
            if (backgroundServiceEnabled) {
                Log.d(TAG, "Background service enabled, starting service...")
                OpenClawService.startService(context)
            }
        }
    }
}
