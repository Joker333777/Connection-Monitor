package com.example.connectionmonitor

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import java.io.Writer

class MonitorDatabase(context: Context) : SQLiteOpenHelper(context, "connection_monitor.db", null, 1) {
    data class Counts(val total: Int, val online: Int)
    data class ServiceStats(val total: Int, val online: Int, val failures: Int, val averageLatencyMs: Long)
    data class HistoryRow(
        val timestamp: Long, val google: Boolean, val googleMs: Long,
        val youtube: Boolean, val youtubeMs: Long, val yandex: Boolean, val yandexMs: Long,
        val telegram: Boolean, val telegramMs: Long, val dns: Boolean, val dnsMs: Long, val vpn: Boolean
    )

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE checks (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            timestamp INTEGER NOT NULL,
            google INTEGER NOT NULL, google_ms INTEGER NOT NULL,
            youtube INTEGER NOT NULL, youtube_ms INTEGER NOT NULL,
            yandex INTEGER NOT NULL, yandex_ms INTEGER NOT NULL,
            telegram INTEGER NOT NULL, telegram_ms INTEGER NOT NULL,
            dns INTEGER NOT NULL, dns_ms INTEGER NOT NULL,
            vpn INTEGER NOT NULL
        )""")
        db.execSQL("CREATE INDEX checks_timestamp_idx ON checks(timestamp)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) { }

    fun insert(timestamp: Long, vpn: Boolean, results: Map<String, Pair<Boolean, Long>>) {
        val values = ContentValues().apply {
            put("timestamp", timestamp)
            listOf("google", "youtube", "yandex", "telegram", "dns").forEach { key ->
                val result = results[key] ?: (false to -1L)
                put(key, if (result.first) 1 else 0)
                put("${key}_ms", result.second)
            }
            put("vpn", if (vpn) 1 else 0)
        }
        writableDatabase.insert("checks", null, values)
        writableDatabase.delete("checks", "timestamp < ?", arrayOf((timestamp - 30L * 24 * 60 * 60 * 1000).toString()))
    }

    fun countsSince(since: Long): Counts {
        readableDatabase.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM(CASE WHEN google=1 OR youtube=1 OR yandex=1 OR telegram=1 THEN 1 ELSE 0 END),0) FROM checks WHERE timestamp >= ?",
            arrayOf(since.toString())
        ).use { cursor ->
            return if (cursor.moveToFirst()) Counts(cursor.getInt(0), cursor.getInt(1)) else Counts(0, 0)
        }
    }

    fun serviceStatsSince(key: String, since: Long): ServiceStats {
        val column = when (key) {
            "google", "youtube", "yandex", "telegram", "dns" -> key
            else -> return ServiceStats(0, 0, 0, -1L)
        }
        readableDatabase.rawQuery(
            "SELECT COUNT(*), COALESCE(SUM($column),0), COALESCE(AVG(CASE WHEN ${column}_ms >= 0 THEN ${column}_ms END),-1) FROM checks WHERE timestamp >= ?",
            arrayOf(since.toString())
        ).use { cursor ->
            return if (cursor.moveToFirst()) {
                val total = cursor.getInt(0)
                val online = cursor.getInt(1)
                ServiceStats(total, online, total - online, cursor.getLong(2))
            } else ServiceStats(0, 0, 0, -1L)
        }
    }

    fun latest(limit: Int = 5): List<HistoryRow> {
        val rows = mutableListOf<HistoryRow>()
        readableDatabase.rawQuery(
            "SELECT timestamp,google,google_ms,youtube,youtube_ms,yandex,yandex_ms,telegram,telegram_ms,dns,dns_ms,vpn FROM checks ORDER BY timestamp DESC LIMIT ?",
            arrayOf(limit.toString())
        ).use { c ->
            while (c.moveToNext()) rows.add(row(c))
        }
        return rows
    }

    fun exportCsv(writer: Writer) {
        writer.write("timestamp,google,google_ms,youtube,youtube_ms,yandex,yandex_ms,telegram,telegram_ms,dns,dns_ms,vpn\n")
        readableDatabase.rawQuery(
            "SELECT timestamp,google,google_ms,youtube,youtube_ms,yandex,yandex_ms,telegram,telegram_ms,dns,dns_ms,vpn FROM checks ORDER BY timestamp ASC", null
        ).use { c ->
            while (c.moveToNext()) {
                val values = (0 until c.columnCount).map { c.getLong(it).toString() }
                writer.write(values.joinToString(",") + "\n")
            }
        }
    }

    private fun row(c: android.database.Cursor) = HistoryRow(
        c.getLong(0), c.getInt(1) == 1, c.getLong(2), c.getInt(3) == 1, c.getLong(4),
        c.getInt(5) == 1, c.getLong(6), c.getInt(7) == 1, c.getLong(8),
        c.getInt(9) == 1, c.getLong(10), c.getInt(11) == 1
    )
}
