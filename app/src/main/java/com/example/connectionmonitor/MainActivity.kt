package com.example.connectionmonitor

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    private lateinit var stateText: TextView
    private lateinit var vpnText: TextView
    private lateinit var lastCheckText: TextView
    private lateinit var cycleText: TextView
    private lateinit var statsText: TextView
    private lateinit var historyText: TextView
    private lateinit var intervalValueText: TextView
    private lateinit var intervalSeekBar: SeekBar
    private lateinit var serviceRows: LinearLayout
    private lateinit var clockText: TextView
    private lateinit var botTokenInput: EditText
    private lateinit var chatIdInput: EditText
    private val serviceKeys = listOf("google", "youtube", "yandex", "telegram", "dns")
    private val serviceNames = mapOf("google" to "Google", "youtube" to "YouTube", "yandex" to "Яндекс", "telegram" to "Telegram", "dns" to "DNS")
    private val prefs by lazy { getSharedPreferences("monitor_status", MODE_PRIVATE) }
    private val database by lazy { MonitorDatabase(this) }
    private var lastStatsRefresh = 0L
    private val handler = Handler(Looper.getMainLooper())
    private var startRequested = false

    private val refresh = object : Runnable {
        override fun run() {
            renderStatus()
            clockText.text = "Текущее время: " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            handler.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        requestNotificationPermissionIfNeeded()
        renderStatus()
    }

    override fun onResume() { super.onResume(); handler.removeCallbacks(refresh); handler.post(refresh) }
    override fun onPause() { handler.removeCallbacks(refresh); super.onPause() }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 28, 32, 28)
            setBackgroundColor(Color.rgb(17, 24, 39))
        }
        fun label(text: String, size: Float, color: Int = Color.WHITE) = TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color); setPadding(0, 8, 0, 8)
        }
        fun button(text: String, action: () -> Unit) = Button(this).apply { this.text = text; setOnClickListener { action() } }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        root.addView(label("Connection Monitor", 26f))
        clockText = label("Текущее время: --:--:--", 16f, Color.rgb(100, 190, 255)); root.addView(clockText)
        root.addView(label("Проверка доступности сервисов и DNS", 13f, Color.LTGRAY))
        stateText = label("Мониторинг остановлен", 19f); root.addView(stateText)
        vpnText = label("VPN: —", 15f); root.addView(vpnText)
        serviceRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(serviceRows)
        lastCheckText = label("Последняя проверка: —", 12f, Color.LTGRAY); root.addView(lastCheckText)
        cycleText = label("Длительность цикла: —", 12f, Color.LTGRAY); root.addView(cycleText)
        root.addView(label("Интервал проверки", 15f, Color.LTGRAY))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val saved = prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL).coerceIn(1, 30)
        intervalSeekBar = SeekBar(this).apply {
            max = 29; progress = saved - 1
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) { intervalValueText.text = "${progress + 1} с" }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) { saveInterval((seekBar?.progress ?: 4) + 1) }
            })
        }
        intervalValueText = label("$saved с", 15f)
        row.addView(intervalSeekBar); row.addView(intervalValueText); root.addView(row)
        root.addView(button("Запустить мониторинг") { requestStart() })
        root.addView(button("Остановить мониторинг") {
            stopService(Intent(this, MonitorService::class.java)); prefs.edit().putBoolean("running", false).apply(); renderStatus()
        })
        root.addView(CheckBox(this).apply {
            text = "Уведомлять о потере и восстановлении интернета"
            setTextColor(Color.WHITE); isChecked = prefs.getBoolean("alerts_enabled", true)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("alerts_enabled", checked).apply() }
        })
        root.addView(CheckBox(this).apply {
            text = "Автозапуск после перезагрузки"
            setTextColor(Color.WHITE); isChecked = prefs.getBoolean("auto_start", false)
            setOnCheckedChangeListener { _, checked -> prefs.edit().putBoolean("auto_start", checked).apply() }
        })
        root.addView(label("Статистика доступности", 18f))
        statsText = label("Пока нет данных", 13f, Color.LTGRAY); root.addView(statsText)
        root.addView(button("Экспорт истории в CSV") { exportCsv() })
        root.addView(label("Последние события", 18f))
        historyText = label("История пока пуста", 12f, Color.LTGRAY); root.addView(historyText)
        root.addView(label("Telegram-уведомления (необязательно)", 17f))
        botTokenInput = EditText(this).apply { hint = "Токен Telegram Bot"; setSingleLine(true); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY) }
        chatIdInput = EditText(this).apply { hint = "Chat ID"; setSingleLine(true); setTextColor(Color.WHITE); setHintTextColor(Color.GRAY) }
        root.addView(botTokenInput); root.addView(chatIdInput)
        root.addView(button("Сохранить Telegram настройки") { saveTelegramSettings() })
        root.addView(button("Открыть настройки батареи") {
            try { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) } catch (_: Exception) { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        })
        root.addView(label("Проверка сайта Telegram не гарантирует работу API или отправку сообщений. Интервал — пауза между завершёнными циклами. Для фоновой работы используется специальный тип foreground service; Android и производитель всё равно могут ограничивать работу приложения энергосбережением. Для публикации в Google Play потребуется обосновать специальный тип службы.", 11f, Color.LTGRAY))
        scroll.addView(root)
        setContentView(scroll)
        loadTelegramSettings()
    }

    private fun requestStart() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            startRequested = true
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        } else startMonitor()
    }

    private fun saveInterval(seconds: Int) {
        val value = seconds.coerceIn(1, 30)
        prefs.edit().putInt(KEY_INTERVAL, value).apply()
        intervalValueText.text = "$value с"
        if (prefs.getBoolean("running", false)) {
            val intent = Intent(this, MonitorService::class.java).setAction(MonitorService.ACTION_UPDATE_INTERVAL)
            ContextCompat.startForegroundService(this, intent)
        }
    }

    private fun startMonitor() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, MonitorService::class.java))
            prefs.edit().putBoolean("running", true).apply()
            renderStatus()
        } catch (e: Exception) {
            stateText.text = "Не удалось запустить: ${e.javaClass.simpleName}"
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_NOTIFICATIONS)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS) { if (startRequested) startMonitor(); startRequested = false }
    }

    private fun renderStatus() {
        stateText.text = if (prefs.getBoolean("running", false)) "Мониторинг: запущен" else "Мониторинг: остановлен"
        vpnText.text = "VPN: " + if (prefs.getBoolean("vpn", false)) "обнаружен" else "не обнаружен"
        serviceRows.removeAllViews()
        serviceKeys.forEach { key ->
            val status = prefs.getString(key, null)
            val latency = prefs.getLong("${key}_latency", -1L)
            val statusText = when (status) { "ok" -> "доступен"; "fail" -> "недоступен"; else -> "ожидание" }
            val latencyText = if (latency >= 0) " · ${latency} мс" else ""
            serviceRows.addView(TextView(this).apply {
                text = "${serviceNames[key]}: $statusText$latencyText"; textSize = 15f
                setTextColor(if (status == "ok") Color.rgb(80, 210, 130) else if (status == "fail") Color.rgb(255, 110, 110) else Color.LTGRAY)
                setPadding(0, 5, 0, 5)
            })
        }
        val checkedAt = prefs.getString("checked_at", null)
        lastCheckText.text = if (checkedAt.isNullOrBlank()) "Последняя проверка: —" else "Последняя проверка: $checkedAt"
        cycleText.text = "Длительность цикла: ${prefs.getLong("cycle_duration_ms", -1L).let { if (it < 0) "—" else "$it мс" }}"
        renderStatsAndHistory()
    }

    private fun renderStatsAndHistory() {
        val now = System.currentTimeMillis()
        if (now - lastStatsRefresh < 10_000L) return
        lastStatsRefresh = now
        fun availability(windowMs: Long): String {
            val counts = database.countsSince(now - windowMs)
            return if (counts.total == 0) "нет данных" else "${(counts.online * 1000 / counts.total) / 10.0}% (${counts.online}/${counts.total} циклов)"
        }
        statsText.text = "24 часа: ${availability(TimeUnit.HOURS.toMillis(24))}\n7 дней: ${availability(TimeUnit.DAYS.toMillis(7))}\nИстория хранится до 7 дней"
        val rows = database.latest(5)
        val lines = rows.map { row ->
            val time = SimpleDateFormat("dd.MM HH:mm:ss", Locale.getDefault()).format(Date(row.timestamp))
            val count = listOf(row.google, row.youtube, row.yandex, row.telegram).count { it }
            "$time — доступно $count/4; DNS ${if (row.dns) "OK" else "ошибка"}"
        }
        historyText.text = if (lines.isEmpty()) "История пока пуста" else lines.joinToString("\n")
    }

    private fun exportCsv() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "text/csv"; putExtra(Intent.EXTRA_TITLE, "connection-monitor-history.csv")
        }
        startActivityForResult(intent, REQUEST_EXPORT)
    }

    @Deprecated("Deprecated in Android API; retained for broad device compatibility")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_EXPORT && resultCode == RESULT_OK) {
            val uri: Uri = data?.data ?: return
            try {
                contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { out ->
                    database.exportCsv(out)
                }
            } catch (e: Exception) { stateText.text = "Ошибка экспорта: ${e.javaClass.simpleName}" }
        }
    }

    private fun saveTelegramSettings() {
        val token = botTokenInput.text.toString().trim()
        val chatId = chatIdInput.text.toString().trim()
        if (token.isBlank() || chatId.isBlank()) { stateText.text = "Укажи токен и Chat ID"; return }
        val secure = TelegramNotifier.securePrefs(this)
        if (secure == null) { stateText.text = "Не удалось создать защищённое хранилище"; return }
        secure.edit().putString("bot_token", token).putString("chat_id", chatId).apply()
        botTokenInput.text.clear(); chatIdInput.text.clear()
        stateText.text = "Telegram настройки сохранены в зашифрованном виде"
    }

    private fun loadTelegramSettings() {
        // Credentials are deliberately not read back into visible text fields.
    }

    companion object {
        private const val REQUEST_NOTIFICATIONS = 1001
        private const val REQUEST_EXPORT = 1002
        private const val KEY_INTERVAL = "interval_seconds"
        private const val DEFAULT_INTERVAL = 5
    }
}
