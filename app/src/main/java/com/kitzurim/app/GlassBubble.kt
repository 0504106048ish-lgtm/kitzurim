package com.kitzurim.app

import android.app.Activity
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.core.graphics.drawable.toBitmap
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/**
 * "בועה שמגדילה בצדדים" לווידג'טי הזכוכית: הווידג'ט מצייר בתוכו את החלק של הטפט שנמצא מאחוריו,
 * והקצוות שלו מגדילים ומעקמים אותו, כמו טיפת מים או זכוכית עבה. האמצע נשאר ישר וקצת כהה, כדי שהכתב ייקרא.
 *
 * ווידג'ט לא יודע איפה הוא על המסך. לכן: נגיעה אחת בווידג'ט, והמשגר מוסר לנו בדיוק איפה הוא (sourceBounds).
 * הטפט: הטפט של הטלפון אם אנדרואיד נותן לקרוא אותו, אחרת התמונה שבחרת (אותה תמונה שבטפט).
 */
object GlassBubble {
    private fun sp(c: Context) = c.getSharedPreferences("kitzurim_glass_bubble", Context.MODE_PRIVATE)

    fun on(c: Context) = ThemePrefs.bool(c, ThemePrefs.GLASS_BUBBLE)

    /** הטפט החי של קיצורים פעיל: הוא מצייר את הבועות (זזות עם הדף), והווידג'טים עצמם שקופים */
    fun liveWall(c: Context) = runCatching {
        android.app.WallpaperManager.getInstance(c).wallpaperInfo?.packageName == c.packageName
    }.getOrDefault(false)

    /** הדף של המשגר עכשיו, מהטפט החי (0..1), והקפיצה בין דף לדף. -1 = לא ידוע */
    @Volatile var curOff = -1f
    @Volatile var curStep = 0f

    // ---------- המקום של הנגן בזמן אמת ----------

    /** התיאור של ווידג'ט המוזיקה: לפיו מוצאים אותו במסך הבית */
    const val TAG = "נגן הזכוכית של קיצורים"

    /** המקום של הנגן על המסך עכשיו, או null = לא על המסך (דף אחר, או אפליקציה פתוחה) */
    @Volatile var live: Rect? = null
    /** שירות הנגישות כבר מצא את הנגן לפחות פעם אחת: מעכשיו הבועה הולכת לפיו (ולא לפי הדפים) */
    @Volatile var liveKnown = false
    /** כל הטפטים החיים שמציירים עכשיו (סמסונג יכולה להריץ שניים: מסך הבית ומסך הנעילה) */
    val liveListeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
    private var home: String? = null
    private var svc: android.accessibilityservice.AccessibilityService? = null
    /** הנגן שנמצא: שואלים אותו שוב ושוב איפה הוא (מהיר), במקום לחפש אותו כל פעם מחדש */
    private var node: android.view.accessibility.AccessibilityNodeInfo? = null
    /** הגודל המלא: כשהנגן חצי מחוץ למסך אנדרואיד מוסר רק את החלק שרואים */
    private var fullW = 0
    private var until = 0L
    private var running = false
    private var lastWalk = 0L

    /** שירות הנגישות עלה: מחפשים את הנגן מיד, בלי לחכות לתנועה על המסך */
    fun attach(s: android.accessibilityservice.AccessibilityService) {
        svc = s
        node = null
        poke()
    }

    /** הטפטים שנראים עכשיו: כל עוד יש כזה, בודקים מדי פעם שהנגן לא זז בלי שאמרו לנו */
    val shownWalls = java.util.concurrent.CopyOnWriteArraySet<Any>()

    /**
     * נגעו במסך, משהו זז, או שהטפט נהיה גלוי: עוקבים אחרי הנגן בקצב המסך עד שהוא נעצר.
     * (מסך הבית מודיע על החלפת דף רק אחרי שהיא נגמרת. לכן הנגיעה בטפט היא שמתחילה את המעקב)
     */
    fun poke() {
        val now = android.os.SystemClock.uptimeMillis()
        val fast = running && now < until
        until = now + 600
        if (fast) return
        running = true
        ThemeFx.main.removeCallbacks(tick)
        ThemeFx.main.post(tick)
    }

