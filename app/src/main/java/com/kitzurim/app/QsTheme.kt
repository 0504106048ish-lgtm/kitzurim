package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.Point
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * עיצוב ההגדרות המהירות ("מרכז הבקרה"): כשהפאנל של המערכת פתוח, מוצאים דרך הנגישות כל כפתור,
 * מחוון ונגן, ומציירים סביב כל אחד אפקט חי בצורה שלו (עיגול, גלולה או מלבן מעוגל).
 * בלי צילום מסך: המיקום והצורה מגיעים מהמערכת עצמה, גם אחרי שינוי סידור.
 * החלון לא תופס נגיעות, אז הכפתורים ממשיכים לעבוד.
 */
internal object QsTheme {
    const val SYSUI = "com.android.systemui"

    /** האפקטים (בסדר של הבחירה בהגדרות) */
    val styles = listOf("✨ זוהר רך", "🌈 אורות RGB", "🏃 ניאון רץ", "💧 זכוכית", "🔌 מעגל חשמלי", "🌊 גל", "💡 רק הדלוקים")

    /** path = הצורה המדויקת של הכפתור (למילוי); ring = טבעת קצת מחוץ לו (לקווים ולזוהר), כדי שהאפקט יקיף את הכפתור ולא יכסה אותו */
    private class Tile(val r: RectF, val on: Boolean, val rad: Float, val path: Path, val ring: Path, val len: Float) {
        val pm = PathMeasure(ring, true)
    }

    private var view: View? = null
    /** כל חלון אפקט שנפתח, עם מי שפתח אותו: נסגרים כולם יחד, כך שלא נשאר חלון ישן (למשל עם סגנון קודם) מתחת לחדש */
    private val opened = mutableListOf<Pair<android.view.WindowManager, View>>()
    @Volatile private var tiles: List<Tile> = emptyList()
    /** מה שנמצא בבדיקה הקודמת: מציירים רק כשהמיקום לא זז בין שתי בדיקות (הפאנל סיים לרדת) */
    private var candidate: List<Rect> = emptyList()
    /** כמה בדיקות ברצף לא נמצא פאנל; מסירים את החלון רק אחרי כמה, כדי שלא יהבהב */
    private var misses = 0
    /** שקיפות האפקט: עולה ויורדת בהדרגה במקום להופיע ולהיעלם בבת אחת */
    @Volatile private var fadeTarget = 0f
    private var pending = false
    private var demoUntil = 0L
    private var lastLog = 0L
    private var lastInfo = 0L

    private val offRx = listOf("כבוי", "מושבת", "לא זמין", "off", "unavailable", "disabled")
        .map { Regex("(^|\\W)" + Regex.escape(it) + "(\\W|$)") }
    private val onRx = listOf("פועל", "מופעל", "דלוק", "on", "enabled")
        .map { Regex("(^|\\W)" + Regex.escape(it) + "(\\W|$)") }

    private fun enabled(s: Context) = ThemePrefs.bool(s, ThemePrefs.QS_THEME) || SystemClock.uptimeMillis() < demoUntil

    fun demo(s: AccessibilityService) {
        demoUntil = SystemClock.uptimeMillis() + 20_000
        hide()
        Actions.toast(s, "עכשיו פתח את ההגדרות המהירות (החלקה מלמעלה)")
        schedule(s)
    }

    /** הסריקה של הפאנל רצה ברקע, כדי שהאנימציה (שמצוירת בחוט הראשי) לא תיעצר באמצע */
    private val bg: Handler by lazy { Handler(HandlerThread("qs-scan").apply { start() }.looper) }

