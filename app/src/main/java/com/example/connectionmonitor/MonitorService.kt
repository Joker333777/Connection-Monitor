package com.example.connectionmonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MonitorService : Service() {
    companion object {
        private const val CHANNEL_ID = "connection_monitor_status"
        private const val NOTIFICATION_ID = 41
        private const val KEY_INTERVAL = "interval_seconds"
        private const val DEFAULT_INTERVAL_SEC = 5
        const val ACTION_UPDATE_INTERVAL = "com.example.connectionmonitor.UPDATE_INTERVAL"
    }

    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("monitor_status", MODE_PRIVATE) }

    @Volatile private var checking = false
    @Volatile private var currentIntervalMs = DEFAULT_INTERVAL_SEC * 1000L
    @Volatile private var nextScheduledAt = 0L   // SystemClock.elapsedRealtime()

    private val loop = object : Runnable {
        override fun run() {
            if (!checking) return

            val cycleStart = SystemClock.elapsedRealtime()
            val intervalMs = readIntervalMs()
            currentIntervalMs = intervalMs

            executor.execute {
                val vpn = isVpnActive()
                val results = linkedMapOf(
                    "google" to checkUrl("https://www.google.com/generate_204"),
                    "youtube" to checkUrl("https://www.youtube.com/generate_204"),
                    "yandex" to checkUrl("https://ya.ru/"),
                    "telegram" to checkUrl("https://telegram.org/")
                )
                val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())

                prefs.edit().apply {
                    putBoolean("vpn", vpn)
                    results.forEach { (key, ok) -> putString(key, if (ok) "ok" else "fail") }
                    putString("checked_at", time)
                    putBoolean("running", true)
                    apply()
                }

                val status = results.entries.joinToString(" · ") { (key, ok) ->
                    "${serviceName(key)} ${if (ok) "OK" else "❌"}"
                }

                handler.post {
                    if (!checking) return@post
                    updateNotification(status, time)

                    // Более точный интервал: отсчитываем от начала цикла
                    val elapsed = SystemClock.elapsedRealtime() - cycleStart
                    val delay = (intervalMs - elapsed).coerceAtLeast(50L) // минимум 50 мс
                    nextScheduledAt = SystemClock.elapsedRealtime() + delay
                    handler.postDelayed(this, delay)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Запуск проверки…", ""))
        checking = true
        currentIntervalMs = readIntervalMs()
        prefs.edit().putBoolean("running", true).apply()
        handler.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_UPDATE_INTERVAL) {
            applyNewInterval()
        }
        return START_STICKY
    }

    /** Сразу применяет новый интервал без остановки сервиса */
    private fun applyNewInterval() {
        val newMs = readIntervalMs()
        currentIntervalMs = newMs
        handler.removeCallbacks(loop)
        if (checking) {
            // Запускаем проверку сразу, дальше уже будет новый интервал
            handler.post(loop)
        }
    }

    private fun readIntervalMs(): Long {
        val sec = prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL_SEC).coerceIn(1, 30)
        return sec * 1000L
    }

    private fun serviceName(key: String) = when (key) {
        "google" -> "Google"
        "youtube" -> "YouTube"
        "yandex" -> "Яндекс"
        else -> "Telegram (сайт)"
    }

    private fun isVpnActive(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun checkUrl(address: String): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(address).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "ConnectionMonitor/1.2")
            }
            connection.responseCode in 200..399
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Мониторинг соединения",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Доступность Google, YouTube, Яндекса и Telegram"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun buildNotification(status: String, time: String): Notification {
        val content = if (time.isBlank()) status else "$status · $time"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Connection Monitor")
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun updateNotification(status: String, time: String) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, buildNotification(status, time))
    }

    override fun onDestroy() {
        checking = false
        prefs.edit().putBoolean("running", false).apply()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
