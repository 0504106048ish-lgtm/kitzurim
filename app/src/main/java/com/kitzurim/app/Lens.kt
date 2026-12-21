package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.view.Display
import android.view.View
import kotlin.math.min

/**
 * גלולת זכוכית-עדשה: מה שמאחורי הגלולה נראה דרכה, מוגדל, מטושטש, ומתעקם לכיוון הקצוות.
 * אנדרואיד לא נותן לראות "חי" מה שמתחת, אז ברגע שגלולה מופיעה מצלמים פעם אחת את החלק העליון
 * של המסך (דרך שירות הנגישות, מאנדרואיד 11), מקטינים ומטשטשים, ומציירים ממנו את הזכוכית.
 * אין תמונה (טלפון ישן, אפליקציה שחוסמת צילום): הזכוכית הכהה הרגילה
 */
object Lens {
    /** פי כמה התמונה קטנה מהמסך (גם מטשטש, וגם חוסך זיכרון) */
    private const val DS = 4
    /** כמה מוגדל מה שמאחור */
    const val ZOOM = 1.25f

    @Volatile var shot: Bitmap? = null
        private set
    /** כמה פעמים התמונה התחלפה: הציור יודע לחשב מחדש */
    @Volatile var version = 0
        private set
    /** צילום בדרך */
    var busy = false
        private set
    /** מספר הבקשה: צילום שבוטל (הגלולה כבר הופיעה בלעדיו) לא נלקח */
    private var gen = 0

    /** הגלולה הופיעה לפני שהצילום חזר: הוא כבר יכלול אותה, אז לא לוקחים אותו (זכוכית חצי שקופה במקום) */
    fun cancel() {
        if (!busy) return
        gen++
        shot = null
        version++
    }

    /** האם הגלולה תהיה זכוכית (אפשר לכבות: "מסגרת לגלולה" כבויה = שחור רגיל) */
    fun supported() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R