    /** בודקים שוב בעוד רגע: מהר כשהפאנל זז, לאט כשהוא עומד */
    fun schedule(s: AccessibilityService, delay: Long = 140) {
        if (!enabled(s)) {
            if (view != null) hide()
            return
        }
        if (pending) return
        pending = true
        ThemeFx.main.postDelayed({
            if (ThemeFx.service == null || !enabled(s)) {
                pending = false
                hide()
                return@postDelayed
            }
            val p = ThemeFx.screen(s)
            val d = s.resources.displayMetrics.density
            bg.post {
                val found = runCatching { findTiles(s, p, d) }.getOrNull()
                val built = if (found != null && found.size >= 3) runCatching { found.map { tile(it.first, it.second, d) } }.getOrNull() else null
                ThemeFx.main.post {
                    pending = false
                    runCatching { apply(s, found, built) }.onFailure { hide() }
                }
            }
        }, delay)
    }

    fun hide() {
        view?.let { v -> if (opened.none { it.second === v }) runCatching { ThemeFx.wm?.removeView(v) } }
        opened.forEach { (w, v) -> runCatching { w.removeViewImmediate(v) } }
        opened.clear()
        view = null
        tiles = emptyList()
        candidate = emptyList()
        misses = 0
        fadeTarget = 0f
    }

    /** התוצאה של הסריקה (בחוט הראשי) */
    private fun apply(s: AccessibilityService, found: List<Pair<Rect, Boolean>>?, built: List<Tile>?) {
        if (ThemeFx.service == null || !enabled(s)) {
            hide()
            return
        }
        if (found == null || built == null || found.size < 3) {
            // הפאנל נסגר (או רגע באמצע שינוי): מעמעמים מיד, ומסירים רק אם זה נמשך
            fadeTarget = 0f
            candidate = emptyList()
            if (++misses >= 4 || view == null) hide() else schedule(s)
            return
        }
        misses = 0
        if (same(found, candidate)) {
            // המיקום לא זז מאז הבדיקה הקודמת: הפאנל במקום, מציירים
            if (tiles.isEmpty() || !same(found, tiles.map { Rect(it.r.left.toInt(), it.r.top.toInt(), it.r.right.toInt(), it.r.bottom.toInt()) })) {
                tiles = built
            }
            fadeTarget = 1f
        } else {
            // הפאנל עוד זז (יורד, נפתח עד הסוף, נגלל): מסתירים עד שיעצור, כדי שהצורות לא יזוזו מהכפתורים
            fadeTarget = 0f
        }
        candidate = found.map { it.first }
        if (view == null) create(s)
        // ממשיכים לבדוק כל עוד הפאנל פתוח, כדי לתפוס תזוזה גם בלי אירוע
        schedule(s, if (fadeTarget == 1f) 450 else 140)
    }

    private fun same(a: List<Pair<Rect, Boolean>>, b: List<Rect>): Boolean {
        if (a.size != b.size || a.isEmpty()) return false
        for (i in a.indices) {
            val x = a[i].first
            val y = b[i]
            if (abs(x.left - y.left) > 3 || abs(x.top - y.top) > 3 || abs(x.right - y.right) > 3 || abs(x.bottom - y.bottom) > 3) return false
        }
        return true
    }

