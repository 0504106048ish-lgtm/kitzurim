package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Quick Panel אמיתי דרך QuickStar של סמסונג (Good Lock), כמו ב-AT Theme Studio:
 * קיצורים מכינה תמונות לפי ערכת הנושא, ושירות הנגישות פותח את עריכת הפאנל ולוחץ בשבילך
 * (עריכה ← סגנון הפאנל ← כל חלק ← תמונה ← התמונה החדשה ביותר). אפשר לעצור בכל רגע (נגיעה בכפתור "חזרה").
 * כל שלב נכתב ביומן, וגם מה שהיה על המסך כשמשהו לא נמצא, כדי לתקן לפי הטלפון האמיתי.
 */
object QsStar {
    const val PKG = "com.samsung.android.qstuner"
    const val GOODLOCK = "com.samsung.android.goodlock"

    fun installed(c: Context) = runCatching { c.packageManager.getPackageInfo(PKG, 0); true }.getOrDefault(false)

    /** פותח את Galaxy Store בעמוד של QuickStar (או של Good Lock) */
    fun openStore(c: Context) {
        val tries = listOf(
            "samsungapps://ProductDetail/$PKG",
            "samsungapps://ProductDetail/$GOODLOCK",
            "https://galaxystore.samsung.com/detail/$GOODLOCK",
        )
        for (u in tries) {
            val ok = runCatching {
                c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
            }.getOrDefault(false)
            if (ok) return
        }
    }

    // ---------- התמונות ----------

    /** החלקים של הפאנל שמקבלים תמונה, מה כתוב עליהם (עברית ואנגלית), וגודל התמונה */
    private class Part(val name: String, val labels: List<String>, val w: Int, val h: Int)

    private val parts = listOf(
        Part("כפתורים", listOf("לוח הכפתורים", "לחצנים", "כפתורים", "Button panel", "Buttons", "Tiles"), 600, 600),
        Part("בהירות", listOf("מחוון בהירות", "בהירות", "Brightness slider", "Brightness"), 1000, 240),
        Part("נגן", listOf("נגן מדיה", "נגן", "מדיה", "Media player", "Media"), 1000, 520),
        Part("עוצמת קול", listOf("מחוון עוצמת קול", "עוצמת קול", "Volume slider", "Volume"), 1000, 240),
    )

