package com.example.connectionmonitor

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val prefs = context.getSharedPreferences("monitor_status", Context.MODE_PRIVATE)
        MonitorSchedule.scheduleDaily(context)
        if (!prefs.getBoolean("auto_start", false)) return
        try { ContextCompat.startForegroundService(context, Intent(context, MonitorService::class.java)) }
        catch (_: Exception) { prefs.edit().putBoolean("running", false).apply() }
    }
}