    /** חלון גדול של המערכת (הפאנל שירד), וכל הכפתורים שבו */
    private fun findTiles(s: AccessibilityService, p: Point, d: Float): List<Pair<Rect, Boolean>>? {
        val wins = runCatching { s.windows }.getOrNull() ?: return null
        val b = Rect()
        for (w in wins) {
            if (w.type != AccessibilityWindowInfo.TYPE_SYSTEM) continue
            w.getBoundsInScreen(b)
            if (b.height() < p.y * 0.55f) continue
            val root = w.root ?: continue
            if (root.packageName?.toString() != SYSUI) continue
            val all = ArrayList<Pair<Rect, Boolean>>()
            val strong = ArrayList<Boolean>()
            val labels = ArrayList<String>()
            val names = ArrayList<String>()
            collect(root, all, strong, labels, names, p, d, intArrayOf(0))
            // רק מה שבאמת כפתור עם רקע משלו: מתג (דלוק/כבוי), מחוון, כפתור נגן, משהו גדול,
            // או אחד מכמה כפתורים באותו גודל (הריבוע של הכפתורים העגולים).
            // סמל קטן בלי רקע (הגדרות, כיבוי, עריכה, הפס הקטן, המפתח שליד "הארגון שלך") לא מסומן
            val big = (60 * d).toInt()
            val keep = all.mapIndexed { i, (r, _) ->
                val twins = all.filter { (o, _) -> abs(o.width() - r.width()) < 6 && abs(o.height() - r.height()) < 6 }
                // חלק מהריבוע: באותה שורה או עמודה יש עוד לפחות 2 באותו גודל
                val inGrid = twins.size >= 6 && (
                    twins.count { (o, _) -> abs(o.centerY() - r.centerY()) < 8 } >= 3 ||
                        twins.count { (o, _) -> abs(o.centerX() - r.centerX()) < 8 } >= 3
                    )
                strong[i] || (r.width() >= big && r.height() >= big) || inGrid
            }
            val raw = all.filterIndexed { i, _ -> keep[i] }
            if (raw.size >= 3) {
                // בלי כפולים: כפתור פנימי שתופס בדיוק את אותו מקום כמו זה שמסביבו
                val uniq = ArrayList<Pair<Rect, Boolean>>()
                for (x in raw) {
                    if (uniq.none { (u, _) -> abs(u.left - x.first.left) < 6 && abs(u.top - x.first.top) < 6 && abs(u.right - x.first.right) < 6 && abs(u.bottom - x.first.bottom) < 6 }) uniq.add(x)
                }
                val now = SystemClock.uptimeMillis()
                if (now - lastInfo > 10 * 60_000) {
                    lastInfo = now
                    val skipped = labels.filterIndexed { i, _ -> !keep[i] }.filter { it.isNotBlank() }.take(10)
                    val line = "הגדרות מהירות: מסומנים ${uniq.size} כפתורים" + if (skipped.isEmpty()) "" else ". דילגתי על: " + skipped.joinToString(", ")
                    ThemeFx.main.post { ActivityLog.add(s, "⚡", line) }
                }
                return uniq
            }
            // הפאנל פתוח אבל לא נמצאו כפתורים: כותבים ביומן מה כן נמצא (פעם בדקה), כדי שאפשר יהיה לתקן
            val now = SystemClock.uptimeMillis()
            if (now - lastLog > 60_000) {
                lastLog = now
                val line = "הגדרות מהירות: נמצאו רק ${raw.size} כפתורים. בחלון: " + names.take(12).joinToString(", ")
                ThemeFx.main.post { ActivityLog.add(s, "⚡", line) }
            }
        }
        return null
    }