    private val tick = object : Runnable {
        override fun run() {
            val s = svc
            if (s == null || !on(s) || liveListeners.isEmpty()) { running = false; return }
            val before = live
            runCatching { look(s) }
            val now = android.os.SystemClock.uptimeMillis()
            if (live != before) until = maxOf(until, now + 400)
            when {
                now < until -> ThemeFx.main.postDelayed(this, 16)
                // שקט: בדיקה קלה כמה פעמים בשנייה, רק כשמסך הבית נראה
                shownWalls.isNotEmpty() -> ThemeFx.main.postDelayed(this, 200)
                else -> running = false
            }
        }
    }

    fun onEvent(s: android.accessibilityservice.AccessibilityService, e: android.view.accessibility.AccessibilityEvent) {
        if (liveListeners.isEmpty() || !on(s)) return
        svc = s
        val pkg = e.packageName?.toString()
        // מסך הבית זז, או שחלון נפתח או נסגר. (אירועים מתוך הווידג'ט עצמו באים בשם של קיצורים)
        if (pkg == homeOf(s) || e.eventType == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            e.eventType == android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED) poke()
    }

    internal fun homeOf(c: Context): String? = home ?: runCatching {
        c.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
    }.getOrNull()?.takeIf { it != "android" }?.also { home = it }

    private fun isPlayer(n: android.view.accessibility.AccessibilityNodeInfo) =
        n.contentDescription?.toString() == TAG || n.viewIdResourceName == "com.kitzurim.app:id/gm_root"

    private fun visible(n: android.view.accessibility.AccessibilityNodeInfo, sw: Int, sh: Int): Rect? {
        if (!n.isVisibleToUser) return null
        val r = Rect(); n.getBoundsInScreen(r)
        return r.takeIf { it.width() > 2 && it.height() > 20 && it.right > 0 && it.left < sw && it.bottom > 0 && it.top < sh }
    }

    private fun look(s: android.accessibilityservice.AccessibilityService) {
        val (sw, sh) = screen(s)
        val old = node
        if (old != null) {
            // בדף אחר השאלה נכשלת, אבל זוכרים אותו: ברגע שהדף שלו מתחיל להיכנס למסך הוא שוב עונה
            if (runCatching { old.refresh() }.getOrDefault(false)) visible(old, sw, sh)?.let { set(whole(it, sw)); return }
        }
        // חיפוש מלא: לא בכל פריים
        val now = android.os.SystemClock.uptimeMillis()
        val gap = if (now >= until) 5000 else if (node != null) 300 else 100
        if (now - lastWalk < gap) { if (node != null) set(null); return }
        lastWalk = now
        val h = homeOf(s)
        val roots = runCatching { s.windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(s.rootInActiveWindow) }
            .filter { if (h != null) it.packageName?.toString() == h else it.packageName?.toString() != s.packageName }
        // מסך הבית לא בין החלונות (אפליקציה מעליו): הטפט לא נראה, משאירים כמו שהיה
        if (roots.isEmpty()) { note(s, "מסך הבית לא נמצא (${h ?: "לא ידוע"})"); return }
        // עוברים בעצמנו על מה שיש במסך הבית. (החיפוש המובנה לפי מזהה לא מוצא ווידג'ט של אפליקציה אחרת)
        var seen = 0
        val queue = ArrayDeque(roots)
        while (queue.isNotEmpty() && seen < 1500) {
            val n = queue.removeFirst()
            seen++
            if (isPlayer(n)) {
                val r = visible(n, sw, sh)
                if (r != null) {
                    node = n
                    note(s, "נמצא")
                    set(whole(r, sw))
                    return
                }
                node = n
                continue
            }
            for (i in 0 until n.childCount) runCatching { n.getChild(i) }.getOrNull()?.let { queue.addLast(it) }
        }
        note(s, "לא בדף הזה ($seen פריטים)")
        set(null)
    }

