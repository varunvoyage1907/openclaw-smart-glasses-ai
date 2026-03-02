package com.openclaw.chat.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import com.openclaw.chat.R
import com.openclaw.chat.glasses.GlassesManager
import com.openclaw.chat.ui.MainActivity

class OpenClawService : Service() {
    
    companion object {
        private const val TAG = "OpenClawService"
        private const val CHANNEL_ID = "openclaw_service_channel"
        private const val NOTIFICATION_ID = 1001
        private const val RESTART_DELAY_MS = 1000L
        
        private var isRunning = false
        private var shouldRestart = true
        
        fun isServiceRunning() = isRunning
        
        fun startService(context: Context) {
            shouldRestart = true
            val intent = Intent(context, OpenClawService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
        
        fun stopService(context: Context) {
            shouldRestart = false
            val intent = Intent(context, OpenClawService::class.java)
            context.stopService(intent)
        }
    }
    
    private lateinit var glassesManager: GlassesManager
    
    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service created")
        glassesManager = GlassesManager.getInstance(this)
        createNotificationChannel()
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "Service started")
        isRunning = true
        
        val notification = createNotification()
        startForeground(NOTIFICATION_ID, notification)
        
        return START_STICKY
    }
    
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d(TAG, "Task removed (app killed from multitasking)")
        
        // Schedule service restart if it should stay running
        if (shouldRestart && glassesManager.isConnected()) {
            Log.d(TAG, "Scheduling service restart...")
            scheduleRestart()
        }
    }
    
    private fun scheduleRestart() {
        val restartIntent = Intent(applicationContext, OpenClawService::class.java)
        val pendingIntent = PendingIntent.getService(
            applicationContext,
            1,
            restartIntent,
            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE
        )
        
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarmManager.set(
            AlarmManager.ELAPSED_REALTIME_WAKEUP,
            SystemClock.elapsedRealtime() + RESTART_DELAY_MS,
            pendingIntent
        )
    }
    
    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "Service destroyed, shouldRestart=$shouldRestart")
        isRunning = false
        
        // If we should restart and glasses are connected, schedule restart
        if (shouldRestart && glassesManager.isConnected()) {
            Log.d(TAG, "Service destroyed but should restart - scheduling...")
            scheduleRestart()
        }
    }
    
    override fun onBind(intent: Intent?): IBinder? = null
    
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "OpenClaw Background Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps glasses connection active in background"
                setShowBadge(false)
            }
            
            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager.createNotificationChannel(channel)
        }
    }
    
    private fun createNotification(): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        
        val glassesConnected = glassesManager.isConnected()
        val glassesName = glassesManager.connectedDeviceName.value
        
        val contentText = if (glassesConnected && glassesName != null) {
            "🕶️ Connected to $glassesName"
        } else {
            "Running in background"
        }
        
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("OpenClaw")
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_glasses)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }
    
    fun updateNotification() {
        val notification = createNotification()
        val notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.notify(NOTIFICATION_ID, notification)
    }
}