    /**
     * כל מה שאפשר ללחוץ עליו (או מחוון), בגודל של כפתור: לא קטן מ-36dp ולא כל הפאנל.
     * גם מה שבתוך כרטיס (הכפתורים העגולים, כפתורי הנגן) מקבל אפקט משלו
     */
    private fun collect(
        n: AccessibilityNodeInfo,
        out: MutableList<Pair<Rect, Boolean>>,
        strong: MutableList<Boolean>,
        labels: MutableList<String>,
        names: MutableList<String>,
        p: Point,
        d: Float,
        count: IntArray,
        inPlayer: Boolean = false,
    ) {
        if (count[0]++ > 3000 || out.size > 120) return
        if (!n.isVisibleToUser) return
        val r = Rect()
        n.getBoundsInScreen(r)
        val cls = n.className?.toString() ?: ""
        val slider = n.rangeInfo != null || cls.contains("SeekBar") || cls.contains("Slider")
        val minS = (36 * d).toInt()
        // מחוון (למשל פס ההתקדמות של השיר) יכול להיות דק
        val minH = if (slider) (12 * d).toInt() else minS
        if ((n.isClickable || slider) &&
            r.top > 20 * d &&
            r.width() in minS..p.x &&
            r.height() in minH..(p.y * 0.75f).toInt()
        ) {
            // קבוצה (כרטיס שיש בו כמה כפתורים, למשל הנגן או ריבוע הכפתורים): לא מסמנים אותה, רק את הכפתורים שבתוכה
            val group = !slider && clickableInside(n, 0, intArrayOf(0)) >= 2
            // הנגן: מסגרת סביב כל הכרטיס, וגם הכפתורים העגולים שבתוכו (הקודם, הפעלה, הבא) מסומנים
            val newPlayer = !inPlayer && group && hasMedia(n, 0)
            val player = inPlayer || newPlayer
            if (newPlayer) {
                out.add(Rect(r) to false)
                strong.add(true)
                labels.add("נגן")
            }
            if (!group) {
                out.add(shapeOf(n, r, d) to isOn(n))
                // מחוון דק ושוכב (פס ההתקדמות של השיר) לא מעניין; מחוון גבוה (בהירות, עוצמה) כן
                val thinBar = slider && r.height() < 44 * d && r.width() > r.height() * 3
                if (thinBar) out.removeAt(out.size - 1)
                else {
                    strong.add(slider || n.isCheckable || hasState(n) || isMedia(n) || (inPlayer && abs(r.width() - r.height()) < max(r.width(), r.height()) * 0.2f))
                    labels.add((n.contentDescription ?: n.text)?.toString()?.take(14) ?: "")
                }
            }
            // גם מה שבתוכו (הכפתורים העגולים בתוך הכרטיס, כפתורי הנגן, העיגול שבתוך Wi-Fi) מקבל אפקט משלו
            for (i in 0 until n.childCount) {
                val c = n.getChild(i) ?: continue
                collect(c, out, strong, labels, names, p, d, count, player)
            }
            return
        }
        if (names.size < 30) {
            val label = (n.contentDescription ?: n.text)?.toString()?.take(18)
            if (!label.isNullOrBlank()) names.add(label)
        }
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            collect(c, out, strong, labels, names, p, d, count, inPlayer)
        }
    }

    /** למתג יש מצב (פועל/כבוי) שהמערכת מדווחת */
    private fun hasState(n: AccessibilityNodeInfo): Boolean =
        Build.VERSION.SDK_INT >= 30 && !n.stateDescription.isNullOrBlank()

    private val mediaWords = listOf("הפעל", "השהה", "השהיה", "הבא", "הקודם", "נגן", "play", "pause", "next", "previous", "prev")

    /** כפתור של הנגן (הפעלה, השהיה, הבא, הקודם) */
    private fun isMedia(n: AccessibilityNodeInfo): Boolean {
        val t = (n.contentDescription ?: n.text)?.toString()?.lowercase() ?: return false
        return t.length < 30 && mediaWords.any { t.contains(it) }
    }

    /** יש בתוך הצומת כפתור של נגן (הפעלה, השהיה, הבא, הקודם) */
    private fun hasMedia(n: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 7) return false
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (isMedia(c) || hasMedia(c, depth + 1)) return true
        }
        return false
    }

    /** כמה כפתורים יש בתוך הצומת (עוצרים ב-2) */
    private fun clickableInside(n: AccessibilityNodeInfo, depth: Int, found: IntArray): Int {
        if (depth > 6 || found[0] >= 2) return found[0]
        for (i in 0 until n.childCount) {
            val c = n.getChild(i) ?: continue
            if (c.isVisibleToUser && (c.isClickable || c.rangeInfo != null)) found[0]++
            if (found[0] >= 2) break
            clickableInside(c, depth + 1, found)
        }
        return found[0]
    }

    /**
     * החלק של הכפתור שהאפקט יושב עליו. בסמסונג כפתור קטן הוא עיגול ומתחתיו השם שלו,
     * והאזור שלוחצים עליו כולל את שניהם: אז מחפשים בתוכו את העיגול עצמו (חלק ריבועי)
     */
    private fun shapeOf(n: AccessibilityNodeInfo, r: Rect, d: Float): Rect {
        val w = r.width()
        val h = r.height()
        // כפתור ריבועי או רחב (גלולה, נגן), או מחוון גבוה (בהירות, עוצמה): הצורה היא הכפתור כולו
        val cls = n.className?.toString() ?: ""
        val slider = n.rangeInfo != null || cls.contains("SeekBar") || cls.contains("Slider")
        if (h <= w * 1.12f || h > w * 1.7f || slider) return Rect(r)
        var best: Rect? = null
        fun look(x: AccessibilityNodeInfo, depth: Int) {
            if (depth > 4) return
            for (i in 0 until x.childCount) {
                val c = x.getChild(i) ?: continue
                if (!c.isVisibleToUser) continue
                val cr = Rect()
                c.getBoundsInScreen(cr)
                val cw = cr.width()
                val ch = cr.height()
                val square = cw >= 28 * d && ch >= 28 * d && abs(cw - ch) <= max(cw, ch) * 0.15f && cw <= w
                if (square && (best == null || cw > best!!.width())) best = cr
                look(c, depth + 1)
            }
        }
        look(n, 0)
        val b = best ?: return Rect(r)
        // העיגול צריך להיות חלק ניכר מרוחב הכפתור, אחרת זה סמל קטן בתוך כפתור גדול
        return if (b.width() >= w * 0.45f) b else Rect(r)
    }

    /** הצורה: ריבוע קטן = עיגול, צר = גלולה, גדול (נגן) = מלבן מעוגל */
    private fun tile(r: Rect, on: Boolean, d: Float): Tile {
        val f = RectF(r)
        val w = f.width()
        val h = f.height()
        val small = min(w, h)
        val rad = if (small <= 96 * d || abs(w - h) < max(w, h) * 0.15f && small <= 120 * d) small / 2f else min(34 * d, small / 2f)
        val path = Path().apply { addRoundRect(f, rad, rad, Path.Direction.CW) }
        val out = 4 * d
        val rf = RectF(f).apply { inset(-out, -out) }
        val ring = Path().apply { addRoundRect(rf, rad + out, rad + out, Path.Direction.CW) }
        val len = PathMeasure(ring, true).length
        return Tile(f, on, rad, path, ring, len)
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
        val demo = SystemClock.uptimeMillis() < demoUntil
        val v = TilesView(
            s,
            accent = ThemePrefs.accent(s),
            style = ThemePrefs.int(s, ThemePrefs.QS_STYLE, 0).coerceIn(0, styles.size - 1),
            rainbow = ThemePrefs.bool(s, ThemePrefs.QS_RAINBOW),
            power = ThemePrefs.float(s, ThemePrefs.QS_INTENSITY, 0.7f),
            speed = ThemePrefs.float(s, ThemePrefs.QS_SPEED, 1f),
            motion = ThemePrefs.bool(s, ThemePrefs.QS_MOTION) || demo,
        )
        // ציור במעבד הגרפי: בלי זה חלון של שירות מצויר לאט, והאנימציה נתקעת
        val lp = ThemeFx.fullParams(s).apply { flags = flags or android.view.WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED }
        // לפני שפותחים: סוגרים כל חלון קודם (אחרת אפשר לראות שני סגנונות יחד, למשל גל וגם נקודה שרצה)
        opened.forEach { (w, old) -> runCatching { w.removeViewImmediate(old) } }
        opened.clear()
        if (runCatching { wm.addView(v, lp) }.isFailure) return null
        opened += wm to v
        view = v
        return v
    }

    private class TilesView(
        ctx: Context,
        private val accent: Int,
        private val style: Int,
        private val rainbow: Boolean,
        power: Float,
        speed: Float,
        private val motion: Boolean,
    ) : View(ctx) {
        private val d = ctx.resources.displayMetrics.density
        private val pw = power.coerceIn(0.15f, 1f)
        private val sp = speed.coerceIn(0.3f, 2.5f)
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val start = SystemClock.uptimeMillis()
        private val loc = IntArray(2)
        private val tmp = RectF()
        private val seg = Path()
        private val mx = Matrix()
        private val rainbowColors = intArrayOf(
            0xFFFF3B5C.toInt(), 0xFFFFB84D.toInt(), 0xFFFFF05A.toInt(), 0xFF2AD49A.toInt(),
            0xFF38C6E8.toInt(), 0xFF4C8DF6.toInt(), 0xFFB18CFF.toInt(), 0xFFFF3B5C.toInt(),
        )
        private val auroraColors = intArrayOf(accent, 0xFF4FB3FF.toInt(), 0xFFB18CFF.toInt())

        /** שקיפות נוכחית (0..1): מתקרבת בהדרגה ל-fadeTarget */
        private var fade = 0f

        private fun a(v: Int) = (v * pw * fade).toInt().coerceIn(0, 255)

        /** הצבע של כפתור (בקשת: כל כפתור בגוון אחר, שזז עם הזמן) */
        private fun colorFor(i: Int, t: Float): Int {
            if (!rainbow) return accent
            val hue = ((i * 37f + t * 40f * sp) % 360f + 360f) % 360f
            return Color.HSVToColor(floatArrayOf(hue, 0.75f, 1f))
        }

        override fun onDraw(canvas: Canvas) {
            postInvalidateOnAnimation()
            fade += (fadeTarget - fade) * 0.2f
            if (fade < 0.01f) fade = 0f
            val list = tiles
            if (list.isEmpty() || fade == 0f) return
            getLocationOnScreen(loc)
            canvas.save()
            canvas.translate(-loc[0].toFloat(), -loc[1].toFloat())
            val t = (SystemClock.uptimeMillis() - start) / 1000f
            if (motion) aurora(canvas, list, t)
            when (style) {
                0 -> list.forEachIndexed { i, x -> softGlow(canvas, x, i, t) }
                1 -> list.forEach { rgb(canvas, it, t) }
                2 -> list.forEachIndexed { i, x -> runner(canvas, x, i, t) }
                3 -> list.forEachIndexed { i, x -> glass(canvas, x, i, t) }
                4 -> circuit(canvas, list, t)
                5 -> list.forEachIndexed { i, x -> wave(canvas, x, i, t) }
                else -> list.forEachIndexed { i, x -> onOnly(canvas, x, i) }
            }
            canvas.restore()
        }

        /** זוהר רך שנושם */
        private fun softGlow(c: Canvas, x: Tile, i: Int, t: Float) {
            val col = colorFor(i, t)
            val breath = 0.55f + 0.45f * sin(t * 2.2f * sp + i * 0.6f)
            for (k in 0..3) {
                stroke.strokeWidth = (2f + k * 3f) * d
                stroke.color = ThemeFx.alpha(col, a(((210 - k * 55) * breath).toInt()))
                c.drawPath(x.ring, stroke)
            }
        }

        /** קשת צבעים שמסתובבת סביב הכפתור */
        private fun rgb(c: Canvas, x: Tile, t: Float) {
            val sh = SweepGradient(x.r.centerX(), x.r.centerY(), rainbowColors, null)
            mx.reset()
            mx.setRotate((t * 120f * sp) % 360f, x.r.centerX(), x.r.centerY())
            sh.setLocalMatrix(mx)
            stroke.shader = sh
            for (k in 0..2) {
                stroke.strokeWidth = (2.5f + k * 3.5f) * d
                stroke.alpha = a(255 - k * 85)
                c.drawPath(x.ring, stroke)
            }
            stroke.shader = null
            stroke.alpha = 255
        }

        /** נקודת אור שרצה סביב הכפתור, עם זנב */
        private fun runner(c: Canvas, x: Tile, i: Int, t: Float) {
            val col = colorFor(i, t)
            stroke.strokeWidth = 1.2f * d
            stroke.color = ThemeFx.alpha(col, a(70))
            c.drawPath(x.ring, stroke)
            val pm = x.pm
            val head = ((t * 0.45f * sp + i * 0.13f) % 1f) * x.len
            val tail = x.len * 0.28f
            for (k in 0..3) {
                seg.reset()
                val from = head - tail * (1f - k * 0.22f)
                segment(pm, x.len, from, head, seg)
                stroke.strokeWidth = (2f + k * 1.6f) * d
                stroke.color = ThemeFx.alpha(col, a(90 + k * 50))
                c.drawPath(seg, stroke)
            }
        }

        /** קטע מהמסגרת, גם כשהוא עובר את נקודת ההתחלה */
        private fun segment(pm: PathMeasure, len: Float, from: Float, to: Float, out: Path) {
            if (from >= 0f) {
                pm.getSegment(from, to, out, true)
            } else {
                pm.getSegment(len + from, len, out, true)
                pm.getSegment(0f, to, out, true)
            }
        }

        /** זכוכית: מילוי שקוף, קצה עליון בהיר, וברק שעובר באלכסון */
        private fun glass(c: Canvas, x: Tile, i: Int, t: Float) {
            val col = colorFor(i, t)
            fill.shader = LinearGradient(
                x.r.left, x.r.top, x.r.left, x.r.bottom,
                ThemeFx.alpha(Color.WHITE, a(70)), ThemeFx.alpha(col, a(40)), Shader.TileMode.CLAMP,
            )
            c.drawPath(x.path, fill)
            fill.shader = null
            c.save()
            c.clipPath(x.path)
            val w = x.r.width() + x.r.height()
            val pos = x.r.left - x.r.height() + ((t * 0.35f * sp + i * 0.09f) % 1.6f) * w
            fill.shader = LinearGradient(
                pos, x.r.top, pos + x.r.height() * 0.8f, x.r.bottom,
                intArrayOf(Color.TRANSPARENT, ThemeFx.alpha(Color.WHITE, a(120)), Color.TRANSPARENT),
                null, Shader.TileMode.CLAMP,
            )
            c.drawRect(x.r, fill)
            fill.shader = null
            c.restore()
            stroke.strokeWidth = 1.4f * d
            stroke.shader = LinearGradient(
                x.r.left, x.r.top, x.r.left, x.r.bottom,
                ThemeFx.alpha(Color.WHITE, a(230)), ThemeFx.alpha(Color.WHITE, a(40)), Shader.TileMode.CLAMP,
            )
            c.drawPath(x.ring, stroke)
            stroke.shader = null
        }

        /** מעגל חשמלי: קווים דקים בין כפתורים שכנים, ופולסים של אור שרצים עליהם */
        private fun circuit(c: Canvas, list: List<Tile>, t: Float) {
            list.forEachIndexed { i, x ->
                val col = colorFor(i, t)
                stroke.strokeWidth = 1.6f * d
                stroke.color = ThemeFx.alpha(col, a(170))
                c.drawPath(x.ring, stroke)
                // השכן הקרוב מימין ומלמטה
                val right = list.filter { it !== x && it.r.left >= x.r.right - 2 && abs(it.r.centerY() - x.r.centerY()) < x.r.height() }
                    .minByOrNull { it.r.left - x.r.right }
                val below = list.filter { it !== x && it.r.top >= x.r.bottom - 2 && abs(it.r.centerX() - x.r.centerX()) < x.r.width() }
                    .minByOrNull { it.r.top - x.r.bottom }
                listOfNotNull(right, below).forEachIndexed { k, o ->
                    val horizontal = o === right
                    val x1 = if (horizontal) x.r.right else x.r.centerX()
                    val y1 = if (horizontal) x.r.centerY() else x.r.bottom
                    val x2 = if (horizontal) o.r.left else o.r.centerX()
                    val y2 = if (horizontal) o.r.centerY() else o.r.top
                    // קו עם "שבירה" באמצע, כמו פס על לוח חשמלי
                    val mxp = (x1 + x2) / 2f
                    val myp = (y1 + y2) / 2f
                    seg.reset()
                    seg.moveTo(x1, y1)
                    if (horizontal) { seg.lineTo(mxp, y1); seg.lineTo(mxp, y2) } else { seg.lineTo(x1, myp); seg.lineTo(x2, myp) }
                    seg.lineTo(x2, y2)
                    stroke.strokeWidth = 1.2f * d
                    stroke.color = ThemeFx.alpha(col, a(110))
                    c.drawPath(seg, stroke)
                    // פולס
                    val f = (t * 0.8f * sp + i * 0.21f + k * 0.5f) % 1f
                    val px = x1 + (x2 - x1) * f
                    val py = y1 + (y2 - y1) * f
                    glow.shader = RadialGradient(px, py, 7 * d, intArrayOf(ThemeFx.alpha(col, a(255)), Color.TRANSPARENT), null, Shader.TileMode.CLAMP)
                    c.drawCircle(px, py, 7 * d, glow)
                    glow.shader = null
                }
            }
        }

        /** גל צבעוני שממלא את תחתית הכפתור */
        private fun wave(c: Canvas, x: Tile, i: Int, t: Float) {
            val col = colorFor(i, t)
            c.save()
            c.clipPath(x.path)
            val level = x.r.bottom - x.r.height() * (0.3f + 0.12f * sin(t * 0.9f * sp + i))
            val amp = min(x.r.height(), 60 * d) * 0.08f
            val wl = max(x.r.width(), 40 * d)
            seg.reset()
            seg.moveTo(x.r.left, x.r.bottom)
            var px = x.r.left
            while (px <= x.r.right + 4) {
                seg.lineTo(px, level + amp * sin((px - x.r.left) / wl * 6.283f + t * 3f * sp))
                px += 4 * d
            }
            seg.lineTo(x.r.right, x.r.bottom)
            seg.close()
            fill.color = ThemeFx.alpha(col, a(110))
            c.drawPath(seg, fill)
            c.restore()
            stroke.strokeWidth = 1.3f * d
            stroke.color = ThemeFx.alpha(col, a(160))
            c.drawPath(x.ring, stroke)
        }

        /** רק הכפתורים הדלוקים זוהרים, הכבויים במסגרת עמומה */
        private fun onOnly(c: Canvas, x: Tile, i: Int) {
            if (x.on) {
                fill.color = ThemeFx.alpha(accent, a(60))
                c.drawPath(x.path, fill)
                for (k in 0..2) {
                    stroke.strokeWidth = (1.5f + k * 2.5f) * d
                    stroke.color = ThemeFx.alpha(accent, a(220 - k * 70))
                    tmp.set(x.r)
                    tmp.inset(-(4 + k * 1.5f) * d, -(4 + k * 1.5f) * d)
                    c.drawRoundRect(tmp, x.rad + (4 + k) * d, x.rad + (4 + k) * d, stroke)
                }
            } else {
                stroke.strokeWidth = 1 * d
                stroke.color = ThemeFx.alpha(Color.WHITE, (50 * fade).toInt())
                c.drawPath(x.ring, stroke)
            }
        }

        /** שלושה כתמי אור שזזים לאט מאחורי הכפתורים */
        private fun aurora(c: Canvas, list: List<Tile>, el: Float) {
            var l = Float.MAX_VALUE
            var t = Float.MAX_VALUE
            var r = 0f
            var b = 0f
            for (x in list) {
                l = min(l, x.r.left); t = min(t, x.r.top); r = max(r, x.r.right); b = max(b, x.r.bottom)
            }
            val pad = 24 * d
            l -= pad; t -= pad; r += pad; b += pad
            val rad = max(r - l, b - t) * 0.45f
            c.save()
            c.clipRect(l, t, r, b)
            for (i in 0..2) {
                val cx = l + (r - l) * (0.5f + 0.4f * sin(el * 0.4f * sp + i * 2.1f))
                val cy = t + (b - t) * (0.5f + 0.4f * cos(el * 0.3f * sp + i * 1.7f))
                glow.shader = RadialGradient(
                    cx, cy, rad,
                    intArrayOf(ThemeFx.alpha(auroraColors[i], a(60)), Color.TRANSPARENT),
                    null, Shader.TileMode.CLAMP,
                )
                c.drawCircle(cx, cy, rad, glow)
            }
            glow.shader = null
            c.restore()
        }
    }
}
