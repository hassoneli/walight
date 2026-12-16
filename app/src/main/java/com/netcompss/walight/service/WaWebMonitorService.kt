package com.netcompss.walight.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.netcompss.walight.WaLightApplication
import com.netcompss.walight.web.WaWebController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Foreground service that keeps the WhatsApp Web WebView alive in the background,
 * periodically triggers DOM scans, and posts Wear OS notifications for new messages.
 */
class WaWebMonitorService : Service() {

    companion object {
        private const val ACTION_START = "com.netcompss.walight.action.START_MONITOR"
        private const val ACTION_STOP = "com.netcompss.walight.action.STOP_MONITOR"
        private const val POLL_INTERVAL_MS = 15_000L

        fun start(context: Context) {
            val intent = Intent(context, WaWebMonitorService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, WaWebMonitorService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: WaWebController

    override fun onCreate() {
        super.onCreate()
        WaNotificationHelper.ensureChannels(this)
        controller = (application as WaLightApplication).waController
        startAsForeground("Watching WhatsApp Web…")
        controller.setMonitoringActive(true)
        controller.ensureStarted()

        // Collect new incoming message events and notify
        serviceScope.launch {
            controller.newMessageEvents.collect { event ->
                WaNotificationHelper.showIncomingMessageNotification(this@WaWebMonitorService, event)
            }
        }

        // Keep WebView timers active and poll periodically
        serviceScope.launch {
            while (isActive) {
                delay(POLL_INTERVAL_MS)
                controller.triggerScan()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            controller.setMonitoringActive(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        controller.setMonitoringActive(true)
        controller.ensureStarted()
        return START_STICKY
    }

    private fun startAsForeground(status: String) {
        val notification = WaNotificationHelper.buildForegroundNotification(this, status)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                WaNotificationHelper.FOREGROUND_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(WaNotificationHelper.FOREGROUND_NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        controller.setMonitoringActive(false)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