    /**
     * לצלם את מה שמאחור. רק כשאין גלולה על המסך (אחרת היינו מצלמים את הגלולה עצמה);
     * בזמן שגלולה פתוחה ומתחלפת נשארים עם התמונה מהרגע שהיא הופיעה
     */
    fun capture(s: AccessibilityService, pillOnScreen: Boolean, onReady: () -> Unit = {}) {
        if (!supported() || pillOnScreen || busy) return
        busy = true
        val my = ++gen
        runCatching {
            s.takeScreenshot(Display.DEFAULT_DISPLAY, s.mainExecutor, object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(r: AccessibilityService.ScreenshotResult) {
                    busy = false
                    if (my != gen) { runCatching { r.hardwareBuffer.close() }; return }
                    runCatching {
                        val hw = Bitmap.wrapHardwareBuffer(r.hardwareBuffer, r.colorSpace)
                        if (hw != null) {
                            // רק החלק העליון (שם הגלולה והנגן), מוקטן
                            val topH = (hw.height * 0.45f).toInt().coerceAtLeast(1)
                            val sw = hw.copy(Bitmap.Config.ARGB_8888, false)
                            hw.recycle()
                            r.hardwareBuffer.close()
                            val small = Bitmap.createScaledBitmap(
                                Bitmap.createBitmap(sw, 0, 0, sw.width, topH),
                                (sw.width / DS).coerceAtLeast(1), (topH / DS).coerceAtLeast(1), true,
                            ).copy(Bitmap.Config.ARGB_8888, true)
                            sw.recycle()
                            blur(small, 3)
                            shot = small
                            version++
                            onReady()
                        }
                    }
                }
                override fun onFailure(errorCode: Int) {
                    // אפליקציה שחוסמת צילום (בנק וכו'), או צילום מהר מדי: בלי עדשה הפעם
                    busy = false
                    if (my != gen) return
                    if (errorCode != AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT) { shot = null; version++ }
                    onReady()
                }
            })
        }.onFailure { busy = false }
    }

    /** טשטוש מהיר: שני מעברים של ממוצע בקופסה, לרוחב ולגובה */
    private fun blur(b: Bitmap, radius: Int) {
        val w = b.width; val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)
        repeat(2) {
            boxPass(px, tmp, w, h, radius, true)
            boxPass(tmp, px, w, h, radius, false)
        }
        b.setPixels(px, 0, w, 0, 0, w, h)
    }

    private fun boxPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean) {
        val len = if (horizontal) w else h
        val lines = if (horizontal) h else w
        for (l in 0 until lines) {
            var sr = 0; var sg = 0; var sb = 0
            fun at(i: Int): Int {
                val k = i.coerceIn(0, len - 1)
                return if (horizontal) src[l * w + k] else src[k * w + l]
            }
            for (i in -r..r) { val c = at(i); sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255 }
            val n = 2 * r + 1
            for (i in 0 until len) {
                val o = if (horizontal) l * w + i else i * w + l
                dst[o] = (255 shl 24) or ((sr / n) shl 16) or ((sg / n) shl 8) or (sb / n)
                val a = at(i - r); val b = at(i + r + 1)
                sr += ((b shr 16) and 255) - ((a shr 16) and 255)
                sg += ((b shr 8) and 255) - ((a shr 8) and 255)
                sb += (b and 255) - (a and 255)
            }
        }
    }

    // ── הציור ──

    private const val AGSL = """
        uniform shader img;
        uniform float2 size;
        uniform float2 origin;
        uniform float radius;
        uniform float zoom;
        uniform float strength;
        uniform float bevel;
        uniform float ds;
        float sdBox(float2 p, float2 b, float r) {
            float2 q = abs(p) - b + r;
            return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
        }
        half4 main(float2 p) {
            float2 c = size * 0.5;
            float2 rel = p - c;
            float inside = -sdBox(rel, c, radius);
            // ככל שקרובים לקצה, הזכוכית "מושכת" פנימה יותר (כמו עדשה עבה)
            float t = 1.0 - clamp(inside / max(bevel, 1.0), 0.0, 1.0);
            float k = t * t * (3.0 - 2.0 * t);
            float e = 1.0;
            float2 g = float2(sdBox(rel + float2(e, 0.0), c, radius) - sdBox(rel - float2(e, 0.0), c, radius),
                              sdBox(rel + float2(0.0, e), c, radius) - sdBox(rel - float2(0.0, e), c, radius));
            float gl = length(g);
            float2 n = gl > 0.0001 ? g / gl : float2(0.0);
            float2 src = c + rel / zoom - n * k * strength;
            return img.eval((origin + src) / ds);
        }
    """

    /** מצייר את העדשה בתוך המלבן המעוגל. false = אין תמונה, לצייר את הזכוכית הרגילה */
    class Painter(private val d: Float) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val tint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val clip = Path()
        private val loc = IntArray(2)
        private val m = Matrix()
        private var shaderFor: Bitmap? = null
        private var bmpShader: BitmapShader? = null
        private var runtime: Any? = null
        private var lumKey = ""
        /** הרקע מאחור בהיר: זכוכית בהירה וכתב כהה */
        var light = false
            private set

        fun draw(c: Canvas, host: View?, rect: RectF, r: Float): Boolean {
            val b = shot ?: return false
            if (host == null || !host.isAttachedToWindow) return false
            // המיקום של הגלולה בלי ההגדלה שלה (בזמן שהנגן נפתח הוא מוקטן): אחרת הרקע בזכוכית מצויר במקום של
            // הגודל הקטן, נשאר ככה כל הפתיחה, וקופץ למקום הנכון רק אחרי שהנגן נפתח לגמרי
            val parent = host.parent as? View
            if (parent != null) {
                parent.getLocationOnScreen(loc)
                loc[0] += (host.left + host.translationX).toInt()
                loc[1] += (host.top + host.translationY).toInt()
            } else host.getLocationOnScreen(loc)
            val ox = loc[0] + rect.left
            val oy = loc[1] + rect.top
            if (shaderFor !== b) {
                shaderFor = b
                bmpShader = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                    if (Build.VERSION.SDK_INT >= 33) it.filterMode = BitmapShader.FILTER_MODE_LINEAR
                }
                runtime = if (Build.VERSION.SDK_INT >= 33) runCatching {
                    android.graphics.RuntimeShader(AGSL).apply { setInputShader("img", bmpShader!!) }
                }.getOrNull() else null
            }
            val bs = bmpShader ?: return false
            // בהיר או כהה מאחור (לפי הממוצע באזור של הגלולה)
            val key = "${b.generationId}:${ox.toInt() / 8}:${oy.toInt() / 8}:${rect.width().toInt() / 8}:${rect.height().toInt() / 8}"
            if (key != lumKey) { lumKey = key; light = luminance(b, ox, oy, rect.width(), rect.height()) > 0.6f }

            // גלולה קטנה: הגדלה ועיקום מורגשים. כרטיס גדול (הנגן): כמעט בלי הגדלה, ורק פס דק בקצה מתעקם,
            // אחרת כל מה שמאחור נהיה כתם ענק
            // כמו באייפון: האמצע בגודל אמיתי (בלי הגדלה), רק הקצוות מתעקמים
            val zoom = 1f
            val bevel = min(rect.height() / 2f, 14 * d)
            val strength = min(bevel * 0.7f, 12 * d)
            val rt = runtime
            if (Build.VERSION.SDK_INT >= 33 && rt is android.graphics.RuntimeShader) {
                rt.setFloatUniform("size", rect.width(), rect.height())
                rt.setFloatUniform("origin", ox, oy)
                rt.setFloatUniform("radius", r.coerceAtMost(rect.height() / 2f))
                rt.setFloatUniform("zoom", zoom)
                rt.setFloatUniform("strength", strength)
                rt.setFloatUniform("bevel", bevel)
                rt.setFloatUniform("ds", DS.toFloat())
                m.reset(); m.setTranslate(rect.left, rect.top)
                rt.setLocalMatrix(m)
                paint.shader = rt
            } else {
                // אנדרואיד 11-12: רק הגדלה, בלי עיקום בקצוות
                val cx = rect.width() / 2f; val cy = rect.height() / 2f
                m.reset()
                m.setScale(DS * zoom, DS * zoom)
                m.postTranslate(rect.left + cx - (ox + cx) * zoom, rect.top + cy - (oy + cy) * zoom)
                bs.setLocalMatrix(m)
                paint.shader = bs
            }
            clip.reset()
            clip.addRoundRect(rect, r, r, Path.Direction.CW)
            c.save()
            c.clipPath(clip)
            c.drawRect(rect, paint)
            // גוון
            // כמו באייפון: על רקע בהיר זכוכית בהירה (והכתב נהיה כהה), על כהה מעושנת (כתב לבן)
            tint.color = if (light) Color.argb(97, 225, 227, 232) else Color.argb(80, 34, 36, 42)
            c.drawRect(rect, tint)
            c.restore()
            return true
        }

        private fun luminance(b: Bitmap, ox: Float, oy: Float, w: Float, h: Float): Float {
            val x0 = (ox / DS).toInt().coerceIn(0, b.width - 1)
            val y0 = (oy / DS).toInt().coerceIn(0, b.height - 1)
            val x1 = ((ox + w) / DS).toInt().coerceIn(x0 + 1, b.width)
            val y1 = ((oy + h) / DS).toInt().coerceIn(y0 + 1, b.height)
            var sum = 0f; var n = 0
            var y = y0
            while (y < y1) {
                var x = x0
                while (x < x1) {
                    val p = b.getPixel(x, y)
                    sum += (0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)) / 255f
                    n++
                    x += 2
                }
                y += 2
            }
            return if (n == 0) 0f else sum / n
        }
    }
}

