package com.example.connectionmonitor

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import java.util.Calendar

object MonitorSchedule {
    const val ACTION_START = "com.example.connectionmonitor.SCHEDULE_START"
    const val ACTION_STOP = "com.example.connectionmonitor.SCHEDULE_STOP"
    private const val PREFS = "monitor_status"
    private const val START_REQUEST = 8101
    private const val STOP_REQUEST = 8102

    fun scheduleDaily(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean("schedule_enabled", false)) {
            cancel(context)
            return
        }
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        scheduleOne(context, alarm, ACTION_START, START_REQUEST, prefs.getInt("schedule_start_minute", 8 * 60))
        scheduleOne(context, alarm, ACTION_STOP, STOP_REQUEST, prefs.getInt("schedule_stop_minute", 23 * 60))
    }

    private fun scheduleOne(context: Context, alarm: AlarmManager, action: String, requestCode: Int, minuteOfDay: Int) {
        val now = System.currentTimeMillis()
        val minute = minuteOfDay.coerceIn(0, 1439)
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, minute / 60)
            set(Calendar.MINUTE, minute % 60)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
        }
        val pending = pendingIntent(context, action, requestCode)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && alarm.canScheduleExactAlarms()) {
            alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pending)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pending)
        } else {
            alarm.set(AlarmManager.RTC_WAKEUP, calendar.timeInMillis, pending)
        }
    }

    fun cancel(context: Context) {
        val alarm = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        alarm.cancel(pendingIntent(context, ACTION_START, START_REQUEST))
        alarm.cancel(pendingIntent(context, ACTION_STOP, STOP_REQUEST))
    }

    private fun pendingIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0)
        return PendingIntent.getBroadcast(
            context, requestCode,
            Intent(context, ScheduleReceiver::class.java).setAction(action), flags
        )
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val prefs = context.getSharedPreferences("monitor_status", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("schedule_enabled", false)) return

        when (intent?.action) {
            MonitorSchedule.ACTION_START -> {
                try {
                    ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java))
                    prefs.edit().putBoolean("running", true).apply()
                } catch (_: Exception) {
                    prefs.edit().putBoolean("running", false).apply()
                }
            }
            MonitorSchedule.ACTION_STOP -> {
                context.stopService(Intent(context, MonitorService::class.java))
                prefs.edit().putBoolean("running", false).apply()
            }
        }
        // Schedule the same action for the next day after handling this alarm.
        when (intent?.action) {
            MonitorSchedule.ACTION_START, MonitorSchedule.ACTION_STOP -> MonitorSchedule.scheduleDaily(context)
        }
    }
}