    /** בזמן החלפת דף: משלימים את החלק שמחוץ למסך, כדי שהבועה תחליק החוצה ולא תימעך */
    private fun whole(r: Rect, sw: Int): Rect {
        val cutL = r.left <= 0
        val cutR = r.right >= sw
        if (!cutL && !cutR) fullW = r.width()
        else if (fullW > r.width()) { if (cutR && !cutL) r.right = r.left + fullW else if (cutL && !cutR) r.left = r.right - fullW }
        return r
    }

    private val noted = HashSet<String>()

    /** שורה אחת ביומן הפעילות לכל מצב, כדי שאפשר יהיה לראות מה קורה בטלפון */
    private fun note(c: Context, what: String) {
        if (!noted.add(what.substringBefore(" ("))) return
        runCatching { ActivityLog.add(c, "🫧", "בועה: הנגן במסך הבית - $what") }
    }

    private fun set(r: Rect?) {
        if (r != null) liveKnown = true
        if (r == live) return
        live = r
        liveListeners.forEach { it() }
    }

    /** באיזה דף היה הווידג'ט כשנגעו בו */
    fun page(c: Context, id: Int): Float = sp(c).getFloat("o$id", -1f)

    /** כל המקומות שנשמרו: מספר ווידג'ט -> מקום */
    fun all(c: Context): Map<Int, Rect> = sp(c).all.mapNotNull { (k, v) ->
        if (!k.startsWith("p")) null else k.drop(1).toIntOrNull()?.let { id -> (v as? String)?.let { Rect.unflattenFromString(it) }?.let { id to it } }
    }.toMap()

    fun listen(c: Context, l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) = sp(c).registerOnSharedPreferenceChangeListener(l)
    fun unlisten(c: Context, l: android.content.SharedPreferences.OnSharedPreferenceChangeListener) = sp(c).unregisterOnSharedPreferenceChangeListener(l)

    // ---------- הטפט ----------

    private fun pickedFile(c: Context) = File(c.filesDir, "glass_wall.jpg")

    /** בחרת את תמונת הטפט: שומרים בגודל המסך */
    fun setPicked(c: Context, uri: Uri): Boolean {
        val (sw, sh) = screen(c)
        val b = Wallpapers.decode(c, uri, sw, sh) ?: return false
        pickedFile(c).outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        cache = null
        return true
    }

    fun hasPicked(c: Context) = pickedFile(c).exists()

    /** האם יש לנו טפט לעבוד איתו (בשביל ההסבר בהגדרות) */
    fun canSeeWallpaper(c: Context) = wallpaper(c) != null

    private var cache: Pair<String, Bitmap>? = null
    private var pixels: Pair<Bitmap, IntArray>? = null
    /** הזכוכית האחרונה של כל ווידג׳ט: לא מציירים שוב אם המקום והטפט לא השתנו (למשל כשמתחלף שיר) */
    private val done = HashMap<Int, Pair<String, Bitmap>>()
    private var wallKey = ""

