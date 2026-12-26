package ai.trader.signals

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat

object AnalysisAlarm {
    private const val REQUEST_CODE = 7101
    private const val INTERVAL_MILLIS = 60 * 60 * 1000L

    fun scheduleNext(context: Context) {
        val alarmManager = context.getSystemService(AlarmManager::class.java)
        val triggerAt = System.currentTimeMillis() + INTERVAL_MILLIS
        val pendingIntent = pendingIntent(context)
        if (Build.VERSION.SDK_INT >= 31 && !alarmManager.canScheduleExactAlarms()) {
            scheduleInexact(alarmManager, triggerAt, pendingIntent)
            return
        }
        try {
            alarmManager.setExactAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAt,
                pendingIntent,
            )
        } catch (_: SecurityException) {
            scheduleInexact(alarmManager, triggerAt, pendingIntent)
        }
    }

    private fun scheduleInexact(
        alarmManager: AlarmManager,
        triggerAt: Long,
        pendingIntent: PendingIntent,
    ) {
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pendingIntent)
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(pendingIntent(context))
    }

    private fun pendingIntent(context: Context) = PendingIntent.getBroadcast(
        context,
        REQUEST_CODE,
        Intent(context, AnalysisAlarmReceiver::class.java).setAction(ACTION_ANALYSIS_ALARM),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    const val ACTION_ANALYSIS_ALARM = "ai.trader.signals.ANALYSIS_ALARM"
}

class AnalysisAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) {
            val settings = context.getSharedPreferences(
                SignalMonitorService.SETTINGS,
                Context.MODE_PRIVATE,
            )
            if (settings.getBoolean(SignalMonitorService.MONITOR_ENABLED_KEY, false)) {
                AnalysisAlarm.scheduleNext(context)
            }
            return
        }
        if (intent.action != AnalysisAlarm.ACTION_ANALYSIS_ALARM) return
        val settings = context.getSharedPreferences(
            SignalMonitorService.SETTINGS,
            Context.MODE_PRIVATE,
        )
        if (!settings.getBoolean(SignalMonitorService.MONITOR_ENABLED_KEY, false)) return
        if (!SecureKeyStore.hasKey(context)) return
        ContextCompat.startForegroundService(
            context,
            Intent(context, SignalMonitorService::class.java)
                .setAction(AnalysisAlarm.ACTION_ANALYSIS_ALARM),
        )
    }
}
