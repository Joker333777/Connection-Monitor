package com.example.connectionmonitor

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.pm.ServiceInfo
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MonitorService : Service() {
    companion object {
        private const val CHANNEL_ID = "connection_monitor_status"
        private const val ALERT_CHANNEL_ID = "connection_monitor_alerts"
        private const val NOTIFICATION_ID = 41
        private const val ALERT_ID = 42
        private const val KEY_INTERVAL = "interval_seconds"
        private const val DEFAULT_INTERVAL_SEC = 5
        const val ACTION_UPDATE_INTERVAL = "com.example.connectionmonitor.UPDATE_INTERVAL"
        private const val CONNECT_TIMEOUT_MS = 2500
        private const val READ_TIMEOUT_MS = 2500
        private const val CYCLE_LIMIT_MS = 3500L
    }

    private val handler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(6)
    private val prefs by lazy { getSharedPreferences("monitor_status", MODE_PRIVATE) }
    private val databaseDelegate = lazy { MonitorDatabase(this) }
    private val database by databaseDelegate
    private val cycleRunning = AtomicBoolean(false)
    @Volatile private var checking = false
    private var previousOnline: Boolean? = null

    private val loop = object : Runnable {
        override fun run() {
            if (!checking || !cycleRunning.compareAndSet(false, true)) return
            executor.execute {
                val cycleStarted = System.currentTimeMillis()
                try {
                    val tasks = linkedMapOf(
                        "google" to Callable { checkHttp("https://www.google.com/generate_204") },
                        "youtube" to Callable { checkHttp("https://www.youtube.com/generate_204") },
                        "yandex" to Callable { checkHttp("https://ya.ru/") },
                        "telegram" to Callable { checkHttp("https://telegram.org/") },
                        "dns" to Callable { checkDns() }
                    )
                    val completion = ExecutorCompletionService<Pair<String, CheckResult>>(executor)
                    val futures = tasks.map { (key, task) -> completion.submit { key to task.call() } }
                    val results = linkedMapOf<String, CheckResult>()
                    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(CYCLE_LIMIT_MS)
                    while (results.size < tasks.size) {
                        val remaining = deadline - System.nanoTime()
                        if (remaining <= 0) break
                        val completed = completion.poll(remaining, TimeUnit.NANOSECONDS) ?: break
                        try {
                            val (key, result) = completed.get()
                            results[key] = result
                        } catch (_: Exception) { }
                    }
                    tasks.keys.filterNot { results.containsKey(it) }.forEach { results[it] = CheckResult(false, -1) }
                    futures.forEach { if (!it.isDone) it.cancel(true) }

                    val now = System.currentTimeMillis()
                    val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(now))
                    val vpn = isVpnActive()
                    val online = results.filterKeys { it != "dns" }.values.any { it.ok }
                    prefs.edit().apply {
                        putBoolean("vpn", vpn)
                        results.forEach { (key, result) ->
                            putString(key, if (result.ok) "ok" else "fail")
                            putLong("${key}_latency", result.latencyMs)
                        }
                        putString("checked_at", stamp)
                        putLong("checked_at_ms", now)
                        putLong("cycle_duration_ms", System.currentTimeMillis() - cycleStarted)
                        putBoolean("running", checking)
                        apply()
                    }
                    database.insert(now, vpn, results.mapValues { it.value.ok to it.value.latencyMs })

                    val old = previousOnline
                    previousOnline = online
                    if (old != null && old != online && prefs.getBoolean("alerts_enabled", true)) {
                        val message = if (online) "Интернет-соединение восстановлено" else "Потеряно интернет-соединение"
                        showAlert(message)
                        sendTelegramAlert(message)
                    }

                    val summary = results.entries.joinToString(" · ") { (key, value) ->
                        "${serviceName(key)} ${if (value.ok) "OK ${value.latencyMs}мс" else "❌"}"
                    }
                    handler.post {
                        if (checking) updateNotification(summary, stamp.substringAfter(' '))
                        cycleRunning.set(false)
                        if (checking) handler.postDelayed(this, readIntervalMs())
                    }
                } catch (_: Exception) {
                    cycleRunning.set(false)
                    handler.post { if (checking) handler.postDelayed(this, readIntervalMs()) }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        val initialNotification = buildNotification("Запуск проверки…", "")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, initialNotification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MANIFEST)
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }
        checking = true
        prefs.edit().putBoolean("running", true).apply()
        handler.post(loop)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_UPDATE_INTERVAL) {
            handler.removeCallbacks(loop)
            if (checking && !cycleRunning.get()) handler.post(loop)
        }
        return START_STICKY
    }

    private data class CheckResult(val ok: Boolean, val latencyMs: Long)

    private fun checkDns(): CheckResult {
        val start = System.nanoTime()
        return try {
            val addresses = InetAddress.getAllByName("dns.google")
            CheckResult(addresses.isNotEmpty(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
        } catch (_: Exception) { CheckResult(false, -1) }
    }

    private fun checkHttp(address: String): CheckResult {
        var connection: HttpURLConnection? = null
        val start = System.nanoTime()
        return try {
            connection = (URL(address).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                useCaches = false
                setRequestProperty("Cache-Control", "no-cache")
                setRequestProperty("User-Agent", "ConnectionMonitor/1.3")
            }
            val code = connection.responseCode
            CheckResult(code in 200..399, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start))
        } catch (_: Exception) { CheckResult(false, -1) }
        finally { connection?.disconnect() }
    }

    private fun isVpnActive(): Boolean = try {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    } catch (_: Exception) { false }

    private fun serviceName(key: String) = when (key) {
        "google" -> "Google"; "youtube" -> "YouTube"; "yandex" -> "Яндекс"; "dns" -> "DNS"; else -> "Telegram"
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Мониторинг соединения", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Текущий статус проверок"; setShowBadge(false)
            })
            manager.createNotificationChannel(NotificationChannel(ALERT_CHANNEL_ID, "События соединения", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Уведомления о потере и восстановлении интернета"
            })
        }
    }

    private fun buildNotification(status: String, time: String): Notification {
        val content = if (time.isBlank()) status else "$status · $time"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Connection Monitor").setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setOngoing(true).setOnlyAlertOnce(true).setCategory(NotificationCompat.CATEGORY_SERVICE).build()
    }

    private fun updateNotification(status: String, time: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification(status, time))
    }

    private fun showAlert(message: String) {
        val notification = NotificationCompat.Builder(this, ALERT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error).setContentTitle("Connection Monitor")
            .setContentText(message).setAutoCancel(true).build()
        getSystemService(NotificationManager::class.java).notify(ALERT_ID, notification)
    }

    private fun sendTelegramAlert(message: String) {
        executor.execute {
            try {
                val secure = TelegramNotifier.securePrefs(this) ?: return@execute
                val token = secure.getString("bot_token", null).orEmpty()
                val chatId = secure.getString("chat_id", null).orEmpty()
                if (token.isBlank() || chatId.isBlank()) return@execute
                TelegramNotifier.send(token, chatId, message)
            } catch (_: Exception) { }
        }
    }

    private fun readIntervalMs(): Long = prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL_SEC).coerceIn(1, 30) * 1000L

    override fun onTimeout(startId: Int, foregroundServiceType: Int) {
        checking = false
        prefs.edit().putBoolean("running", false).apply()
        stopSelf(startId)
    }

    override fun onDestroy() {
        checking = false
        prefs.edit().putBoolean("running", false).apply()
        handler.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        if (databaseDelegate.isInitialized()) database.close()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
        else @Suppress("DEPRECATION") stopForeground(true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
