package ai.trader.signals

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) return
        val settings = context.getSharedPreferences(SignalMonitorService.SETTINGS, Context.MODE_PRIVATE)
        if (!settings.getBoolean(SignalMonitorService.MONITOR_ENABLED_KEY, false)) return
        if (!settings.getBoolean(MainActivity.RESUME_AFTER_BOOT_KEY, true)) return
        if (!SecureKeyStore.hasKey(context)) return
        AnalysisAlarm.cancel(context)
        ContextCompat.startForegroundService(
            context,
            Intent(context, SignalMonitorService::class.java),
        )
    }
}
