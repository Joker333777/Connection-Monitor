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
import androidx.core.app.NotificationCompat
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
    private val cycleRunning = AtomicBoolean(false)
    @Volatile private var checking = false

    private val loop = object : Runnable {
        override fun run() {
            if (!checking || !cycleRunning.compareAndSet(false, true)) return
            executor.execute {
                try {
                    val vpn = isVpnActive()
                    val results = linkedMapOf(
                        "google" to checkGoogleSearch(),
                        "youtube" to checkHttp("https://www.youtube.com/"),
                        "yandex" to checkHttp("https://ya.ru/"),
                        "telegram" to checkHttp("https://telegram.org/")
                    )
                    val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                    prefs.edit().apply {
                        putBoolean("vpn", vpn)
                        results.forEach { (key, ok) -> putString(key, if (ok) "ok" else "fail") }
                        putString("checked_at", time)
                        putBoolean("running", checking)
                        apply()
                    }
                    val status = results.entries.joinToString(" · ") { (key, ok) ->
                        "${serviceName(key)} ${if (ok) "OK" else "❌"}"
                    }
                    handler.post {
                        if (checking) updateNotification(status, time)
                        cycleRunning.set(false)
                        // Fixed-delay scheduling: never spins rapidly when a request is slow.
                        if (checking) handler.postDelayed(this, readIntervalMs())
                    }
                } catch (_: Exception) {
                    cycleRunning.set(false)
                    handler.post {
                        if (checking) handler.postDelayed(this, readIntervalMs())
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Запуск проверки…", ""))
        checking = true
        prefs.edit().putBoolean("running", true).apply()
        handler.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_UPDATE_INTERVAL) applyNewInterval()
        return START_STICKY
    }

    private fun applyNewInterval() {
        handler.removeCallbacks(loop)
        if (checking && !cycleRunning.get()) handler.post(loop)
        // If a cycle is running, its completion schedules the next cycle using the new value.
    }

    private fun readIntervalMs(): Long =
        prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL_SEC).coerceIn(1, 30) * 1000L

    private fun serviceName(key: String) = when (key) {
        "google" -> "Google"
        "youtube" -> "YouTube"
        "yandex" -> "Яндекс"
        else -> "Telegram"
    }

    private fun isVpnActive(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    }

    private fun checkGoogleSearch(): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL("https://www.google.com/search?q=connection+test").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
            }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) false
            else {
                val body = connection.inputStream.bufferedReader().use { it.readText().take(200_000) }
                body.contains("<html", ignoreCase = true) &&
                    (body.contains("Google", ignoreCase = true) || body.contains("google", ignoreCase = true))
            }
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }

    private fun checkHttp(address: String): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(address).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "ConnectionMonitor/1.2")
            }
            connection.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Мониторинг соединения", NotificationManager.IMPORTANCE_LOW).apply {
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
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(status, time))
    }

    override fun onDestroy() {
        checking = false
        prefs.edit().putBoolean("running", false).apply()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
