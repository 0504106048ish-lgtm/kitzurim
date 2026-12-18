package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * עיצוב ההגדרות המהירות: כשהפאנל של המערכת פתוח, מוצאים את הכפתורים (דרך הנגישות)
 * ומציירים מעליהם מסגרת זוהרת בצבע הנושא לכפתור דלוק, ומסגרת עמומה לכבוי.
 * החלון לא תופס נגיעות, אז הכפתורים ממשיכים לעבוד. "תנועה חיה": אור צבעוני שזז לאט מאחור.
 */
internal object QsTheme {
    const val SYSUI = "com.android.systemui"

    private class Tile(val r: RectF, val on: Boolean)

    private var view: View? = null
    private var tiles: List<Tile> = emptyList()
    private var pending = false
    private var demoUntil = 0L

    private val offRx = listOf("כבוי", "מושבת", "לא זמין", "off", "unavailable", "disabled")
        .map { Regex("(^|\\W)" + Regex.escape(it) + "(\\W|$)") }
    private val onRx = listOf("פועל", "מופעל", "דלוק", "on", "enabled")
        .map { Regex("(^|\\W)" + Regex.escape(it) + "(\\W|$)") }

    private fun enabled(s: Context) = ThemePrefs.bool(s, ThemePrefs.QS_THEME) || SystemClock.uptimeMillis() < demoUntil

    fun demo(s: AccessibilityService) {
        demoUntil = SystemClock.uptimeMillis() + 20_000
        Actions.toast(s, "עכשיו פתח את ההגדרות המהירות (החלקה מלמעלה)")
        schedule(s)
    }

    /** בודקים שוב בעוד רגע (לא יותר מפעם ב-120ms) */
    fun schedule(s: AccessibilityService) {
        if (!enabled(s)) {
            if (view != null) hide()
            return
        }
        if (pending) return
        pending = true
        ThemeFx.main.postDelayed({
            pending = false
            runCatching { scan(s) }.onFailure { hide() }
        }, 120)
    }

    fun hide() {
        view?.let { v -> runCatching { ThemeFx.wm?.removeView(v) } }
        view = null
        tiles = emptyList()
    }

    private fun scan(s: AccessibilityService) {
        if (ThemeFx.service == null || !enabled(s)) {
            hide()
            return
        }
        val p = ThemeFx.screen(s)
        val d = s.resources.displayMetrics.density
        val found = findTiles(s, p, d)
        if (found == null || found.size < 4) {
            hide()
            return
        }
        tiles = found
        val v = view ?: create(s) ?: return
        v.invalidate()
    }

    /** חלון גדול של המערכת (הפאנל שירד), ובו לפחות 4 כפתורים בחלק העליון */
    private fun findTiles(s: AccessibilityService, p: Point, d: Float): List<Tile>? {
        val wins = runCatching { s.windows }.getOrNull() ?: return null
        val b = Rect()
        for (w in wins) {
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            w.getBoundsInScreen(b)
            if (b.height() < p.y * 0.55f) continue
            val root = w.root ?: continue
            if (root.packageName?.toString() != SYSUI) continue
            val out = ArrayList<Tile>()
            collect(root, out, p, d, intArrayOf(0))
            if (out.size >= 4) return out
        }
        return null
    }

    private fun collect(n: AccessibilityNodeInfo, out: MutableList<Tile>, p: Point, d: Float, count: IntArray) {
        if (count[0]++ > 700 || out.size > 40) return
        if (!n.isVisibleToUser) return
        val r = Rect()
        n.getBoundsInScreen(r)
        val minS = (40 * d).toInt()
        if (n.isClickable && r.top < p.y * 0.62f &&
            r.width() in minS..(p.x * 0.52f).toInt() &&
            r.height() in minS..(140 * d).toInt()
        ) {
            out.add(Tile(RectF(r), isOn(n)))
            return
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            collect(c, out, p, d, count)
        }
    }

    private fun isOn(n: AccessibilityNodeInfo): Boolean {
        if (n.isCheckable) return n.isChecked
        val st = if (Build.VERSION.SDK_INT >= 30) n.stateDescription?.toString() ?: "" else ""
        val all = (st + " " + (n.contentDescription ?: "") + " " + (n.text ?: "")).lowercase()
        if (offRx.any { it.containsMatchIn(all) }) return false
        return onRx.any { it.containsMatchIn(all) }
    }

    private fun create(s: AccessibilityService): View? {
        val wm = ThemeFx.wm ?: return null
        val v = TilesView(s, ThemePrefs.accent(s), ThemePrefs.bool(s, ThemePrefs.QS_MOTION) || SystemClock.uptimeMillis() < demoUntil)
        if (runCatching { wm.addView(v, ThemeFx.fullParams(s)) }.isFailure) return null
        view = v
        return v
    }

    private class TilesView(ctx: Context, private val accent: Int, private val motion: Boolean) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val start = SystemClock.uptimeMillis()
        private val loc = IntArray(2)
        private val tmp = RectF()
        private val colors = intArrayOf(accent, 0xFF4FB3FF.toInt(), 0xFFB18CFF.toInt())

        override fun onDraw(canvas: Canvas) {
            val list = tiles
            if (list.isEmpty()) return
            getLocationOnScreen(loc)
            canvas.save()
            canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
            if (motion) aurora(canvas, list)
            for (t in list) {
                val rad = min(t.r.width(), t.r.height()) * 0.42f
                if (t.on) {
                    fill.color = ThemeFx.alpha(accent, 46)
                    canvas.drawRoundRect(t.r, rad, rad, fill)
                    for (i in 0..2) {
                        val sw = (1.5f + i * 2.5f) * d
                        stroke.strokeWidth = sw
                        stroke.color = ThemeFx.alpha(accent, 200 - i * 70)
                        tmp.set(t.r)
                        tmp.inset(-i * 1.5f * d, -i * 1.5f * d)
                        canvas.drawRoundRect(tmp, rad + i * d, rad + i * d, stroke)
                    }
                } else {
                    stroke.strokeWidth = 1 * d
                    stroke.color = ThemeFx.alpha(Color.WHITE, 50)
                    canvas.drawRoundRect(t.r, rad, rad, stroke)
                }
            }
            canvas.restore()
            if (motion) postInvalidateOnAnimation()
        }

        /** שלושה כתמי אור שזזים לאט מאחורי הכפתורים */
        private fun aurora(c: Canvas, list: List<Tile>) {
            var l = Float.MAX_VALUE
            var t = Float.MAX_VALUE
            var r = 0f
            var b = 0f
            for (x in list) {
                l = min(l, x.r.left); t = min(t, x.r.top); r = max(r, x.r.right); b = max(b, x.r.bottom)
            }
            val pad = 24 * d
            l -= pad; t -= pad; r += pad; b += pad
            val el = (SystemClock.uptimeMillis() - start) / 1000f
            val rad = max(r - l, b - t) * 0.45f
            c.save()
            c.clipRect(l, t, r, b)
            for (i in 0..2) {
                val cx = l + (r - l) * (0.5f + 0.4f * sin(el * 0.4f + i * 2.1f))
                val cy = t + (b - t) * (0.5f + 0.4f * cos(el * 0.3f + i * 1.7f))
                glow.shader = RadialGradient(
                    cx, cy, rad,
                    intArrayOf(ThemeFx.alpha(colors[i], 60), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP,
                )
                c.drawCircle(cx, cy, rad, glow)
            }
            glow.shader = null
            c.restore()
        }
    }
}
