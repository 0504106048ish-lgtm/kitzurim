package com.kitzurim.app

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaMetadata
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.SystemClock
import android.provider.CalendarContract
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import android.text.format.DateFormat
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Calendar
import java.util.Date
import kotlin.math.max
import kotlin.math.min

/**
 * פס חי במסך הנעילה: קפסולה למטה שמתחלפת כל 4 שניות.
 * מוזיקה (נגיעה = עצירה/המשך), מזג אוויר, הפגישה הבאה היום, צעדים, וההתראה האחרונה.
 */
internal object LockBar {
    private class Item(val icon: Drawable?, val title: String, val sub: String, val onTap: (() -> Unit)?)
    private class Notif(val key: String, val pkg: String, val app: String, val title: String)

    private var view: LinearLayout? = null
    private var iconV: ImageView? = null
    private var line1: TextView? = null
    private var line2: TextView? = null
    private var current: Item? = null
    private var idx = 0
    private var demoUntil = 0L
    private var lastNotif: Notif? = null
    private var stepsNow: Int? = null
    private var stepListener: SensorEventListener? = null

    private val cycle = object : Runnable {
        override fun run() {
            runCatching { next(true) }
            ThemeFx.main.postDelayed(this, 4000)
        }
    }

    fun inDemo() = SystemClock.uptimeMillis() < demoUntil

    fun demo(s: AccessibilityService) {
        demoUntil = SystemClock.uptimeMillis() + 9000
        show(s)
    }

