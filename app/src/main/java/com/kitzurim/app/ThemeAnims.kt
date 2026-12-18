package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

/** אנימציות: פתיחת הטלפון, טבעת סביב חיישן טביעת האצבע, ופתיחת אפליקציה */
internal object ThemeAnims {
    private var finger: View? = null
    private val shots = ArrayList<View>()
    private var lastPkg: String? = null
    private var lastAppAt = 0L
    private var homePkg: String? = null

    fun fingerShown() = finger != null

    // ---------------- טביעת אצבע ----------------

    /** טבעת פועמת ונקודות שמסתובבות סביב החיישן, כל עוד מסך הנעילה דולק */
    fun showFinger(s: AccessibilityService) {
        if (finger != null) return
        val wm = ThemeFx.wm ?: return
        val d = s.resources.displayMetrics.density
        val p = ThemeFx.screen(s)
        val size = (150 * d).toInt()
        val cy = (ThemePrefs.float(s, ThemePrefs.FINGER_Y, 0.84f) * p.y).toInt()
        val accent = ThemePrefs.accent(s)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val v = FxView(s, 2200, true) { c: Canvas, t: Float, w: Int, h: Int ->
            val cx = w / 2f
            val cyy = h / 2f
            val r = 34 * d
            // זוהר רך באמצע
            paint.style = Paint.Style.FILL
            paint.color = ThemeFx.alpha(accent, 34)
            c.drawCircle(cx, cyy, r * 0.62f, paint)
            // שלוש טבעות שמתרחבות ונעלמות
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2 * d
            for (k in 0..2) {
                val ph = (t + k / 3f) % 1f
                paint.color = ThemeFx.alpha(accent, ((1f - ph) * 170).toInt())
                c.drawCircle(cx, cyy, r * (0.6f + ph * 0.95f), paint)
            }
            // נקודות שמסתובבות
            paint.style = Paint.Style.FILL
            for (i in 0 until 6) {
                val ang = t * 2 * PI + i * PI / 3
                paint.color = ThemeFx.alpha(accent, 210)
                c.drawCircle(cx + (r * 0.95f * cos(ang)).toFloat(), cyy + (r * 0.95f * sin(ang)).toFloat(), 2.6f * d, paint)
            }
        }
        if (runCatching { wm.addView(v, NotchOverlay.params(size, size, p.x / 2 - size / 2, cy - size / 2, false)) }.isSuccess) {
            finger = v
        }
    }

    fun hideFinger() {
        finger?.let { v -> runCatching { ThemeFx.wm?.removeView(v) } }
        finger = null
    }

    /** הדגמה: ארבע שניות, ואז נעלם (אם לא במסך נעילה עם המתג דלוק) */
    fun demoFinger(s: AccessibilityService) {
        showFinger(s)
        ThemeFx.main.postDelayed({
            val keep = ThemeFx.locked(s) && ThemeFx.interactive(s) && ThemePrefs.bool(s, ThemePrefs.ANIM_FINGER)
            if (!keep) hideFinger()
        }, 4000)
    }

    // ---------------- פתיחת הטלפון ----------------

