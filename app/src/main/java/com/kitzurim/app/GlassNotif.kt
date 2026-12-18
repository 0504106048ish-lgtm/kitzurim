package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.service.notification.StatusBarNotification
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** כרטיס התראה בסגנון זכוכית למעלה, ואופציה: קצוות מסך זוהרים */
internal object GlassNotif {
    private class Info(
        val key: String,
        val app: String,
        val title: String,
        val text: String,
        val icon: Drawable?,
        val intent: PendingIntent?,
    )

    private var card: View? = null
    private var edge: View? = null
    private var shownKey: String? = null
    private val lastAt = HashMap<String, Long>()
    private val hideRun = Runnable { hide(false) }

    fun posted(ctx: Context, sbn: StatusBarNotification) {
        val s = ThemeFx.service ?: return
        if (!ThemePrefs.bool(s, ThemePrefs.GLASS_NOTIF)) return
        val n = sbn.notification ?: return
        if (sbn.packageName == s.packageName) return
        if (sbn.isOngoing) return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_FOREGROUND_SERVICE != 0) return
        val cat = n.category
        if (cat == Notification.CATEGORY_CALL || cat == Notification.CATEGORY_TRANSPORT ||
            cat == Notification.CATEGORY_PROGRESS || cat == Notification.CATEGORY_SERVICE
        ) return
        // מסך כבוי או נעול: לא מראים (במסך הנעילה יש את הפס)
        if (!ThemeFx.interactive(s) || ThemeFx.locked(s)) return
        // עדכון של אותה התראה תוך זמן קצר: לא קופץ שוב
        val now = System.currentTimeMillis()
        val prev = lastAt[sbn.key]
        if (lastAt.size > 200) lastAt.clear()
        lastAt[sbn.key] = now
        if (prev != null && now - prev < 4000) return

        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = (n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: n.extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString()?.trim().orEmpty()
        if (title.isEmpty() && text.isEmpty()) return
        val pm = ctx.packageManager
        val app = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString() }
            .getOrDefault(sbn.packageName)
        val icon = runCatching { n.getLargeIcon()?.loadDrawable(ctx) }.getOrNull()
            ?: runCatching { pm.getApplicationIcon(sbn.packageName) }.getOrNull()
        show(s, Info(sbn.key, app, title, text, icon, n.contentIntent))
    }

    fun removed(key: String) {
        if (key == shownKey) hide(false)
    }

    fun demo(s: AccessibilityService) {
        val icon = runCatching { s.applicationInfo.loadIcon(s.packageManager) }.getOrNull()
        show(s, Info("demo", "קיצורים", "אבא", "מה שלומך? מתי אתה מגיע הביתה?", icon, null))
    }

    private fun show(s: AccessibilityService, info: Info) {
        hide(true)
        val wm = ThemeFx.wm ?: return
        val d = s.resources.displayMetrics.density
        val accent = ThemePrefs.accent(s)
        val priv = ThemePrefs.bool(s, ThemePrefs.GLASS_PRIVATE)
        var revealed = !priv

        val root = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
            // זכוכית כהה: מעבר צבע שקוף-למחצה ומסגרת בהירה דקה
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xEE262E3F.toInt(), 0xE6121722.toInt()),
            ).apply {
                cornerRadius = 24 * d
                setStroke((1 * d).toInt().coerceAtLeast(1), 0x40FFFFFF)
            }
        }
        // פס דק בצבע הנושא
        val bar = View(s).apply {
            background = GradientDrawable().apply {
                cornerRadius = 2 * d
                setColor(accent)
            }
        }
        root.addView(bar, LinearLayout.LayoutParams((3 * d).toInt(), (34 * d).toInt()).apply { marginEnd = (10 * d).toInt() })

        val iv = ImageView(s).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(info.icon)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            clipToOutline = true
        }
        root.addView(iv, LinearLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt()).apply { marginEnd = (12 * d).toInt() })

        val col = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        val appTv = TextView(s).apply {
            text = info.app
            textSize = 11.5f
            setTextColor(accent)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val titleTv = TextView(s).apply {
            text = info.title
            textSize = 15f
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        val body = TextView(s).apply {
            text = if (revealed) info.text else "הודעה חדשה · נגיעה להצגה"
            textSize = 13f
            setTextColor(0xCCFFFFFF.toInt())
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        col.addView(appTv)
        if (info.title.isNotEmpty()) col.addView(titleTv)
        if (info.text.isNotEmpty() || !revealed) col.addView(body)
        root.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        // נגיעה: פרטי = קודם מראה, ואז פותח. החלקה למעלה = סוגר
        var downY = 0f
        var moved = false
        root.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downY = ev.rawY
                    moved = false
                    ThemeFx.main.removeCallbacks(hideRun)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.rawY - downY
                    if (abs(dy) > 10 * d) moved = true
                    v.translationY = if (dy < 0) dy else dy / 4f
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dy = ev.rawY - downY
                    if (dy < -40 * d) {
                        hide(false)
                    } else {
                        v.animate().translationY(0f).setDuration(150).start()
                        if (!moved && ev.actionMasked == MotionEvent.ACTION_UP) {
                            if (!revealed) {
                                revealed = true
                                body.text = info.text.ifEmpty { "…" }
                            } else {
                                open(s, info.intent)
                                hide(false)
                                return@setOnTouchListener true
                            }
                        }
                        ThemeFx.main.postDelayed(hideRun, 5000)
                    }
                    true
                }
                else -> false
            }
        }

        val p = ThemeFx.screen(s)
        val w = p.x - (24 * d).toInt()
        val lp = NotchOverlay.params(w, WindowManager.LayoutParams.WRAP_CONTENT, (12 * d).toInt(), (34 * d).toInt(), true)
        if (runCatching { wm.addView(root, lp) }.isFailure) return
        card = root
        shownKey = info.key
        root.translationY = -90 * d
        root.alpha = 0f
        root.animate().translationY(0f).alpha(1f).setDuration(300).setInterpolator(DecelerateInterpolator(1.6f)).start()
        ThemeFx.main.postDelayed(hideRun, 5000)
        if (ThemePrefs.bool(s, ThemePrefs.GLASS_EDGE)) edgeGlow(s)
    }

    private fun open(s: AccessibilityService, pi: PendingIntent?) {
        pi ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                val o = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(s, 0, null, null, null, null, o.toBundle())
            } else {
                pi.send()
            }
        }
    }

    fun hide(immediate: Boolean) {
        ThemeFx.main.removeCallbacks(hideRun)
        val v = card ?: return
        card = null
        shownKey = null
        val wm = ThemeFx.wm
        if (immediate || wm == null) {
            runCatching { wm?.removeView(v) }
            return
        }
        v.animate().translationY(-v.height.toFloat() - 20f).alpha(0f).setDuration(220)
            .withEndAction { runCatching { wm.removeView(v) } }.start()
    }

    fun hideEdge() {
        edge?.let { v -> runCatching { ThemeFx.wm?.removeView(v) } }
        edge = null
    }

    /** קצוות המסך זוהרים בצבע הנושא, אור מסתובב, כשנייה וחצי */
    fun edgeGlow(s: AccessibilityService) {
        val wm = ThemeFx.wm ?: return
        hideEdge()
        val accent = ThemePrefs.accent(s)
        val d = s.resources.displayMetrics.density
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        val rect = RectF()
        val m = Matrix()
        val v = FxView(s, 1500, false) { c: Canvas, t: Float, w: Int, h: Int ->
            val a = sin(PI * t).toFloat()
            val sg = SweepGradient(
                w / 2f, h / 2f,
                intArrayOf(accent, Color.TRANSPARENT, accent, Color.TRANSPARENT, accent),
                null,
            )
            m.setRotate(t * 360f, w / 2f, h / 2f)
            sg.setLocalMatrix(m)
            paint.shader = sg
            for (i in 0..4) {
                val sw = (2f + i * 3f) * d
                paint.strokeWidth = sw
                paint.alpha = (a * (210 - i * 40)).toInt().coerceIn(0, 255)
                rect.set(sw / 2f, sw / 2f, w - sw / 2f, h - sw / 2f)
                c.drawRoundRect(rect, 38 * d, 38 * d, paint)
            }
        }
        v.onEnd = {
            runCatching { wm.removeView(v) }
            if (edge === v) edge = null
        }
        if (runCatching { wm.addView(v, ThemeFx.fullParams(s)) }.isSuccess) edge = v
    }
}
