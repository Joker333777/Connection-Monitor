package com.example.connectionmonitor

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : Activity() {
    private lateinit var stateText: TextView
    private lateinit var vpnText: TextView
    private lateinit var googleText: TextView
    private lateinit var youtubeText: TextView
    private lateinit var yandexText: TextView
    private lateinit var telegramText: TextView
    private lateinit var lastCheckText: TextView
    private lateinit var clockText: TextView
    private lateinit var intervalValueText: TextView
    private lateinit var intervalSeekBar: SeekBar

    private val prefs by lazy { getSharedPreferences("monitor_status", MODE_PRIVATE) }
    private val handler = Handler(Looper.getMainLooper())
    private var startRequested = false

    private val refresh = object : Runnable {
        override fun run() {
            updateClock()
            renderStatus()
            // Сверяемся с системными часами, а не прибавляем секунду вручную.
            val delay = 1000L - (System.currentTimeMillis() % 1000L)
            handler.postDelayed(this, delay)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        requestNotificationPermissionIfNeeded()
        renderStatus()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refresh)
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 36, 36, 28)
            setBackgroundColor(Color.rgb(17, 24, 39))
        }

        fun label(text: String, size: Float, color: Int = Color.WHITE) =
            TextView(this).apply {
                this.text = text
                textSize = size
                setTextColor(color)
                setPadding(0, 9, 0, 9)
            }

        root.addView(label("Connection Monitor", 26f))

        clockText = label("--:--:--", 32f)
        root.addView(clockText)

        root.addView(
            label(
                "Проверка доступности сервисов через текущее подключение.",
                14f,
                Color.LTGRAY
            )
        )

        stateText = label("Мониторинг остановлен", 17f)
        root.addView(stateText)

        vpnText = label("VPN: —", 16f)
        googleText = label("Google: ожидание проверки", 16f)
        youtubeText = label("YouTube: ожидание проверки", 16f)
        yandexText = label("Яндекс: ожидание проверки", 16f)
        telegramText = label("Telegram: ожидание проверки", 16f)
        lastCheckText = label("Последняя проверка: —", 12f, Color.LTGRAY)

        listOf(vpnText, googleText, youtubeText, yandexText, telegramText, lastCheckText)
            .forEach { root.addView(it) }

        // --- Interval slider ---
        root.addView(label("Интервал проверки (сек)", 15f, Color.LTGRAY))

        val intervalRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 4, 0, 12)
        }

        val savedInterval = prefs.getInt(KEY_INTERVAL, DEFAULT_INTERVAL)
            .coerceIn(MIN_INTERVAL, MAX_INTERVAL)

        intervalSeekBar = SeekBar(this).apply {
            max = MAX_INTERVAL - MIN_INTERVAL          // 0..29 → 1..30
            progress = savedInterval - MIN_INTERVAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        intervalValueText = TextView(this).apply {
            text = "$savedInterval с"
            textSize = 16f
            setTextColor(Color.WHITE)
            setPadding(16, 0, 0, 0)
            minWidth = 72
        }

        intervalSeekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                val seconds = progress + MIN_INTERVAL
                intervalValueText.text = "$seconds с"
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                val seconds = (seekBar?.progress ?: 0) + MIN_INTERVAL
                saveInterval(seconds)
            }
        })

        intervalRow.addView(intervalSeekBar)
        intervalRow.addView(intervalValueText)
        root.addView(intervalRow)

        root.addView(Button(this).apply {
            text = "Запустить фоновый мониторинг"
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) != PackageManager.PERMISSION_GRANTED
                ) {
                    startRequested = true
                    ActivityCompat.requestPermissions(
                        this@MainActivity,
                        arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                        REQUEST_NOTIFICATIONS
                    )
                } else {
                    startMonitor()
                }
            }
        })

        root.addView(Button(this).apply {
            text = "Остановить мониторинг"
            setOnClickListener {
                stopService(Intent(this@MainActivity, MonitorService::class.java))
                prefs.edit().putBoolean("running", false).apply()
                renderStatus()
            }
        })

        root.addView(
            label(
                "Интервал сохраняется и применяется сразу. Фоновая проверка использует выбранное значение (1–30 с). VPN приложение не переключает. Результат показывает доступность контрольных HTTPS-адресов.",
                12f,
                Color.LTGRAY
            )
        )

        setContentView(root)
    }

    private fun saveInterval(seconds: Int) {
        val value = seconds.coerceIn(MIN_INTERVAL, MAX_INTERVAL)
        prefs.edit().putInt(KEY_INTERVAL, value).apply()
        intervalValueText.text = "$value с"

        // Сервис читает сохранённый интервал при планировании следующей проверки.
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                REQUEST_NOTIFICATIONS
            )
        }
    }

    private fun startMonitor() {
        ContextCompat.startForegroundService(
            this,
            Intent(this, MonitorService::class.java)
        )
        prefs.edit().putBoolean("running", true).apply()
        renderStatus()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_NOTIFICATIONS) {
            if (startRequested) startMonitor()
            startRequested = false
        }
    }

    private fun updateClock() {
        // Date() получает актуальное системное время и текущий часовой пояс Android.
        clockText.text = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
    }

    private fun renderStatus() {
        stateText.text =
            if (prefs.getBoolean("running", false)) "Мониторинг: запущен"
            else "Мониторинг: остановлен"

        vpnText.text = "VPN: " +
            if (prefs.getBoolean("vpn", false)) "обнаружен" else "не обнаружен"

        googleText.text = serviceLine("Google", "google")
        youtubeText.text = serviceLine("YouTube", "youtube")
        yandexText.text = serviceLine("Яндекс", "yandex")
        telegramText.text = serviceLine("Telegram", "telegram")

        val checkedAt = prefs.getString("checked_at", null)
        lastCheckText.text =
            if (checkedAt.isNullOrBlank()) "Последняя проверка: —"
            else "Последняя проверка: $checkedAt"
    }

    private fun serviceLine(title: String, key: String): String {
        val status = prefs.getString(key, null)
        return when (status) {
            "ok" -> "$title: доступен"
            "fail" -> "$title: недоступен"
            else -> "$title: ожидание проверки"
        }
    }

    companion object {
        private const val REQUEST_NOTIFICATIONS = 1001
        private const val KEY_INTERVAL = "interval_seconds"
        private const val MIN_INTERVAL = 1
        private const val MAX_INTERVAL = 30
        private const val DEFAULT_INTERVAL = 5
    }
}
