package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.app.WallpaperManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.View
import android.view.WindowManager
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * שעון מאחורי הדמות במסך הנעילה.
 * את השעון של המערכת אי אפשר להזיז, אז מכסים את החלק העליון של מסך הנעילה בשכבה:
 * אותה תמונה בדיוק (מסתירה את השעון של המערכת), מעליה שעון של קיצורים, ומעליו הדמות הגזורה מהתמונה.
 * הגזירה נעשית בטלפון עצמו (ML Kit של גוגל). השכבה לא נוגעת בנגיעות: פתיחת הטלפון עובדת כרגיל.
 */
object DepthClock {
    private const val BAND = 0.42f

    private fun bgFile(c: Context) = File(c.filesDir, "depth_bg.jpg")
    private fun fgFile(c: Context) = File(c.filesDir, "depth_fg.png")

    fun ready(c: Context) = bgFile(c).exists() && fgFile(c).exists()

    private val main = Handler(Looper.getMainLooper())

    /** הגודל האמיתי של המסך (כולל שורת המצב והניווט) */
    @Suppress("DEPRECATION")
    private fun realSize(c: Context): Pair<Int, Int> {
        // דרך מנהל המסכים: עובד גם בלי חלון פתוח (מהשירות או מהרקע)
        val disp = c.getSystemService(android.hardware.display.DisplayManager::class.java)
            ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            ?: return c.resources.displayMetrics.let { it.widthPixels to it.heightPixels }
        val dm = android.util.DisplayMetrics()
        disp.getRealMetrics(dm)
        return dm.widthPixels to dm.heightPixels
    }

    // =====================================================================
    //  הכנה: חיתוך לגודל המסך, טפט נעילה, וגזירת הדמות
    // =====================================================================

    fun prepare(c: Context, uri: Uri, done: (ok: Boolean, msg: String) -> Unit) {
        val app = c.applicationContext
        fun finish(ok: Boolean, msg: String) = main.post { done(ok, msg) }
        Thread {
            val (sw, sh) = realSize(app)
            val raw = Wallpapers.decode(app, uri, sw, sh)
            if (raw == null) {
                finish(false, "לא הצלחתי לפתוח את התמונה")
                return@Thread
            }
            // חיתוך מהאמצע בדיוק לגודל המסך, כדי שהטפט והשכבה יתאימו פיקסל בפיקסל
            val bg = try { cropToScreen(raw, sw, sh) } catch (_: OutOfMemoryError) { null }
            if (bg == null) {
                finish(false, "התמונה גדולה מדי")
                return@Thread
            }
            try {
                FileOutputStream(bgFile(app)).use { bg.compress(Bitmap.CompressFormat.JPEG, 94, it) }
                fgFile(app).delete()
            } catch (_: Exception) {
                finish(false, "לא הצלחתי לשמור את התמונה")
                return@Thread
            }
            try {
                WallpaperManager.getInstance(app).setBitmap(bg, null, true, WallpaperManager.FLAG_LOCK)
            } catch (_: Exception) {
                finish(false, "לא הצלחתי לשים את התמונה במסך הנעילה")
                return@Thread
            }
            // גזירת הדמות על תמונה קטנה יותר (מהיר יותר), ואחר כך מגדילים בחזרה לגודל המסך
            val small = scaleDown(bg, 1280)
            val seg = SubjectSegmentation.getClient(
                SubjectSegmenterOptions.Builder().enableForegroundBitmap().build(),
            )
            seg.process(InputImage.fromBitmap(small, 0))
                .addOnSuccessListener { result ->
                    val fg = result.foregroundBitmap
                    if (fg == null) {
                        finish(false, "לא מצאתי דמות בתמונה. נסה תמונה עם אדם, חיה או חפץ ברור")
                    } else {
                        Thread {
                            val ok = runCatching {
                                val full = if (fg.width == sw && fg.height == sh) fg else Bitmap.createScaledBitmap(fg, sw, sh, true)
                                FileOutputStream(fgFile(app)).use { full.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            }.isSuccess
                            if (ok) {
                                main.post { refresh() }
                                finish(true, "✓ מוכן. נעל את הטלפון כדי לראות")
                            } else {
                                finish(false, "לא הצלחתי לשמור את הדמות")
                            }
                        }.start()
                    }
                }
                .addOnFailureListener {
                    finish(false, "הכלי של גוגל לגזירת הדמות עוד יורד לטלפון. נסה שוב בעוד דקה")
                }
                .addOnCompleteListener { runCatching { seg.close() } }
        }.start()
    }

    private fun cropToScreen(b: Bitmap, sw: Int, sh: Int): Bitmap {
        val scale = maxOf(sw / b.width.toFloat(), sh / b.height.toFloat())
        val scaled = Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(sw), (b.height * scale).toInt().coerceAtLeast(sh), true)
        if (scaled != b) b.recycle()
        val x = (scaled.width - sw) / 2
        val y = (scaled.height - sh) / 2
        val out = Bitmap.createBitmap(scaled, x, y, sw, sh)
        if (out != scaled) scaled.recycle()
        return out
    }

    private fun scaleDown(b: Bitmap, max: Int): Bitmap {
        val big = maxOf(b.width, b.height)
        if (big <= max) return b
        val f = max / big.toFloat()
        return Bitmap.createScaledBitmap(b, (b.width * f).toInt(), (b.height * f).toInt(), true)
    }