    fun show(s: AccessibilityService) {
        if (view != null) return
        val wm = ThemeFx.wm ?: return
        val d = s.resources.displayMetrics.density
        val p = ThemeFx.screen(s)
        val accent = ThemePrefs.accent(s)
        val w = min(p.x - (48 * d).toInt(), (330 * d).toInt())
        val h = (58 * d).toInt()

        val root = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((9 * d).toInt(), 0, (18 * d).toInt(), 0)
            background = GradientDrawable().apply {
                cornerRadius = h / 2f
                setColor(0xD90E121A.toInt())
                setStroke(max(1, (1 * d).toInt()), ThemeFx.alpha(accent, 0x66))
            }
        }
        val iv = ImageView(s).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        root.addView(iv, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { marginEnd = (10 * d).toInt() })
        val col = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        val t1 = TextView(s).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val t2 = TextView(s).apply {
            setTextColor(0xB3FFFFFF.toInt())
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(t1)
        col.addView(t2)
        root.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        // נגיעה: במוזיקה עוצר/ממשיך, בשאר עובר לפריט הבא
        root.setOnClickListener {
            val cur = current
            val tap = cur?.onTap
            if (tap != null) tap() else runCatching { next(true) }
        }

        val y = (0.78f * p.y).toInt() - h / 2
        if (runCatching { wm.addView(root, NotchOverlay.params(w, h, (p.x - w) / 2, y, true)) }.isFailure) return
        view = root
        iconV = iv
        line1 = t1
        line2 = t2
        idx = 0
        startSteps(s)
        root.alpha = 0f
        root.scaleX = 0.9f
        root.scaleY = 0.9f
        root.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).start()
        ThemeFx.main.removeCallbacks(cycle)
        ThemeFx.main.post(cycle)
    }

    fun hide() {
        ThemeFx.main.removeCallbacks(cycle)
        stopSteps()
        view?.let { v -> runCatching { ThemeFx.wm?.removeView(v) } }
        view = null
        iconV = null
        line1 = null
        line2 = null
        current = null
    }

    fun noteNotification(c: Context, sbn: StatusBarNotification) {
        val n = sbn.notification ?: return
        if (sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0 || sbn.packageName == c.packageName) return
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()
        if (title.isNullOrEmpty()) return
        val pm = c.packageManager
        val app = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString() }
            .getOrDefault(sbn.packageName)
        lastNotif = Notif(sbn.key, sbn.packageName, app, title)
    }

    fun removed(key: String) {
        if (lastNotif?.key == key) lastNotif = null
    }

    /** advance = false: רק מרענן את הפריט הנוכחי (אחרי עצירת שיר) */
    private fun next(advance: Boolean) {
        val s = ThemeFx.service ?: return
        val v = view ?: return
        // הדגמה נגמרה ולא במסך נעילה: מסתירים
        if (demoUntil != 0L && !inDemo()) {
            demoUntil = 0L
            if (!(ThemeFx.locked(s) && ThemeFx.interactive(s) && ThemePrefs.bool(s, ThemePrefs.LOCK_BAR))) {
                hide()
                return
            }
        }
        val items = items(s)
        if (!advance) idx = max(0, idx - 1)
        val item = items[idx % items.size]
        idx++
        val same = current?.title == item.title && current?.sub == item.sub
        current = item
        if (same || items.size == 1) {
            fill(item)
        } else {
            v.animate().alpha(0f).setDuration(150).withEndAction {
                fill(item)
                v.animate().alpha(1f).setDuration(200).start()
            }.start()
        }
    }

    private fun fill(item: Item) {
        val iv = iconV ?: return
        if (item.icon != null) {
            iv.visibility = View.VISIBLE
            iv.setImageDrawable(item.icon)
        } else {
            iv.visibility = View.GONE
        }
        line1?.text = item.title
        line2?.text = item.sub
        line2?.visibility = if (item.sub.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun items(s: AccessibilityService): List<Item> {
        val list = ArrayList<Item>()
        music(s)?.let { list.add(it) }
        runCatching { Weather.cached(s) }.getOrNull()?.let { w ->
            list.add(Item(null, "${w.emoji} ${w.temp}°", w.desc, null))
        }
        calendar(s)?.let { list.add(it) }
        stepsNow?.let { list.add(Item(null, "👟 $it צעדים", "היום", null)) }
        lastNotif?.let { n ->
            val ic = runCatching { s.packageManager.getApplicationIcon(n.pkg) }.getOrNull()
            list.add(Item(ic, n.app, n.title, null))
        }
        if (list.isEmpty()) {
            list.add(Item(null, DateFormat.format("EEEE, d MMMM", Date()).toString(), "", null))
        }
        return list
    }

    private fun music(s: Context): Item? {
        return runCatching {
            val msm = s.getSystemService(MediaSessionManager::class.java) ?: return null
            val sessions = msm.getActiveSessions(ComponentName(s, ReplyListener::class.java))
            val ctl = sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
                ?: sessions.firstOrNull { it.metadata != null }
                ?: return null
            val md = ctl.metadata ?: return null
            val title = md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: return null
            val artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: ""
            val art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ART)
            val playing = ctl.playbackState?.state == PlaybackState.STATE_PLAYING
            Item(
                icon = art?.let { BitmapDrawable(s.resources, it) },
                title = (if (playing) "♫ " else "⏸ ") + title,
                sub = artist,
                onTap = {
                    runCatching {
                        if (ctl.playbackState?.state == PlaybackState.STATE_PLAYING) ctl.transportControls.pause()
                        else ctl.transportControls.play()
                    }
                    ThemeFx.main.postDelayed({ runCatching { next(false) } }, 450)
                },
            )
        }.getOrNull()
    }

    private fun calendar(c: Context): Item? {
        if (c.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            val now = System.currentTimeMillis()
            val end = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 23)
                set(Calendar.MINUTE, 59)
                set(Calendar.SECOND, 59)
            }.timeInMillis
            val b = CalendarContract.Instances.CONTENT_URI.buildUpon()
            ContentUris.appendId(b, now)
            ContentUris.appendId(b, end)
            c.contentResolver.query(
                b.build(),
                arrayOf(
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.ALL_DAY,
                ),
                null, null,
                "${CalendarContract.Instances.BEGIN} ASC",
            )?.use { cur ->
                var found: Item? = null
                while (found == null && cur.moveToNext()) {
                    if (cur.getInt(3) == 1) continue
                    if (cur.getLong(2) <= now) continue
                    val title = cur.getString(0) ?: continue
                    val begin = cur.getLong(1)
                    val sub = if (begin <= now) "עכשיו" else "ב-" + DateFormat.format("HH:mm", begin).toString()
                    found = Item(null, "📅 $title", sub, null)
                }
                found
            }
        }.getOrNull()
    }

    // ---------------- צעדים ----------------

    private fun startSteps(s: Context) {
        if (stepListener != null) return
        if (Build.VERSION.SDK_INT >= 29 &&
            s.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
        ) return
        val sm = s.getSystemService(SensorManager::class.java) ?: return
        val sensor = sm.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) ?: return
        val l = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                stepsNow = todaySteps(s, event.values[0])
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        stepListener = l
        runCatching { sm.registerListener(l, sensor, SensorManager.SENSOR_DELAY_NORMAL) }
    }

    private fun stopSteps() {
        val l = stepListener ?: return
        stepListener = null
        runCatching { ThemeFx.service?.getSystemService(SensorManager::class.java)?.unregisterListener(l) }
    }

    /** המונה של החיישן סופר מאז שהטלפון נדלק: שומרים את הערך הראשון של כל יום */
    private fun todaySteps(c: Context, total: Float): Int {
        val cal = Calendar.getInstance()
        val day = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        var base = ThemePrefs.float(c, "steps_base", -1f)
        if (ThemePrefs.int(c, "steps_day", 0) != day || base < 0f || total < base) {
            base = total
            ThemePrefs.setInt(c, "steps_day", day)
            ThemePrefs.setFloat(c, "steps_base", base)
        }
        return (total - base).toInt()
    }
}
