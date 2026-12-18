package com.example.connectionmonitor

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.TimePickerDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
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
    private lateinit var startStopButton: Button
    private lateinit var scheduleInfoText: TextView
    private lateinit var scheduleStartButton: Button
    private lateinit var scheduleStopButton: Button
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
    private var statsWindowMs = TimeUnit.HOURS.toMillis(24)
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
        statsWindowMs = prefs.getLong("stats_window_ms", TimeUnit.HOURS.toMillis(24))
        requestNotificationPermissionIfNeeded()
        renderStatus()
    }

    override fun onResume() {
        super.onResume()
        if (prefs.getBoolean("schedule_enabled", false)) MonitorSchedule.scheduleDaily(this)
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }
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
        vpnText = TextView(this).apply {
            text = "VPN: проверка подключения…"
            textSize = 18f
            setTextColor(Color.WHITE)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(18, 14, 18, 14)
            background = GradientDrawable().apply {
                setColor(Color.rgb(55, 65, 81))
                cornerRadius = 18f
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = 8
                bottomMargin = 10
            }
        }
        root.addView(vpnText)
        clockText = label("Текущее время: --:--:--", 16f, Color.rgb(100, 190, 255)); root.addView(clockText)
        root.addView(label("Проверка доступности сервисов и DNS", 13f, Color.LTGRAY))
        stateText = label("Мониторинг остановлен", 19f); root.addView(stateText)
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
        startStopButton = button(if (prefs.getBoolean("running", false)) "Остановить мониторинг" else "Запустить мониторинг") {
            toggleMonitoring()
        }
        root.addView(startStopButton)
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
        root.addView(label("Расписание мониторинга", 18f))
        root.addView(CheckBox(this).apply {
            text = "Ежедневное расписание включено"
            setTextColor(Color.WHITE)
            isChecked = prefs.getBoolean("schedule_enabled", false)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean("schedule_enabled", checked).apply()
                if (checked) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        val alarm = getSystemService(AlarmManager::class.java)
                        if (!alarm.canScheduleExactAlarms()) {
                            try {
                                startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
                            } catch (_: Exception) { }
                        }
                    }
                    MonitorSchedule.scheduleDaily(this@MainActivity)
                } else MonitorSchedule.cancel(this@MainActivity)
                renderScheduleInfo()
            }
        })
        scheduleStartButton = button("Запуск: ${formatMinute(prefs.getInt("schedule_start_minute", 8 * 60))}") { chooseScheduleTime(true) }
        scheduleStopButton = button("Остановка: ${formatMinute(prefs.getInt("schedule_stop_minute", 23 * 60))}") { chooseScheduleTime(false) }
        root.addView(scheduleStartButton)
        root.addView(scheduleStopButton)
        scheduleInfoText = label("", 12f, Color.LTGRAY); root.addView(scheduleInfoText)
        renderScheduleInfo()

        root.addView(label("Статистика доступности", 18f))
        val periodRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("1 час" to TimeUnit.HOURS.toMillis(1), "24 часа" to TimeUnit.HOURS.toMillis(24), "7 дней" to TimeUnit.DAYS.toMillis(7), "30 дней" to TimeUnit.DAYS.toMillis(30)).forEach { (caption, window) ->
            periodRow.addView(button(caption) {
                statsWindowMs = window
                prefs.edit().putLong("stats_window_ms", window).apply()
                lastStatsRefresh = 0L
                renderStatsAndHistory()
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(periodRow)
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

    private fun toggleMonitoring() {
        if (prefs.getBoolean("running", false)) {
            stopService(Intent(this, MonitorService::class.java))
            prefs.edit().putBoolean("running", false).apply()
            renderStatus()
        } else requestStart()
    }

    private fun chooseScheduleTime(isStart: Boolean) {
        val key = if (isStart) "schedule_start_minute" else "schedule_stop_minute"
        val default = if (isStart) 8 * 60 else 23 * 60
        val current = prefs.getInt(key, default)
        TimePickerDialog(this, { _, hour, minute ->
            val selected = hour * 60 + minute
            val otherKey = if (isStart) "schedule_stop_minute" else "schedule_start_minute"
            val other = prefs.getInt(otherKey, if (isStart) 23 * 60 else 8 * 60)
            if (selected == other) {
                scheduleInfoText.text = "Время запуска и остановки не должны совпадать."
                return@TimePickerDialog
            }
            prefs.edit().putInt(key, selected).apply()
            if (prefs.getBoolean("schedule_enabled", false)) MonitorSchedule.scheduleDaily(this)
            renderScheduleInfo()
        }, current / 60, current % 60, true).show()
    }

    private fun formatMinute(value: Int): String =
        String.format(Locale.getDefault(), "%02d:%02d", value / 60, value % 60)

    private fun renderScheduleInfo() {
        if (!::scheduleInfoText.isInitialized) return
        val start = formatMinute(prefs.getInt("schedule_start_minute", 8 * 60))
        val stop = formatMinute(prefs.getInt("schedule_stop_minute", 23 * 60))
        scheduleStartButton.text = "Запуск: $start"
        scheduleStopButton.text = "Остановка: $stop"
        scheduleInfoText.text = if (prefs.getBoolean("schedule_enabled", false))
            "Каждый день: запуск в $start, остановка в $stop."
        else "Расписание выключено."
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
        val isRunning = prefs.getBoolean("running", false)
        stateText.text = if (isRunning) "Мониторинг: запущен" else "Мониторинг: остановлен"
        if (::startStopButton.isInitialized) startStopButton.text = if (isRunning) "Остановить мониторинг" else "Запустить мониторинг"
        val vpnActive = isVpnActive()
        vpnText.text = if (vpnActive) "VPN: ПОДКЛЮЧЁН" else "VPN: НЕ ПОДКЛЮЧЁН"
        (vpnText.background as? GradientDrawable)?.setColor(
            if (vpnActive) Color.rgb(22, 101, 52) else Color.rgb(55, 65, 81)
        )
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

    private fun isVpnActive(): Boolean = try {
        val connectivityManager = getSystemService(ConnectivityManager::class.java)
        val network = connectivityManager?.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    } catch (_: Exception) {
        false
    }

    private fun renderStatsAndHistory() {
        val now = System.currentTimeMillis()
        if (now - lastStatsRefresh < 10_000L) return
        lastStatsRefresh = now
        val period = when (statsWindowMs) {
            TimeUnit.HOURS.toMillis(1) -> "Последний час"
            TimeUnit.HOURS.toMillis(24) -> "Последние 24 часа"
            TimeUnit.DAYS.toMillis(7) -> "Последние 7 дней"
            else -> "Последние 30 дней"
        }
        val intervalMs = prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL).coerceIn(1, 30) * 1000L
        val serviceLines = serviceKeys.map { key ->
            val s = database.serviceStatsSince(key, now - statsWindowMs)
            if (s.total == 0) "${serviceNames[key]}: пока нет данных"
            else {
                val percent = s.online * 1000 / s.total / 10.0
                val avg = if (s.averageLatencyMs >= 0) "${s.averageLatencyMs} мс" else "—"
                val downtimeMinutes = TimeUnit.MILLISECONDS.toMinutes(s.failures.toLong() * intervalMs)
                "${serviceNames[key]}: $percent% доступность · ${s.failures} сбоев · ср. ответ $avg · простой ≈ ${downtimeMinutes} мин"
            }
        }
        statsText.text = "$period\\n" + serviceLines.joinToString("\\n") +
            "\\nПростой приблизительный: рассчитывается по интервалу проверок. История хранится 30 дней."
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