    // =====================================================================
    //  השכבה במסך הנעילה
    // =====================================================================

    private var service: AccessibilityService? = null
    private var receiver: BroadcastReceiver? = null
    private var view: DepthView? = null
    private var demoUntil = 0L

    fun attach(s: AccessibilityService) {
        detach()
        service = s
        val r = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, i: Intent) {
                when (i.action) {
                    Intent.ACTION_USER_PRESENT, Intent.ACTION_SCREEN_OFF -> { demoUntil = 0L; hide() }
                    else -> refresh()
                }
            }
        }
        receiver = r
        runCatching {
            s.registerReceiver(
                r,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                },
            )
        }
        refresh()
    }

    fun detach() {
        hide()
        service?.let { s -> receiver?.let { runCatching { s.unregisterReceiver(it) } } }
        receiver = null
        service = null
    }

    /** בודק אם להראות עכשיו (אחרי שינוי במתג, או כשהמסך נדלק) */
    fun refresh() {
        val s = service ?: return
        val demo = System.currentTimeMillis() < demoUntil
        val locked = s.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val screenOn = s.getSystemService(PowerManager::class.java)?.isInteractive == true
        val want = ready(s) && (demo || (ThemePrefs.bool(s, ThemePrefs.DEPTH_CLOCK) && locked && screenOn))
        if (want) show(s) else hide()
    }

    /** הדגמה מההגדרות: מראה את השכבה ל-4 שניות גם כשהטלפון פתוח */
    fun demo(): Boolean {
        val s = service ?: return false
        if (!ready(s)) return false
        demoUntil = System.currentTimeMillis() + 4000L
        hide()
        show(s)
        main.postDelayed({ refresh() }, 4100L)
        return true
    }

    private fun show(s: AccessibilityService) {
        if (view != null) return
        val (sw, sh) = realSize(s)
        val band = (sh * BAND).toInt()
        val v = DepthView(s, sw, sh, band)
        if (!v.loaded) return
        val wm = s.getSystemService(WindowManager::class.java) ?: return
        val p = NotchOverlay.params(sw, band, 0, 0, false)
        try {
            wm.addView(v, p)
            view = v
            v.tick()
        } catch (_: Exception) {
            v.release()
        }
    }

    private fun hide() {
        val v = view ?: return
        view = null
        v.stop()
        runCatching { service?.getSystemService(WindowManager::class.java)?.removeView(v) }
        v.release()
    }

    /** הציור: הרקע, השעון, והדמות מעליו */
    @SuppressLint("ViewConstructor")
    private class DepthView(c: Context, private val sw: Int, private val sh: Int, private val band: Int) : View(c) {
        private var bg: Bitmap? = null
        private var fg: Bitmap? = null
        val loaded: Boolean
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = sw * 0.27f
            setShadowLayer(18f, 0f, 4f, 0x66000000)
        }
        private val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            textSize = sw * 0.048f
            setShadowLayer(10f, 0f, 2f, 0x66000000)
        }
        private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        private val dateFmt = SimpleDateFormat("EEEE, d 'ב'MMMM", Locale.forLanguageTag("he"))
        private val h = Handler(Looper.getMainLooper())
        private val ticker = Runnable { tick() }

        init {
            bg = region(File(c.filesDir, "depth_bg.jpg"))
            fg = region(File(c.filesDir, "depth_fg.png"))
            loaded = bg != null && fg != null
        }

        /** רק החלק העליון של התמונה (חוסך זיכרון) */
        @Suppress("DEPRECATION")
        private fun region(f: File): Bitmap? = try {
            val dec: BitmapRegionDecoder? = BitmapRegionDecoder.newInstance(f.absolutePath, false)
            if (dec == null) {
                null
            } else {
                val out = dec.decodeRegion(Rect(0, 0, minOf(sw, dec.width), minOf(band, dec.height)), BitmapFactory.Options())
                dec.recycle()
                out
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }

        /** מצייר מחדש ומתזמן את הדקה הבאה */
        fun tick() {
            invalidate()
            h.removeCallbacks(ticker)
            val now = System.currentTimeMillis()
            h.postDelayed(ticker, 60_000L - now % 60_000L + 50L)
        }

        fun stop() = h.removeCallbacks(ticker)

        fun release() {
            stop()
            bg?.recycle(); bg = null
            fg?.recycle(); fg = null
        }

        override fun onDraw(canvas: Canvas) {
            val b = bg ?: return
            val dst = Rect(0, 0, width, (b.height * width / b.width.toFloat()).toInt())
            canvas.drawBitmap(b, null, dst, paint)
            val now = Date()
            val cx = width / 2f
            val y = sh * 0.18f
            canvas.drawText(timeFmt.format(now), cx, y + timePaint.textSize * 0.35f, timePaint)
            canvas.drawText(dateFmt.format(now), cx, y + timePaint.textSize * 0.35f + datePaint.textSize * 1.6f, datePaint)
            fg?.let { canvas.drawBitmap(it, null, Rect(0, 0, width, (it.height * width / it.width.toFloat()).toInt()), paint) }
        }
    }
}