    private fun wallpaper(c: Context): Bitmap? {
        val f = pickedFile(c)
        val key = if (f.exists()) "f${f.lastModified()}" else "sys${runCatching { WallpaperManager.getInstance(c).getWallpaperId(WallpaperManager.FLAG_SYSTEM) }.getOrDefault(0)}"
        wallKey = key
        cache?.let { if (it.first == key) return it.second }
        val b = if (f.exists()) runCatching { android.graphics.BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
        else runCatching { WallpaperManager.getInstance(c).drawable?.let { d -> d.toBitmap(min(d.intrinsicWidth, 1600).coerceAtLeast(1), (d.intrinsicHeight * min(d.intrinsicWidth, 1600).toFloat() / d.intrinsicWidth.coerceAtLeast(1)).toInt().coerceAtLeast(1)) } }.getOrNull()
        if (b != null) cache = key to b
        return b
    }

    private fun screen(c: Context): Pair<Int, Int> {
        val b = runCatching { c.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds }.getOrNull()
        val m = c.resources.displayMetrics
        return (b?.width() ?: m.widthPixels) to (b?.height() ?: m.heightPixels)
    }

    // ---------- איפה הווידג'ט ----------

    fun pos(c: Context, id: Int): Rect? = sp(c).getString("p$id", null)?.let { Rect.unflattenFromString(it) }

    fun savePos(c: Context, id: Int, r: Rect) = sp(c).edit().putString("p$id", r.flattenToString()).putFloat("o$id", curOff).apply()

    fun forget(c: Context, id: Int) = sp(c).edit().remove("p$id").remove("o$id").apply()

    /** נגיעה בווידג'ט: עוברים דרך מסך שקוף קטן שרושם איפה הווידג'ט, ואז פותחים את מה שצריך */
    fun tapIntent(c: Context, id: Int, cls: Class<*>, target: Intent?): android.app.PendingIntent {
        val i = Intent(c, GlassTapActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            .putExtra("id", id)
            .putExtra("cls", cls.name)
            .setData(Uri.parse("kitzurim://glass/$id"))
        if (target != null) i.putExtra("target", target)
        // MUTABLE: אחרת המשגר לא יכול להוסיף את המיקום (sourceBounds)
        val flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT or
            (if (android.os.Build.VERSION.SDK_INT >= 31) android.app.PendingIntent.FLAG_MUTABLE else 0)
        return android.app.PendingIntent.getActivity(c, 5000 + id, i, flags)
    }

    // ---------- הציור ----------

    /** התמונה של הזכוכית לווידג'ט אחד, או null (כבוי, אין טפט, או עוד לא ידוע איפה הווידג'ט) */
    fun render(c: Context, id: Int, radiusDp: Float = 28f): Bitmap? {
        if (!on(c)) return null
        if (liveWall(c)) return null
        val r = pos(c, id) ?: return null
        if (r.width() < 10 || r.height() < 10) return null
        val wall = wallpaper(c) ?: return null
        val (sw, sh) = screen(c)
        val key = "$wallKey|${r.flattenToString()}|$sw x $sh|$radiusDp"
        done[id]?.let { if (it.first == key) return it.second }
        // תמונה קטנה מספיק בשביל ווידג'ט (יש גבול לגודל)
        val q = min(1f, 560f / max(r.width(), r.height()))
        val w = (r.width() * q).toInt().coerceAtLeast(2)
        val h = (r.height() * q).toInt().coerceAtLeast(2)
        // הטפט ממלא את המסך כמו במשגר: מוגדל ומרוכז
        val sc = max(sw.toFloat() / wall.width, sh.toFloat() / wall.height)
        val ox = (wall.width * sc - sw) / 2f
        val oy = (wall.height * sc - sh) / 2f
        val ww = wall.width
        val wh = wall.height
        // רק החלק של הטפט שמסביב לווידג'ט (עם שוליים בשביל המשיכה פנימה)
        val src = pixels?.takeIf { it.first === wall }?.second ?: IntArray(ww * wh).also {
            wall.getPixels(it, 0, ww, 0, 0, ww, wh)
            pixels = wall to it
        }
        val d = c.resources.displayMetrics.density
        val rad = min(radiusDp * d, min(r.width(), r.height()) / 2f)
        val bmp = lens(src, ww, wh, sc, ox, oy, r.left.toFloat(), r.top.toFloat(), r.width().toFloat(), r.height().toFloat(), q, rad, d)
        done[id] = key to bmp
        return bmp
    }

    /**
     * העדשה: החלק של הטפט מתחת למלבן (bx,by,bw,bh במסך), כשבשוליים הוא נמשך פנימה, כלומר מוגדל ומתעקם כמו בטיפת זכוכית.
     * src = הפיקסלים של הטפט (ww x wh). נקודה במסך x נמצאת בטפט ב-(x + ox) / sc. q = כמה פיקסלים לכל פיקסל במסך
     */
    fun lens(src: IntArray, ww: Int, wh: Int, sc: Float, ox: Float, oy: Float, bx: Float, by: Float, bw: Float, bh: Float, q: Float, rad: Float, d: Float): Bitmap {
        val w = (bw * q).toInt().coerceAtLeast(2)
        val h = (bh * q).toInt().coerceAtLeast(2)
        val out = IntArray(w * h)
        val r = RectF(bx, by, bx + bw, by + bh)
        val band = min(r.width(), r.height()) * 0.3f
        val k = 0.32f
        val cx = bx + bw / 2f; val cy = by + bh / 2f
        val hx = bw / 2f - rad; val hy = bh / 2f - rad
        for (y in 0 until h) for (x in 0 until w) {
            val px = bx + (x + 0.5f) / q
            val py = by + (y + 0.5f) / q
            // מרחק מהקצה של המלבן המעוגל, והכיוון החוצה
            val dx = px - cx; val dy = py - cy
            val qx = abs(dx) - hx; val qy = abs(dy) - hy
            val dist: Float; val nx: Float; val ny: Float
            if (qx > 0 && qy > 0) {
                val l = hypot(qx, qy); dist = rad - l; nx = sign(dx) * qx / l; ny = sign(dy) * qy / l
            } else if (qx > qy) { dist = rad - qx; nx = sign(dx); ny = 0f } else { dist = rad - qy; nx = 0f; ny = sign(dy) }
            if (dist < 0) { out[y * w + x] = 0; continue }
            var sx = px; var sy = py; var shine = 0f
            if (dist < band) {
                val t = 1f - dist / band
                val pull = t * t * band * k
                sx = px - nx * pull; sy = py - ny * pull
                shine = t
            }
            val wx = ((sx + ox) / sc).toInt().coerceIn(0, ww - 1)
            val wy = ((sy + oy) / sc).toInt().coerceIn(0, wh - 1)
            val p = src[wy * ww + wx]
            val lift = 0.78f + 0.35f * shine
            val rim = max(0f, shine - 0.75f) * 4f * (0.5f + 0.5f * max(0f, -ny * 0.8f - nx * 0.4f))
            val rr = (Color.red(p) * lift + rim * 120).toInt().coerceAtMost(255)
            val gg = (Color.green(p) * lift + rim * 120).toInt().coerceAtMost(255)
            val bb = (Color.blue(p) * lift + rim * 130).toInt().coerceAtMost(255)
            out[y * w + x] = Color.argb(255, rr, gg, bb)
        }
        val bmp = Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
        // מסגרת דקה ובהירה
        val cv = Canvas(bmp)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 1.3f * d * q; color = 0x8CFFFFFF.toInt() }
        val inset = pen.strokeWidth / 2f
        cv.drawRoundRect(RectF(inset, inset, w - inset, h - inset), rad * q, rad * q, pen)
        return bmp
    }
}

/** מסך שקוף לרגע: רושם איפה הווידג'ט (מהמשגר), מצייר מחדש את הזכוכית, ופותח את מה שהנגיעה אמורה לפתוח */
class GlassTapActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getIntExtra("id", -1)
        val b = intent.sourceBounds
        val first = id >= 0 && GlassBubble.pos(this, id) == null
        if (id >= 0 && b != null && b.width() > 0 && (GlassBubble.pos(this, id) != b || GlassBubble.page(this, id) != GlassBubble.curOff)) {
            GlassBubble.savePos(this, id, b)
            GlassWidgets.refreshAll(applicationContext)
        }
        // הנגיעה הראשונה רק מסדרת את הזכוכית; מהשנייה פותחת
        @Suppress("DEPRECATION")
        val target = intent.getParcelableExtra<Intent>("target")
        if (target != null && !(first && GlassBubble.on(this))) runCatching { startActivity(target.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        else if (first && GlassBubble.on(this)) Actions.toast(this, "✓ הזכוכית סודרה לפי המקום של הווידג׳ט")
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
