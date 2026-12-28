package com.nexo.binance.core.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.nexo.binance.BotApplication
import com.nexo.binance.MainActivity
import com.nexo.binance.R
import com.nexo.binance.core.data.runtime.BotRuntimeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Foreground dataSync service keeping the trading loop alive while explicitly started by the user.
 * Uses START_NOT_STICKY so Android never auto-restarts trading after reboot/crash without operator action.
 */
class BotForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private lateinit var runtime: BotRuntimeManager
    private var connectivityManager: ConnectivityManager? = null
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runtime.onNetworkAvailable()
        }
    }

    override fun onCreate() {
        super.onCreate()
        runtime = (application as BotApplication).container.runtime
        ensureChannel()
        connectivityManager = getSystemService(ConnectivityManager::class.java)
        runCatching {
            connectivityManager?.registerDefaultNetworkCallback(networkCallback)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                runtime.stopBot()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_PAUSE -> {
                runtime.togglePauseNewEntries()
                updateNotification()
                return START_NOT_STICKY
            }
            else -> {
                promoteToForeground()
                runtime.startBot()
                observeRuntimeUpdates()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { connectivityManager?.unregisterNetworkCallback(networkCallback) }
        observerJob?.cancel()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun observeRuntimeUpdates() {
        if (observerJob?.isActive == true) return
        observerJob = scope.launch {
            runtime.snapshot.collect { snap ->
                updateNotification()
                if (!snap.isServiceRunning && snap.status.name == "STOPPED") {
                    // Keep idle notification only while service is being started; loop stopped explicitly via ACTION_STOP.
                }
            }
        }
    }

    private fun updateNotification() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val snap = runtime.snapshot.value
        val cfg = runtime.configState.value

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPending = PendingIntent.getActivity(
            this,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = Intent(this, BotForegroundService::class.java).apply {
            action = ACTION_TOGGLE_PAUSE
        }
        val pausePending = PendingIntent.getService(
            this,
            101,
            pauseIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, BotForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            102,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val equityText = String.format(Locale.US, "%.2f USDT", snap.equity)
        val pnlSign = if (snap.unrealizedPnl >= 0.0) "+" else ""
        val pnlText = String.format(Locale.US, "%s%.2f", pnlSign, snap.unrealizedPnl)
        val pauseLabel = if (snap.pauseNewEntries) "Resume" else "Pause"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("BotFT • ${cfg.mode.id.uppercase()} • ${snap.status.name}")
            .setContentText("Equity: $equityText | uPnL: $pnlText | Slots: ${snap.engineState.slots.size}")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openPending)
            .addAction(0, pauseLabel, pausePending)
            .addAction(0, "Stop", stopPending)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "BotFT Trading Monitor",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Ongoing status and equity telemetry for BotFT trading engine."
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    companion object {
        private const val CHANNEL_ID = "botft_runtime_channel"
        private const val NOTIFICATION_ID = 7102
        const val ACTION_START = "com.nexo.binance.action.START_BOT"
        const val ACTION_STOP = "com.nexo.binance.action.STOP_BOT"
        const val ACTION_TOGGLE_PAUSE = "com.nexo.binance.action.TOGGLE_PAUSE"

        fun start(context: Context) {
            val intent = Intent(context, BotForegroundService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, BotForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
