package com.kingfetty.grokptt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Low-priority persistent notification that keeps the process alive and shows live PTT state.
 * Key handling itself lives in [PttAccessibilityService]; a plain service cannot see hardware keys.
 */
class PttForegroundService : Service() {
    companion object {
        private const val CHANNEL_ID = "ptt_status"
        private const val NOTIFICATION_ID = 42
        private const val ACTION_STOP = "com.kingfetty.grokptt.action.STOP_FGS"
        private const val ACTION_DUMP = "com.kingfetty.grokptt.action.DUMP_FROM_NOTIFICATION"

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) =
            ContextCompat.startForegroundService(context, Intent(context, PttForegroundService::class.java))

        fun stop(context: Context) = context.stopService(Intent(context, PttForegroundService::class.java))
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        PttPrefs.init(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                description = getString(R.string.channel_desc)
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, build(PttState.status.value, PowerKeyMonitor.info.value), type)
        _running.value = true

        when (intent?.action) {
            ACTION_STOP -> {
                PttLog.i("Status notification stopped from notification")
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_DUMP -> PttAccessibilityService.instance?.scheduleDump(1500)
                ?: PttLog.w("Dump requested but accessibility service is not enabled")
        }

        if (job == null) {
            val nm = getSystemService(NotificationManager::class.java)
            job = scope.launch {
                combine(PttState.status, PowerKeyMonitor.info) { s, p -> s to p }.collect { (s, p) ->
                    nm.notify(NOTIFICATION_ID, build(s, p))
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        _running.value = false
        super.onDestroy()
    }

    private fun build(s: PttStatus, p: PowerKeyMonitor.Info): Notification {
        val settings = PttPrefs.current
        val title = when {
            !s.serviceConnected -> "PTT: accessibility service off"
            s.talking -> "PTT: talking (unmuted)"
            else -> "PTT: " + if (s.voiceDetected) "voice chat detected" else "voice chat not detected"
        }
        val trigger = when (settings.trigger) {
            TriggerMode.POWER_SHIZUKU -> "Power: ${p.status.label}"
            TriggerMode.VOLUME -> "Trigger: ${settings.keyChoice.label}"
            TriggerMode.OVERLAY_ONLY -> "Trigger: overlay"
        }
        val text = "${s.muteState.label} | $trigger" + if (!settings.enabled) " | PTT disabled" else ""

        val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), immutable)
        val stop = PendingIntent.getService(this, 1, Intent(this, PttForegroundService::class.java).setAction(ACTION_STOP), immutable)
        val dump = PendingIntent.getService(this, 2, Intent(this, PttForegroundService::class.java).setAction(ACTION_DUMP), immutable)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ptt)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(0, "Dump Grok UI", dump)
            .addAction(0, "Stop", stop)
            .build()
    }
}
