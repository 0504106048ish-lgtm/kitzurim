package com.kitzurim.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

/**
 * מזג האוויר עכשיו, מ-Open-Meteo (חינמי, בלי חשבון). המיקום נשלח מעוגל (בערך קילומטר).
 * נשמר בזיכרון של האפליקציה, כך שהווידג'ט, פס הנעילה והטפט קוראים אותו בלי לחכות.
 */
object Weather {
    class Now(
        val temp: Int,
        val code: Int,
        val isDay: Boolean,
        val hi: Int,
        val lo: Int,
        val place: String,
        val at: Long,
    ) {
        val emoji: String get() = emojiFor(code, isDay)
        val desc: String get() = descFor(code)
    }

    private fun sp(c: Context) = c.getSharedPreferences("kitzurim_weather", Context.MODE_PRIVATE)

    /** המצב האחרון שנשמר (עד 6 שעות אחורה), או null */
    fun cached(c: Context): Now? {
        val s = sp(c)
        val at = s.getLong("at", 0)
        if (at == 0L || System.currentTimeMillis() - at > 6 * 3600_000L) return null
        return Now(
            s.getInt("temp", 0), s.getInt("code", 0), s.getBoolean("day", true),
            s.getInt("hi", 0), s.getInt("lo", 0), s.getString("place", "") ?: "", at,
        )
    }

    @Volatile private var busy = false

    /** מביא מזג אוויר חדש ברקע (אם עברו 20 דקות מהפעם הקודמת, או force). done נקרא בתהליך הראשי */
    fun refresh(c: Context, force: Boolean = false, done: ((Now?) -> Unit)? = null) {
        val app = c.applicationContext
        val last = sp(app).getLong("at", 0)
        if (!force && System.currentTimeMillis() - last < 20 * 60_000L) {
            done?.let { cb -> Handler(Looper.getMainLooper()).post { cb(cached(app)) } }
            return
        }
        if (busy) return
        busy = true
        thread(name = "kitz-weather") {
            val now = runCatching { fetch(app) }.getOrNull()
            busy = false
            if (now != null) {
                runCatching { WeatherWidget.refresh(app) }
            }
            done?.let { cb -> Handler(Looper.getMainLooper()).post { cb(now ?: cached(app)) } }
        }
    }

    private fun location(c: Context): Location? {
        val ok = c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!ok) return null
        val lm = c.getSystemService(LocationManager::class.java) ?: return null
        return try {
            lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
        } catch (_: SecurityException) {
            null
        }
    }

    /** האם יש הרשאת מיקום (בלעדיה אין מזג אוויר) */
    fun hasLocation(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun fetch(c: Context): Now? {
        val s = sp(c)
        val loc = location(c)
        val lat: Double
        val lon: Double
        if (loc != null) {
            lat = loc.latitude
            lon = loc.longitude
            s.edit().putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat()).apply()
        } else if (s.contains("lat")) {
            lat = s.getFloat("lat", 0f).toDouble()
            lon = s.getFloat("lon", 0f).toDouble()
        } else {
            return null
        }
        val url = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.2f&longitude=%.2f" +
                "&current=temperature_2m,weather_code,is_day&daily=temperature_2m_max,temperature_2m_min" +
                "&timezone=auto&forecast_days=1",
            lat, lon,
        )
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        val body = try {
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
        val j = JSONObject(body)
        val cur = j.getJSONObject("current")
        val daily = j.optJSONObject("daily")
        val temp = Math.round(cur.getDouble("temperature_2m")).toInt()
        val code = cur.getInt("weather_code")
        val day = cur.optInt("is_day", 1) == 1
        val hi = daily?.optJSONArray("temperature_2m_max")?.optDouble(0)?.let { Math.round(it).toInt() } ?: temp
        val lo = daily?.optJSONArray("temperature_2m_min")?.optDouble(0)?.let { Math.round(it).toInt() } ?: temp
        val place = placeName(c, lat, lon) ?: s.getString("place", "") ?: ""
        val at = System.currentTimeMillis()
        s.edit().putInt("temp", temp).putInt("code", code).putBoolean("day", day)
            .putInt("hi", hi).putInt("lo", lo).putString("place", place).putLong("at", at).apply()
        return Now(temp, code, day, hi, lo, place, at)
    }

    /** שם העיר, מהטלפון עצמו (בלי שירות חיצוני) */
    @Suppress("DEPRECATION")
    private fun placeName(c: Context, lat: Double, lon: Double): String? = runCatching {
        if (!android.location.Geocoder.isPresent()) return null
        val list = android.location.Geocoder(c, Locale("iw")).getFromLocation(lat, lon, 1)
        val a = list?.firstOrNull() ?: return null
        a.locality ?: a.subAdminArea ?: a.adminArea
    }.getOrNull()

    /** קודי מזג האוויר של WMO */
    fun emojiFor(code: Int, day: Boolean) = when (code) {
        0 -> if (day) "☀️" else "🌙"
        1, 2 -> if (day) "🌤️" else "☁️"
        3 -> "☁️"
        45, 48 -> "🌫️"
        in 51..57 -> "🌦️"
        in 61..67, in 80..82 -> "🌧️"
        in 71..77, 85, 86 -> "❄️"
        in 95..99 -> "⛈️"
        else -> "🌡️"
    }

    fun descFor(code: Int) = when (code) {
        0 -> "בהיר"
        1 -> "בהיר ברובו"
        2 -> "מעונן חלקית"
        3 -> "מעונן"
        45, 48 -> "ערפל"
        in 51..57 -> "טפטוף"
        in 61..65, in 80..82 -> "גשם"
        66, 67 -> "גשם קפוא"
        in 71..77, 85, 86 -> "שלג"
        in 95..99 -> "סופת רעמים"
        else -> ""
    }

    /** גשם (בשביל הטפט והווידג'ט) */
    fun isRain(code: Int) = code in 51..67 || code in 80..82 || code in 95..99
}
