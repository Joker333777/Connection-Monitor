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
import java.util.concurrent.TimeUnit

class MonitorService : Service() {
    companion object {
        private const val CHANNEL_ID = "connection_monitor_status"
        private const val NOTIFICATION_ID = 41
        private const val KEY_INTERVAL = "interval_seconds"
        private const val DEFAULT_INTERVAL_SEC = 5
    }

    private val handler = Handler(Looper.getMainLooper())
    // Проверки сайтов идут параллельно, чтобы четыре таймаута не складывались друг с другом.
    private val networkExecutor = Executors.newFixedThreadPool(4)
    private val workerExecutor = Executors.newSingleThreadExecutor()
    private val prefs by lazy { getSharedPreferences("monitor_status", MODE_PRIVATE) }

    @Volatile private var checking = false

    private val loop = object : Runnable {
        override fun run() {
            if (!checking) return

            val cycleStart = SystemClock.elapsedRealtime()
            workerExecutor.execute {
                val vpn = isVpnActive()
                val checks = linkedMapOf(
                    "google" to "https://www.google.com/search?q=connection-monitor",
                    "youtube" to "https://www.youtube.com/",
                    "yandex" to "https://ya.ru/",
                    "telegram" to "https://telegram.org/"
                )

                // Все четыре запроса стартуют одновременно. Результат OK означает
                // успешный HTTP 200 от главной страницы, а не только ответ редиректа.
                val futures = checks.mapValues { (_, address) ->
                    networkExecutor.submit<Boolean> { checkUrl(address) }
                }
                val results = futures.mapValues { (_, future) ->
                    try {
                        future.get(7500L, TimeUnit.MILLISECONDS)
                    } catch (_: Exception) {
                        future.cancel(true)
                        false
                    }
                }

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

                    // Интервал считается от начала цикла. Если проверка заняла больше
                    // выбранного интервала, следующий цикл начнётся сразу после неё.
                    val elapsed = SystemClock.elapsedRealtime() - cycleStart
                    val delay = (readIntervalMs() - elapsed).coerceAtLeast(250L)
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
        prefs.edit().putBoolean("running", true).apply()
        handler.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    private fun readIntervalMs(): Long {
        val sec = prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL_SEC).coerceIn(1, 30)
        return sec * 1000L
    }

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

    private fun checkUrl(address: String): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(address).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 3000
                readTimeout = 3000
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "ConnectionMonitor/1.2")
            }
            connection.responseCode == HttpURLConnection.HTTP_OK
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
        workerExecutor.shutdownNow()
        networkExecutor.shutdownNow()
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