    /** style: 0 גל מלמטה, 1 סמלים עולים, 2 טבעת מהחיישן */
    fun playUnlock(s: AccessibilityService, style: Int = ThemePrefs.int(s, ThemePrefs.ANIM_UNLOCK_STYLE, 0)) {
        val d = s.resources.displayMetrics.density
        val accent = ThemePrefs.accent(s)
        val fy = ThemePrefs.float(s, ThemePrefs.FINGER_Y, 0.84f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF()
        // סמלים עולים: מיקום, גודל ועיכוב אקראיים
        val seeds = List(18) { floatArrayOf(Random.nextFloat(), Random.nextFloat(), Random.nextFloat()) }
        play(s, 800) { c, t, w, h ->
            val diag = hypot(w.toFloat(), h.toFloat())
            when (style) {
                1 -> {
                    paint.style = Paint.Style.FILL
                    for (sd in seeds) {
                        val delay = sd[2] * 0.35f
                        val lt = ((t - delay) / (1f - delay)).coerceIn(0f, 1f)
                        if (lt <= 0f) continue
                        val size = (18 + sd[1] * 18) * d
                        val x = sd[0] * (w - size)
                        val y = h + size - lt * (0.55f + sd[1] * 0.45f) * h
                        paint.color = ThemeFx.alpha(accent, ((1f - lt) * 220).toInt())
                        rect.set(x, y, x + size, y + size)
                        c.drawRoundRect(rect, size * 0.3f, size * 0.3f, paint)
                    }
                }
                2 -> {
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = (10 * (1f - t) + 2) * d
                    paint.color = ThemeFx.alpha(accent, ((1f - t) * 230).toInt())
                    c.drawCircle(w / 2f, fy * h, t * diag, paint)
                }
                else -> {
                    // גל: עיגולים שמתרחבים מאמצע התחתית
                    paint.style = Paint.Style.FILL
                    paint.color = ThemeFx.alpha(accent, ((1f - t) * 40).toInt())
                    c.drawCircle(w / 2f, h.toFloat(), t * diag * 1.1f, paint)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 5 * d
                    for (k in 0..2) {
                        val lt = (t - k * 0.12f).coerceIn(0f, 1f)
                        if (lt <= 0f) continue
                        paint.color = ThemeFx.alpha(accent, ((1f - lt) * 150).toInt())
                        c.drawCircle(w / 2f, h.toFloat(), lt * diag * 1.1f, paint)
                    }
                }
            }
        }
    }

    // ---------------- פתיחת אפליקציה ----------------

    fun onWindow(s: AccessibilityService, pkg: String?) {
        if (pkg == null) return
        if (pkg == QsTheme.SYSUI || pkg == s.packageName || pkg.contains("inputmethod") ||
            pkg.contains("honeyboard") || pkg.contains("keyboard")
        ) return
        val home = homePkg ?: runCatching {
            s.packageManager.resolveActivity(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                PackageManager.MATCH_DEFAULT_ONLY,
            )?.activityInfo?.packageName
        }.getOrNull().also { homePkg = it }
        val prev = lastPkg
        lastPkg = pkg
        if (!ThemePrefs.bool(s, ThemePrefs.ANIM_APP) || pkg == prev || pkg == home) return
        if (ThemeFx.locked(s)) return
        val now = SystemClock.uptimeMillis()
        if (now - lastAppAt < 900) return
        if (runCatching { s.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull() == null) return
        lastAppAt = now
        playApp(s)
    }

    /** מלבן מעוגל בצבע הנושא שגדל מהאמצע ונעלם */
    fun playApp(s: AccessibilityService) {
        val d = s.resources.displayMetrics.density
        val accent = ThemePrefs.accent(s)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val rect = RectF()
        play(s, 380) { c, t, w, h ->
            val e = 1f - (1f - t) * (1f - t)
            val sc = 0.25f + 0.75f * e
            val hw = w * sc / 2f
            val hh = h * sc / 2f
            rect.set(w / 2f - hw, h / 2f - hh, w / 2f + hw, h / 2f + hh)
            paint.style = Paint.Style.FILL
            paint.color = ThemeFx.alpha(accent, ((1f - t) * 60).toInt())
            c.drawRoundRect(rect, 32 * d, 32 * d, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3 * d
            paint.color = ThemeFx.alpha(accent, ((1f - t) * 210).toInt())
            c.drawRoundRect(rect, 32 * d, 32 * d, paint)
        }
    }

    fun hideAll() {
        val wm = ThemeFx.wm
        shots.forEach { v -> runCatching { wm?.removeView(v) } }
        shots.clear()
    }

    /** אנימציה חד-פעמית על כל המסך, שלא תופסת נגיעות */
    private fun play(s: AccessibilityService, ms: Long, drawer: (Canvas, Float, Int, Int) -> Unit) {
        val wm = ThemeFx.wm ?: return
        val v = FxView(s, ms, false, drawer)
        v.onEnd = {
            runCatching { wm.removeView(v) }
            shots.remove(v)
        }
        if (runCatching { wm.addView(v, ThemeFx.fullParams(s)) }.isSuccess) shots.add(v)
    }
}