/**
 * כמו באייפון: כשהזכוכית בהירה, הכתב הלבן בגלולה נהיה כהה (ובחזרה כשהיא כהה).
 * צבעים אחרים (ירוק, כחול וכו') נשארים. הצבע המקורי נשמר על ה-View כדי לחזור אליו
 */
internal fun lensRecolor(root: android.view.View, light: Boolean, glass: Boolean = light) {
    val key = R.id.lens_orig_color
    fun walk(v: android.view.View) {
        if (v is android.widget.TextView) {
            val orig = (v.getTag(key) as? Int) ?: v.currentTextColor.also { v.setTag(key, it) }
            val want = lensInkFor(orig, light)
            if (v.currentTextColor != want) v.setTextColor(want)
            // על הזכוכית (כמו באייפון) בלי הצל השחור מתחת לכתב, כדי שיהיה חד
            @Suppress("UNCHECKED_CAST")
            val sh = (v.getTag(R.id.lens_orig_shadow) as? Array<Any>)
                ?: arrayOf<Any>(v.shadowRadius, v.shadowDx, v.shadowDy, v.shadowColor).also { v.setTag(R.id.lens_orig_shadow, it) }
            val wantR = if (glass) 0f else sh[0] as Float
            if (v.shadowRadius != wantR) v.setShadowLayer(wantR, sh[1] as Float, sh[2] as Float, sh[3] as Int)
            // צבעים בתוך הטקסט (שם בלבן, הודעה באפור): גם הם
            val t = v.text
            if (t is android.text.Spanned && t.getSpans(0, t.length, android.text.style.ForegroundColorSpan::class.java).isNotEmpty()) {
                val sb = t as? android.text.Spannable ?: android.text.SpannableStringBuilder(t)
                if (lensSpans(sb, light)) { if (sb !== t) v.text = sb else v.invalidate() }
            }
        }
        if (v is LensInk) v.lensInk(light, glass)
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(root)
}

/** View שמצייר כתב או קו בעצמו, ויודע להתחלף לכהה על זכוכית בהירה */
internal interface LensInk { fun lensInk(light: Boolean, glass: Boolean) }

/** לבן (או כמעט) על זכוכית בהירה: כהה. כל צבע אחר נשאר */
internal fun lensInkFor(orig: Int, light: Boolean): Int {
    if (!light) return orig
    val hsv = FloatArray(3)
    Color.colorToHSV(orig, hsv)
    // רק לבן ואפור (בלי צבע). ירוק, כחול וכו' נשארים
    if (hsv[1] > 0.28f || hsv[2] < 0.5f) return orig
    val a = Color.alpha(orig)
    return if (hsv[2] > 0.88f) Color.argb(a, 18, 20, 26) else Color.argb(a, 70, 76, 88)
}

/** צבע בתוך טקסט שהוחלף, עם הצבע המקורי (כדי לחזור אליו) */
internal class LensSpan(val orig: Int, color: Int) : android.text.style.ForegroundColorSpan(color)

/** מחליף את הצבעים בתוך הטקסט. true = משהו השתנה */
internal fun lensSpans(t: android.text.Spannable, light: Boolean): Boolean {
    var changed = false
    for (sp in t.getSpans(0, t.length, android.text.style.ForegroundColorSpan::class.java)) {
        val orig = (sp as? LensSpan)?.orig ?: sp.foregroundColor
        val want = lensInkFor(orig, light)
        if (want == sp.foregroundColor) continue
        val st = t.getSpanStart(sp); val en = t.getSpanEnd(sp); val fl = t.getSpanFlags(sp)
        t.removeSpan(sp)
        t.setSpan(LensSpan(orig, want), st, en, fl)
        changed = true
    }
    return changed
}
