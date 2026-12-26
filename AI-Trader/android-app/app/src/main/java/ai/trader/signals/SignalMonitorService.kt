package ai.trader.signals

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.time.Instant
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class SignalMonitorService : Service() {
    private val executor = Executors.newSingleThreadExecutor()
    @Volatile private var active = false
    @Volatile private var cycleInProgress = false
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "AITraderSignals:Analysis",
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopMonitoring()
            return START_NOT_STICKY
        }
        AnalysisAlarm.cancel(this)
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                SERVICE_NOTIFICATION_ID,
                serviceNotification("Hourly market analysis is active"),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(
                SERVICE_NOTIFICATION_ID,
                serviceNotification("Hourly market analysis is active"),
            )
        }
        active = true
        if (!cycleInProgress) {
            cycleInProgress = true
            executor.execute {
                try {
                    runAnalysisCycle()
                } finally {
                    cycleInProgress = false
                    if (active) AnalysisAlarm.scheduleNext(this)
                }
            }
        }
        return START_STICKY
    }

    private fun runAnalysisCycle() {
        var wakeLockAcquired = false
        try {
            val key = SecureKeyStore.get(this)
            if (key.isNullOrBlank()) {
                updateServiceNotification("Add a Gemini key to resume analysis")
                return
            }

            wakeLock?.acquire(TimeUnit.MINUTES.toMillis(15))
            wakeLockAcquired = wakeLock?.isHeld == true
            val candles = linkedMapOf<Instrument, List<Candle>>()
            val errors = mutableListOf<String>()
            MarketData.instruments.forEach { instrument ->
                try {
                    candles[instrument] = MarketData.fetchCandles(instrument, "1h", 100)
                } catch (error: Exception) {
                    errors += "${instrument.symbol}: ${error.message ?: "market data unavailable"}"
                }
            }
            if (candles.isEmpty()) {
                error(errors.take(2).joinToString("; ").ifBlank { "No market data was available." })
            }
            val signals = SignalAnalyzer.analyze(key, candles)
            SignalStore(this).use { store ->
                signals.forEach { signal ->
                    store.save(signal)
                    if (signal.direction != "HOLD") showSignalNotification(signal)
                }
            }
            getSharedPreferences(SETTINGS, MODE_PRIVATE).edit()
                .remove(LAST_ERROR_KEY)
                .apply()
            sendBroadcast(Intent(ACTION_UPDATED).setPackage(packageName))
            val partial = if (errors.isEmpty()) "" else " · ${errors.size} market(s) unavailable"
            updateServiceNotification("Last scan ${Instant.now()}$partial")
        } catch (error: Exception) {
            val message = error.message?.take(120) ?: "Analysis failed"
            updateServiceNotification("Analysis error: $message")
            getSharedPreferences(SETTINGS, MODE_PRIVATE).edit()
                .putString(LAST_ERROR_KEY, message)
                .apply()
        } finally {
            if (wakeLockAcquired && wakeLock?.isHeld == true) wakeLock?.release()
        }
    }

    private fun stopMonitoring() {
        active = false
        AnalysisAlarm.cancel(this)
        if (wakeLock?.isHeld == true) wakeLock?.release()
        getSharedPreferences(SETTINGS, MODE_PRIVATE).edit()
            .putBoolean(MONITOR_ENABLED_KEY, false)
            .apply()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                SERVICE_CHANNEL,
                "Background signal analysis",
                NotificationManager.IMPORTANCE_LOW,
            ).apply { description = "Shows that hourly analysis is running." },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                SIGNAL_CHANNEL,
                "Trading signals",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = "BUY and SELL signal notifications." },
        )
    }

    private fun serviceNotification(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, SignalMonitorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, SERVICE_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("AI-Trader analysis is on")
            .setContentText(text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(R.drawable.ic_launcher, "Stop", stop)
            .build()
    }

    private fun updateServiceNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(SERVICE_NOTIFICATION_ID, serviceNotification(text))
    }

    private fun showSignalNotification(signal: Signal) {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra("signal_symbol", signal.symbol)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            signal.id.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopOrTarget = if (signal.stopLoss != null && signal.takeProfit != null) {
            "Stop ${formatPrice(signal.stopLoss)} · Target ${formatPrice(signal.takeProfit)}"
        } else {
            ""
        }
        val notification = NotificationCompat.Builder(this, SIGNAL_CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("${signal.direction} signal · ${signal.symbol}")
            .setContentText("Entry ${formatPrice(signal.entryPrice)} · ${signal.confidence.toInt()}% confidence")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("$stopOrTarget\n${signal.rationale}"),
            )
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java)
            .notify(signal.id.hashCode(), notification)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        // The foreground service remains active when the user dismisses the UI task.
    }

    override fun onDestroy() {
        active = false
        executor.shutdownNow()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun formatPrice(value: Double): String =
        String.format(java.util.Locale.US, "%.8g", value)

    companion object {
        const val ACTION_UPDATED = "ai.trader.signals.SIGNALS_UPDATED"
        const val ACTION_STOP = "ai.trader.signals.STOP_MONITORING"
        const val SETTINGS = "monitor_settings"
        const val MONITOR_ENABLED_KEY = "monitor_enabled"
        const val LAST_ERROR_KEY = "last_error"
        private const val SERVICE_CHANNEL = "signal_monitor"
        private const val SIGNAL_CHANNEL = "signal_alerts"
        private const val SERVICE_NOTIFICATION_ID = 7001
    }
}