    /** תמונה לחלק אחד, לפי הסגנון והצבע שבחרת בערכות הנושא */
    fun image(c: Context, part: Int, w: Int, h: Int): Bitmap {
        val accent = ThemePrefs.accent(c)
        val style = ThemePrefs.int(c, ThemePrefs.QS_STYLE, 0)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = RectF(0f, 0f, w.toFloat(), h.toFloat())
        val hsv = FloatArray(3).also { Color.colorToHSV(accent, it) }
        fun hue(dh: Float, s: Float = hsv[1], v: Float = hsv[2]) = Color.HSVToColor(floatArrayOf((hsv[0] + dh + 360f) % 360f, s.coerceIn(0f, 1f), v.coerceIn(0f, 1f)))
        val dark = hue(0f, hsv[1] * 0.9f, 0.16f)
        when (style) {
            // אורות RGB: קשת צבעים
            1 -> {
                p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
                    intArrayOf(0xFFFF3B6B.toInt(), 0xFFFFB13B.toInt(), 0xFF3BFF9E.toInt(), 0xFF3BA7FF.toInt(), 0xFFB43BFF.toInt()), null, Shader.TileMode.CLAMP)
                cv.drawRect(r, p)
                p.shader = null; p.color = 0x55000000; cv.drawRect(r, p)
            }
            // זכוכית: בהיר ושקוף למחצה עם ברק
            3 -> {
                p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(hue(0f, 0.25f, 0.95f), hue(30f, 0.35f, 0.75f)), null, Shader.TileMode.CLAMP)
                cv.drawRect(r, p)
                p.shader = LinearGradient(0f, 0f, 0f, h * 0.5f, intArrayOf(0x66FFFFFF, 0x00FFFFFF), null, Shader.TileMode.CLAMP)
                cv.drawRect(0f, 0f, w.toFloat(), h * 0.5f, p)
            }
            // מעגל חשמלי: כהה עם קווים בצבע
            4 -> {
                p.color = dark; cv.drawRect(r, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = h * 0.012f + 2f; p.color = accent
                val rnd = java.util.Random(part * 31L + 7)
                repeat(14) {
                    val y = rnd.nextFloat() * h; val x1 = rnd.nextFloat() * w * 0.6f; val x2 = x1 + w * (0.15f + rnd.nextFloat() * 0.3f)
                    p.alpha = 90 + rnd.nextInt(120)
                    cv.drawLine(x1, y, x2, y, p); cv.drawLine(x2, y, x2 + h * 0.08f, y + h * 0.08f, p)
                    cv.drawCircle(x1, y, p.strokeWidth * 1.6f, p)
                }
                p.style = Paint.Style.FILL
            }
            // גל: שכבות גלים
            5 -> {
                p.color = dark; cv.drawRect(r, p)
                for (k in 0 until 4) {
                    val path = android.graphics.Path()
                    val base = h * (0.45f + k * 0.14f)
                    path.moveTo(0f, h.toFloat()); path.lineTo(0f, base)
                    var x = 0f
                    while (x <= w) { path.lineTo(x, base + kotlin.math.sin(x / w * 6.28f * 1.5f + k) * h * 0.06f); x += 8f }
                    path.lineTo(w.toFloat(), h.toFloat()); path.close()
                    p.color = hue(k * 12f, hsv[1], 0.35f + k * 0.15f); p.alpha = 150
                    cv.drawPath(path, p)
                }
            }
            // זוהר רך, ניאון רץ, רק הדלוקים: כהה עם זוהר בצבע
            else -> {
                p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), intArrayOf(dark, hue(25f, hsv[1], 0.28f)), null, Shader.TileMode.CLAMP)
                cv.drawRect(r, p)
                p.shader = RadialGradient(w * 0.25f, h * 0.2f, maxOf(w, h) * 0.7f, intArrayOf((accent and 0x00FFFFFF) or 0x88000000.toInt(), 0x00000000), null, Shader.TileMode.CLAMP)
                cv.drawRect(r, p)
                p.shader = RadialGradient(w * 0.85f, h * 0.9f, maxOf(w, h) * 0.5f, intArrayOf((hue(40f) and 0x00FFFFFF) or 0x55000000, 0x00000000), null, Shader.TileMode.CLAMP)
                cv.drawRect(r, p)
                if (style == 2) {
                    p.shader = null; p.style = Paint.Style.STROKE; p.strokeWidth = minOf(w, h) * 0.02f + 2f; p.color = accent
                    val i = p.strokeWidth
                    cv.drawRoundRect(RectF(i, i, w - i, h - i), minOf(w, h) * 0.2f, minOf(w, h) * 0.2f, p)
                    p.style = Paint.Style.FILL
                }
            }
        }
        p.shader = null
        return bmp
    }

    /** שומר בגלריה (תיקייה Pictures/Kitzurim), כך שזו התמונה החדשה ביותר ונמצאת ראשונה בבחירה */
    fun save(c: Context, bmp: Bitmap, name: String): Uri? = runCatching {
        val v = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "kitzurim_qs_${name}_${System.currentTimeMillis()}.png")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Kitzurim")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val uri = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return null
        c.contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (Build.VERSION.SDK_INT >= 29) c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        uri
    }.getOrNull()

    /** שומר את כל התמונות בבת אחת (לבחירה ידנית מהגלריה) */
    fun saveAll(c: Context): Int = parts.mapIndexed { i, pt -> save(c, image(c, i, pt.w, pt.h), "$i") }.count { it != null }

    // ---------- הלחיצות האוטומטיות ----------

    private var running = false
    private var step = 0
    private var partIdx = 0
    private var stepStart = 0L
    private var startedAt = 0L
    private val applied = mutableListOf<String>()
    private val tick = Runnable { runCatching { next() }.onFailure { fail("שגיאה: ${it.message}") } }

    private enum class S { PANEL, EDIT, STYLE, PART, IMAGE, PICK, CONFIRM, SAVE }
    private var state = S.PANEL

    fun running() = running

    /** מתחילים: אם אין QuickStar, פותחים את החנות */
    fun start(c: Context): String? {
        val s = ThemeFx.service ?: return "צריך להדליק את שירות הנגישות של קיצורים"
        if (!installed(c)) { openStore(c); return "צריך להתקין את QuickStar מ-Good Lock (נפתחה החנות)" }
        if (running) return null
        running = true
        state = S.PANEL
        partIdx = 0
        applied.clear()
        startedAt = System.currentTimeMillis()
        stepStart = startedAt
        log(s, "מתחיל להחיל את ערכת הנושא על הפאנל דרך QuickStar")
        ThemeFx.main.post(tick)
        return null
    }

    fun stop() {
        running = false
        ThemeFx.main.removeCallbacks(tick)
    }

    private fun log(c: Context, t: String) = ActivityLog.add(c, "🎨", "Quick Panel: $t")

    private fun go(st: S) { state = st; stepStart = System.currentTimeMillis() }
    private fun waited() = System.currentTimeMillis() - stepStart
    private fun again(ms: Long = 500) { if (running) ThemeFx.main.postDelayed(tick, ms) }

    private fun next() {
        val s = ThemeFx.service ?: return stop()
        if (!running) return
        if (System.currentTimeMillis() - startedAt > 120_000) return fail("לקח יותר מדי זמן")
        when (state) {
            S.PANEL -> {
                s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
                go(S.EDIT); again(900)
            }
            S.EDIT -> {
                if (click(s, listOf("עריכה", "ערוך", "Edit"), exact = true, pkg = QsTheme.SYSUI)) { log(s, "נכנס לעריכה"); go(S.STYLE); again(1000) }
                else if (waited() > 5000) fail("לא מצאתי את כפתור העריכה (העיפרון)")
                else again()
            }
            S.STYLE -> {
                if (click(s, listOf("סגנון הפאנל", "עריכת סגנון הפאנל", "סגנון הלוח", "עיצוב הפאנל", "סגנון", "Edit panel style", "Panel style", "Style"))) {
                    log(s, "נכנס לסגנון הפאנל"); go(S.PART); again(1000)
                } else if (waited() > 5000) fail("לא מצאתי את סגנון הפאנל. צריך להדליק את QuickStar בתוך Good Lock")
                else again()
            }
            S.PART -> {
                if (partIdx >= parts.size) { go(S.SAVE); again(300); return }
                val pt = parts[partIdx]
                if (click(s, pt.labels)) { go(S.IMAGE); again(900) }
                else if (waited() > 3000) { log(s, "לא מצאתי את ${pt.name}, ממשיך"); partIdx++; go(S.PART); again(200) }
                else again()
            }
            S.IMAGE -> {
                val pt = parts[partIdx]
                // התמונה נשמרת עכשיו, כדי שתהיה החדשה ביותר בבחירה
                if (waited() < 600) { save(s, image(s, partIdx, pt.w, pt.h), "$partIdx"); again(700); return }
                if (click(s, listOf("הוספת תמונה", "בחירת תמונה", "תמונה", "גלריה", "Add image", "Select image", "Image", "Gallery", "+"))) { go(S.PICK); again(1300) }
                else if (waited() > 4500) { log(s, "ב${pt.name} לא מצאתי איפה מוסיפים תמונה, ממשיך"); s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); partIdx++; go(S.PART); again(900) }
                else again()
            }
            S.PICK -> {
                if (pickFirst(s)) { go(S.CONFIRM); again(1000) }
                else if (waited() > 6000) { log(s, "לא הצלחתי לבחור את התמונה"); s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); partIdx++; go(S.PART); again(900) }
                else again(600)
            }
            S.CONFIRM -> {
                // חיתוך או אישור אחרי הבחירה (אם יש)
                if (click(s, listOf("סיום", "אישור", "בוצע", "החל", "שמירה", "Done", "OK", "Apply", "Save", "Crop"))) {
                    applied += parts[partIdx].name; partIdx++; go(S.PART); again(1100)
                } else if (waited() > 2500) { applied += parts[partIdx].name; partIdx++; go(S.PART); again(300) }
                else again()
            }
            S.SAVE -> {
                click(s, listOf("סיום", "שמירה", "החל", "Done", "Save", "Apply"))
                stop()
                if (applied.isEmpty()) fail("לא הוחלה אף תמונה", stopFirst = false)
                else {
                    log(s, "הוחל על: ${applied.joinToString(", ")}")
                    Actions.toast(s, "✓ הפאנל עודכן: ${applied.joinToString(", ")}")
                }
            }
        }
    }

    private fun fail(why: String, stopFirst: Boolean = true) {
        val s = ThemeFx.service
        if (stopFirst) stop()
        if (s == null) return
        log(s, "נעצר: $why. על המסך היה: ${visible(s).take(40).joinToString(" | ")}")
        Actions.toast(s, "Quick Panel: $why")
    }

    // ---------- חיפוש על המסך ----------

    private fun roots(s: AccessibilityService): List<AccessibilityNodeInfo> =
        runCatching { s.windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(s.rootInActiveWindow) }

    private fun label(n: AccessibilityNodeInfo) =
        (n.text?.toString()?.trim().orEmpty()).ifEmpty { n.contentDescription?.toString()?.trim().orEmpty() }

    private fun walk(n: AccessibilityNodeInfo?, depth: Int = 0, out: (AccessibilityNodeInfo) -> Boolean): Boolean {
        if (n == null || depth > 40) return false
        if (out(n)) return true
        for (i in 0 until n.childCount) if (walk(n.getChild(i), depth + 1, out)) return true
        return false
    }

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var x: AccessibilityNodeInfo? = n
        var k = 0
        while (x != null && k < 6) { if (x.isClickable && x.isEnabled) return x; x = x.parent; k++ }
        return null
    }

    /** לוחץ על הדבר הראשון שכתוב עליו אחד מהשמות (לפי הסדר: הראשון ברשימה עדיף) */
    private fun click(s: AccessibilityService, names: List<String>, exact: Boolean = false, pkg: String? = null): Boolean {
        val all = mutableListOf<AccessibilityNodeInfo>()
        roots(s).forEach { r ->
            if (pkg != null && r.packageName?.toString() != pkg) return@forEach
            walk(r) { n -> if (n.isVisibleToUser && label(n).isNotEmpty()) all += n; all.size > 3000 }
        }
        for (name in names) {
            val hit = all.firstOrNull { n ->
                val l = label(n)
                if (exact || name.length <= 2) l.equals(name, ignoreCase = true) else l.equals(name, ignoreCase = true) || l.contains(name, ignoreCase = true)
            } ?: continue
            val target = clickable(hit) ?: continue
            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        return false
    }

    /** בבחירת התמונה: לוחץ על התמונה הראשונה ברשת (החדשה ביותר) */
    private fun pickFirst(s: AccessibilityService): Boolean {
        val d = s.resources.displayMetrics.density
        val cands = mutableListOf<Pair<AccessibilityNodeInfo, Rect>>()
        roots(s).forEach { r ->
            val p = r.packageName?.toString().orEmpty()
            if (p == QsTheme.SYSUI || p == s.packageName) return@forEach
            walk(r) { n ->
                val cls = n.className?.toString().orEmpty()
                val l = label(n)
                val photo = cls.endsWith("ImageView") || l.contains("תמונה") || l.contains("Photo", true) || l.contains("Image", true)
                if (photo && n.isVisibleToUser) {
                    val b = Rect().also { n.getBoundsInScreen(it) }
                    if (b.width() > 60 * d && b.height() > 60 * d && b.top > 120 * d) clickable(n)?.let { cands += it to b }
                }
                cands.size > 200
            }
        }
        // השורה העליונה; בעברית הראשונה מימין
        val rtl = s.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val best = cands.sortedWith(compareBy<Pair<AccessibilityNodeInfo, Rect>> { it.second.top / (20 * d).toInt() }
            .thenBy { if (rtl) -it.second.right else it.second.left }).firstOrNull() ?: return false
        return best.first.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** מה כתוב על המסך (בשביל היומן כשמשהו לא נמצא) */
    private fun visible(s: AccessibilityService): List<String> {
        val out = LinkedHashSet<String>()
        roots(s).forEach { r ->
            walk(r) { n ->
                val l = label(n)
                if (l.isNotEmpty() && n.isVisibleToUser && l.length < 40) out += (if (n.isClickable) "[$l]" else l)
                out.size > 80
            }
        }
        return out.toList()
    }
}
