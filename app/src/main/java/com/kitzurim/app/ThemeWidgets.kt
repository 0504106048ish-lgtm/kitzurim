package com.kitzurim.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.service.notification.StatusBarNotification
import android.view.View
import android.widget.RemoteViews
import androidx.core.graphics.drawable.toBitmap

/** וידג'ט מזג אוויר: רקע של יום, לילה או גשם, הטמפרטורה ומה בחוץ. נגיעה מרעננת */
class WeatherWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { mgr.updateAppWidget(it, views(ctx)) }
        Weather.refresh(ctx)
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        if (intent.action == ACTION_TAP) {
            Weather.refresh(ctx, force = true)
        }
    }

    companion object {
        private const val ACTION_TAP = "com.kitzurim.app.WX_TAP"

        private fun views(ctx: Context): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_weather)
            val w = Weather.cached(ctx)
            if (w == null) {
                v.setTextViewText(R.id.wx_temp, "--°")
                v.setTextViewText(R.id.wx_icon, "🌤️")
                v.setTextViewText(
                    R.id.wx_desc,
                    if (Weather.hasLocation(ctx)) "נוגעים כדי לרענן" else "צריך הרשאת מיקום",
                )
                v.setTextViewText(R.id.wx_place, "מזג אוויר")
            } else {
                v.setTextViewText(R.id.wx_temp, "${w.temp}°")
                v.setTextViewText(R.id.wx_icon, w.emoji)
                v.setTextViewText(R.id.wx_desc, "${w.desc} · ${w.hi}° / ${w.lo}°")
                v.setTextViewText(R.id.wx_place, w.place.ifBlank { "מזג אוויר" })
                val bg = when {
                    Weather.isRain(w.code) -> R.drawable.widget_wx_rain
                    w.isDay -> R.drawable.widget_wx_day
                    else -> R.drawable.widget_wx_night
                }
                v.setInt(R.id.wx_root, "setBackgroundResource", bg)
            }
            val tap = PendingIntent.getBroadcast(
                ctx, 310,
                Intent(ctx, WeatherWidget::class.java).setAction(ACTION_TAP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            v.setOnClickPendingIntent(R.id.wx_root, tap)
            return v
        }

        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = runCatching { mgr.getAppWidgetIds(ComponentName(ctx, WeatherWidget::class.java)) }.getOrNull() ?: return
            if (ids.isNotEmpty()) ids.forEach { mgr.updateAppWidget(it, views(ctx)) }
        }

        /** מבקש מהמשגר להוסיף את הווידג'ט למסך הבית */
        fun pin(ctx: Context) = ThemeWidgets.pin(ctx, WeatherWidget::class.java)
    }
}

/** וידג'ט התראות: עד 5 אפליקציות שיש בהן התראות, ועל כל סמל כמה. נגיעה פותחת את האפליקציה */
class BadgesWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { mgr.updateAppWidget(it, views(ctx)) }
    }

    companion object {
        private val slots = listOf(
            Triple(R.id.bd1, R.id.bd_i1, R.id.bd_n1),
            Triple(R.id.bd2, R.id.bd_i2, R.id.bd_n2),
            Triple(R.id.bd3, R.id.bd_i3, R.id.bd_n3),
            Triple(R.id.bd4, R.id.bd_i4, R.id.bd_n4),
            Triple(R.id.bd5, R.id.bd_i5, R.id.bd_n5),
        )

        private fun sp(c: Context) = c.getSharedPreferences("kitzurim_badges", Context.MODE_PRIVATE)

        /** הספירה האחרונה: "pkg:count" מופרדים בפסיק, מהגדולה לקטנה */
        private fun counts(c: Context): List<Pair<String, Int>> =
            (sp(c).getString("counts", "") ?: "").split(",").mapNotNull {
                val pkg = it.substringBefore(":", "")
                val n = it.substringAfter(":", "").toIntOrNull()
                if (pkg.isBlank() || n == null) null else pkg to n
            }

        private var lastAt = 0L
        private val main = android.os.Handler(android.os.Looper.getMainLooper())
        private var pending: Runnable? = null

        /** נקרא מהשירות של ההתראות כשהתראה נוספת או נעלמת (מקובץ לפעם בשנייה) */
        fun onNotifications(ctx: Context, active: Array<StatusBarNotification>?) {
            if (!installed(ctx)) return
            val app = ctx.applicationContext
            val list = (active ?: return).filter {
                !it.isOngoing && it.packageName != app.packageName &&
                    (it.notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY) == 0
            }
            val map = list.groupingBy { it.packageName }.eachCount()
                .entries.sortedByDescending { it.value }.take(5)
            sp(app).edit().putString("counts", map.joinToString(",") { "${it.key}:${it.value}" }).apply()
            pending?.let { main.removeCallbacks(it) }
            val r = Runnable { lastAt = System.currentTimeMillis(); refresh(app) }
            pending = r
            val wait = (1000 - (System.currentTimeMillis() - lastAt)).coerceIn(0, 1000)
            main.postDelayed(r, wait)
        }

        private fun installed(ctx: Context): Boolean {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return false
            return runCatching { mgr.getAppWidgetIds(ComponentName(ctx, BadgesWidget::class.java)).isNotEmpty() }.getOrDefault(false)
        }

        private fun views(ctx: Context): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_badges)
            val pm = ctx.packageManager
            val items = counts(ctx).filter { pm.getLaunchIntentForPackage(it.first) != null }
            v.setViewVisibility(R.id.bd_empty, if (items.isEmpty()) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.bd_row, if (items.isEmpty()) View.GONE else View.VISIBLE)
            val size = (44 * ctx.resources.displayMetrics.density).toInt().coerceAtMost(132)
            slots.forEachIndexed { i, (box, icon, num) ->
                val it = items.getOrNull(i)
                if (it == null) {
                    v.setViewVisibility(box, View.INVISIBLE)
                    return@forEachIndexed
                }
                v.setViewVisibility(box, View.VISIBLE)
                runCatching { v.setImageViewBitmap(icon, pm.getApplicationIcon(it.first).toBitmap(size, size)) }
                v.setTextViewText(num, if (it.second > 99) "99+" else it.second.toString())
                val open = pm.getLaunchIntentForPackage(it.first)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                v.setOnClickPendingIntent(
                    box,
                    PendingIntent.getActivity(ctx, 320 + i, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
                )
            }
            return v
        }

        fun refresh(ctx: Context) {
            val mgr = AppWidgetManager.getInstance(ctx) ?: return
            val ids = runCatching { mgr.getAppWidgetIds(ComponentName(ctx, BadgesWidget::class.java)) }.getOrNull() ?: return
            if (ids.isNotEmpty()) ids.forEach { mgr.updateAppWidget(it, views(ctx)) }
        }

        fun pin(ctx: Context) = ThemeWidgets.pin(ctx, BadgesWidget::class.java)
    }
}

object ThemeWidgets {
    /** המשגר שואל איפה לשים את הווידג'ט. false = המשגר לא תומך (מוסיפים ידנית מרשימת הווידג'טים) */
    fun pin(ctx: Context, cls: Class<*>): Boolean = runCatching {
        val mgr = AppWidgetManager.getInstance(ctx)
        if (!mgr.isRequestPinAppWidgetSupported) return false
        mgr.requestPinAppWidget(ComponentName(ctx, cls), null, null)
    }.getOrDefault(false)
}
