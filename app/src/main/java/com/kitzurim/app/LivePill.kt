package com.kitzurim.app

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.graphics.drawable.toBitmap
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * המקום שמשאירים למצלמה באמצע הגלולות: צמוד ככל האפשר. המלבן שהטלפון נותן לחור גדול בהרבה
 * מהחור שרואים (בערך 60%), אז רק קצת יותר מהחור האמיתי
 */
internal fun holeRoom(hole: Int, d: Float): Int = if (hole <= 0) 0 else (hole * 0.72f + 4 * d).toInt()

/**
 * הגלולה החיה: הטבעת סביב המצלמה נמתחת לצדדים (עם קפיצה קטנה בסוף, כמו גומי)
 * ומראה פרטים: הודעה, שיחה, זמן שיחה, שיר, טעינה.
 * התוכן מחולק לשני צדדים, ובאמצע רווח בדיוק ברוחב החור, כדי ששום דבר לא יוסתר מאחורי המצלמה.
 */
@SuppressLint("StaticFieldLeak")
object LivePill {
    private var window: FrameLayout? = null
    private var pill: LinearLayout? = null
    private var bg: View? = null
    private var body: TextView? = null
    private var extra: View? = null
    private var kind: String? = null
    private var timerText: TextView? = null
    private var collapsedW = 0
    /** הגלולה הבאה נמתחת ישר מהגלולה שעל המסך (בלי להיכנס לחור ולצאת שוב), למשל הקשה על גלולת השיחה */
    private var growNext = false
    /** הגלולה מחכה לצילום של הזכוכית: מה שמראה אותה כשהוא מוכן */
    private var lensReveal: (() -> Unit)? = null

    /** כמה קטן העיגול שיוצא מהחור ונכנס אליו (יחסית לגובה הגלולה): בגודל החור שרואים */
    private var holeScale = 0.4f
    private val main = Handler(Looper.getMainLooper())
    private val autoClose = Runnable {
        when {
            kind == "callmenu" -> collapseMenu()
            // הודעה שהגיעה בזמן שיחה: נבלעת במצלמה, והגלולה של השיחה יוצאת ממנה שוב
            kind == "msg" && msgFromCall && callOngoing() -> backToCall()
            else -> hide()
        }
    }

    // ---------- מעבר בין השיחה להודעה: גלישה מהמצלמה ----------
    /** הגלולה הבאה: התוכן יוצא מתוך המצלמה לשני הצדדים (במקום להופיע במקום) */
    private var camNext = false
    /** ההודעה שמוצגת הגיעה בזמן שיחה: כשהיא נגמרת חוזרים לגלולה של השיחה דרך המצלמה */
    private var msgFromCall = false
    /** באמצע בליעה למצלמה: השעון של השיחה לא מצייר בינתיים */
    private var swapping = false
    private var lastInCallAt = 0L
    private var lastInCallSecs = 0
    private fun callOngoing() = SystemClock.elapsedRealtime() - lastInCallAt < 2500

    /** התוכן שעל המסך (הזמן, השם, הכפתורים) נבלע לתוך המצלמה, ואז then */
    private fun camSwap(then: () -> Unit) {
        val p = pill
        if (p == null || bg == null || window == null) { then(); return }
        main.removeCallbacks(autoClose)
        swapping = true
        val holeX = p.width / 2f
        for (i in 0 until p.childCount) {
            val c = p.getChildAt(i)
            c.animate().cancel()
            c.pivotX = c.width / 2f
            c.pivotY = c.height / 2f
            c.animate().translationX(holeX - (c.left + c.width / 2f)).scaleX(0.2f).scaleY(0.2f).alpha(0f)
                .setStartDelay(0).setDuration(200).setInterpolator(AccelerateInterpolator(1.4f)).start()
        }
        // כרטיס (שליש מסך): מה שמתחת לשורה העליונה עולה ונבלע גם הוא
        extra?.let { e ->
            e.animate().cancel()
            e.pivotX = e.width / 2f; e.pivotY = 0f
            e.animate().scaleX(0.3f).scaleY(0.3f).alpha(0f).setDuration(200).setInterpolator(AccelerateInterpolator(1.4f)).start()
        }
        body?.animate()?.alpha(0f)?.setDuration(150)?.start()
        main.postDelayed({ swapping = false; then() }, 210)
    }

    /** ההודעה נגמרה ועדיין בשיחה: נבלעת במצלמה, הגלולה מתכווצת, והזמן יוצא מהמצלמה */
    private fun backToCall() {
        msgFromCall = false
        camSwap {
            if (kind != "msg") return@camSwap
            kind = null
            camNext = true
            growNext = true
            runCatching { inCall(lastInCallSecs) }
            camNext = false
            growNext = false
            if (kind == null && window != null) hide()
        }
    }

    /** תפריט השיחה נסגר (לבד, בנגיעה מחוץ לו או בהקשה עליו): מתכווץ ישר לגלולה הקטנה, בלי להיכנס לחור */
    private fun collapseMenu() {
        menuOpen = false
        growNext = true
        runCatching { inCall(99) }
        growNext = false
        if (kind == "callmenu") hide()
    }

    /** מפתח ההתראה של השיחה הנכנסת שמוצגת עכשיו */
    var callKey: String? = null
        private set

    // ---------- מה מציגים ----------

    fun showMessage(sender: String, text: String, color: Int, open: PendingIntent?, fromRing: Boolean = false, msg: LastMsg? = null, burst: Boolean = false) {
        val s = NotchOverlay.service ?: return
        // הטלפון הפוך: זוכרים מי כתב, כדי לספר כשמרימים אותו
        if (!fromRing) FaceDown.noteMessage(msg?.sender ?: sender)
        // הקשה על העיגול הדלוק: מראים גם אם הגלולה של הודעות כבויה
        if (!fromRing && (!NotchPrefs.pill(s) || !NotchPrefs.pillMessages(s))) return
        // כרטיס הזכוכית (ערכות נושא) דלוק: הוא מראה את ההודעה, אז הגלולה לא מראה אותה שוב.
        // רק כשהמסך דלוק ופתוח: במסך כבוי או נעול הכרטיס לא מופיע, אז הגלולה כן (אחרת המסך השחור של
        // "הודעה כשהמסך כבוי" נדלק בלי כלום ונכבה מיד, בכל הודעה)
        if (!fromRing && !Aod.active() && ThemePrefs.bool(s, ThemePrefs.GLASS_NOTIF) && ThemeFx.interactive(s) && !ThemeFx.locked(s)) return
        // בזמן שיחה: ההודעה מופיעה מעל הסימן הקטן של השיחה, וכשהיא נסגרת הסימן חוזר. רק בצלצול, בחיוג או כשתפריט השיחה פתוח לא מפריעים
        if (kind == "call" || kind == "dial") return
        // תפריט השיחה פתוח (השתק, נתק, רמקול): ההודעה מחליפה אותו, ואחריה חוזר הסימן הקטן של השיחה
        if (kind == "callmenu") menuOpen = false
        // בזמן שיחה: הזמן (או הכרטיס) נבלע במצלמה, הגלולה נמתחת, וההודעה יוצאת מתוך המצלמה לשני הצדדים.
        // כשההודעה נגמרת: ההפך, והגלולה של השיחה חוזרת
        val fromCall = !fromRing && kind != "msg" && callOngoing()
        if (fromCall) {
            msgFromCall = true
            camSwap {
                camNext = true
                growNext = true
                showMessageNow(sender, text, color, open, fromRing, msg, burst)
                camNext = false
                growNext = false
            }
            return
        }
        if (kind != "msg") msgFromCall = false
        showMessageNow(sender, text, color, open, fromRing, msg, burst)
    }

    private fun showMessageNow(sender: String, text: String, color: Int, open: PendingIntent?, fromRing: Boolean, msg: LastMsg?, burst: Boolean) {
        val s = NotchOverlay.service ?: return
        // עוד הודעה באותה שיחה בזמן שהגלולה שלה פתוחה: רק מתעדכנת במקום, בלי לקפוץ מחדש
        if (burst && kind == "msg" && msg?.key != null && msg.key == shownKey) instantNext = true
        // הצבע של המסגרת: מתוך התמונה של מי ששלח (כל אחד נראה אחרת)
        val photo = msg?.photo
        // בחרת צבע לאפליקציה: המסגרת בצבע הזה (לא לפי התמונה)
        val ownApp = msg?.pkg?.let { NotchPrefs.customColor(s, "app_$it") } != null
        val frame = if (photo != null && NotchPrefs.pillPhotoColor(s) && !ownApp) vivid(photo) ?: color else color
        // שורה אחת בשורת המצב (לא יורדת): מימין לחור השם, ובקצה התמונה (או העיגול עם האות).
        // משמאל לחור ההודעה, שזזה פעם אחת לאט עד הסוף. הקשה פותחת
        // הודעה עם ירידת שורה (למשל טקסט ואחריו קישור): הכל בשורה אחת רצה, בלי שתי שורות זו על זו
        val flat = text.replace(Regex("\\s*[\\r\\n\\u2028\\u2029]+\\s*"), " · ").replace(Regex("\\s{2,}"), " ").trim()
        val marquee = msgRow(sender.replace(Regex("\\s+"), " ").trim(), flat, frame, open, photo, msg?.thumb, msg?.pkg)
        instantNext = false
        // הודעה חדשה (לא עוד אחת באותו רצף): הקצוות של המסך זוהרים לרגע
        if (!fromRing && !burst && kind == "msg" && NotchPrefs.edgeGlow(s)) edgeGlow(frame)
        // זוכרים איזו התראה מוצגת: אם היא נמחקת (קראת, ענית), הגלולה נסגרת מיד
        if (kind == "msg") shownKey = msg?.key
        marquee?.let { closeAfterMarquee(it) }
    }

    /** גלולת ההודעה בשורה אחת. מחזירה את הטקסט שזז (כדי לדעת מתי לסגור) */
    private fun msgRow(sender: String, text: String, color: Int, open: PendingIntent?, photo: Bitmap? = null, thumb: Bitmap? = null, pkg: String? = null): MarqueeText? {
        // הודעה קצרה שנכנסת בצד אחד: מחולקת לשניים, השם (והעיגול עם האות) מימין לחור וההודעה משמאל
        val s = NotchOverlay.service ?: return null
        val d = s.resources.displayMetrics.density
        val msgText = text.replace('\n', ' ').trim()
        val c = NotchOverlay.cutout(s)
        val hole = max(c.width(), c.height())
        val maxSide = (s.resources.displayMetrics.widthPixels - 2 * NotchPrefs.pillMargin(s) * d - holeRoom(hole, d) - 2 * 12 * d) / 2 - 10 * d
        val paint = android.text.TextPaint().apply { textSize = 12.5f * s.resources.displayMetrics.scaledDensity }
        // "דני: ההודעה" כשורה אחת: מתחלקת בין מילים לשני צידי החור באופן מאוזן (בלי חצי ריק),
        // ואם היא ארוכה מדי לשני הצדדים, זזה פעם אחת עד הסוף. העיגול עם האות בקצה הימני
        val line = android.text.SpannableStringBuilder().apply {
            append(sender.trim())
            setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.ForegroundColorSpan(Color.WHITE), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(":  ")
            append(text.replace('\n', ' ').trim())
        }
        show("msg", 300, color, 3000, onTap = { launch(open) }, long = line, longColor = Color.rgb(210, 216, 228), lead = sender.trim(), longBody = text) { ctx, _, right ->
            // תמונה שנשלחה: קטנה, ליד התמונה של השולח
            if (thumb != null) right.addView(thumbView(ctx, thumb))
            // התמונה (או העיגול עם האות), ובפינה שלה הסמל המקורי של האפליקציה (וואטסאפ, טלגרם...), כמו בסמסונג
            right.addView(withAppBadge(ctx, if (photo != null) avatar(ctx, photo) else letter(ctx, sender, color), pkg))
        }
        return null
    }


    /** סמלי אפליקציות קטנים (שומרים כדי לא לטעון כל פעם) */
    private val appIcons = HashMap<String, Bitmap?>()

    /** הלוגו של אפליקציית המוזיקה שמנגנת (כשלשיר אין תמונה) */
    private fun appLogo(ctx: Context, pkg: String?, px: Int): Bitmap? = pkg?.let { p ->
        appIcons.getOrPut("$p@$px") {
            runCatching { ctx.packageManager.getApplicationIcon(p).toBitmap(px, px) }.getOrNull()
        }
    }

    /** תמונת השיר מהנגן, רק אם היא תמונה אמיתית */
    private fun mdArt(md: MediaMetadata?): Bitmap? =
        realArt(md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART))

    /** כבר בדקנו את התמונה הזו (בודקים כל תמונה פעם אחת) */
    private val artCheck = java.util.WeakHashMap<Bitmap, Boolean>()

    /**
     * תמונת שיר אמיתית, או null: יש אפליקציות ששולחות במקום תמונה ריבוע אפור או סמל כללי של תו.
     * אז מראים את הלוגו של האפליקציה. סימן: כמעט בלי צבע וכמעט בלי שינוי בהירות
     */
    private fun realArt(b: Bitmap?): Bitmap? {
        if (b == null || b.isRecycled) return null
        val ok = artCheck.getOrPut(b) {
            runCatching {
                val src = if (b.config == Bitmap.Config.HARDWARE) b.copy(Bitmap.Config.ARGB_8888, false) else b
                val sm = Bitmap.createScaledBitmap(src, 12, 12, true)
                val hsv = FloatArray(3)
                var sum = 0f; var sum2 = 0f; var color = 0f
                for (y in 0 until 12) for (x in 0 until 12) {
                    Color.colorToHSV(sm.getPixel(x, y), hsv)
                    sum += hsv[2]; sum2 += hsv[2] * hsv[2]
                    color = max(color, hsv[1] * hsv[2])
                }
                if (sm !== src) sm.recycle()
                if (src !== b) src.recycle()
                val mean = sum / 144f
                val sd = kotlin.math.sqrt(max(0f, sum2 / 144f - mean * mean))
                color > 0.15f || sd > 0.2f
            }.getOrDefault(true)
        }
        return if (ok) b else null
    }

    /** האפליקציה שמנגנת עכשיו (בשביל הלוגו), גם כשהנגן לא במצב "מנגן" ברגע הזה */
    private fun musicPkg(s: Context, c: MediaController?): String? = c?.packageName ?: runCatching {
        s.getSystemService(android.media.session.MediaSessionManager::class.java)
            ?.getActiveSessions(android.content.ComponentName(s, ReplyListener::class.java))
            ?.firstOrNull()?.packageName
    }.getOrNull()

    /**
     * התמונה של מי ששלח, ובפינה התחתונה עיגול קטן עם הסמל המקורי של האפליקציה (הלוגו של וואטסאפ, של טלגרם...),
     * כדי לדעת מאיפה ההודעה. אם אין סמל: רק התמונה
     */
    private fun withAppBadge(ctx: Context, face: View, pkg: String?): View {
        val d = ctx.resources.displayMetrics.density
        val icon = pkg?.let { p ->
            appIcons.getOrPut(p) {
                runCatching { ctx.packageManager.getApplicationIcon(p).toBitmap((32 * d).toInt(), (32 * d).toInt()) }.getOrNull()
            }
        } ?: return face
        val size = (22 * d).toInt()
        val badge = (11 * d).toInt()
        return FrameLayout(ctx).apply {
            // קצת מקום מסביב, כדי שהסמל יוכל לבלוט מהפינה של התמונה
            layoutParams = LinearLayout.LayoutParams(size + (3 * d).toInt(), size + (3 * d).toInt())
            addView(face, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.END))
            addView(
                ImageView(ctx).apply {
                    setImageBitmap(icon)
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    // טבעת שחורה דקה מסביב, שהסמל לא יתמזג עם התמונה
                    background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.BLACK) }
                    val ring = (1.2f * d).toInt().coerceAtLeast(1)
                    setPadding(ring, ring, ring, ring)
                    clipToOutline = true
                    outlineProvider = object : android.view.ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) = o.setOval(0, 0, v.width, v.height)
                    }
                },
                FrameLayout.LayoutParams(badge, badge, Gravity.BOTTOM or Gravity.START),
            )
        }
    }
    /** תמונת הפרופיל העגולה של מי ששלח, במקום העיגול עם האות */
    private fun avatar(ctx: Context, photo: Bitmap): ImageView {
        val d = ctx.resources.displayMetrics.density
        return ImageView(ctx).apply {
            setImageBitmap(photo)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) = o.setOval(0, 0, v.width, v.height)
            }
            layoutParams = LinearLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt())
        }
    }

    /** תמונה קטנה ממה שנשלח בהודעה, בפינות מעוגלות */
    private fun thumbView(ctx: Context, pic: Bitmap): ImageView {
        val d = ctx.resources.displayMetrics.density
        return ImageView(ctx).apply {
            setImageBitmap(pic)
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) = o.setRoundRect(0, 0, v.width, v.height, 5 * d)
            }
            layoutParams = LinearLayout.LayoutParams((28 * d).toInt(), (20 * d).toInt()).apply { marginEnd = (5 * d).toInt() }
        }
    }

    /** הצבע החזק בתמונה (לא אפור, לא כהה מדי ולא לבן), בשביל המסגרת של הגלולה */
    private fun vivid(b: Bitmap): Int? {
        val hsv = FloatArray(3)
        var best: Int? = null
        var score = 0f
        val step = (kotlin.math.min(b.width, b.height) / 12).coerceAtLeast(1)
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val p = b.getPixel(x, y)
                Color.colorToHSV(p, hsv)
                val sc = hsv[1] * (if (hsv[2] < 0.35f) 0f else hsv[2])
                if (Color.alpha(p) > 200 && sc > score) { score = sc; best = p }
                x += step
            }
            y += step
        }
        if (best == null || score < 0.25f) return null
        // בהיר מספיק כדי שיראו אותו על השחור
        Color.colorToHSV(best, hsv)
        hsv[1] = hsv[1].coerceAtMost(0.85f)
        hsv[2] = hsv[2].coerceAtLeast(0.8f)
        return Color.HSVToColor(hsv)
    }

    /** הגלולה נסגרת רק אחרי שהטקסט סיים לזוז, ועוד רגע לקרוא את הסוף */
    private fun closeAfterMarquee(m: MarqueeText) {
        m.post {
            if (kind != "msg") return@post
            main.removeCallbacks(autoClose)
            main.postDelayed(autoClose, max(3000L, m.durationMs(m.width) + 1000L).coerceAtMost(7000L))
        }
    }

    private var shownKey: String? = null

    /** התראה נמחקה: אם הגלולה מראה אותה עכשיו, נסגרת מיד ולא מחכה עד הסוף */
    fun notificationGone(key: String) {
        if (key == shownKey && kind == "msg") hide()
    }

    /** אותו צבע, קצת יותר בהיר (בשביל ברק בכפתור זכוכית) */
    private fun lighter(c: Int) = Color.rgb(
        Color.red(c) + (255 - Color.red(c)) / 4,
        Color.green(c) + (255 - Color.green(c)) / 4,
        Color.blue(c) + (255 - Color.blue(c)) / 4,
    )

    /** כפתור דלוק (השתקה, רמקול): לבן מלא וסמל כהה. כבוי: זכוכית שקופה וסמל לבן */
    private fun setBtnOn(v: ImageView, on: Boolean) {
        val d = v.resources.displayMetrics.density
        v.background = GradientDrawable().apply {
            cornerRadius = 14 * d
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            if (on) {
                colors = intArrayOf(Color.WHITE, Color.rgb(225, 230, 238))
            } else {
                colors = intArrayOf(Color.argb(70, 255, 255, 255), Color.argb(30, 255, 255, 255))
                setStroke((0.8f * d).toInt().coerceAtLeast(1), Color.argb(90, 255, 255, 255))
            }
        }
        v.imageTintList = ColorStateList.valueOf(if (on) Color.rgb(10, 12, 16) else Color.WHITE)
    }

    /** כפתור עגול קטן לשורה הדקה */
    private fun thinBtn(ctx: Context, icon: Int, bg: Int, wide: Boolean = false, onClick: () -> Unit): ImageView {
        val d = ctx.resources.displayMetrics.density
        // סמל בקו דק (לא אימוג'י), בעיגול קטן; קטנים מספיק כדי ששלושה ייכנסו בצד אחד של הגלולה
        return ImageView(ctx).apply {
            setImageResource(icon)
            scaleType = ImageView.ScaleType.FIT_CENTER
            val pad = (6 * d).toInt()
            setPadding(pad, pad, pad, pad)
            // כפתור זכוכית: אפור כהה הופך ללבן שקוף עם מסגרת בהירה; כפתור צבעוני (נתק, ענה) נשאר בצבע שלו עם ברק
            background = GradientDrawable().apply {
                cornerRadius = 14 * d
                orientation = GradientDrawable.Orientation.TOP_BOTTOM
                if (bg == Color.rgb(42, 47, 58)) {
                    colors = intArrayOf(Color.argb(70, 255, 255, 255), Color.argb(30, 255, 255, 255))
                    setStroke((0.8f * d).toInt().coerceAtLeast(1), Color.argb(90, 255, 255, 255))
                } else {
                    colors = intArrayOf(lighter(bg), bg)
                    setStroke((0.8f * d).toInt().coerceAtLeast(1), Color.argb(70, 255, 255, 255))
                }
            }
            // גדול מספיק כדי לראות את הסמל וללחוץ בנוחות (הגלולה עם הכפתורים גבוהה יותר בשביל זה)
            layoutParams = LinearLayout.LayoutParams(((if (wide) 40 else 32) * d).toInt(), (30 * d).toInt()).apply {
                marginStart = (2 * d).toInt()
                marginEnd = (2 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    /** שם מודגש, ומתחתיו שורה קטנה (סטטוס או ההודעה) */
    private fun twoLines(ctx: Context, top: String, bottom: String, bottomColor: Int) = LinearLayout(ctx).apply {
        // שורה אחת (הגלולה צרה): מימין השם, ומשמאלו הסטטוס
        orientation = LinearLayout.HORIZONTAL
        layoutDirection = View.LAYOUT_DIRECTION_RTL
        gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
        // הרוחב נקבע ב-fit לפי המקום שבאמת יש בצד (מקצר עם "…")
        addView(label(ctx, top, 12.5f, Color.WHITE, bold = true).apply { gravity = Gravity.RIGHT },
            LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.RIGHT })
        addView(label(ctx, "  " + bottom.replace('\n', ' '), 11.5f, bottomColor).apply { gravity = Gravity.RIGHT },
            LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.RIGHT })
    }

    /** מה שצריך כדי לפתוח שוב את כרטיס השיחה (אחרי שהתקפל לגלולה הקטנה) */
    private var ringArgs: (() -> Unit)? = null
    /** נגיעה מחוץ לגלולה: במקום לסגור, עושים את זה (בשיחה נכנסת: מתקפלים לקטנה) */
    private var onOutside: (() -> Unit)? = null
    private val foldCall = Runnable { if (kind == "call" && callExpanded) callCompact?.invoke() }
    private var callExpanded = false
    private var callCompact: (() -> Unit)? = null
    /** החלקה למעלה על כרטיס השיחה הנכנסת (של קיצורים): מכווצת לעיגול סביב המצלמה. null = אי אפשר להחליק */
    private var callSwipe: (() -> Unit)? = null

    /**
     * שיחה נכנסת: הגלולה יוצאת מהמצלמה ונפתחת לכרטיס בצבעים של המתקשר (מהתמונה שלו): תמונה, שם, דחה וענה.
     * אחרי 5 שניות, או בנגיעה במסך, הכרטיס מתקפל לשורה הקטנה (השם, דחה וענה) והטלפון ממשיך לצלצל.
     * הקשה על השורה הקטנה פותחת את הכרטיס שוב.
     */
    fun showCall(
        key: String, name: String, decline: PendingIntent?, answer: PendingIntent?, photo: Bitmap? = null,
        expanded: Boolean = true, force: Boolean = false, onBlock: (() -> Unit)? = null,
        /** שיחה של קיצורים כשאתה במסך אחר: שורה קטנה (מספר / "לא שמור"), ההודעה האחרונה שלו, והאם התמונה מוואטסאפ */
        sub: String? = null, lastMsg: String? = null, waPhoto: Boolean = false,
        /** המספר, בשורה של השם (null = אין שם, והמספר כבר כתוב במקומו) */
        number: String? = null,
    ) {
        // אותה שיחה שכבר מוצגת (ההתראה התעדכנה): לא פותחים שוב את הכרטיס אחרי שהתקפל
        if (expanded && !force && kind == "call" && callKey == key) return
        if (expanded && callKey != key) FaceDown.noteCall(key, name)
        val s = NotchOverlay.service ?: return
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillCalls(s))) return
        callKey = key
        main.removeCallbacks(foldCall)
        // התמונה: מההתראה, ואם זו שיחה של קיצורים עצמה, מאנשי הקשר (או מוואטסאפ)
        val pic = photo ?: runCatching { Calls.main()?.let { Calls.photo(s, it) } }.getOrNull()
        val cols = artColors(pic) ?: songColors(name)
        val blue = NotchPrefs.tint(NotchOverlay.service, "call", Color.rgb(79, 179, 255))
        val green = Color.rgb(34, 197, 94)
        val red = Color.rgb(229, 72, 77)
        callExpanded = expanded
        callCompact = { instantNext = true; showCall(key, name, decline, answer, pic, expanded = false, onBlock = onBlock, sub = sub, lastMsg = lastMsg, waPhoto = waPhoto, number = number) }
        ringArgs = { showCall(key, name, decline, answer, pic, expanded = true, force = true, onBlock = onBlock, sub = sub, lastMsg = lastMsg, waPhoto = waPhoto, number = number) }
        fun doAnswer() {
            runCatching { answer?.send() }
            onOutside = null
            callSwipe = null
            if (key == Calls.RING_KEY) answeredInPill() else hide()
        }
        fun doDecline() { runCatching { decline?.send() }; onOutside = null; callSwipe = null; hide() }
        // שיחה של קיצורים כשאתה במסך אחר: כרטיס גדול שנשאר (לא מתקפל לבד), מסגרת ירוקה מהבהבת,
        // החלקה למעלה מכווצת לעיגול קטן סביב המצלמה (הטלפון ממשיך לצלצל), הקשה עליו פותחת שוב
        val own = key == Calls.RING_KEY
        val ringGreen = Color.rgb(42, 212, 154)
        callSwipe = if (own && expanded) ({ callCompact?.invoke(); Unit }) else null
        if (!expanded && own) {
            onOutside = null
            show("call", 320, ringGreen, null, onTap = { ringArgs?.invoke() }) { ctx, _, right ->
                right.addView(withAppBadge(ctx, if (pic != null) avatar(ctx, pic) else letter(ctx, name, cols.first), null))
            }
            blinkRing(ringGreen)
            return
        }
        if (!expanded) {
            // גלולה עם השם שמהבהבת (מסגרת ירוקה שנדלקת ונכבית), כדי שתשים לב לשיחה.
            // הקשה עליה פותחת למעלה את כרטיס השיחה (תמונה, שם, ענה ודחה), והאפליקציה שהיית בה נשארת מתחת
            onOutside = null
            show("call", 320, ringGreen, null, onTap = { ringArgs?.invoke() }) { ctx, left, right ->
                left.addView(label(ctx, "שיחה נכנסת", 11.5f, Color.argb(200, 255, 255, 255)))
                right.addView(label(ctx, "📞 $name", 12.5f, Color.WHITE, bold = true))
            }
            blinkRing(ringGreen)
            return
        }
        // הכרטיס: מתחת לשורה של השם, שני כפתורים גדולים בצורת גלולה (דחה / ענה) עם סמל ומילה
        val ctx0: Context = s
        val d = ctx0.resources.displayMetrics.density
        fun bigBtn(icon: Int, text: String, bg: Int, pulse: Boolean, onClick: () -> Unit) = LinearLayout(ctx0).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            background = GradientDrawable().apply { cornerRadius = 18 * d; setColor(bg) }
            setPadding(0, (7 * d).toInt(), 0, (7 * d).toInt())
            addView(ImageView(ctx0).apply { setImageResource(icon); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams((17 * d).toInt(), (17 * d).toInt()))
            addView(label(ctx0, "  $text", 13f, Color.WHITE, bold = true))
            setOnClickListener { onClick() }
            if (pulse) {
                // ענה: פועם קלות, כמו טלפון שמצלצל
                ValueAnimator.ofFloat(1f, 1.05f).apply {
                    duration = 650; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE
                    addUpdateListener { v ->
                        if (!isAttachedToWindow && v.currentPlayTime > 1500) { v.cancel(); return@addUpdateListener }
                        val f = v.animatedValue as Float; scaleX = f; scaleY = f
                    }
                    start()
                }
            }
        }
        val card = LinearLayout(ctx0).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (2 * d).toInt())
            addView(bigBtn(R.drawable.ic_c_phone, "ענה", green, true) { doAnswer() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (4 * d).toInt() })
            addView(bigBtn(R.drawable.ic_c_close, "דחה", red, false) { doDecline() }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (8 * d).toInt() })
            // שיחת וואטסאפ כשהחסימה דלוקה: "חסום" בשקט (מעכשיו הוא לא יצלצל, ואצלו ימשיך לצלצל כאילו לא ענית)
            if (onBlock != null) addView(bigBtn(R.drawable.ic_c_close, "חסום", Color.rgb(60, 64, 76), false) { onBlock(); onOutside = null; hide() }, LinearLayout.LayoutParams(0, -2, 0.8f).apply { marginStart = (8 * d).toInt() })
        }
        // "מי מתקשר?": השם גדול בשורה משלו מתחת למצלמה, ההודעה האחרונה שלו (בירוק), ואז הכפתורים
        val extraView: View = if (own) LinearLayout(ctx0).apply {
            orientation = LinearLayout.VERTICAL
            // שורה אחת: השם מימין, והמספר משמאל במסגרת דקה ומעוגלת
            addView(nameRow(ctx0, name, number), LinearLayout.LayoutParams(-1, -2))
            if (!lastMsg.isNullOrBlank()) addView(label(ctx0, "💬 $lastMsg", 11.5f, Color.rgb(143, 240, 204)).apply {
                textDirection = View.TEXT_DIRECTION_RTL
                gravity = Gravity.RIGHT
                setSingleLine(true)
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding((14 * d).toInt(), 0, (14 * d).toInt(), (4 * d).toInt())
            }, LinearLayout.LayoutParams(-1, -2))
            addView(card, LinearLayout.LayoutParams(-1, -2))
        } else card
        // נגיעה במסך מחוץ לכרטיס: מתקפל לשורה הקטנה (הטלפון ממשיך לצלצל).
        // בשיחה של קיצורים במסך אחר: לא, אתה ממשיך לעבוד מתחת, ומכווצים בהחלקה למעלה
        onOutside = if (own) null else ({ callCompact?.invoke(); Unit })
        show("call", 320, if (own) ringGreen else cols.first, null, onTap = null, extra = extraView) { ctx, left, right ->
            left.addView(label(ctx, if (own) sub ?: "שיחה נכנסת" else "שיחה נכנסת", 11.5f, Color.argb(200, 255, 255, 255)))
            right.addView(withAppBadge(ctx, if (pic != null) avatar(ctx, pic) else letter(ctx, name, cols.first), if (own && waPhoto) "com.whatsapp" else null))
            // (בשיחה של קיצורים השם גדול בשורה משלו מתחת, אז כאן רק התמונה)
            if (!own) right.addView(label(ctx, name, 13f, Color.WHITE, bold = true).apply { setPadding((6 * d).toInt(), 0, 0, 0) }, 0)
        }
        // הצבעים של המתקשר: הילה בתוך הכרטיס ומסגרת בצבע שלו
        (bg?.background as? GlassDrawable)?.let { g ->
            g.glowA = cols.first
            g.glowB = cols.second
            g.setStroke((1.5f * d).toInt(), if (own) ringGreen else cols.first)
            g.invalidateSelf()
        }
        // שיחה של קיצורים במסך אחר: אחרי 10 שניות מתכווצת לעיגול סביב המצלמה (ממשיכה לצלצל). אחרת אחרי 5
        if (own) blinkRing(ringGreen)
        main.postDelayed(foldCall, if (own) 10_000L else 5000L)
    }

    /**
     * השם (22) והמספר (18) בשורה אחת. שם ארוך: שניהם קטנים יחד, רק כמה שצריך, עד ששניהם נכנסים עם רווח ביניהם.
     * יש גבול תחתון (שם 15), כדי שיישאר קריא: רק שם ארוך מאוד עוד נחתך ב"…"
     */
    private fun nameRow(ctx: Context, name: String, number: String?, numColor: Int = Color.WHITE, onNum: (TextView) -> Unit = {}): View {
        val d = ctx.resources.displayMetrics.density
        val nameV = label(ctx, name, 22f, Color.WHITE, bold = true).apply {
            nameText = this
            textDirection = View.TEXT_DIRECTION_RTL
            gravity = Gravity.RIGHT
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, 0, 0, 0)
        }
        val numV = if (number.isNullOrBlank()) null else label(ctx, number, 18f, numColor, bold = true).apply {
            textDirection = View.TEXT_DIRECTION_LTR
            setSingleLine(true)
            background = GradientDrawable().apply {
                cornerRadius = 14 * d
                setColor(Color.argb(26, 255, 255, 255))
                setStroke(d.toInt().coerceAtLeast(1), Color.argb(140, 255, 255, 255))
            }
            setPadding((10 * d).toInt(), (2 * d).toInt(), (10 * d).toInt(), (2 * d).toInt())
        }
        numV?.let(onNum)
        val gap = (12 * d).toInt()
        return object : LinearLayout(ctx) {
            private var fitted = -1
            // "מחייג…" מתחלף בזמן השיחה: מתאימים שוב כשהאורך משתנה
            private var fittedLen = -1
            override fun onMeasure(w: Int, h: Int) {
                val room = MeasureSpec.getSize(w) - paddingLeft - paddingRight
                val len = numV?.text?.length ?: 0
                if (room > 0 && (room != fitted || len != fittedLen)) {
                    fitted = room
                    fittedLen = len
                    var k = 1f
                    while (true) {
                        nameV.setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f * k)
                        numV?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f * k)
                        val used = nameV.paint.measureText(name) + 2 * d +
                            (numV?.let { it.paint.measureText(it.text.toString()) + it.paddingLeft + it.paddingRight + gap } ?: 0f)
                        if (used <= room || k <= 0.69f) break
                        k -= 0.02f
                    }
                }
                super.onMeasure(w, h)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((14 * d).toInt(), 0, (14 * d).toInt(), (4 * d).toInt())
            addView(nameV, LinearLayout.LayoutParams(0, -2, 1f))
            if (numV != null) addView(numV, LinearLayout.LayoutParams(-2, -2).apply { marginStart = gap })
        }
    }

    /** המסגרת של גלולת השיחה הנכנסת מהבהבת, עד שהגלולה מתחלפת (ענית, דחית, נפתח הכרטיס) */
    private fun blinkRing(color: Int) {
        val v = bg ?: return
        val g = v.background as? GlassDrawable ?: return
        val d = v.resources.displayMetrics.density
        ValueAnimator.ofFloat(1f, 0.15f).apply {
            duration = 550
            repeatMode = ValueAnimator.REVERSE
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { a ->
                if (bg !== v || kind != "call") { a.cancel(); return@addUpdateListener }
                val f = a.animatedValue as Float
                g.ring = Color.argb((255 * f).toInt(), Color.red(color), Color.green(color), Color.blue(color))
                g.invalidateSelf()
            }
            start()
        }
    }

    /** גלולת השיחה הנכנסת מוצגת עכשיו (אם לא, מסך השיחה נפתח כרגיל) */
    fun ringShown(key: String): Boolean = kind == "call" && callKey == key && window != null

    /** גלולת השיחה הנכנסת פתוחה ככרטיס (ולא מכווצת לעיגול) */
    fun ringExpanded(): Boolean = kind == "call" && callExpanded

    fun callNotificationRemoved(key: String) {
        if (key == callKey) {
            callKey = null
            onOutside = null
            callSwipe = null
            main.removeCallbacks(foldCall)
            if (kind == "call") hide()
        }
    }

    // ---------- שיחה פעילה (יוצאת או אחרי שענית) ----------
    // מה שידוע מההתראה של השיחה: שם, מתי ענו, והכפתורים (ניתוק, השתקה, רמקול)
    private var callName: String? = null
    private var callActions: List<Notification.Action> = emptyList()
    private var callInfoKnown = false
    private var answeredAt = 0L // שעון רגיל (מילישניות). 0 = עוד לא ענו
    private var dialSince = 0L // מתי התחיל החיוג (כדי להקטין אחרי 2 שניות)
    private var bigUntil = 0L
    /** אחרי יציאה ממסך השיחה: עד מתי רק הגלולה הקטנה (בלי הגדולה עם השם) */
    private var smallOnlyUntil = 0L
    private var showSmallNow = false
    private var menuOpen = false
    /** השם והתמונה שמוצגים עכשיו בגלולה או בכרטיס של השיחה: משם הם עפים למסך השיחה */
    private var nameText: TextView? = null
    private var picView: View? = null

    /** איפה הטקסט עצמו נמצא על המסך (בלי הרווח שסביבו) */
    private fun textRect(t: TextView?): android.graphics.RectF? {
        val l = t?.layout ?: return null
        if (!t.isAttachedToWindow || l.lineCount == 0) return null
        val at = IntArray(2)
        t.getLocationOnScreen(at)
        val x = at[0] + t.totalPaddingLeft - t.scrollX
        val y = (at[1] + t.totalPaddingTop).toFloat()
        return android.graphics.RectF(x + l.getLineLeft(0), y, x + l.getLineRight(0), y + l.getLineBottom(0)).takeIf { it.width() > 0f }
    }

    /** המקום של הגלולה (או הכרטיס), השם, הזמן והתמונה על המסך */
    private fun morphFrom(): MorphFrom? {
        val b = bg ?: return null
        if (!b.isAttachedToWindow || b.width == 0 || b.height == 0) return null
        val at = IntArray(2)
        fun rect(v: View): android.graphics.RectF {
            v.getLocationOnScreen(at)
            return android.graphics.RectF(at[0].toFloat(), at[1].toFloat(), at[0] + v.width * v.scaleX, at[1] + v.height * v.scaleY)
        }
        // הגלולה הקטנה: הרקע שלה רק נמתח עכשיו מהחור, אז לוקחים את הגודל הסופי (של מה שבתוכה)
        val row = pill?.takeIf { kind == "incall" && it.width > 0 }
        val box = if (row != null) {
            row.rootView.getLocationOnScreen(at)
            val x = (at[0] + row.left).toFloat()
            val y = (at[1] + row.top).toFloat()
            android.graphics.RectF(x, y, x + row.width, y + row.height)
        } else rect(b)
        val pic = picView?.takeIf { it.isAttachedToWindow && it.width > 0 }?.let { rect(it) }
        return MorphFrom(
            box, min(box.height() / 2f, 28 * b.resources.displayMetrics.density),
            textRect(nameText), nameText?.textSize ?: 1f, textRect(timerText), timerText?.textSize ?: 1f, pic,
        )
    }

    /** הכרטיס של השיחה פתוח: מסך השיחה מוכן מראש ברקע (אחרי שהכרטיס סיים להיפתח), ואם לא פתחו אותו הוא מתפנה */
    private fun prepareCallScreen() {
        main.postDelayed({ if (menuOpen && kind == "callmenu") CallMorph.prepare() }, 550)
        main.postDelayed({ CallMorph.dropIfIdle() }, 13_000)
    }

    /** המסגרת שהתרחבה לכל המסך: נשארת עד שמסך השיחה באמת מצויר, ואז נעלמת בהדרגה (בלי רגע שחור) */
    private var growRoot: View? = null

    /** מסך השיחה צייר את עצמו: המסגרת שמעליו נמוגה */
    fun callScreenDrawn() {
        CallMorph.release()
        val r = growRoot ?: return
        growRoot = null
        val wm = NotchOverlay.wm ?: return
        r.animate().alpha(0f).setDuration(220).withEndAction { runCatching { wm.removeView(r) } }.start()
    }
    // מה שההתראה של השיחה פותחת: מסך השיחה של אפליקציית הטלפון
    private var callScreen: PendingIntent? = null

    /** שולח כפתור של התראה, עם אישור לפתוח מסך מהרקע (מאנדרואיד 14 בלי זה הוא נחסם בשקט) */
    private fun sendAction(pi: PendingIntent): Boolean {
        val s = NotchOverlay.service
        return runCatching {
            if (Build.VERSION.SDK_INT >= 34 && s != null) {
                val o = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(s, 0, null, null, null, null, o.toBundle())
            } else {
                pi.send()
            }
        }.isSuccess
    }

    /** ההתראה של שיחה פעילה התעדכנה (נקרא מ-ReplyListener) */
    fun ongoingCall(name: String, answeredWall: Long?, actions: List<Notification.Action>, screen: PendingIntent? = null) {
        callInfoKnown = true
        if (screen != null) callScreen = screen
        callName = name
        callActions = actions
        if (answeredWall != null && answeredAt == 0L) {
            answeredAt = answeredWall
            // ענו עכשיו: קודם גדול עם השם לכמה שניות, ואז קטן.
            // רק אם ענו באמת הרגע: כשיוצאים ממסך השיחה באמצע שיחה המידע נטען מחדש,
            // ואז הגלולה הגדולה הופיעה לרגע ורק אחר כך הקטינה את עצמה
            val fresh = System.currentTimeMillis() - answeredWall < 4000
            if (fresh && SystemClock.elapsedRealtime() > smallOnlyUntil) bigUntil = SystemClock.elapsedRealtime() + 2000
        }
    }

    private fun callAction(words: List<String>) = callActions.firstOrNull { a ->
        val t = a.title?.toString()?.lowercase() ?: ""
        words.any { t.contains(it) }
    }

    /** בזמן שיחה. נקראת כל שנייה. secondsFromAudio = מתי הטלפון נכנס למצב שיחה */
    fun inCall(secondsFromAudio: Int) {
        val s = NotchOverlay.service ?: return
        // יש שיחה עכשיו (בשביל המעבר בין השיחה להודעה). 99 = קריאה פנימית, לא שעון אמיתי
        lastInCallAt = SystemClock.elapsedRealtime()
        if (secondsFromAudio != 99) lastInCallSecs = secondsFromAudio
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillCalls(s))) return
        // באמצע בליעה למצלמה (מעבר להודעה או ממנה): לא מציירים את השיחה עכשיו
        if (swapping) return
        // הגלולה בדיוק הופכת למסך השיחה: לא מראים אותה שוב מעליו
        if (CallMorph.opening) return
        // הודעה, קוד או העתקה מוצגים עכשיו מעל השיחה: מחכים שייסגרו, ואז הסימן של השיחה חוזר לבד
        if (kind == "msg" || kind == "code" || kind == "clip") return
        // מסך השיחה של קיצורים פתוח: אין צורך בגלולה
        // (רגע אחרי שיצאנו ממנו הוא עוד נחשב "פתוח": לא מסתירים את הקטנה, אחרת היא מהבהבת)
        if (CallActivity.visible && !showSmallNow && SystemClock.elapsedRealtime() > smallOnlyUntil - 6500) {
            if (inCallPill()) hide()
            return
        }
        // ההתראה של השיחה עוד לא הגיעה: מחכים רגע, כדי לא להראות שניות לפני שענו
        if (!callInfoKnown && secondsFromAudio < 3) return
        val answeredByInfo = !callInfoKnown || answeredAt > 0
        val secs = if (answeredAt > 0) ((System.currentTimeMillis() - answeredAt) / 1000).toInt().coerceAtLeast(0) else secondsFromAudio
        val t = clock(secs * 1000L)
        val name = callName ?: "שיחה"
        val green = NotchPrefs.tint(NotchOverlay.service, "call", Color.rgb(42, 212, 154))
        // קיצורים היא אפליקציית הטלפון: יודעים בדיוק מתי ענו, בלי לחכות להתראה
        val own = runCatching { Calls.isDefault(s) && Calls.main() != null }.getOrDefault(false)
        val answered = if (own) Calls.main()?.let { Calls.answeredAt[it] } != null else answeredByInfo
        when {
            // מחייג: גדול עם השם, בלי שניות
            // התפריט פתוח (גם בזמן חיוג): לא מחליפים אותו, רק מעדכנים את הזמן
            menuOpen -> if (answered && kind == "callmenu") {
                val ownAt = if (own) Calls.main()?.let { Calls.answeredAt[it] } else null
                timerText?.text = if (ownAt != null) clock(System.currentTimeMillis() - ownAt) else t
            }
            // מחייג: 2 שניות גדול עם השם, ואז קטן עם "…" (בלי שניות) עד שעונים
            !answered -> {
                val now = SystemClock.elapsedRealtime()
                if (dialSince == 0L) dialSince = now
                if (now - dialSince < 2000) {
                    if (kind != "dial") {
                        show("dial", 300, green, null, onTap = null, long = nameLine(name, "מחייג…")) { ctx, _, right ->
                            right.addView(phoneIcon(ctx, green))
                        }
                    }
                } else if (kind != "incall") {
                    // קיצורים היא אפליקציית הטלפון: גם בזמן חיוג השם, ו"…" במקום הזמן (כמו אצל סמסונג)
                    // "מחייג" במילים (שלוש נקודות קטנות לא נראו טוב)
                    if (own) callMark(green, "מחייג", callShortName(s)) else callMark(green)
                }
            }
            // ענו עכשיו: גדול עם השם והזמן
            SystemClock.elapsedRealtime() < bigUntil -> if (kind != "callbig") {
                show("callbig", 300, green, null, onTap = { openCallMenu() }, long = nameLine(name, "בשיחה · $t")) { ctx, _, right ->
                    right.addView(phoneIcon(ctx, green))
                }
            } else {
                body?.text = nameLine(name, "בשיחה · $t")
            }
            // אחר כך: סימן קטן שיש שיחה. הקשה פותחת את השיחה.
            // כשקיצורים היא אפליקציית הטלפון (אין את הגלולה של המערכת עם הזמן): גם זמן השיחה, מתעדכן כל שנייה
            else -> {
                val ownTime = if (own) {
                    val c = Calls.main()
                    val at = c?.let { Calls.answeredAt[it] }
                    // בהמתנה: במקום הזמן
                    if (c != null && Calls.state(c) == android.telecom.Call.STATE_HOLDING) "בהמתנה"
                    else clock((if (at != null) System.currentTimeMillis() - at else secs * 1000L).coerceAtLeast(0))
                } else null
                if (kind != "incall") callMark(green, ownTime, if (own) callShortName(s) else null)
                else if (ownTime != null) timerText?.text = ownTime
            }
        }
    }

    /** סימן קטן ליד המצלמה: נקודה ירוקה וטלפון (וכשקיצורים היא אפליקציית הטלפון: גם הזמן) */
    /** השם הפרטי של מי שמדברים איתו (מילה ראשונה, קצר), לגלולה הקטנה */
    private fun callShortName(s: Context): String? {
        val full = runCatching { Calls.main()?.let { Calls.name(s, it) } }.getOrNull() ?: callName ?: return null
        // מספר (לא שמור): את כל המספר, אף פעם לא חותכים מספר
        if (full.count { it.isDigit() } >= 7 && full.none { it.isLetter() }) return full.filter { it.isDigit() || it == '+' }
        val first = full.trim().split(' ').firstOrNull { it.isNotBlank() } ?: return null
        return if (first.length > 9) first.take(8) + "…" else first
    }

    private fun callMark(green: Int, time: String? = null, name: String? = null) {
        show("incall", 150, green, null, onTap = { openCallMenu() }) { ctx, left, right ->
            val d = ctx.resources.displayMetrics.density
            if (time != null) {
                // אין "גלולה ירוקה" של המערכת עם הזמן, אז הזמן כאן, כמו אצל סמסונג:
                // משמאל לחור נקודה ירוקה והזמן, ומימין השם של מי שמדברים איתו והטלפון
                left.addView(View(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(green)
                    }
                    layoutParams = LinearLayout.LayoutParams((6 * d).toInt(), (6 * d).toInt()).apply {
                        marginEnd = (4 * d).toInt()
                    }
                })
                val tv = label(ctx, time, 12f, green, bold = true).apply {
                    textDirection = View.TEXT_DIRECTION_LTR
                    fontFeatureSettings = "tnum"
                }
                left.addView(tv)
                timerText = tv
                nameText = null
                picView = null
                if (name != null) right.addView(label(ctx, name, 12f, Color.WHITE, bold = true).apply {
                    nameText = this
                    // מספר נכתב משמאל לימין (אחרת ה"…" והספרות מתהפכים)
                    textDirection = if (name.none { it.isLetter() }) View.TEXT_DIRECTION_LTR else View.TEXT_DIRECTION_RTL
                }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (4 * d).toInt() })
                right.addView(phoneIcon(ctx, green))
                return@show
            }
            left.addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(green)
                }
                layoutParams = LinearLayout.LayoutParams((7 * d).toInt(), (7 * d).toInt()).apply {
                    marginStart = (5 * d).toInt()
                    marginEnd = (5 * d).toInt()
                }
            })
            right.addView(phoneIcon(ctx, green))
        }
    }

    /** תפריט השיחה: שם, זמן, וכפתורים מההתראה של השיחה (השתקה, ניתוק, רמקול) */
    /** כמה זמן תפריט השיחה (השתק, נתק, רמקול) פתוח לפני שהוא מתכווץ לגלולה הקטנה */
    private var menuMs = 5000L
    /** תפריט השיחה בגודל הכרטיס של השיחה הנכנסת (אחרי שענית מהכרטיס), עם כפתורים גדולים */
    private var bigMenu = false

    /** כפתור גדול בכרטיס אחרי שענית: סמל ומילה, בצורת גלולה */
    private fun bigMenuBtn(ctx: Context, icon: Int, text: String, bg: Int, onClick: () -> Unit): LinearLayout {
        val d = ctx.resources.displayMetrics.density
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            tag = bg
            setPadding(0, (7 * d).toInt(), 0, (7 * d).toInt())
            addView(ImageView(ctx).apply { setImageResource(icon); setColorFilter(Color.WHITE) }, LinearLayout.LayoutParams((17 * d).toInt(), (17 * d).toInt()))
            addView(label(ctx, "  $text", 13f, Color.WHITE, bold = true))
            setOnClickListener { onClick() }
            setBigOn(this, false)
        }
    }

    /** כפתור גדול דלוק (השתק / רמקול): לבן עם סמל ומילה כהים */
    private fun setBigOn(v: LinearLayout, on: Boolean) {
        val d = v.resources.displayMetrics.density
        val bg = v.tag as? Int ?: Color.rgb(42, 47, 58)
        val glass = bg == Color.rgb(42, 47, 58)
        v.background = GradientDrawable().apply {
            cornerRadius = 18 * d
            when {
                on -> setColor(Color.WHITE)
                glass -> { setColor(Color.argb(40, 255, 255, 255)); setStroke((1 * d).toInt().coerceAtLeast(1), Color.argb(70, 255, 255, 255)) }
                else -> setColor(bg)
            }
        }
        val fg = if (on) Color.rgb(10, 12, 16) else Color.WHITE
        for (i in 0 until v.childCount) when (val c = v.getChildAt(i)) {
            is ImageView -> c.setColorFilter(fg)
            is TextView -> c.setTextColor(fg)
        }
    }


    /** ענית מהגלולה (כשאתה במסך אחר): הכרטיס הופך לתפריט השיחה (זמן, השתק, נתק, רמקול) ל-10 שניות, ואז מתכווץ */
    private fun answeredInPill() {
        onOutside = null
        callSwipe = null
        menuOpen = true
        menuMs = 10_000L
        bigMenu = true
        growNext = true
        showCallMenu()
        bigMenu = false
        growNext = false
        if (kind != "callmenu") { menuOpen = false; menuMs = 5000L; hide() } else prepareCallScreen()
    }

    private fun openCallMenu() {
        // הגלולה נפתחת לאותו כרטיס כמו מיד אחרי שעונים: תמונה, שם גדול, זמן, והשתק, רמקול ונתק.
        // 10 שניות ומתכווץ. הקשה על הכרטיס או על השם פותחת את מסך השיחה המלא
        menuOpen = true
        menuMs = 10_000L
        bigMenu = true
        // נמתחת ישר מהגלולה הקטנה, בלי להתכווץ קודם לחור
        growNext = true
        showCallMenu()
        bigMenu = false
        growNext = false
        prepareCallScreen()
    }

    /** מסך השיחה המלא של קיצורים: הגלולה מתרחבת לכל המסך (ההפך ממה שקורה כשיוצאים), ואז הוא נפתח */
    private fun openFullCall() {
        val s = NotchOverlay.service ?: return
        if (Calls.main() == null) {
            launch(callScreen)
            return
        }
        val open = {
            runCatching {
                s.startActivity(
                    android.content.Intent(s, CallActivity::class.java)
                        .addFlags(
                            android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                                android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION,
                        )
                )
            }
            Unit
        }
        menuOpen = false
        // מה נמצא מתחת עכשיו: אם זה מסך הבית, היציאה בלחצן הבית יכולה להיות רק לגלולה
        CallActivity.overHome = false
        kotlin.concurrent.thread {
            CallActivity.overHome = runCatching {
                val home = GlassBubble.homeOf(s)
                val apps = s.windows.filter { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION }
                home != null && apps.isNotEmpty() && apps.all { it.root?.packageName?.toString() == home }
            }.getOrDefault(false)
        }
        // השם והזמן עפים מהכרטיס למקום שלהם במסך, והכפתורים עולים יחד איתם
        val from = morphFrom()
        if (from != null && CallMorph.open(from, shown = { removeNow() }, done = open)) return
        if (!morphScreen(grow = true, onEnd = open)) open()
    }

    /**
     * יוצאים ממסך השיחה (בית או חזור): כל המסך מתכווץ לגלולה הקטנה סביב המצלמה,
     * ואז הגלולה של השיחה נשארת שם.
     */
    fun shrinkFromScreen(leave: () -> Unit) {
        // מסך השיחה כמו שהוא מתכווץ, והשם והזמן חוזרים לגלולה
        val ok = CallMorph.close(
            prep = {
                smallPillNow()
                if (kind == "incall") window?.alpha = 0f
                lensReveal = null
                Lens.cancel()
            },
            shown = leave,
            target = { if (kind == "incall") morphFrom() else null },
            pillAlpha = { a -> if (kind == "incall") window?.alpha = a },
            done = { if (kind == "incall") bg?.let { landJelly(it) } },
        )
        if (ok) return
        leave()
        morphScreen(grow = false) {}
    }

    /** הגלולה הקטנה של השיחה, מיד ובלי אנימציה (גם אם מסך השיחה עוד לא סיים להיסגר) */
    private fun smallPillNow() {
        dialSince = SystemClock.elapsedRealtime() - 10_000
        bigUntil = 0L
        smallOnlyUntil = SystemClock.elapsedRealtime() + 8000
        instantNext = true
        showSmallNow = true
        inCall(99)
        showSmallNow = false
        instantNext = false
    }

    /** הגלולה נחתה (אחרי היציאה ממסך השיחה): קפיצה גמישה קטנה, נמעכת ונמתחת ונרגעת */
    private fun landJelly(b: View) {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 520
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (bg !== b) { cancel(); return@addUpdateListener }
                val t = it.animatedValue as Float
                val w = kotlin.math.sin(t * 3f * Math.PI.toFloat()) * (1f - t) * (1f - t)
                b.pivotX = b.width / 2f; b.pivotY = b.height / 2f
                b.scaleX = 1f + 0.08f * w
                b.scaleY = 1f - 0.14f * w
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (bg === b) { b.scaleX = 1f; b.scaleY = 1f }
                }
            })
            start()
        }
    }

    /**
     * מעבר בין מסך השיחה לגלולה: grow=false המסך מתכווץ לחור, grow=true הגלולה מתרחבת לכל המסך.
     * מחזיר false אם לא הצליח להתחיל (ואז פותחים בלי אנימציה)
     */
    private fun morphScreen(grow: Boolean, onEnd: () -> Unit): Boolean {
        val s = NotchOverlay.service ?: return false
        val wm = NotchOverlay.wm ?: return false
        if (!NotchPrefs.pill(s) || !NotchPrefs.pillCalls(s)) return false
        val d = s.resources.displayMetrics.density
        val dm = s.resources.displayMetrics
        val screenW = dm.widthPixels
        val screenH = dm.heightPixels + (80 * d).toInt()
        val c = NotchOverlay.cutout(s)
        var cx = c.exactCenterX() + NotchPrefs.offsetX(s) * d
        var cy = c.exactCenterY() + NotchPrefs.offsetY(s) * d
        val hole = max(c.width(), c.height())
        // בדיוק בגודל של הגלולה הקטנה של השיחה (נקודה, חור וטלפון), כדי שבסוף ההתכווצות
        // היא לא תיראה קודם גדולה ואז "תקפוץ" לקטנה
        var endH = (hole * 0.7f + 2 * d).coerceIn(22 * d, 26 * d)
        // (כשקיצורים היא אפליקציית הטלפון יש בגלולה גם את הזמן, אז היא קצת יותר רחבה)
        val withTime = runCatching { Calls.isDefault(s) }.getOrDefault(false)
        // הצד הרחב: הזמן, או השם עם הטלפון
        val nameW = if (withTime) callShortName(s)?.let {
            android.text.TextPaint().apply { textSize = 12f * s.resources.displayMetrics.scaledDensity; isFakeBoldText = true }.measureText(it)
        } ?: 0f else 0f
        val sideW = if (withTime) max(40 * d, nameW + 26 * d) else 22 * d
        var endW = holeRoom(hole, d) + 2 * sideW + 10 * d
        val green = NotchPrefs.tint(NotchOverlay.service, "call", Color.rgb(42, 212, 154))

        // משמאל לימין: אחרת בעברית המיקום נמדד מצד ימין והמסגרת עפה לפינה במקום לחור
        val root = FrameLayout(s).apply { layoutDirection = View.LAYOUT_DIRECTION_LTR }
        // צבעי מסך השיחה של מי שמדברים איתו (מהתמונה או לפי השם), כדי שהמעבר ייראה כמו המסך עצמו
        val full = Calls.main()?.let { cl -> runCatching { contactArgb(Calls.name(s, cl), Calls.photo(s, cl)) }.getOrNull() }
            ?.let { (a, _) -> intArrayOf(androidx.core.graphics.ColorUtils.blendARGB(Color.rgb(11, 13, 19), a, 0.5f), Color.rgb(11, 13, 19)) }
            ?: intArrayOf(Color.rgb(24, 28, 40), Color.rgb(11, 13, 19))
        val bgDrawable = GradientDrawable().apply {
            cornerRadius = 40 * d
            // כמו הרקע של מסך השיחה (ניאון ירקרק)
            colors = full
            gradientType = GradientDrawable.RADIAL_GRADIENT
            gradientRadius = screenH * 0.6f
            setStroke((1.5f * d).toInt(), Color.TRANSPARENT)
        }
        val box = View(s).apply { background = bgDrawable }
        root.addView(box, FrameLayout.LayoutParams(screenW, screenH, Gravity.TOP or Gravity.LEFT))
        val lp = NotchOverlay.params(screenW, screenH, 0, 0, touchable = false)
        runCatching { wm.addView(root, lp) }.onFailure { return false }
        // מתרחבת: הגלולה הקטנה נעלמת ברגע שהמסגרת מתחילה לגדול ממנה
        if (grow) removeNow()

        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (grow) 360 else 520
            // יוצאים מהשיחה: תנועה רכה ואחידה (מתחילה לאט, לא "עפה" למעלה), ובסוף הגלולה נוחתת עם ג'לי קטן
            interpolator = if (grow) android.view.animation.AccelerateDecelerateInterpolator() else android.view.animation.PathInterpolator(0.65f, 0f, 0.35f, 1f)
            // מתכווצת: כבר בהתחלה מכינים את הגלולה הקטנה האמיתית (שקופה, מוכנה עם השם והזמן),
            // מודדים איפה ובאיזה גודל היא בדיוק, וממשיכים להתכווץ בדיוק אליה. בסוף רק מחליפים: בלי קפיצה
            var prepared = false
            addUpdateListener {
                // f=1 גלולה, f=0 כל המסך
                val f = if (grow) 1f - (it.animatedValue as Float) else it.animatedValue as Float
                if (!grow && !prepared) {
                    prepared = true
                    dialSince = SystemClock.elapsedRealtime() - 10_000
                    bigUntil = 0L
                    smallOnlyUntil = SystemClock.elapsedRealtime() + 8000
                    instantNext = true
                    showSmallNow = true
                    inCall(99)
                    showSmallNow = false
                    instantNext = false
                    window?.alpha = 0f
                    // לא מחכים לצילום של הזכוכית (הוא היה מצלם את המסך שמתכווץ): זכוכית מעושנת רגילה, והיא מופיעה רק בסוף
                    lensReveal = null
                    Lens.cancel()
                }
                if (prepared) {
                    // המקום והגודל האמיתיים של הגלולה שהוכנה
                    bg?.let { b ->
                        if (b.width > 0 && b.height > 0) {
                            val loc = IntArray(2)
                            b.getLocationOnScreen(loc)
                            val rl = IntArray(2)
                            root.getLocationOnScreen(rl)
                            endW = b.width.toFloat()
                            endH = b.height.toFloat()
                            cx = loc[0] - rl[0] + b.width / 2f
                            cy = loc[1] - rl[1] + b.height / 2f
                        }
                    }
                }
                val w = screenW + (endW - screenW) * f
                val h = screenH + (endH - screenH) * f
                val left = (screenW / 2f) + (cx - screenW / 2f) * f - w / 2f
                // עולה בעקומה עדינה (קצת יותר מהר מהכיווץ), ולא בקו ישר
                val fy = if (grow) f else 1f - Math.pow((1f - f).toDouble(), 1.4).toFloat()
                val top = (screenH / 2f) + (cy - screenH / 2f) * fy - h / 2f
                val p = box.layoutParams as FrameLayout.LayoutParams
                p.width = w.toInt()
                p.height = h.toInt()
                p.leftMargin = left.toInt()
                p.topMargin = top.toInt()
                box.layoutParams = p
                bgDrawable.cornerRadius = 40 * d + (endH / 2f - 40 * d) * f
                if (!grow) {
                    // הצבע עובר בהדרגה מהמסך של השיחה לזכוכית של הגלולה, עם קו האור הלבן (בלי החלפה בבת אחת)
                    val framed = NotchPrefs.pillFrame(s)
                    val g = ((f - 0.35f) / 0.5f).coerceIn(0f, 1f)
                    val to = if (framed) Color.argb(150, 24, 26, 32) else Color.BLACK
                    bgDrawable.colors = intArrayOf(
                        androidx.core.graphics.ColorUtils.blendARGB(full[0], to, g),
                        androidx.core.graphics.ColorUtils.blendARGB(full[1], to, g),
                    )
                    bgDrawable.setStroke((1.2f * d).toInt(), if (framed) Color.argb((160 * g).toInt(), 255, 255, 255) else Color.TRANSPARENT)
                } else if (f > 0.7f) {
                    // ליד הגלולה: שחור עם המסגרת הירוקה של הגלולה
                    // כמו הגלולה עצמה: זכוכית עם מסגרת, או שחור לגמרי אם המסגרת כבויה
                    val framed = NotchPrefs.pillFrame(s)
                    bgDrawable.colors = if (framed) intArrayOf(GlassDrawable.TOP, GlassDrawable.TOP) else intArrayOf(Color.BLACK, Color.BLACK)
                    bgDrawable.setStroke((1.5f * d).toInt(), if (framed) green else Color.TRANSPARENT)
                } else {
                    bgDrawable.colors = full
                    bgDrawable.setStroke((1.5f * d).toInt(), Color.TRANSPARENT)
                }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (grow) {
                        // מסך השיחה נפתח מתחת, ורק אז המסגרת שהתרחבה נעלמת
                        onEnd()
                        // נשארת עד שמסך השיחה מצויר (callScreenDrawn), ולכל היותר 2 שניות
                        growRoot?.let { old -> runCatching { wm.removeView(old) } }
                        growRoot = root
                        main.postDelayed({ if (growRoot === root) callScreenDrawn() }, 2000)
                    } else {
                        // הגלולה הקטנה כבר מוכנה בדיוק מתחת: רק מראים אותה, ומיד מורידים את המסגרת שהתכווצה
                        val ready = window
                        if (prepared && ready != null) {
                            ready.alpha = 1f
                            bg?.let { landJelly(it) }
                            onEnd()
                            ready.post { runCatching { wm.removeView(root) } }
                            return
                        }
                        // הגלולה של השיחה נכנסת למקום, ורק אז המסגרת שהתכווצה נעלמת.
                        // ישר הקטנה (בלי הגדולה עם השם ל-2 שניות): המסך התכווץ לגלולה קטנה, אז היא נשארת קטנה
                        dialSince = SystemClock.elapsedRealtime() - 10_000
                        bigUntil = 0L
                        smallOnlyUntil = SystemClock.elapsedRealtime() + 8000
                        // מסך השיחה עוד לא סיים להיסגר: מראים את הקטנה בכל זאת, מיד
                        showSmallNow = true
                        inCall(99)
                        showSmallNow = false
                        onEnd()
                        main.postDelayed({ runCatching { wm.removeView(root) } }, 120)
                    }
                }
            })
            start()
        }
        return true
    }

    private fun showCallMenu() {
        val s = NotchOverlay.service ?: return
        if (!menuOpen) return
        val d = s.resources.displayMetrics.density
        val green = NotchPrefs.tint(NotchOverlay.service, "call", Color.rgb(42, 212, 154))
        // שורה אחת: השם, ולידו (קרוב לחור) "מחייג…" או הזמן בירוק
        val who = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
        }
        // קיצורים היא אפליקציית הטלפון: השם והזמן ישר מהשיחה עצמה
        val ownCall = Calls.main()
        val ownAt = ownCall?.let { Calls.answeredAt[it] }
        val at = ownAt ?: answeredAt.takeIf { it > 0 }
        // בתפריט יש מקום: השם המלא (בגלולה הקטנה נשאר רק השם הפרטי).
        // בלי רוחב קבוע. שם ארוך: הכתב קטן קצת, ואם עדיין לא נכנס "…" בסוף. שום דבר לא זז (fit מכבד את התג STATIC)
        val fullName = ownCall?.let { c -> runCatching { Calls.name(s, c) }.getOrNull() }?.trim()?.takeIf { it.isNotBlank() }
        val shown = fullName ?: callName ?: "שיחה"
        val name = label(s, shown, 12.5f, Color.WHITE, bold = true).apply { tag = STATIC }
        val time = label(s, if (at != null) clock(System.currentTimeMillis() - at) else "מחייג…", 12f, green).apply {
            textDirection = View.TEXT_DIRECTION_LTR
            fontFeatureSettings = "tnum"
        }
        who.addView(time, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (5 * d).toInt() })
        who.addView(name, LinearLayout.LayoutParams(-2, -2))
        // הקשה על השם והזמן: מסך השיחה המלא
        who.setOnClickListener { openFullCall() }
        val row = mutableListOf<View>()
        // אחרי שענית מהכרטיס: אותו גודל כמו הכרטיס של השיחה הנכנסת, עם כפתורים גדולים (סמל ומילה)
        val big = bigMenu
        fun makeBtn(icon: Int, text: String, bg: Int, wide: Boolean, onClick: () -> Unit): View =
            if (big) bigMenuBtn(s, icon, text, bg, onClick) else thinBtn(s, icon, bg, wide, onClick)
        fun setOn(v: View, on: Boolean) {
            if (v is ImageView) setBtnOn(v, on) else if (v is LinearLayout) setBigOn(v, on)
        }
        // כפתור: קודם מה שיש בהתראה של השיחה, ואם אין, קיצורים עושה את זה בעצמה
        fun btn(icon: Int, text: String, bg: Int, wide: Boolean, a: Notification.Action?, after: ((View) -> Unit)? = null, own: () -> Unit): View {
            lateinit var v: View
            v = makeBtn(icon, text, bg, wide) {
                // מאנדרואיד 14 כפתור של התראה ששולחים מהרקע נחסם בשקט, אז מאשרים במפורש
                val sent = a != null && sendAction(a.actionIntent)
                if (!sent) runCatching { own() }
                after?.invoke(v)
                main.removeCallbacks(autoClose)
                main.postDelayed(autoClose, if (big) 10_000L else 5000L)
            }
            return v
        }
        val dark = Color.rgb(42, 47, 58)
        val audio = s.getSystemService(android.media.AudioManager::class.java)
        // השתקה ורמקול: כפתור דלוק נהיה לבן עם סמל כהה, כדי שרואים שהוא פועל
        val own = Calls.main() != null
        // המצב האמיתי של המיקרופון והרמקול (לא מה שחשבנו), כדי שהכפתור יראה את האמת
        @Suppress("DEPRECATION")
        fun micMuted() = if (own) Calls.muted else audio?.isMicrophoneMute == true
        @Suppress("DEPRECATION")
        fun onSpeaker(): Boolean = when {
            own -> Calls.route == android.telecom.CallAudioState.ROUTE_SPEAKER
            Build.VERSION.SDK_INT >= 31 -> audio?.communicationDevice?.type == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || audio?.isSpeakerphoneOn == true
            else -> audio?.isSpeakerphoneOn == true
        }
        // השתקה / רמקול: מנסים דרך הכפתור של ההתראה, בודקים אחרי רגע אם המצב באמת השתנה,
        // ואם לא: מנסים ישירות, ואם גם זה לא עבד פותחים את מסך השיחה של הטלפון (שם זה תמיד עובד)
        fun toggle(icon: Int, text: String, words: List<String>, read: () -> Boolean, direct: () -> Unit): View {
            lateinit var v: View
            v = makeBtn(icon, text, dark, false) {
                val before = read()
                val a = if (own) null else callAction(words)
                if (own) runCatching { direct() } else if (a == null || !sendAction(a.actionIntent)) runCatching { direct() }
                main.postDelayed({
                    if (read() != before || own) {
                        setOn(v, read())
                        return@postDelayed
                    }
                    // הכפתור של ההתראה לא שינה כלום: מנסים ישירות
                    if (a != null) runCatching { direct() }
                    main.postDelayed({
                        setOn(v, read())
                        if (read() == before) {
                            menuOpen = false
                            hide()
                            launch(callScreen)
                            Actions.toast(s, "פתחתי את מסך השיחה")
                        }
                    }, 450)
                }, 700)
                main.removeCallbacks(autoClose)
                main.postDelayed(autoClose, if (big) 10_000L else 5000L)
            }
            setOn(v, read())
            return v
        }
        row.add(toggle(R.drawable.ic_c_mute, "השתק", listOf("השתק", "מיקרופון", "mute"), ::micMuted) {
            if (own) Calls.toggleMute() else audio?.let { it.isMicrophoneMute = !it.isMicrophoneMute }
        })
        row.add(btn(R.drawable.ic_c_hang, "נתק", Color.rgb(229, 72, 77), true, null) {
            val call = Calls.main()
            if (call != null) {
                Calls.hangup(call)
            } else {
                // שיחה רגילה: מנתקים ישירות דרך הטלפון (הכי בטוח). שיחת וואטסאפ: דרך הכפתור "נתק" שבהתראה
                @Suppress("DEPRECATION", "MissingPermission")
                val ended = Build.VERSION.SDK_INT >= 28 &&
                    s.checkSelfPermission(android.Manifest.permission.ANSWER_PHONE_CALLS) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                    runCatching { s.getSystemService(android.telecom.TelecomManager::class.java)?.endCall() == true }.getOrDefault(false)
                if (!ended) {
                    val a = callAction(listOf("נתק", "סיים", "סיום", "hang", "end", "decline"))
                    if (a == null || !sendAction(a.actionIntent)) launch(callScreen)
                }
            }
            menuOpen = false
            hide()
        })
        row.add(toggle(R.drawable.ic_c_speaker, "רמקול", listOf("רמקול", "speaker"), ::onSpeaker) {
            if (own) Calls.toggleSpeaker() else audio?.let { it.isSpeakerphoneOn = !it.isSpeakerphoneOn }
        })
        // הקשה על הכרטיס (לא על כפתור): מסך השיחה המלא
        val ms = menuMs
        menuMs = 5000L
        if (big) {
            // אותו כרטיס כמו של השיחה הנכנסת: למעלה התמונה, מתחתיה השם ולידו "מחייג…" או הזמן (כמו המספר בשיחה נכנסת),
            // ומתחת שלושה כפתורים גדולים, מימין לשמאל: רמקול, השתק, נתק
            var bigTime = time
            val pic = ownCall?.let { c -> runCatching { Calls.photo(s, c) }.getOrNull() }
            // אותם צבעים כמו במסך השיחה, כדי שהעיגול לא יחליף צבע כשהוא עף אליו
            val cols = contactArgb(shown, pic)
            val btns = LinearLayout(s).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (2 * d).toInt())
                // משמאל לימין: נתק, השתק, רמקול. leftMargin ולא marginStart: הכפתורים עצמם מימין לשמאל, אז הרווח היה עובר לצד הלא נכון
                listOf(row[1], row[0], row[2]).forEachIndexed { i, v ->
                    addView(v, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) leftMargin = (8 * d).toInt() })
                }
            }
            // השם גדול בשורה משלו מתחת למצלמה (כמו בכרטיס של השיחה הנכנסת), ומתחת הכפתורים
            val box = LinearLayout(s).apply {
                orientation = LinearLayout.VERTICAL
                addView(nameRow(s, shown, time.text.toString(), green) { v ->
                    v.fontFeatureSettings = "tnum"
                    // "מחייג…": שלוש הנקודות בסוף המילה (הזמן נשאר משמאל לימין)
                    v.textDirection = View.TEXT_DIRECTION_FIRST_STRONG_LTR
                    bigTime = v
                }.apply { setOnClickListener { openFullCall() } }, LinearLayout.LayoutParams(-1, -2))
                addView(btns, LinearLayout.LayoutParams(-1, -2))
            }
            show("callmenu", 320, green, ms, onTap = { openFullCall() }, extra = box) { ctx, _, right ->
                right.addView((if (pic != null) avatar(ctx, pic) else letter(ctx, shown, cols.first)).also { picView = it })
            }
            (bg?.background as? GlassDrawable)?.let { g ->
                g.glowA = cols.first
                g.glowB = cols.second
                g.invalidateSelf()
            }
            timerText = bigTime
            return
        }
        // התפריט הדק (נפתח מהגלולה הקטנה): הקשה עליו מקפלת אותו חזרה, כמו קודם. מסך מלא רק דרך השם
        show("callmenu", 300, green, ms, onTap = { collapseMenu() }) { _, left, right ->
            row.forEach { left.addView(it) }
            right.addView(who)
        }
        timerText = time
    }

    fun callEnded() {
        // השיחה נגמרה: הודעה שמוצגת עכשיו נסגרת רגיל (לא חוזרת לגלולה של שיחה)
        lastInCallAt = 0L
        msgFromCall = false
        callInfoKnown = false
        callName = null
        callScreen = null
        callActions = emptyList()
        answeredAt = 0L
        dialSince = 0L
        bigUntil = 0L
        smallOnlyUntil = 0L
        menuOpen = false
        if (kind == "incall" || kind == "call" || kind == "dial" || kind == "callbig" || kind == "callmenu") hide()
    }

    /** השם בשורה אחת, ומתחת "מחייג…" או הזמן */
    private fun nameLine(name: String, status: String): CharSequence =
        android.text.SpannableStringBuilder().apply {
            append(name.trim())
            setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.ForegroundColorSpan(Color.WHITE), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("\n")
            append(status)
        }

    private fun phoneIcon(ctx: Context, color: Int): TextView {
        val d = ctx.resources.displayMetrics.density
        return TextView(ctx).apply {
            text = "✆︎"
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt())
        }
    }

    /** פותח את מה שההתראה פותחת (למשל הצ'אט בוואטסאפ). מאנדרואיד 14 צריך לאשר במפורש פתיחה מהרקע */
    private fun launch(pi: PendingIntent?) {
        pi ?: return
        val s = NotchOverlay.service
        runCatching {
            if (Build.VERSION.SDK_INT >= 34 && s != null) {
                val o = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(s, 0, null, null, null, null, o.toBundle())
            } else {
                pi.send()
            }
        }
    }

    // ---------- נגן: נפתח בהקשה על העיגול כשמתנגן שיר ----------

    private var player: MediaController? = null
    private var pv: PlayerViews? = null
    private var dragging = false
    private var lastArt: Bitmap? = null
    private var glowArt: Bitmap? = null
    private var glowDone = false
    private var glowTitle = ""
    private var lastArtTitle = ""
    private const val PLAYER_MS = 7000L

    /** תג לטקסט שלא זז אף פעם (מתקצר עם "…" במקום לגלול) */
    private const val STATIC = "static"

    private class PlayerViews(
        val title: TextView,
        val artist: TextView,
        val cover: ImageView?,
        val seek: WaveBar?,
        val pos: TextView?,
        val dur: TextView?,
        val play: TextView,
    )

    private val playerTick = object : Runnable {
        override fun run() {
            updatePlayer()
            main.postDelayed(this, 500)
        }
    }

    fun isPlayerOpen() = kind == "player"

    private val CALL_KINDS = setOf("call", "incall", "dial", "callbig", "callmenu")
    fun inCallPill() = kind in CALL_KINDS

    /** יש עכשיו גלולה פתוחה */
    fun showing() = kind != null

    /**
     * הקשה על העיגול בזמן שגלולת שיחה פתוחה: הולכת לגלולה (פותחת את השיחה),
     * ולא לקיצור שבחרת להקשה. מחזיר true אם ההקשה טופלה כאן
     */
    fun tapPill(): Boolean {
        if (!inCallPill()) return false
        pill?.takeIf { it.hasOnClickListeners() }?.performClick()
        return true
    }

    /** מתי הנגן נסגר בנגיעה מחוץ לו: אם הנגיעה הייתה על העיגול, לא פותחים אותו מיד שוב */
    private var closedByOutside = 0L
    fun closedJustNow() = SystemClock.elapsedRealtime() - closedByOutside < 500

    /** כל נגיעה בנגן מאריכה את הזמן שהוא פתוח */
    private fun keepOpen() {
        main.removeCallbacks(autoClose)
        main.postDelayed(autoClose, PLAYER_MS)
    }

    /** demo: בהדמיה מראים רק חלק אחד של הנגן (פס, קודם/הבא, תמונה), כדי שיראו מה כל מתג מוסיף */
    fun showPlayer(c: MediaController, demo: Triple<Boolean, Boolean, Boolean>? = null) {
        val optProgress = demo?.first ?: NotchPrefs.playerProgress(NotchOverlay.service ?: return)
        val optSkip = demo?.second ?: NotchPrefs.playerSkip(NotchOverlay.service ?: return)
        val optCover = demo?.third ?: NotchPrefs.playerCover(NotchOverlay.service ?: return)
        val s = NotchOverlay.service ?: return
        if (inCallPill()) return
        val d = s.resources.displayMetrics.density
        val purple = NotchPrefs.tint(NotchOverlay.service, "music", Color.rgb(179, 136, 255))
        val grey = Color.rgb(160, 168, 184)
        player = c
        lastArt = null

        val box = LinearLayout(s).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding((4 * d).toInt(), 0, (4 * d).toInt(), 0)
        }

        // שורה: תמונת האלבום מימין, ולידה שם השיר והזמר. לחיצה פותחת את אפליקציית המוזיקה
        val row = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener {
                launch(c.sessionActivity)
                hide()
            }
        }
        val cover = if (optCover) ImageView(s).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                cornerRadius = 14 * d
                setColor(Color.rgb(40, 44, 56))
            }
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams((60 * d).toInt(), (60 * d).toInt()).apply { marginEnd = (12 * d).toInt() }
        } else null
        cover?.let { row.addView(it) }
        val texts = LinearLayout(s).apply { orientation = LinearLayout.VERTICAL }
        val title = label(s, "", 15f, Color.WHITE, bold = true)
        val artist = label(s, "", 12.5f, Color.rgb(199, 203, 214))
        texts.addView(title)
        texts.addView(artist)
        row.addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(row)

        // פס התקדמות: אפשר לגרור כדי לקפוץ בשיר
        var seek: WaveBar? = null
        var pos: TextView? = null
        var dur: TextView? = null
        if (optProgress) {
            // גל קול: הלבן מתמלא עד איפה שהשיר. גוררים עליו כדי לקפוץ בשיר
            seek = WaveBar(s, onSeek = { f ->
                val length = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
                if (length > 0) runCatching { c.transportControls.seekTo((length * f).toLong()) }
                keepOpen()
            }, onDrag = { on ->
                dragging = on
                if (on) main.removeCallbacks(autoClose)
            }).apply { seed = ((c.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "").hashCode() % 100) / 10f }
            box.addView(seek, LinearLayout.LayoutParams(-1, (30 * d).toInt()).apply { topMargin = (8 * d).toInt() })
            val times = FrameLayout(s)
            pos = label(s, "0:00", 11f, grey)
            dur = label(s, "0:00", 11f, grey)
            times.addView(pos, FrameLayout.LayoutParams(-2, -2, Gravity.LEFT))
            times.addView(dur, FrameLayout.LayoutParams(-2, -2, Gravity.RIGHT))
            box.addView(times)
        }

        // כפתורים: הקודם, הפעלה / השהיה, הבא
        val controls = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER
        }
        // כפתורי זכוכית שקופים: עיגול שקוף עם מסגרת דקה בהירה, וסמל נקי בפנים (במקום תווים של טקסט)
        fun ctl(icon: Int, size: Int, filled: Boolean, onClick: () -> Unit) = TextView(s).apply {
            text = ""
            background = glassButton(s, icon, filled)
            layoutParams = LinearLayout.LayoutParams((size * d).toInt(), (size * d).toInt()).apply {
                marginStart = (14 * d).toInt()
                marginEnd = (14 * d).toInt()
            }
            setOnClickListener {
                onClick()
                keepOpen()
                main.postDelayed({ updatePlayer() }, 250)
            }
        }
        val skip = optSkip
        if (skip) controls.addView(ctl(R.drawable.ic_p_prev, 38, false) { runCatching { c.transportControls.skipToPrevious() } })
        val play = ctl(R.drawable.ic_p_pause, 44, true) {
            runCatching {
                if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
                else c.transportControls.play()
            }
        }
        controls.addView(play)
        if (skip) controls.addView(ctl(R.drawable.ic_p_next, 38, false) { runCatching { c.transportControls.skipToNext() } })
        box.addView(controls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (2 * d).toInt() })

        pv = PlayerViews(title, artist, cover, seek, pos, dur, play)
        updatePlayer()
        // גלולה של מוזיקה כבר פתוחה: הנגן נמתח ישר ממנה (לא נסגרת ונפתחת מחדש מהחור)
        if (kind != null) growNext = true
        // הקשה על השורה של המצלמה סוגרת את הנגן
        show("player", 320, purple, PLAYER_MS, onTap = {}, extra = box) { ctx, _, right ->
            right.addView(label(ctx, "♪", 14f, purple, bold = true))
        }
        glowArt = null
        glowDone = false
        if (kind == "player") {
            applyGlow()
            main.post(playerTick)
        }
    }

    /** ההילה של הנגן בצבעים של תמונת השיר (מתחלפת כשהשיר מתחלף) */
    private fun applyGlow() {
        val c = player ?: return
        if (kind != "player") return
        val md = c.metadata
        // רק תמונה אמיתית של השיר (הסמל של ספוטיפיי, עיגול אפור, לא נחשב תמונה)
        val art = mdArt(md)
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        if (glowDone && art === glowArt && title == glowTitle) return
        glowArt = art
        glowTitle = title
        glowDone = true
        val g = bg?.background as? GlassDrawable ?: return
        val d = (NotchOverlay.service ?: return).resources.displayMetrics.density
        // אין תמונה (או שהיא בלי צבע): זוג צבעים לפי שם השיר, תמיד אותו זוג לאותו שיר
        val cols = artColors(art) ?: songColors(title)
        g.glowA = cols.first
        g.glowB = cols.second
        g.setStroke((1.5f * d).toInt(), cols.first)
        g.invalidateSelf()
    }

    /** מעדכן את הנגן: שם, תמונה, מיקום בשיר, והכפתור הפעלה / השהיה */
    private fun updatePlayer() {
        val c = player ?: return
        val v = pv ?: return
        applyGlow()
        val md = c.metadata
        val st = c.playbackState
        v.title.text = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
        val who = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM) ?: ""
        v.artist.text = who
        v.artist.visibility = if (who.isBlank()) View.GONE else View.VISIBLE
        v.cover?.let { img ->
            val art = mdArt(md)
            val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: ""
            if (art !== lastArt || (art == null && title != lastArtTitle)) {
                lastArt = art
                lastArtTitle = title
                // אין תמונה: ריבוע בצבעים של השיר עם האות הראשונה, במקום העיגול האפור
                img.setImageBitmap(art ?: appLogo(img.context, c.packageName, 180) ?: songArt(title, 180))
            }
        }
        val playing = st?.state == PlaybackState.STATE_PLAYING
        val want = if (playing) R.drawable.ic_p_pause else R.drawable.ic_p_play
        if (v.play.tag != want) { v.play.tag = want; v.play.background = glassButton(v.play.context, want, true) }
        val length = md?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
        if (st != null && length > 0) {
            val at = (st.position + if (playing) ((SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong() else 0L)
                .coerceIn(0L, length)
            if (!dragging) v.seek?.progress = (at * 1000 / length).toInt()
            v.pos?.text = clock(at)
            v.dur?.text = clock(length)
        }
    }

    private fun clock(ms: Long): String {
        val sec = ms / 1000
        return "%d:%02d".format(sec / 60, sec % 60)
    }

    // ---------- ניווט, אוזניות, הורדה, מוזיקה קבועה ----------

    private var navKey: String? = null
    private var navStep: String? = null
    private var navIcon: ImageView? = null
    private val navSmall = Runnable { navCompact() }
    private var navLabel = ""
    private var navOpen: PendingIntent? = null
    private var navImg: android.graphics.drawable.Drawable? = null
    private var navTint = false
    /** הסמל של אפליקציית הניווט עצמה (Waze / מפות), בשביל הגלולה הקטנה */
    private var navAppIcon: android.graphics.drawable.Drawable? = null
    /** אחרי 5 שניות: הגלולה מתכווצת לקטנה, רק עם הסמל (גדול וברור, בצד של המצלמה) */
    private var navMini = false
    private val navShrink = Runnable {
        if (kind == "nav" && !navMini) {
            navMini = true
            growNext = true
            navCompact()
        }
    }
    private val NAV_BLUE get() = NotchPrefs.tint(NotchOverlay.service, "nav", Color.rgb(51, 204, 255))

    // ניווט ברכב (אנדרואיד אוטו): עד מתי מותר להראות אותו בטלפון (0 = עוד לא הוצג בחיבור הזה)
    private var carNavUntil = 0L
    /** מתי ראינו לאחרונה שמחוברים לרכב (0 = לא ברכב) */
    private var carSeenAt = 0L
    private val carNavHide = Runnable { navKey?.let { navEnded(it) } }
    /** התראות הניווט שקיימות עכשיו, ומתי נעלמה האחרונה: ניווט חדש באותה נסיעה מקבל שוב 5 שניות */
    private val navKeys = HashSet<String>()
    private var navGoneAt = 0L

    /** בודק כל כמה שניות אם התחברנו לרכב כשהגלולה כבר על המסך (וויז לא תמיד מעדכן את ההתראה אחרי החיבור) */
    private val carNavCheck = object : Runnable {
        override fun run() {
            val s = NotchOverlay.service ?: return
            val key = navKey ?: return
            if (carNavDone(s)) navEnded(key) else main.postDelayed(this, 3000)
        }
    }

    /**
     * ברכב, ו-5 השניות של הניווט בטלפון כבר עברו: לא מראים אותו יותר.
     * אנדרואיד אוטו "מתנתק" לפעמים לכמה שניות באמצע נסיעה, אז יוצאים ממצב רכב רק אחרי 3 דקות בלי חיבור
     */
    private fun carNavDone(s: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (CarMirror.connected(s)) carSeenAt = now
        else if (carSeenAt == 0L || now - carSeenAt >= 180_000) {
            carSeenAt = 0L
            carNavUntil = 0L
            main.removeCallbacks(carNavHide)
            return false
        }
        if (carNavUntil == 0L) {
            carNavUntil = now + 5000
            main.removeCallbacks(carNavHide)
            main.postDelayed(carNavHide, 5000)
        }
        return now >= carNavUntil
    }

    /** התראת הניווט נעלמה מהטלפון */
    fun navRemoved(key: String) {
        if (navKeys.remove(key) && navKeys.isEmpty()) navGoneAt = SystemClock.elapsedRealtime()
        navEnded(key)
    }

    /** אין כרגע גלולה, או שמוצגת רק המוזיקה הקבועה (שמפנה מקום לכל דבר אחר) */
    private fun free() = kind == null || kind == "musicLive"

    /**
     * ניווט (וויז / גוגל מפות): גלולה קטנה מאוד, עם הסמל של האפליקציה והשם שלה בכחול.
     * אם בהתראה יש מרחק לפנייה הבאה, רואים אותו במקום השם, ובפנייה חדשה ההוראה המלאה לכמה שניות.
     * הקשה פותחת את אפליקציית הניווט.
     */
    fun showNav(key: String, pkg: String, title: String, text: String, arrow: android.graphics.drawable.Drawable?, open: PendingIntent?) {
        val s = NotchOverlay.service ?: return
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillNav(s))) return
        // מחוברים לאנדרואיד אוטו: הניווט כבר על מסך הרכב, אז הגלולה בטלפון רק ב-5 השניות הראשונות של הניווט
        if (!demoMode) {
            // ניווט חדש (ההתראה לא הייתה לפחות דקה, לא סתם התחלפה): שוב 5 שניות
            if (navKeys.isEmpty() && navGoneAt > 0 && SystemClock.elapsedRealtime() - navGoneAt > 60_000) carNavUntil = 0L
            navKeys.add(key)
            if (carNavDone(s)) { navKey?.let { navEnded(it) }; return }
        }
        if (inCallPill() || kind == "player" || kind == "msg") return
        val hasDist = title.any { it.isDigit() }
        val appName = runCatching {
            s.packageManager.getApplicationLabel(s.packageManager.getApplicationInfo(pkg, 0)).toString()
        }.getOrNull() ?: if (pkg == "com.waze") "Waze" else "מפות"
        val appIcon = runCatching { s.packageManager.getApplicationIcon(pkg) }.getOrNull()
        // ניווט חדש: שוב 5 שניות בגודל מלא
        if (key != navKey) navMini = false
        navAppIcon = appIcon
        navKey = key
        if (!demoMode) {
            main.removeCallbacks(carNavCheck)
            main.postDelayed(carNavCheck, 3000)
        }
        navOpen = open
        navLabel = if (hasDist) title else appName
        navImg = if (hasDist && arrow != null) arrow else appIcon
        navTint = hasDist && arrow != null
        val step = if (hasDist) text else ""
        val newStep = step.isNotBlank() && step != navStep
        navStep = step
        when {
            newStep -> {
                main.removeCallbacks(navSmall)
                main.removeCallbacks(navShrink)
                navMini = false
                show("navbig", 300, NAV_BLUE, null, onTap = { launch(open) }, long = navLine(title, step)) { ctx, _, right ->
                    right.addView(navIconView(ctx))
                }
                main.postDelayed(navSmall, 4500)
            }
            kind == "navbig" -> body?.text = navLine(title, step)
            kind == "nav" -> if (!navMini) {
                timerText?.text = navLabel
                navImg?.let { navIcon?.setImageDrawable(it) }
            }
            free() -> navCompact()
        }
    }

    private fun navCompact() {
        val s = NotchOverlay.service ?: return
        if (navKey == null || inCallPill() || kind == "player" || kind == "msg") return
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillNav(s))) return
        val open = navOpen
        val mini = navMini
        show("nav", 150, NAV_BLUE, null, onTap = { launch(open) }) { ctx, left, right ->
            if (mini) {
                // קטנה: רק הסמל של Waze, כמה שיותר גדול בגובה הגלולה, בצד של המצלמה (לא מתחת לחור)
                val d = ctx.resources.displayMetrics.density
                val icon = navAppIcon ?: navImg
                if (icon == null) right.addView(label(ctx, "➤", 14f, NAV_BLUE, bold = true))
                else right.addView(ImageView(ctx).apply {
                    setImageDrawable(icon)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams((21 * d).toInt(), (21 * d).toInt())
                    navIcon = this
                })
                return@show
            }
            val t = label(ctx, navLabel, 12.5f, NAV_BLUE, bold = true)
            timerText = t
            left.addView(t)
            right.addView(navIconView(ctx))
        }
        // 5 שניות כמו עכשיו, ואחר כך מתכווצת
        main.removeCallbacks(navShrink)
        if (!mini) main.postDelayed(navShrink, 5000)
    }

    /** הניווט הסתיים (ההתראה נעלמה) */
    fun navEnded(key: String) {
        if (key != navKey) return
        navKey = null
        navStep = null
        navMini = false
        main.removeCallbacks(carNavCheck)
        main.removeCallbacks(navSmall)
        main.removeCallbacks(navShrink)
        if (kind == "nav" || kind == "navbig") hide()
    }

    private fun navLine(distance: String, step: String): CharSequence =
        android.text.SpannableStringBuilder().apply {
            append(distance.trim())
            setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.ForegroundColorSpan(NAV_BLUE), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (step.isNotBlank()) {
                append("\n")
                append(step.trim())
            }
        }

    /** הסמל של וויז / מפות (או חץ הפנייה) */
    private fun navIconView(ctx: Context): View {
        val d = ctx.resources.displayMetrics.density
        val img = navImg ?: return label(ctx, "➤", 13f, NAV_BLUE, bold = true)
        return ImageView(ctx).apply {
            setImageDrawable(img)
            if (navTint) setColorFilter(NAV_BLUE)
            layoutParams = LinearLayout.LayoutParams((18 * d).toInt(), (18 * d).toInt())
            navIcon = this
        }
    }

    // ---------- מוזיקה כל הזמן: תמונת האלבום מסתובבת וגלי צליל ----------
    private var liveArt: ImageView? = null

    /** נקרא כל שנייה כשמתנגן שיר. מראה את הגלולה הקבועה אם אין משהו אחר על המסך */
    fun musicLive(art0: android.graphics.Bitmap?) {
        val s = NotchOverlay.service ?: return
        val art = realArt(art0)
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillMusicLive(s))) return
        if (navKey != null) return // בזמן ניווט הניווט חשוב יותר
        if (songWindow != null) return // שיר חדש מוצג עכשיו (הוא יצא מהגלולה הזו)
        if (kind == "musicLive") {
            if (art != null) liveArt?.setImageBitmap(art)
            return
        }
        if (kind != null) return
        val purple = NotchPrefs.tint(NotchOverlay.service, "music", Color.rgb(179, 136, 255))
        show("musicLive", 120, purple, null, onTap = {
            // מיד, בלי לחכות שהגלולה הקטנה תיסגר: הנגן נמתח ישר ממנה
            NotchOverlay.playingController(s)?.let { c -> showPlayer(c) }
            Unit
        }) { ctx, left, right ->
            left.addView(eqBars(ctx, purple))
            right.addView(NotchOverlay.playingController(s).let { pc -> artView(ctx, art, purple, pc?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE), musicPkg(s, pc)) }.also { liveArt = it })
        }
        // המסגרת: עמומה, ומעליה הקו הסגול שמתמלא עד סוף השיר
        val b = bg
        val r = window
        if (kind == "musicLive" && b != null && r != null) {
            val d = s.resources.displayMetrics.density
            (b.background as? GradientDrawable)?.setStroke((1.5f * d).toInt(), Color.argb(60, Color.red(purple), Color.green(purple), Color.blue(purple)))
            outline = PillOutline(s, b, 1.8f * d).also { r.addView(it, FrameLayout.LayoutParams(-1, -1)) }
            refreshOutline()
        }
    }

    // ---------- המסגרת של גלולת המוזיקה: מתמלאת לפי השיר, וכחולה לשנייה כשמשנים עוצמה ----------
    private var outline: PillOutline? = null
    private var songProgress = 1f
    private var volValue = 0f
    private var volUntil = 0L
    private val outlineTick = Runnable { refreshOutline() }

    /** איפה השיר (0 עד 1). אורך לא ידוע: מסגרת מלאה */
    fun musicProgress(p: Float?) {
        // אורך לא ידוע או שידור חי: בלי מסגרת מתמלאת (לא מלאה כאילו השיר נגמר)
        songProgress = p ?: 0f
        refreshOutline()
    }

    /** שינו עוצמה בזמן שהגלולה של המוזיקה פתוחה */
    fun musicVolume(v: Float) {
        if (kind != "musicLive") return
        volValue = v
        volUntil = SystemClock.uptimeMillis() + 1500
        refreshOutline()
        main.removeCallbacks(outlineTick)
        main.postDelayed(outlineTick, 1550)
    }

    private fun refreshOutline() {
        val o = outline ?: return
        val s = NotchOverlay.service
        val vol = SystemClock.uptimeMillis() < volUntil
        if (vol) o.set(volValue, NotchPrefs.tint(s, "volume", Color.rgb(79, 179, 255)), vol = true)
        else o.set(songProgress, NotchPrefs.tint(s, "music", Color.rgb(179, 136, 255)))
    }

    /** מסגרת שמתמלאת סביב הגלולה, מהאמצע למעלה עם כיוון השעון */
    private class PillOutline(ctx: Context, private val target: View, private val sw: Float) : View(ctx) {
        private var progress = 0f
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = sw
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
        private val path = android.graphics.Path()
        private val seg = android.graphics.Path()
        private val pm = android.graphics.PathMeasure()

        init {
            target.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> invalidate() }
        }

        // השיר מתקדם ברצף והווליום מחליק, בלי קפיצות
        private val songS = Smooth(follow = true)
        private val volS = Smooth(follow = false)
        private var isVol = false
        private val glide = Runnable { invalidate() }

        fun set(p: Float, color: Int, vol: Boolean = false) {
            // מעבר בין השיר לווליום (ובחזרה): המסגרת מחליקה מהמקום שבו היא עכשיו, לא קופצת
            if (vol && !isVol) volS.glideFrom(songS.shown)
            if (!vol && isVol) songS.glideFrom(volS.shown)
            isVol = vol
            if (vol) volS.set(p) else { songS.set(p); volS.clear() }
            paint.color = color
            invalidate()
        }

        override fun onDetachedFromWindow() {
            removeCallbacks(glide)
            super.onDetachedFromWindow()
        }

        override fun onDraw(c: android.graphics.Canvas) {
            val sm = if (isVol) volS else songS
            val next = sm.step()
            if (sm.shown >= 0f) progress = sm.shown
            removeCallbacks(glide)
            if (next != null) { if (next <= 16L) postOnAnimation(glide) else postDelayed(glide, next) }
            if (progress <= 0f) return
            val l = target.left + target.translationX + sw / 2
            val t = target.top + sw / 2
            val r = target.right + target.translationX - sw / 2
            val b = target.bottom - sw / 2
            val rad = (b - t) / 2f
            if (r - l < 2 * rad) return
            val cx = (l + r) / 2
            path.reset()
            path.moveTo(cx, t)
            path.lineTo(r - rad, t)
            path.arcTo(android.graphics.RectF(r - 2 * rad, t, r, b), -90f, 180f)
            path.lineTo(l + rad, b)
            path.arcTo(android.graphics.RectF(l, t, l + 2 * rad, b), 90f, 180f)
            path.lineTo(cx, t)
            pm.setPath(path, false)
            seg.reset()
            pm.getSegment(0f, pm.length * progress, seg, true)
            c.drawPath(seg, paint)
        }
    }

    /** המוזיקה נעצרה */
    fun musicStopped() {
        if (kind == "musicLive") hide()
    }

    private fun artView(ctx: Context, art: android.graphics.Bitmap?, color: Int, title: String? = null, pkg: String? = null): ImageView {
        val d = ctx.resources.displayMetrics.density
        return ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            clipToOutline = true
            // אין תמונה לשיר: הלוגו של האפליקציה שמנגנת (ספוטיפיי, יוטיוב מיוזיק...), ואם אין, ריבוע בצבעי השיר
            val logo = if (art == null) appLogo(ctx, pkg, 64) else null
            if (art != null) setImageBitmap(art) else if (logo != null) setImageBitmap(logo) else if (!title.isNullOrBlank()) setImageBitmap(songArt(title, 64))
            layoutParams = LinearLayout.LayoutParams((18 * d).toInt(), (18 * d).toInt())
            // מסתובבת לאט, כמו תקליט (הלוגו של האפליקציה לא מסתובב)
            if (logo == null) ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 6000
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener { rotation = it.animatedValue as Float }
                start()
            }
        }
    }

    /** ארבעה פסים קטנים שקופצים בקצב */
    private fun eqBars(ctx: Context, color: Int): View {
        val d = ctx.resources.displayMetrics.density
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val maxH = 14 * d
        listOf(0L, 220L, 440L, 120L).forEach { delay ->
            val bar = View(ctx).apply {
                background = GradientDrawable().apply {
                    cornerRadius = 2 * d
                    setColor(color)
                }
            }
            row.addView(bar, LinearLayout.LayoutParams((2.5f * d).toInt(), maxH.toInt()).apply {
                marginStart = (1.2f * d).toInt()
                marginEnd = (1.2f * d).toInt()
            })
            ValueAnimator.ofFloat(0.25f, 1f).apply {
                duration = 450
                startDelay = delay
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                addUpdateListener { bar.scaleY = it.animatedValue as Float }
                start()
            }
        }
        return row
    }

    /** אוזניות התחברו: השם והסוללה */
    fun showEarbuds(name: String, battery: Int?) {
        val s = NotchOverlay.service ?: return
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillEarbuds(s))) return
        if (inCallPill() || kind == "player") return
        val c = NotchPrefs.tint(NotchOverlay.service, "buds", Color.rgb(160, 168, 255))
        // תמיד משהו גם לצד השני של המצלמה: הסוללה, ואם אין, "מחוברות" (שם במילה אחת לא ישאיר צד ריק)
        val text = if (battery != null) "$name · $battery%" else "$name · מחוברות"
        if (kind == "buds") {
            body?.text = text
            return
        }
        show("buds", 260, c, 3000, onTap = null, long = text) { ctx, _, right ->
            right.addView(LineIcon(ctx, "buds", c))
        }
    }

    /** קוד אימות: הקוד בגדול, וכבר מועתק. הקשה מעתיקה שוב */
    fun showCode(code: String) {
        val s = NotchOverlay.service ?: return
        if (!demoMode && !NotchPrefs.pill(s)) return
        if (kind == "call" || kind == "dial" || kind == "callmenu" || kind == "player") return
        val green = NotchPrefs.tint(s, "msg", Color.rgb(42, 212, 154))
        show("code", 260, green, 9000, onTap = {
            Codes.copy(s, code)
            Actions.toast(s, "📋 הקוד הועתק")
        }) { ctx, left, right ->
            // הקוד משמאל לחור בכתב גדול עם רווחים קטנים בין הספרות, ומימין "הועתק ✓" והמפתח
            left.addView(label(ctx, code.chunked(3).joinToString(" "), 16f, Color.WHITE, bold = true).apply {
                textDirection = View.TEXT_DIRECTION_LTR
                letterSpacing = 0.08f
            })
            right.addView(label(ctx, "הועתק ✓", 12f, green))
            right.addView(View(ctx), LinearLayout.LayoutParams((6 * ctx.resources.displayMetrics.density).toInt(), 1))
            right.addView(LineIcon(ctx, "key", green))
        }
    }

    /** הועתק טקסט: הגלולה מראה מה הועתק. הקשה פותחת שיתוף */
    fun showClip(text: String) {
        val s = NotchOverlay.service ?: return
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillClip(s))) return
        if (inCallPill() || kind == "player" || kind == "code") return
        if (!demoMode && (NotchOverlay.offHere() || NotchOverlay.pillBlocked("clip"))) return
        val blue = NotchPrefs.tint(s, "shot", Color.rgb(79, 179, 255))
        val clean = text.replace('\n', ' ').trim().take(300)
        if (clean.isEmpty()) return
        // כשיש פעולה (חייג / נווט / פתח) הגלולה נשארת קצת יותר, כדי שיהיה זמן ללחוץ
        show("clip", 260, blue, if (clipAction(s, text) != null) 5000 else 3000, onTap = {
            runCatching {
                s.startActivity(
                    android.content.Intent.createChooser(
                        android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                            .putExtra(android.content.Intent.EXTRA_TEXT, text),
                        "לשתף",
                    ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
            Unit
        }, long = "הועתק:  $clean", longColor = Color.rgb(225, 230, 238)) { ctx, _, right ->
            // פעולה לפי מה שהועתק: מספר טלפון = חייג, כתובת = נווט בוויז, קישור = פתח
            clipAction(ctx, text)?.let { (title, go) ->
                right.addView(actionChip(ctx, title, blue) { go(); hide() })
            }
            // מספר טלפון: גם כפתור ירוק שפותח צ'אט בוואטסאפ עם המספר
            clipWhatsApp(ctx, text)?.let { go ->
                right.addView(actionChip(ctx, "💬 וואטסאפ", Color.rgb(37, 211, 102)) { go(); hide() }, 0)
            }
            right.addView(LineIcon(ctx, "clip", blue))
        }
    }

    /** מה אפשר לעשות עם מה שהועתק (או null): שם הכפתור ומה הוא עושה */
    private fun clipAction(ctx: Context, raw: String): Pair<String, () -> Unit>? {
        val t = raw.trim()
        fun start(i: android.content.Intent) {
            runCatching { ctx.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
        // קישור
        val url = android.util.Patterns.WEB_URL.matcher(t).takeIf { it.find() }?.group()
        if (url != null && (url.startsWith("http") || url.startsWith("www.") || url.contains('/'))) {
            val full = if (url.startsWith("http")) url else "https://$url"
            return "🔗 פתח" to { start(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(full))) }
        }
        // מספר טלפון: רק ספרות, מקפים, רווחים ו-+, בין 9 ל-13 ספרות
        val digits = t.filter { it.isDigit() }
        if (t.all { it.isDigit() || it in "-+ ()" } && digits.length in 9..13) {
            val number = t.filter { it.isDigit() || it == '+' }
            return "📞 חייג" to { start(android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:$number"))) }
        }
        // כתובת: "רחוב 12", "שדרות ...", "דרך ..." (קצר, עם מספר בית או מילת רחוב)
        val street = Regex("""(רחוב|רח'|שדרות|שד'|דרך|סמטת|כיכר|מבוא)\s""").containsMatchIn(t)
        val nameNum = Regex("""[א-ת]{2,}\s+\d{1,4}(\s|,|$)""").containsMatchIn(t)
        if (t.length in 5..90 && (street || nameNum) && t.count { it == '\n' } <= 1) {
            val q = android.net.Uri.encode(t.replace('\n', ' '))
            return "🧭 נווט" to {
                start(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://waze.com/ul?q=$q&navigate=yes")))
            }
        }
        return null
    }

    /** הועתק מספר טלפון: פותח צ'אט בוואטסאפ עם המספר (גם כשהוא לא שמור באנשי הקשר) */
    private fun clipWhatsApp(ctx: Context, raw: String): (() -> Unit)? {
        val t = raw.trim()
        val digits = t.filter { it.isDigit() }
        if (!(t.all { it.isDigit() || it in "-+ ()" } && digits.length in 9..13)) return null
        // וואטסאפ צריך את המספר עם קידומת המדינה: 050... ← 97250...
        val intl = when {
            t.startsWith("+") -> digits
            digits.startsWith("00") -> digits.drop(2)
            digits.startsWith("972") -> digits
            digits.startsWith("0") -> "972" + digits.drop(1)
            else -> "972$digits"
        }
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { ctx.packageManager.getLaunchIntentForPackage(it) != null }
            ?: return null
        return {
            val i = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://api.whatsapp.com/send?phone=$intl"))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { ctx.startActivity(android.content.Intent(i).setPackage(pkg)) }
                .onFailure { runCatching { ctx.startActivity(i) } }
        }
    }

    /** כפתור קטן עם מילה (לפעולות בגלולה) */
    private fun actionChip(ctx: Context, title: String, color: Int, onClick: () -> Unit) = TextView(ctx).apply {
        val d = ctx.resources.displayMetrics.density
        text = title
        setTextColor(Color.rgb(4, 20, 30))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding((9 * d).toInt(), 0, (9 * d).toInt(), 0)
        background = GradientDrawable().apply {
            cornerRadius = 10 * d
            setColor(color)
        }
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, (20 * d).toInt()).apply {
            marginStart = (2 * d).toInt()
            marginEnd = (4 * d).toInt()
        }
        setOnClickListener { onClick() }
    }

    /** צילום מסך נשמר: תמונה קטנה של הצילום ו"נשמר". הקשה פותחת את הצילום */
    fun showScreenshot(thumb: Bitmap?, uri: android.net.Uri) {
        val s = NotchOverlay.service ?: return
        if (inCallPill() || kind == "player") return
        // בלי חלון על כל המסך (ההבזק והתמונה שעפה): הוא הסתיר מהמקלדת של גוגל את ההצעה להדביק את הצילום.
        // רק הגלולה הקטנה עם הצילום
        showScreenshotPill(thumb, uri)
    }

    private fun showScreenshotPill(thumb: Bitmap?, uri: android.net.Uri) {
        val s = NotchOverlay.service ?: return
        val blue = NotchPrefs.tint(s, "shot", Color.rgb(79, 179, 255))
        val d = s.resources.displayMetrics.density
        val open = {
            runCatching {
                s.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_VIEW)
                        .setDataAndType(uri, "image/*")
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                )
            }
            Unit
        }
        val line = android.text.SpannableStringBuilder().apply {
            append("צילום מסך נשמר ✓")
            setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        show("shot", 260, blue, 3000, onTap = open, long = line, longColor = Color.WHITE) { ctx, _, right ->
            right.addView(ImageView(ctx).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply {
                    cornerRadius = 4 * d
                    setColor(blue)
                }
                clipToOutline = true
                if (thumb != null) setImageBitmap(thumb)
            }, LinearLayout.LayoutParams((14 * d).toInt(), (22 * d).toInt()))
        }
    }

    /** הורדה הסתיימה */
    fun showDownloaded(name: String, open: PendingIntent?) {
        val s = NotchOverlay.service ?: return
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillDownloads(s))) return
        if (inCallPill() || kind == "player") return
        val blue = NotchPrefs.tint(NotchOverlay.service, "download", Color.rgb(79, 179, 255))
        val line = android.text.SpannableStringBuilder().apply {
            append("הורד ✓")
            setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(android.text.style.ForegroundColorSpan(Color.WHITE), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (name.isNotBlank()) append("  ").append(name.trim())
        }
        show("download", 280, blue, 3000, onTap = { launch(open) }, long = line) { ctx, _, right ->
            right.addView(LineIcon(ctx, "down", blue))
        }
    }

    /**
     * שיר חדש התחיל: שורה דקה אחת (תמונה קטנה, "שם השיר · הזמר") שיורדת מהעיגול שסביב המצלמה
     * אל מתחת לשורת המצב, ואחרי 3 שניות חוזרת לתוך העיגול. הקשה פותחת את הנגן המלא.
     */
    private var songWindow: FrameLayout? = null
    private var songClosing: FrameLayout? = null
    private var songImg: ImageView? = null

    /** הפעם הבאה שהגלולה מופיעה: בלי אנימציה (חוזרת למקום שהיא כבר הייתה בו) */
    private var instantNext = false

    fun showMusic(title: String) {
        val s = NotchOverlay.service ?: return
        val wm = NotchOverlay.wm ?: return
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillMusic(s))) return
        if (inCallPill() || kind == "player" || kind == "msg") return
        if (NotchOverlay.offHere() || NotchOverlay.pillBlocked("music")) return
        songWindow?.let { w -> runCatching { wm.removeView(w) } }
        songWindow = null

        val purple = NotchPrefs.tint(NotchOverlay.service, "music", Color.rgb(179, 136, 255))
        val grey = Color.rgb(160, 168, 184)
        val d = s.resources.displayMetrics.density
        val screenW = s.resources.displayMetrics.widthPixels
        val c = NotchOverlay.cutout(s)
        val cx = c.exactCenterX() + NotchPrefs.offsetX(s) * d
        val cy = c.exactCenterY() + NotchPrefs.offsetY(s) * d
        val hole = max(c.width(), c.height()).toFloat().coerceAtLeast(18 * d)
        val barId = s.resources.getIdentifier("status_bar_height", "dimen", "android")
        val barH = if (barId != 0) s.resources.getDimensionPixelSize(barId) else (28 * d).toInt()
        val pillH = 28 * d
        val endTop = barH + 4 * d

        // הגלולה הקטנה של המוזיקה כבר על המסך: השורה צומחת ממנה וחוזרת אליה (ולא שתיהן ביחד)
        val liveBg = bg
        val fromLive = kind == "musicLive" && liveBg != null && liveBg.width > 0
        val sW = if (fromLive) liveBg!!.width.toFloat() else hole
        val sH = if (fromLive) liveBg!!.height.toFloat() else hole
        val sTop = if (fromLive) liveBg!!.top.toFloat() else cy - hole / 2f
        if (fromLive) {
            main.removeCallbacks(autoClose)
            removeNow()
        }

        val ctl = NotchOverlay.playingController(s)
        val md = ctl?.metadata
        val art = mdArt(md)
        val who = md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: ""

        // התוכן: תמונה עגולה קטנה, ובשורה אחת "שם השיר · הזמר"
        val content = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            setPadding((5 * d).toInt(), 0, (10 * d).toInt(), 0)
            alpha = 0f
        }
        val img = ImageView(s).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(purple)
            }
            clipToOutline = true
            // אין תמונה לשיר: הלוגו של האפליקציה שמנגנת, ואם אין, ריבוע בצבעי השיר
            if (art != null) setImageBitmap(art)
            else (appLogo(s, musicPkg(s, ctl), 64) ?: title.takeIf { !it.isNullOrBlank() }?.let { songArt(it, 64) })?.let { setImageBitmap(it) }
        }
        content.addView(img, LinearLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt()).apply { marginEnd = (7 * d).toInt() })
        val line = android.text.SpannableStringBuilder().apply {
            append(title.trim())
            setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if (who.isNotBlank()) {
                val st = length
                append("  ·  ").append(who.trim())
                setSpan(android.text.style.ForegroundColorSpan(grey), st, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        // שיר חדש: שורה אחת בגובה החור, כמו הודעה (לא שורה שיורדת מתחת לשורת המצב).
        // השם זז פעם אחת עד הסוף; אחרי שהיא נסגרת הגלולה הקטנה של המוזיקה חוזרת לבד
        show("music", 240, purple, 3000, onTap = {
            ctl?.let { c -> showPlayer(c) }
            Unit
        }, long = line) { ctx, _, right ->
            right.addView(artView(ctx, art, purple, title, musicPkg(s, ctl)).also { songImg = it })
        }
        // בספוטיפיי התמונה של השיר החדש מגיעה רק אחרי רגע: בודקים שוב, ומחליפים כשהיא מגיעה
        if (art == null) listOf(500L, 1200L, 2200L).forEach { t ->
            main.postDelayed({
                val img = songImg ?: return@postDelayed
                if (kind != "music") return@postDelayed
                val md2 = NotchOverlay.playingController(s)?.metadata
                val a2 = mdArt(md2)
                if (a2 != null) img.setImageBitmap(a2)
            }, t)
        }
        if (true) return
        val tv = label(s, line, 12.5f, Color.WHITE)
        content.addView(tv)

        // רוחב לפי התוכן, ולא יותר מהרווח שבין השעה לסוללה
        val maxW = (screenW - 2 * 68 * d).toInt()
        val free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        content.measure(free, free)
        val endW = min(content.measuredWidth.toFloat() + 6 * d, maxW.toFloat())
        // ארוך מדי: מקצרים רק את הטקסט, בדיוק כמה שחסר (התמונה והמרווחים נשארים)
        if (content.measuredWidth + 6 * d > maxW) tv.maxWidth = (maxW - 6 * d - (content.measuredWidth - tv.measuredWidth)).toInt().coerceAtLeast((40 * d).toInt())

        val winW = max(endW, sW).toInt() + (8 * d).toInt()
        val winX = (cx - winW / 2f).toInt()
        val winH = (endTop + pillH + 6 * d).toInt()
        val cxIn = cx - winX
        var onSwipe: () -> Unit = {}
        val root = SwipeUpFrame(s) { onSwipe() }
        root.onSideSwipe = { right -> NotchOverlay.pillSideSwipe(right) }
        // משמאל לימין במכוון: אחרת בעברית המיקום נמדד מצד ימין והשורה "בורחת" לימין
        root.layoutDirection = View.LAYOUT_DIRECTION_LTR
        val box = FrameLayout(s).apply {
            background = GlassDrawable(d).apply {
                cornerRadius = sH / 2f
                setStroke((1.5f * d).toInt(), purple)
            }
        }
        box.addView(content, FrameLayout.LayoutParams(-1, -1))
        root.addView(box, FrameLayout.LayoutParams(sW.toInt(), sH.toInt(), Gravity.TOP or Gravity.LEFT))
        val back = SongBack(cxIn, sW, sH, sTop, fromLive, art)
        val openPlayer = View.OnClickListener {
            hideSong(wm, root, box, content, back.copy(toLive = false))
            ctl?.let { cc -> main.postDelayed({ showPlayer(cc) }, 120) }
        }
        box.setOnClickListener(openPlayer)
        onSwipe = { hideSong(wm, root, box, content, back) }
        runCatching { wm.addView(root, NotchOverlay.params(winW, winH, winX, 0, touchable = true)) }.onFailure { return }
        songWindow = root

        // צומחת מהגלולה הקטנה (או מהעיגול), למטה ולרוחב, עד שורה דקה מתחת לשורת המצב
        fun place(f: Float) {
            val w = sW + (endW - sW) * f
            val h = sH + (pillH - sH) * f
            val top = sTop + (endTop - sTop) * f
            val lp = box.layoutParams as FrameLayout.LayoutParams
            lp.width = w.toInt()
            lp.height = h.toInt()
            lp.leftMargin = (cxIn - w / 2f).toInt()
            lp.topMargin = top.toInt()
            box.layoutParams = lp
            (box.background as GradientDrawable).cornerRadius = h / 2f
        }
        place(0f)
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 460
            interpolator = OvershootInterpolator(0.8f)
            addUpdateListener { place(it.animatedValue as Float) }
            start()
        }
        content.animate().alpha(1f).setStartDelay(300).setDuration(180).start()
        // שתי שניות על המסך, ואז חוזרת
        main.postDelayed({ if (songWindow === root) hideSong(wm, root, box, content, back) }, 2500)
    }

    /** לאן השורה חוזרת: לגלולה הקטנה של המוזיקה (ואז היא חוזרת בדיוק כמו שהייתה) או לעיגול */
    private data class SongBack(val cxIn: Float, val w: Float, val h: Float, val top: Float, val toLive: Boolean, val art: Bitmap?)

    /** מתכווצת חזרה למקום שממנו יצאה */
    private fun hideSong(wm: android.view.WindowManager, root: FrameLayout, box: FrameLayout, content: View, to: SongBack) {
        if (songWindow !== root || songClosing === root) return
        songClosing = root
        val lp0 = box.layoutParams as FrameLayout.LayoutParams
        val w0 = lp0.width.toFloat()
        val h0 = lp0.height.toFloat()
        val top0 = lp0.topMargin.toFloat()
        content.animate().alpha(0f).setDuration(100).start()
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 320
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                val w = w0 + (to.w - w0) * f
                val h = h0 + (to.h - h0) * f
                val top = top0 + (to.top - top0) * f
                val lp = box.layoutParams as FrameLayout.LayoutParams
                lp.width = w.toInt()
                lp.height = h.toInt()
                lp.leftMargin = (to.cxIn - w / 2f).toInt()
                lp.topMargin = top.toInt()
                box.layoutParams = lp
                (box.background as GradientDrawable).cornerRadius = h / 2f
                // לעיגול: נעלמת בסוף. לגלולה הקטנה: נשארת, והגלולה חוזרת בדיוק במקומה
                if (!to.toLive) box.alpha = if (f > 0.8f) (1f - f) * 5f else 1f
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    songWindow = null
                    if (to.toLive) {
                        instantNext = true
                        musicLive(to.art)
                        instantNext = false
                    }
                    // רגע אחרי שהגלולה כבר מצוירת, כדי שלא יהיה הבהוב
                    main.postDelayed({ runCatching { wm.removeView(root) } }, if (to.toLive) 60 else 0)
                }
            })
            start()
        }
    }

    /**
     * סוללה חלשה (15%): מי אכל את הסוללה. שורה עם האחוז, ומתחת האפליקציות שהכי היו בשימוש היום (סמל, שם, פס ואחוז),
     * ושני כפתורים: לעצור את הראשונה (פותח את הדף שלה, שם "עצירה בכפייה") ו"חיסכון" (מצב חיסכון בסוללה).
     * בלי הרשאה לזמני שימוש: כפתור שמבקש אותה.
     */
    fun showLowBattery(level: Int, apps: List<Triple<String, String, Int>>) {
        val s = NotchOverlay.service ?: return
        if (!demoMode && !NotchPrefs.pill(s)) return
        if (inCallPill()) return
        val d = s.resources.displayMetrics.density
        val orange = Color.rgb(255, 159, 67)
        val ctx0: Context = s
        fun open(i: android.content.Intent) { runCatching { s.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }; hide() }
        fun pillBtn(text: String, bg: Int, onClick: () -> Unit) = label(ctx0, text, 13f, Color.WHITE, bold = true).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { cornerRadius = 16 * d; setColor(bg) }
            setPadding(0, (8 * d).toInt(), 0, (8 * d).toInt())
            setOnClickListener { onClick() }
        }
        val card = LinearLayout(ctx0).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding((12 * d).toInt(), (2 * d).toInt(), (12 * d).toInt(), (4 * d).toInt())
            if (apps.isEmpty()) {
                addView(label(ctx0, "כדי לראות מה צרך הכי הרבה, צריך לאשר לקיצורים לראות זמני שימוש (פעם אחת)", 12f, Color.argb(200, 255, 255, 255)).apply { setSingleLine(false) })
            } else {
                addView(label(ctx0, "הכי צרכו היום:", 11.5f, Color.argb(190, 255, 255, 255)))
                apps.forEachIndexed { i, (pkg, name, pct) ->
                    val col = when (i) { 0 -> Color.rgb(255, 77, 94); 1 -> orange; else -> Color.rgb(42, 212, 154) }
                    addView(LinearLayout(ctx0).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, (6 * d).toInt(), 0, 0)
                        addView(ImageView(ctx0).apply {
                            runCatching { setImageDrawable(ctx0.packageManager.getApplicationIcon(pkg)) }
                        }, LinearLayout.LayoutParams((18 * d).toInt(), (18 * d).toInt()))
                        addView(label(ctx0, "  $name", 12.5f, Color.WHITE), LinearLayout.LayoutParams(0, -2, 1f))
                        addView(label(ctx0, "$pct%", 12.5f, Color.WHITE, bold = true))
                    })
                    // פס בצבע: אדום לראשונה, כתום לשנייה, ירוק לשלישית
                    addView(FrameLayout(ctx0).apply {
                        background = GradientDrawable().apply { cornerRadius = 4 * d; setColor(Color.argb(40, 255, 255, 255)) }
                        addView(View(ctx0).apply {
                            background = GradientDrawable().apply { cornerRadius = 4 * d; setColor(col) }
                        }, FrameLayout.LayoutParams(0, -1).also { lp -> post { lp.width = (width * pct / 100f).toInt(); requestLayout() } })
                    }, LinearLayout.LayoutParams(-1, (6 * d).toInt()).apply { topMargin = (3 * d).toInt() })
                }
            }
            addView(LinearLayout(ctx0).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, (10 * d).toInt(), 0, 0)
                if (apps.isEmpty()) {
                    addView(pillBtn("לאשר", orange) { LowBattery.openAccess(s); hide() }, LinearLayout.LayoutParams(0, -2, 1f))
                } else {
                    val first = apps[0]
                    addView(pillBtn("לעצור את ${first.second}", Color.rgb(229, 72, 77)) {
                        open(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:${first.first}")))
                    }, LinearLayout.LayoutParams(0, -2, 1.4f))
                }
                addView(pillBtn("חיסכון", Color.argb(45, 255, 255, 255)) {
                    open(android.content.Intent(android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS))
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = (8 * d).toInt() })
            })
        }
        show("lowbat", 320, orange, 9000, onTap = null, extra = card) { ctx, left, right ->
            right.addView(label(ctx, "🪫 $level%", 14f, orange, bold = true))
            left.addView(label(ctx, "סוללה חלשה", 12.5f, Color.WHITE))
        }
    }

    fun showCharging(percent: Int, minutesToFull: Long?) {
        val s = NotchOverlay.service ?: return
        if (!demoMode && (!NotchPrefs.pill(s) || !NotchPrefs.pillCharging(s))) return
        if (inCallPill()) return
        val green = NotchPrefs.tint(NotchOverlay.service, "charge", Color.rgb(62, 209, 140))
        val text = minutesToFull?.let { "מלאה בעוד " + Battery.minutesText(it) } ?: "בטעינה"
        show("charge", 240, green, 2500, onTap = null, long = text) { ctx, left, right ->
            // מימין האחוזים, משמאל כמה זמן עד מלאה (ואם לא נכנס: בשורה מתחת)
            right.addView(label(ctx, "$percent%", 14.5f, green, bold = true))
            right.addView(LineIcon(ctx, "bolt", green))
            left.addView(label(ctx, text, 13.5f, Color.WHITE))
        }
    }

    // ---------- הגלולה עצמה ----------

    private fun show(
        newKind: String,
        widthDp: Int,
        color: Int,
        autoMs: Long?,
        onTap: (() -> Unit)?,
        long: CharSequence? = null,
        longColor: Int = Color.WHITE,
        /** בהודעה ארוכה שזזה: השם נשאר קבוע ליד התמונה, ורק ההודעה (longBody) זזה */
        lead: String? = null,
        longBody: CharSequence? = null,
        extra: View? = null,
        fill: (Context, LinearLayout, LinearLayout) -> Unit,
    ) {
        val s = NotchOverlay.service ?: return
        val wm = NotchOverlay.wm ?: return
        // באפליקציה שבה קיצורים כבוי: רק שיחה עוברת
        if (newKind !in CALL_KINDS && (NotchOverlay.offHere() || NotchOverlay.pillBlocked(newKind))) return
        if (kind == "callmenu" && newKind != "callmenu") menuOpen = false
        // מסך נעול או כבוי: בלי אנימציה, מופיעה מיד (שם האנימציה לפעמים נתקעת והטקסט לא נראה)
        val quiet = runCatching {
            // רק כשהמסך באמת כבוי. מסך נעילה דלוק (וגם המסך השחור של "הודעה כשהמסך כבוי"): בדיוק כמו בבית,
            // יוצאת מהמצלמה עם כל מה שבחרת (טיפה, מסגרת וכו'). אם האנימציה נתקעת, אחרי רגע הכול מוצג בכל מקרה
            s.getSystemService(android.os.PowerManager::class.java)?.isInteractive == false
        }.getOrDefault(false)
        val instant = instantNext || quiet
        main.removeCallbacks(autoClose)
        // זכוכית-עדשה: מצלמים את מה שמאחור לפני שהגלולה מופיעה (כשכבר יש גלולה: נשארים עם התמונה הקודמת).
        // הגלולה נשארת שקופה עד שהצילום מוכן, אחרת היא נכנסת לצילום ונראית פעמיים (גלולה בתוך הזכוכית)
        lensReveal = null
        val lensWait = if (NotchPrefs.pillFrame(s) && Lens.supported() && (window == null || Lens.busy)) 170L else 0L
        if (NotchPrefs.pillFrame(s)) Lens.capture(s, pillOnScreen = window != null) { lensReveal?.invoke(); bg?.invalidate() }
        // נמתחת מהגלולה שעל המסך: זוכרים את הגודל שלה, והיא נשארת עד שהחדשה מופיעה (בלי הבהוב)
        val from = if (growNext && !instant) bg?.let { if (it.width > 0) it.width to it.height else null } else null
        growNext = false
        // התוכן יוצא מתוך המצלמה (מעבר בין השיחה להודעה)
        // גם בכל הודעה חדשה (לא רק אחרי שיחה): השם וההודעה גולשים החוצה מהחור, כל אחד לצד שלו
        val cam = (camNext || newKind == "msg") && !instant
        camNext = false
        val oldWindow = if (from != null) window else null
        if (oldWindow != null) window = null
        removeNow()
        timerText = null

        val d = s.resources.displayMetrics.density
        val screenW = s.resources.displayMetrics.widthPixels
        // מסך מסובב: המצלמה בצד, אז הגלולה למעלה באמצע המסך, בלי רווח לחור
        val landscape = s.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val c = NotchOverlay.cutout(s)
        val cx = if (landscape) screenW / 2f else c.exactCenterX() + NotchPrefs.offsetX(s) * d
        val hole = if (landscape) 0 else max(c.width(), c.height())
        val cy = if (landscape) 6 * d + (max(hole.toFloat(), 22 * d) + 18 * d) / 2f else c.exactCenterY() + NotchPrefs.offsetY(s) * d
        // גלולות קטנות (ניווט, מוזיקה, זמן שיחה): דקות כמו הסימן של ספוטיפיי בשורת המצב, צמודות לחור
        val tight = newKind == "incall" || newKind == "nav" || newKind == "musicLive"
        // כל השאר: שורה אחת, קצת יותר גבוהה מהחור (לא כרטיס גבוה), כדי שהגלולה תהיה צמודה אליו
        // כל הגלולות צרות, בגובה החור (חוץ מהנגן, שנפתח מתחת לשורת המצב)
        // המלבן שהטלפון נותן לחור גדול בהרבה מהחור שרואים, אז הגובה לפי הטקסט: שורה אחת ועוד מעט (בין 22 ל-26)
        // גלולה עם כפתורים (שיחה נכנסת, תפריט השיחה): קצת יותר גבוהה, כדי שהכפתורים יהיו ברורים
        val withButtons = newKind == "call" || newKind == "callmenu"
        val h = when {
            newKind == "player" -> max(hole + 12 * d, 30 * d).toInt()
            withButtons -> (34 * d).toInt()
            else -> (hole * 0.7f + 2 * d).coerceIn(22 * d, 26 * d).toInt()
        }
        // רוחב לפי התוכן, עד הרווח שבין השעה לסוללה (שלא נכסה אותן)
        // רחבה עד השעה ועד הסוללה (אפשר לכוון ב"גודל ומיקום"), כדי שלא יראו חתיכות של סמלים בצדדים
        // הנגן: רחב כמעט עד הקצוות (הוא נפתח מתחת לשורת המצב, אז אין שעה לכסות)
        val margin = if (newKind == "player") 10 * d else NotchPrefs.pillMargin(s) * d
        // (החור לא תמיד בדיוק באמצע המסך: הגלולה סביב החור, אז הצד הקרוב לקצה קובע את הרוחב)
        val maxW = if (landscape) min(screenW - 2 * margin, 380 * d).toInt() else (2 * (min(cx, screenW - cx) - margin)).toInt()
        // הרווח באמצע: קצת יותר מהחור עצמו (המלבן שהטלפון נותן לחור גדול מהחור שרואים), כדי שהטקסט יהיה צמוד אליו
        // (קצת יותר רחב מבעבר: אצל חלק מהטלפונים המלבן מדויק, ואותיות נכנסו מתחת למצלמה)
        // הודעה בינונית שמתחלקת לשני צידי החור: אותיות נכנסו מתחת למצלמה, אז רווח ברוחב החור המלא ועוד קצת (כמו בטקסט שזז)
        // צמוד לחור ככל האפשר (בכל הגלולות). הודעה בינונית כבר לא נחתכת: היא זזה הלוך וחזור מתחת לחור
        val gapW = holeRoom(hole, d)
        // גלולת השיחה הקטנה: צמודה ככל האפשר (רק שניות וסמל)
        val compact = newKind == "incall" || newKind == "nav" || newKind == "musicLive"
        val padW = ((if (compact) 5 else 12) * d).toInt()
        collapsedW = h
        // החור שרואים קטן מהמלבן שהטלפון נותן (בערך 60%): ממנו הגלולה יוצאת ואליו היא חוזרת
        holeScale = if (hole > 0) (hole * 0.6f / h).coerceIn(0.25f, 1f) else 0.3f

        // החלקה למעלה סוגרת (חוץ משיחה, שלא תיסגר בטעות)
        // (תפריט השיחה: החלקה למעלה סוגרת אותו לגלולה הקטנה, השיחה עצמה נשארת)
        // (שיחה נכנסת של קיצורים כשאתה במסך אחר: החלקה למעלה מכווצת לעיגול סביב המצלמה, השיחה ממשיכה לצלצל)
        val swipeCall = if (newKind == "call") callSwipe else null
        val root: FrameLayout = if (newKind in CALL_KINDS && newKind != "callmenu" && swipeCall == null) FrameLayout(s) else SwipeUpFrame(s) {
            if (kind == newKind) {
                if (swipeCall != null) swipeCall()
                else if (newKind == "callmenu") collapseMenu() else { menuOpen = false; hide() }
            }
        }
        // החלקה לצדדים על הגלולה הפתוחה: כמו על החור (למשל עוד שיר הבא)
        if (newKind != "callmenu" && newKind !in CALL_KINDS) (root as? SwipeUpFrame)?.onSideSwipe = { right -> NotchOverlay.pillSideSwipe(right) }
        // רק הרקע נמתח; התוכן כבר בגודל הסופי ורק מופיע, כדי שהטקסט לא יקפוץ בזמן המתיחה
        val b = View(s).apply {
            background = GlassDrawable(d).apply {
                cornerRadius = h / 2f
                setStroke((1.5f * d).toInt(), color)
            }
        }
        val p = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
            setPadding(padW, 0, padW, 0)
        }
        // שני צדדים, ורווח באמצע ברוחב החור (ועוד קצת), כדי שהטקסט לא יוסתר
        val left = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            alpha = 0f
        }
        val right = LinearLayout(s).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            alpha = 0f
        }
        fill(s, left, right)
        if (onTap != null) {
            p.setOnClickListener {
                onTap()
                // אם ההקשה כבר פתחה גלולה אחרת (למשל תפריט השיחה), לא סוגרים אותה
                if (window === root) hide()
            }
        }

        // רוחב לפי התוכן: כמה שצריך, עם מרווח נוח (לא צמוד), ולא יותר מהמקסימום.
        // שני הצדדים באותו רוחב, כדי שהחור יישאר בדיוק באמצע
        val maxSide = ((maxW - gapW - 2 * padW) / 2).coerceAtLeast(0)

        // תמיד נפתחת גם למטה: למעלה ליד המצלמה מי שלח / אחוזים, ומתחת הטקסט.
        // הגודל לפי הטקסט: מילה אחת = כרטיס קטן בשורה אחת, הרבה מלל = רחב יותר ועד 3 שורות
        val free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        left.measure(free, free)
        // כל ההתראות בשורה אחת (כמו הודעה), בלי כרטיס שיורד למטה:
        // הטקסט הארוך עובר לצד שמאל של החור וזז פעם אחת עד הסוף
        val expanded = extra != null
        val body: TextView? = null
        var longMarquee: MarqueeText? = null
        if (long != null) {
            left.removeAllViews()
            val flat = android.text.SpannableStringBuilder(long).also { sb ->
                var i = sb.indexOf("\n")
                while (i >= 0) {
                    sb.replace(i, i + 1, " · ")
                    i = sb.indexOf("\n")
                }
                // כותרת מודגשת (הועתק, שם האוזניות, הפנס דולק...): עד הנקודתיים או הנקודה הראשונה.
                // טקסט קצר בלי חלוקה כולו כותרת. מי שכבר הדגיש בעצמו (הודעה, שיחה, שיר) נשאר כמו שהוא
                if (sb.getSpans(0, sb.length, android.text.style.StyleSpan::class.java).isEmpty()) {
                    val str = sb.toString()
                    val cut = listOf(str.indexOf(":").let { if (it > 0) it + 1 else -1 }, str.indexOf(" · "))
                        .filter { it > 0 }.minOrNull() ?: if (str.length <= 22) str.length else -1
                    if (cut > 0) sb.setSpan(android.text.style.StyleSpan(Typeface.BOLD), 0, cut, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            val col = if (longColor == Color.WHITE) Color.rgb(225, 230, 238) else longColor
            val probe = android.text.TextPaint().apply { textSize = 12.5f * s.resources.displayMetrics.scaledDensity }
            // הטקסט מתחלק בין מילים לשני צידי החור, כך ששני הצדדים בערך באותו רוחב:
            // הגלולה באמצע סביב המצלמה, בלי חצי ריק, ושום מילה לא מתחת לחור ולא חתוכה
            right.measure(free, free)
            val iconW = right.measuredWidth
            val pad = (20 * d).toInt()
            val heb = flat.any { it in 'א'..'ת' }
            // בעברית החלק הראשון יושב מימין לחור יחד עם הסמל; באנגלית החלק השני
            val parts = if (heb) splitAtWord(flat, probe, maxSide - pad - iconW, maxSide - pad, iconW, 0)
            else splitAtWord(flat, probe, maxSide - pad, maxSide - pad - iconW, 0, iconW)
            if (parts == null && android.text.Layout.getDesiredWidth(flat, probe) + 20 * d <= maxSide) {
                // מילה אחת קצרה: בצד אחד (משמאל לחור), והסמל מימין
                left.addView(label(s, flat, 12.5f, col).apply { textDirection = View.TEXT_DIRECTION_RTL })
                right.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            } else {
                // הודעה בינונית (נכנסת בשני צידי החור): לא מתחלקת סביב החור, אלא זזה הלוך וחזור מתחתיו,
                // כך שגם מה שנופל על המצלמה נראה. קצרה וארוכה: כמו קודם
                // הודעה קצרה ("כן") עם שם ארוך: לא זזה. השם מימין לחור (מקוצר עם ...), ההודעה משמאל לו, במקום
                val body = longBody?.toString()?.replace('\n', ' ')?.trim()
                // (קובעים לפי ההודעה עצמה, בלי השם: שם ארוך לא הופך הודעה קצרה או בינונית ל"ארוכה")
                val bodyW = if (lead != null && body != null) android.text.Layout.getDesiredWidth(body, probe) else -1f
                val shortBody = bodyW >= 0 && bodyW + 20 * d <= maxSide
                val medium = bodyW >= 0 && !shortBody && bodyW <= 2 * maxSide - iconW
                if (shortBody) {
                    val nameV = label(s, "$lead:", 12.5f, Color.WHITE, bold = true).apply {
                        textDirection = View.TEXT_DIRECTION_RTL
                        maxWidth = (maxSide - iconW - (10 * d).toInt()).coerceAtLeast((60 * d).toInt())
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setSingleLine(true)
                    }
                    right.addView(nameV, 0, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (5 * d).toInt() })
                    left.addView(label(s, body!!, 12.5f, col).apply { textDirection = View.TEXT_DIRECTION_RTL })
                    right.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                } else if (parts != null && lead == null) {
                    val first = label(s, parts.first, 12.5f, col)
                    val rest = label(s, parts.second, 12.5f, col)
                    if (heb) {
                        // עברית: מתחילים מימין לחור (ליד הסמל) וממשיכים משמאל לו
                        first.textDirection = View.TEXT_DIRECTION_RTL
                        rest.textDirection = View.TEXT_DIRECTION_RTL
                        right.addView(first, 0)
                        left.addView(rest)
                    } else {
                        // אנגלית: מתחילים משמאל לחור וממשיכים מימין לו
                        first.textDirection = View.TEXT_DIRECTION_LTR
                        rest.textDirection = View.TEXT_DIRECTION_LTR
                        left.addView(first)
                        right.addView(rest, 0)
                    }
                    right.gravity = Gravity.START or Gravity.CENTER_VERTICAL
                } else {
                    // ארוך: עובר לאורך כל הגלולה וזז פעם אחת עד הסוף.
                    // בהודעה: השם נשאר קבוע ליד התמונה, ורק ההודעה עצמה זזה
                    val moving = if (lead != null && longBody != null) {
                        val nameV = label(s, "$lead:", 12.5f, Color.WHITE, bold = true).apply {
                            textDirection = View.TEXT_DIRECTION_RTL
                            // כל המקום שיש מימין לחור (ליד התמונה), ולא 110 קבוע שחתך גם שמות קצרים יחסית
                            maxWidth = (maxSide - iconW - (10 * d).toInt()).coerceAtLeast((40 * d).toInt())
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            setSingleLine(true)
                        }
                        right.addView(nameV, 0, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = (5 * d).toInt() })
                        android.text.SpannableStringBuilder(longBody.toString().replace('\n', ' ').trim())
                    } else flat
                    longMarquee = MarqueeText(s, moving, 12.5f, col).apply { pingPong = medium }
                    // לכל הרוחב: גם כשהטקסט לא ארוך מספיק כדי לזוז, הוא מתחלק שווה משני צידי המצלמה (ולא נצמד לצד אחד)
                    left.addView(longMarquee, LinearLayout.LayoutParams(-1, -2).apply { marginEnd = (4 * d).toInt() })
                }
            }
        }
        fit(left, maxSide)
        fit(right, maxSide)
        val wSpec = View.MeasureSpec.makeMeasureSpec(maxSide, View.MeasureSpec.AT_MOST)
        val hSpec = View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.AT_MOST)
        left.measure(wSpec, hSpec)
        right.measure(wSpec, hSpec)
        var side = min(max(left.measuredWidth, right.measuredWidth) + ((if (compact) 1 else 6) * d).toInt(), maxSide)
        // נגן: תמיד ברוחב המלא (בין השעה לסוללה)
        // נגן וכל הגלולות הפתוחות: תמיד ברוחב המלא, עד השעה והסוללה. רק הגלולות הקטנות (סימן שיחה, מוזיקה, ניווט) צמודות לתוכן
        // רק הנגן וטקסט ארוך שזז ברוחב המלא. כל דבר קטן (בלוטוס, טעינה, הודעה קצרה...) בגודל של מה שיש בו
        if (extra != null || longMarquee != null) side = maxSide
        // גלולות קטנות: כל צד ברוחב שלו (בגודל המלל), והגלולה זזה קצת הצידה כדי שהחור יישב בדיוק ברווח שבאמצע
        val small = extra == null && longMarquee == null
        // קצת אוויר מסביב לתוכן (בגלולות הזעירות, כמו סימן השיחה, כמעט בלי)
        val air = ((if (tight) 2 else 8) * d).toInt()
        val minSide = if (tight) 0 else (16 * d).toInt()
        // שני הצדדים תמיד באותו רוחב (של הצד הרחב יותר), כדי שהגלולה תשב בדיוק באמצע סביב המצלמה
        // ולא תזוז הצידה. הגלולה עדיין קטנה כשיש מעט תוכן
        val even = if (small) min(max(max(left.measuredWidth, right.measuredWidth) + air, minSide), maxSide) else side
        val leftW = even
        val rightW = even
        val shift = 0f

        // גובה הכרטיס לפי כמות הטקסט: כמה שורות שצריך (עד 3), ולא יותר
        var bodyH = 0
        if (body != null) {
            // רוחב לפי הטקסט: אם הוא נכנס בשתי שורות קצרות, הכרטיס לא יהיה רחב מדי.
            // עם קצת מרווח, כי מילים לא נשברות בדיוק באמצע
            body.measure(free, free)
            val lineW = body.measuredWidth
            val cardMax = maxW - 2 * padW
            val lines = ((lineW + cardMax - 1) / cardMax).coerceIn(1, 3)
            val bodyW = min(cardMax, if (lines == 1) lineW + (8 * d).toInt() else lineW / lines + (40 * d).toInt())
            side = max(side, (bodyW - gapW + 1) / 2).coerceAtMost(maxSide)
            val cardInner = 2 * side + gapW
            body.measure(
                View.MeasureSpec.makeMeasureSpec(cardInner, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            bodyH = body.measuredHeight + (2 * d).toInt()
        }
        // מתחת לטקסט: הנגן (פס התקדמות וכפתורים)
        var extraH = 0
        if (extra != null) {
            extra.measure(
                View.MeasureSpec.makeMeasureSpec(2 * side + gapW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            extraH = extra.measuredHeight + (6 * d).toInt()
            extra.alpha = 0f
        }
        val targetW = max(leftW + gapW + rightW + 2 * padW, collapsedW)
        val targetH = h + bodyH + extraH
        if (longMarquee != null) {
            // טקסט שזז: עובר לאורך כל הגלולה (גם מתחת לחור), והסמל או התמונה בקצה הימני
            right.gravity = Gravity.END or Gravity.CENTER_VERTICAL
            // הגלולה תמיד באמצע סביב החור, אז המקום שלו בתוך הטקסט ידוע. (מדידה על המסך טעתה: בזמן הפתיחה הטקסט עוד מחליק החוצה מהמצלמה)
            longMarquee.holeX = if (hole > 0) targetW / 2f - padW else -1f
            p.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
            p.addView(right, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        } else {
            p.addView(left, LinearLayout.LayoutParams(leftW, LinearLayout.LayoutParams.MATCH_PARENT))
            p.addView(View(s), LinearLayout.LayoutParams(gapW, 1))
            p.addView(right, LinearLayout.LayoutParams(rightW, LinearLayout.LayoutParams.MATCH_PARENT))
        }

        // החלון רק קצת גדול מהגלולה (מקום לקפיצה של המתיחה), ושקוף: רואים מה שמתחת.
        // לא לחרוג מלמעלה: אם החור קרוב לקצה, הגלולה יורדת קצת
        val pillTop = max(0, (cy - h / 2f).toInt())
        // החלון תמיד סימטרי סביב החור ובתוך המסך: אחרת בגלולה רחבה (הודעה בינונית) הטלפון מזיז את החלון,
        // הגלולה כבר לא באמצע סביב המצלמה, והחור מסתיר אותיות
        val roomHalf = min(cx, screenW - cx)
        val winW = max(min(targetW * 1.12f + 2 * kotlin.math.abs(shift), 2 * roomHalf).toInt(), targetW)
        if (expanded) (b.background as GradientDrawable).cornerRadius = min(h / 2f, 20 * d)
        root.addView(
            b,
            FrameLayout.LayoutParams(from?.first ?: collapsedW, from?.second ?: h, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = pillTop },
        )
        root.addView(
            p,
            FrameLayout.LayoutParams(targetW, h, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = pillTop },
        )
        b.translationX = shift
        p.translationX = shift
        if (body != null) {
            root.addView(
                body,
                FrameLayout.LayoutParams(2 * side + gapW, bodyH, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                    .apply { topMargin = pillTop + h - (6 * d).toInt() },
            )
            if (onTap != null) body.setOnClickListener { onTap(); if (window === root) hide() }
        }
        if (extra != null) {
            root.addView(
                extra,
                FrameLayout.LayoutParams(2 * side + gapW, extraH, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
                    .apply { topMargin = pillTop + h - (6 * d).toInt() + bodyH },
            )
        }

        // הנגן: נגיעה בכל מקום אחר במסך סוגרת אותו
        val lp = NotchOverlay.params(winW, pillTop + targetH + (6 * d).toInt(), (cx - winW / 2f).toInt(), 0, touchable = newKind != "dial")
        // (תפריט השיחה לא נסגר בנגיעה בחוץ: רק בהקשה עליו, בהחלקה למעלה או לבד אחרי 5 שניות)
        if (newKind == "player" || (newKind == "call" && extra != null)) {
            lp.flags = lp.flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            root.setOnTouchListener { _, e ->
                if (e.actionMasked == MotionEvent.ACTION_OUTSIDE && newKind == "call") {
                    // שיחה נכנסת: נגיעה במסך מקפלת את הכרטיס לשורה הקטנה (ממשיך לצלצל)
                    main.post { onOutside?.invoke() }
                } else if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    closedByOutside = SystemClock.elapsedRealtime()
                    menuOpen = false
                    hide()
                }
                false
            }
        }
        runCatching { wm.addView(root, lp) }.onFailure { oldWindow?.let { w -> runCatching { wm.removeView(w) } }; return }
        // הגלולה הקודמת יורדת רק אחרי שהחדשה כבר על המסך, באותו גודל ומקום
        oldWindow?.let { w -> main.postDelayed({ runCatching { wm.removeView(w) } }, 32) }
        window = root
        if (lensWait > 0) {
            root.alpha = 0f
            lensReveal = { lensReveal = null; root.alpha = 1f }
            // הצילום מתעכב: מופיעה בלי לחכות, והצילום המאוחר (שכבר יכלול אותה) לא נלקח
            main.postDelayed({ if (lensReveal != null && window === root) { Lens.cancel(); lensReveal?.invoke() } }, lensWait)
        }
        pill = p
        bg = b
        this.body = body
        kind = newKind

        // טיפה מהחור: קודם עיגול קטן "נוטף" מהמצלמה (יורד, נמתח, קופץ חזרה), ורק אז נמתח לגלולה
        // (אפשר לכבות בהגדרות: אז הגלולה נפתחת ישר)
        val drop = from == null && !instant && extra == null && NotchOverlay.service?.let { NotchPrefs.pillDrip(it) } != false
        // יוצאת מהחור: מתחילה כעיגול שחור בגודל החור, בדיוק עליו, וגדלה ממנו (לא מופיעה פתאום כעיגול נפרד)
        // (נמתחת מגלולה קיימת: בלי לצאת מהחור)
        // הנגן נפתח מהר יותר משאר הגלולות
        val fast = newKind == "player"
        // הנגן: "קפיץ". נפתח בבת אחת מהחור בגודל המלא, עם קפיצה גמישה (במקום להימתח לרוחב ואז למטה)
        val spring = fast && !instant && !quiet
        val emergeMs = if (!spring && from == null && !instant && !quiet) (if (fast) 90L else 150L) else 0L
        val startW = from?.first ?: collapsedW
        val startH = from?.second ?: h
        // כרטיס גבוה (שליש מסך) שהופך לגלולה: מתכווץ למעלה אל המצלמה (הקצה העליון נשאר), לא לאמצע
        val fromCard = from != null && startH > h * 1.5f
        if (from != null) b.translationY = if (fromCard) 0f else (h - startH) / 2f
        if (emergeMs > 0) {
            b.pivotX = collapsedW / 2f
            b.pivotY = h / 2f
            b.scaleX = holeScale; b.scaleY = holeScale; b.alpha = 0f
            b.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(emergeMs).setStartDelay(lensWait)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
        }
        val dripMs = if (drop) 320L else 0L
        val dropMs = emergeMs + dripMs + lensWait
        if (drop) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = dripMs
                startDelay = emergeMs + lensWait
                interpolator = android.view.animation.LinearInterpolator()
                addUpdateListener {
                    b.pivotX = collapsedW / 2f; b.pivotY = 0f
                    val f = it.animatedValue as Float
                    // עד 45%: יורדת ונמתחת למטה. אחר כך: חוזרת למעלה ונמעכת קצת לרוחב, ונרגעת
                    val down = if (f < 0.45f) f / 0.45f else 1f - (f - 0.45f) / 0.55f
                    val ease = (1f - kotlin.math.cos(down * Math.PI.toFloat())) / 2f
                    b.translationY = ease * 6 * d
                    val stretch = if (f < 0.45f) 1f + 0.28f * ease else 1f - 0.12f * kotlin.math.sin(((f - 0.45f) / 0.55f) * Math.PI.toFloat())
                    b.scaleY = stretch
                    b.scaleX = 1f / kotlin.math.sqrt(stretch)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        b.translationY = 0f; b.scaleX = 1f; b.scaleY = 1f
                    }
                })
                start()
            }
        }
        if (spring) {
            // טיפה שנמתחת: נקודה בגודל החור יוצאת ממנו, נמתחת כמו טיפת מים, נופלת לגודל המלא ומתנדנדת קצת.
            // הכרטיס, השורה העליונה, והנגן עצמו (תמונה, פס השיר, כפתורים) זזים יחד כגוש אחד מאותה נקודה,
            // כך שהכפתורים נפתחים מבפנים ולא מופיעים לבד אחרי הכרטיס
            val slp = b.layoutParams
            slp.width = targetW; slp.height = targetH; b.layoutParams = slp
            b.translationY = 0f
            b.alpha = 1f
            val dot = max(hole * 0.6f, 8 * d)
            val sx0 = (dot / targetW).coerceIn(0.02f, 1f)
            val sy0 = (dot / targetH).coerceIn(0.02f, 1f)
            val group = listOfNotNull<View>(b, p, extra)
            val fall = 18 * d
            extra?.alpha = 0f
            dropScale(group, b, h, sx0, sy0)
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 480
                startDelay = lensWait
                interpolator = LinearInterpolator()
                addUpdateListener {
                    if (bg !== b) { cancel(); return@addUpdateListener }
                    val f = it.animatedValue as Float
                    val e = 1f - (1f - f) * (1f - f)
                    val sx = keys(e, floatArrayOf(0f, 0.2f, 0.7f, 0.85f, 1f), floatArrayOf(sx0, sx0 * 2f, 1.04f, 0.99f, 1f))
                    val sy = keys(e, floatArrayOf(0f, 0.2f, 0.7f, 0.85f, 1f), floatArrayOf(sy0, sy0 * 3.2f, 0.9f, 1.02f, 1f))
                    dropScale(group, b, h, sx, sy)
                    // התוכן גולש למטה בתוך הטיפה ומופיע
                    val k = ((f - 0.35f) / 0.65f).coerceIn(0f, 1f)
                    extra?.alpha = k
                    extra?.translationY = -fall * (1f - k) * (1f - k)
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (bg !== b) return
                        dropScale(group, b, h, 1f, 1f)
                        extra?.alpha = 1f; extra?.translationY = 0f
                    }
                })
                start()
            }
        }
        // מתיחה אלסטית: קודם לצדדים, ואם צריך גם למטה, ועוצרת עם קפיצה קטנה ועדינה
        if (!spring) ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = dropMs
            duration = if (instant) 0L else if (fast) 360L else if (expanded) 520L else 420L
            interpolator = OvershootInterpolator(0.9f)
            addUpdateListener {
                val f = it.animatedValue as Float
                // בכרטיס: הרוחב נגמר מהר (60% מהזמן) ואז הגובה. הקפיצה הקטנה רק בסוף
                val fw = if (expanded) (f / 0.6f).coerceAtMost(1f) + max(0f, f - 1f) else f
                val fh = if (expanded) ((f - 0.35f) / 0.65f).coerceIn(0f, 1.1f) else 0f
                val lp = b.layoutParams
                lp.width = (startW + (targetW - startW) * fw).toInt().coerceAtLeast(collapsedW)
                lp.height = if (from != null) {
                    // מהגובה של הגלולה הקודמת לגובה המלא של החדשה (בכרטיס: כולל השם והכפתורים שמתחת לשורה),
                    // ומתחילה ממורכזת על החור כמו הקודמת
                    val k = f.coerceAtMost(1f)
                    b.translationY = if (fromCard) 0f else (h - startH) / 2f * (1f - k)
                    (startH + (targetH - startH) * k).toInt()
                } else (h + (bodyH + extraH) * fh).toInt().coerceAtLeast(h)
                b.layoutParams = lp
            }
            start()
        }
        // ג'לי: כשהזכוכית סיימה להיפתח היא נמעכת ונמתחת קצת, ונרגעת (רק הרקע, הכתב נשאר יציב)
        if (!instant && !quiet && !spring && NotchPrefs.pillFrame(s)) {
            val openMs = if (fast) 360L else if (expanded) 520L else 420L
            ValueAnimator.ofFloat(0f, 1f).apply {
                startDelay = dropMs + (openMs * 0.5f).toLong()
                duration = 560
                interpolator = LinearInterpolator()
                addUpdateListener {
                    if (bg !== b) { cancel(); return@addUpdateListener }
                    val f = it.animatedValue as Float
                    // גל שנחלש: לרוחב ולגובה בכיוונים הפוכים, כמו ג'לי
                    val w = kotlin.math.sin(f * 3f * Math.PI.toFloat()) * (1f - f) * (1f - f)
                    b.pivotX = b.width / 2f; b.pivotY = b.height / 2f
                    b.scaleX = 1f + 0.07f * w
                    b.scaleY = 1f - 0.12f * w
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        if (bg === b) { b.scaleX = 1f; b.scaleY = 1f }
                    }
                })
                start()
            }
        }
        val dl = if (instant) 0L else 1L
        val textDelay = if (from != null) 120L else 220L
        if (cam) {
            // יוצא מהמצלמה: כל צד מתחיל קטן וצמוד לחור, וגולש החוצה לצד שלו
            val go = (gapW / 2f + side * 0.55f)
            left.pivotX = leftW.toFloat(); left.pivotY = h / 2f
            right.pivotX = 0f; right.pivotY = h / 2f
            left.translationX = go; right.translationX = -go
            left.scaleX = 0.3f; left.scaleY = 0.3f; right.scaleX = 0.3f; right.scaleY = 0.3f
            listOf(left, right).forEach { v ->
                v.animate().alpha(1f).translationX(0f).scaleX(1f).scaleY(1f)
                    .setStartDelay(160L + dropMs).setDuration(380)
                    .setInterpolator(android.view.animation.DecelerateInterpolator(1.8f)).start()
            }
        } else {
            left.animate().alpha(1f).setStartDelay(textDelay * dl + dropMs).setDuration(180 * dl).start()
            right.animate().alpha(1f).setStartDelay(textDelay * dl + dropMs).setDuration(180 * dl).start()
        }
        body?.animate()?.alpha(1f)?.setStartDelay(340 + lensWait)?.setDuration(180)?.start()
        if (!spring) extra?.animate()?.alpha(1f)?.setStartDelay((if (fast) 200L else 360L) + lensWait)?.setDuration(160)?.start()
        this.extra = extra
        if (quiet) {
            // מסך נעול: מציגים מיד, בלי לחכות לאנימציה
            left.animate().cancel(); right.animate().cancel()
            left.alpha = 1f; right.alpha = 1f
            extra?.animate()?.cancel(); extra?.alpha = 1f
            val blp = b.layoutParams
            blp.width = targetW; blp.height = targetH; b.layoutParams = blp
        }
        // מסך נעול או כבוי: אנדרואיד לפעמים לא מריץ את האנימציה, והטקסט נשאר שקוף (שחור על שחור).
        // ליתר ביטחון: אחרי רגע הכול מוצג בכל מקרה, ברוחב המלא
        main.postDelayed({
            // נסגרת כבר (kind ריק): לא מחזירים את הטקסט והכפתורים, אחרת הם נשארים לבד בלי המסגרת
            if (window !== root || kind == null) return@postDelayed
            left.animate().cancel(); right.animate().cancel(); extra?.animate()?.cancel()
            left.alpha = 1f; right.alpha = 1f; extra?.alpha = 1f
            left.translationX = 0f; right.translationX = 0f
            left.scaleX = 1f; left.scaleY = 1f; right.scaleX = 1f; right.scaleY = 1f
            if (b.alpha < 1f || b.scaleX < 1f) { b.animate().cancel(); b.scaleX = 1f; b.scaleY = 1f; b.alpha = 1f }
            val blp = b.layoutParams
            if (blp.width < targetW || blp.height < targetH) { blp.width = targetW; blp.height = targetH; b.layoutParams = blp }
        }, 750 + dropMs)

        if (autoMs != null) main.postDelayed(autoClose, autoMs)
        // טקסט שזז: נסגרת רק אחרי שסיים לזוז, ועוד שנייה לקרוא את הסוף
        if (autoMs != null) longMarquee?.let { m ->
            m.post {
                if (window !== root) return@post
                main.removeCallbacks(autoClose)
                main.postDelayed(autoClose, max(2500L, m.durationMs(m.width) + 900L).coerceAtMost(7000L))
            }
        }
    }

    /** מתכווצת חזרה לעיגול ונעלמת */
    fun hide() {
        if (kind == "callmenu") menuOpen = false
        main.removeCallbacks(autoClose)
        val p = pill ?: return removeNow()
        val b = bg ?: return removeNow()
        val wasPlayer = kind == "player"
        kind = null
        if (wasPlayer) p.animate().alpha(0f).setDuration(120).start()
        if (wasPlayer) {
            // הנגן: ההפך מהפתיחה. התוכן נאסף למעלה בתוך הטיפה, והכל יחד (הכרטיס, הכפתורים, פס השיר)
            // נמעך קצת, נאסף לטיפה ונבלע בחור. שום דבר לא נשאר מאחור בלי הכרטיס
            outline?.animate()?.alpha(0f)?.setDuration(80)?.start()
            outline = null
            main.removeCallbacks(playerTick)
            val ex = extra
            val group = listOfNotNull<View>(b, p, ex)
            group.forEach { it.animate().cancel() }
            val h = p.height.takeIf { it > 0 } ?: b.height
            val d = p.resources.displayMetrics.density
            val dot = 8 * d
            val sx0 = (dot / b.width.coerceAtLeast(1)).coerceIn(0.02f, 1f)
            val sy0 = (dot / b.height.coerceAtLeast(1)).coerceIn(0.02f, 1f)
            val rise = 16 * d
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 330
                interpolator = LinearInterpolator()
                addUpdateListener {
                    if (pill !== p) { cancel(); return@addUpdateListener }
                    val f = it.animatedValue as Float
                    val e = f * f
                    val sx = keys(e, floatArrayOf(0f, 0.3f, 0.8f, 1f), floatArrayOf(1f, 1.03f, sx0 * 2f, sx0))
                    val sy = keys(e, floatArrayOf(0f, 0.3f, 0.8f, 1f), floatArrayOf(1f, 0.9f, sy0 * 3.2f, sy0))
                    dropScale(group, b, h, sx, sy)
                    val k = (f / 0.45f).coerceIn(0f, 1f)
                    ex?.alpha = 1f - k
                    ex?.translationY = -rise * k
                    p.alpha = 1f - k
                    b.alpha = if (f > 0.85f) (1f - f) / 0.15f else 1f
                }
                start()
            }
            main.postDelayed({ if (pill === p) removeNow() }, 360)
            return
        }
        outline?.animate()?.alpha(0f)?.setDuration(100)?.start()
        outline = null
        main.removeCallbacks(playerTick)
        val w0 = b.width.coerceAtLeast(collapsedW)
        val h0 = b.height
        val hMin = p.height.takeIf { it > 0 } ?: h0
        // התוכן (הטקסט, הכפתורים של השיחה, ההודעה) נסגר ביחד עם המסגרת ובתוכה: מתכווץ איתה לאמצע ודוהה,
        // ולא נשאר רגע לבד בלי רקע אחרי שהמסגרת כבר נעלמה
        val under = listOfNotNull<View>(body, extra)
        val inside = listOf<View>(p) + under
        inside.forEach { v -> v.animate().cancel(); v.pivotX = v.width / 2f; v.pivotY = 0f }
        val bodyH0 = (h0 - hMin).coerceAtLeast(1)
        ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 240
            interpolator = AccelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                val lp = b.layoutParams
                lp.width = (collapsedW + (w0 - collapsedW) * f).toInt()
                lp.height = (hMin + (h0 - hMin) * f).toInt()
                b.layoutParams = lp
                val sx = (lp.width.toFloat() / w0).coerceIn(0f, 1f)
                val sy = ((lp.height - hMin).toFloat() / bodyH0).coerceIn(0f, 1f)
                val a = (f * 1.6f - 0.25f).coerceIn(0f, 1f)
                p.scaleX = sx; p.alpha = a
                under.forEach { v -> v.scaleX = sx; v.scaleY = sy; v.alpha = a * sy }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    // נכנסת חזרה לחור: העיגול מתכווץ לגודל החור, בדיוק עליו, ונעלם בתוכו
                    if (pill !== p) return
                    b.pivotX = b.width / 2f
                    b.pivotY = b.height / 2f
                    b.animate().scaleX(holeScale).scaleY(holeScale).alpha(0f).setDuration(150)
                        .setInterpolator(AccelerateInterpolator()).start()
                }
            })
            start()
        }
        main.postDelayed({ if (pill === p) removeNow() }, 430)
    }

    /** כפתור זכוכית עגול ושקוף לנגן, עם הסמל באמצע. הכפתור הראשי (הפעלה / השהיה) קצת יותר בהיר */
    private fun glassButton(ctx: Context, icon: Int, main: Boolean): android.graphics.drawable.Drawable {
        val d = ctx.resources.displayMetrics.density
        val ring = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            orientation = GradientDrawable.Orientation.TOP_BOTTOM
            // שקוף לגמרי: רק נצנוץ דק למעלה ומסגרת דקה, הרקע של הזכוכית נראה דרכו
            colors = intArrayOf(Color.argb(if (main) 26 else 18, 255, 255, 255), Color.TRANSPARENT)
            setStroke((1 * d).toInt().coerceAtLeast(1), Color.argb(if (main) 120 else 90, 255, 255, 255))
        }
        val sym = ctx.getDrawable(icon)!!.mutate().apply { setTint(Color.WHITE) }
        val inset = ((if (main) 11 else 10) * d).toInt()
        return android.graphics.drawable.LayerDrawable(arrayOf(ring, android.graphics.drawable.InsetDrawable(sym, inset)))
    }

    /** מכווץ / מותח כמה חלונות יחד מאותה נקודה (מרכז החור), כאילו הם גוש אחד */
    private fun dropScale(views: List<View>, anchor: View, h: Int, sx: Float, sy: Float) {
        val py = anchor.top + h / 2f
        views.forEach { v ->
            v.pivotX = v.width / 2f
            v.pivotY = py - v.top
            v.scaleX = sx
            v.scaleY = sy
        }
    }

    /** ערך בין נקודות (קו ישר בין כל שתיים) */
    private fun keys(f: Float, at: FloatArray, v: FloatArray): Float {
        if (f <= at[0]) return v[0]
        for (i in 1 until at.size) if (f <= at[i]) {
            val t = (f - at[i - 1]) / (at[i] - at[i - 1])
            return v[i - 1] + (v[i] - v[i - 1]) * t
        }
        return v.last()
    }

    private fun removeNow() {
        shownKey = null
        window?.let { w -> runCatching { NotchOverlay.wm?.removeView(w) } }
        window = null
        pill = null
        bg = null
        body = null
        extra = null
        outline = null
        main.removeCallbacks(playerTick)
        kind = null
    }

    /**
     * צד שלא נכנס: קודם מקטינים קצת את הכתב, ואם עדיין ארוך מקצרים רק את הטקסט,
     * כך שהעיגולים והכפתורים תמיד נשארים שלמים
     */
    /**
     * מחלק טקסט לשני חלקים בין מילים: החלק הראשון עד maxFirst והשני עד maxRest.
     * בוחר את החלוקה הכי מאוזנת. null אם אי אפשר (טקסט ארוך מדי לשני הצדדים)
     */
    private fun splitAtWord(
        text: CharSequence,
        paint: android.text.TextPaint,
        maxFirst: Int,
        maxRest: Int,
        firstExtra: Int = 0,
        restExtra: Int = 0,
    ): Pair<CharSequence, CharSequence>? {
        var best: Pair<CharSequence, CharSequence>? = null
        var bestDiff = Float.MAX_VALUE
        for (i in text.indices) {
            if (text[i] != ' ') continue
            val a = text.subSequence(0, i).trimEnd()
            val b = text.subSequence(i + 1, text.length).trimStart()
            if (a.isEmpty() || b.isEmpty()) continue
            val wa = android.text.Layout.getDesiredWidth(a, paint)
            val wb = android.text.Layout.getDesiredWidth(b, paint)
            if (wa <= maxFirst && wb <= maxRest) {
                // מאזנים את שני הצדדים כולל מה שכבר יושב בהם (הסמל), כדי שהגלולה תהיה צמודה
                val diff = kotlin.math.abs((wa + firstExtra) - (wb + restExtra))
                if (diff < bestDiff) { bestDiff = diff; best = a to b }
            }
        }
        return best
    }

    private fun fit(side: LinearLayout, maxSide: Int) {
        val free = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        side.measure(free, free)
        val need = side.measuredWidth
        if (need <= maxSide || need == 0) return
        // כל הטקסטים בצד, גם אלה שבתוך שורות פנימיות (שם מעל הודעה וכו')
        val texts = ArrayList<TextView>()
        fun collect(v: View) {
            if (v is TextView) {
                if (v.layoutParams == null || v.layoutParams.width == LinearLayout.LayoutParams.WRAP_CONTENT) texts.add(v)
            } else if (v is android.view.ViewGroup) {
                for (i in 0 until v.childCount) collect(v.getChildAt(i))
            }
        }
        collect(side)
        // טקסט שמסומן STATIC (השם בתפריט השיחה): רק הוא מתקצר, לא זז, ונחתך ב-"…" בסוף.
        // הזמן והכפתורים לידו נשארים בדיוק כמו שהם
        val fixed = texts.filter { it.tag == STATIC }
        if (fixed.isNotEmpty()) {
            fixed.forEach { it.setTextSize(TypedValue.COMPLEX_UNIT_PX, it.textSize * 0.9f) }
            side.measure(free, free)
            val over = side.measuredWidth - maxSide
            if (over > 0) {
                val minW = (40 * side.resources.displayMetrics.density).toInt()
                fixed.forEach { t ->
                    t.measure(free, free)
                    t.maxWidth = (t.measuredWidth - over).coerceAtLeast(minW)
                    t.isSingleLine = true
                    t.ellipsize = TextUtils.TruncateAt.END
                }
            }
            return
        }
        if (texts.isNotEmpty()) {
            // קודם מקטינים קצת את הכתב
            val scale = max(0.85f, maxSide.toFloat() / need)
            texts.forEach { it.setTextSize(TypedValue.COMPLEX_UNIT_PX, it.textSize * scale) }
            // ואם עדיין ארוך: הטקסט לא נחתך ב-"…" אלא זז בתוך המקום שיש לו, כך שכל מילה נקראת
            repeat(4) {
                side.measure(free, free)
                val over = side.measuredWidth - maxSide
                if (over <= 0) return
                val minW = (24 * side.resources.displayMetrics.density).toInt()
                texts.forEach { t ->
                    t.measure(free, free)
                    t.maxWidth = (t.measuredWidth - over).coerceAtLeast(minW)
                    t.isSingleLine = true
                    t.ellipsize = TextUtils.TruncateAt.MARQUEE
                    t.marqueeRepeatLimit = -1
                    t.isHorizontalFadingEdgeEnabled = true
                    t.isSelected = true
                }
            }
        }
        // עדיין לא נכנס (כמה כפתורים בצד אחד): מקטינים את הכפתורים והמרווחים שלהם באותו יחס,
        // כדי שאף כפתור לא ייחתך בקצה הגלולה
        side.measure(free, free)
        val total = side.measuredWidth
        if (total <= maxSide) return
        val ratio = (maxSide - 1).toFloat() / total
        for (i in 0 until side.childCount) {
            val v = side.getChildAt(i)
            val lp = v.layoutParams as? LinearLayout.LayoutParams ?: continue
            if (lp.width > 0) lp.width = (lp.width * ratio).toInt()
            if (lp.height > 0) lp.height = (lp.height * ratio).toInt()
            lp.marginStart = (lp.marginStart * ratio).toInt()
            lp.marginEnd = (lp.marginEnd * ratio).toInt()
            v.layoutParams = lp
            if (v is ImageView) {
                v.setPadding((v.paddingLeft * ratio).toInt(), (v.paddingTop * ratio).toInt(), (v.paddingRight * ratio).toInt(), (v.paddingBottom * ratio).toInt())
            }
        }
    }

    /** כפתור "דוגמא" במסך הבית: מראה איך תיראה הגלולה, גם כשהמתגים כבויים */
    /** הדגמה במילים (לאפשרויות שאין להן מראה משלהן): הגלולה יוצאת מהמצלמה עם הסבר קצר של מה זה עושה */
    fun explain(icon: String, text: String) {
        val s = NotchOverlay.service ?: return
        val col = NotchPrefs.tint(s, "msg", Color.rgb(42, 212, 154))
        demoMode = true
        try {
            show("explain", 320, col, 5000, onTap = null, long = text) { ctx, _, right ->
                right.addView(label(ctx, icon, 15f, Color.WHITE))
            }
        } finally {
            demoMode = false
        }
    }

    /** תמונת פרופיל לדוגמה (עיגול כתום עם האות ד), בשביל ההדגמות */
    private fun demoFace(c: Context): Bitmap {
        val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.LinearGradient(0f, 0f, 96f, 96f, Color.rgb(240, 160, 96), Color.rgb(192, 57, 43), android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, 96f, 96f, p)
        p.shader = null
        p.color = Color.WHITE
        p.textSize = 52f
        p.textAlign = android.graphics.Paint.Align.CENTER
        p.isFakeBoldText = true
        cv.drawText("ד", 48f, 66f, p)
        return b
    }

    /** תמונה קטנה לדוגמה (כאילו נשלחה תמונה בהודעה) */
    private fun demoThumb(c: Context): Bitmap {
        val b = Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.shader = android.graphics.LinearGradient(0f, 0f, 0f, 80f, Color.rgb(90, 170, 255), Color.rgb(255, 200, 120), android.graphics.Shader.TileMode.CLAMP)
        cv.drawRect(0f, 0f, 120f, 80f, p)
        p.shader = null
        p.color = Color.rgb(40, 120, 60)
        cv.drawCircle(30f, 90f, 45f, p)
        cv.drawCircle(95f, 95f, 50f, p)
        return b
    }

    fun demo(type: String): Boolean {
        val s = NotchOverlay.service ?: return false
        if (inCallPill()) return true
        val grey = Color.rgb(210, 216, 228)
        when (type) {
            "msg", "long", "photo" -> {
                // בדיוק כמו הודעה אמיתית מוואטסאפ: תמונה של השולח (אם "התמונה של מי ששלח" דלוק), סמל וואטסאפ בפינה,
                // ומסגרת בצבע מהתמונה (אם "צבע המסגרת לפי התמונה" דלוק)
                val green = NotchPrefs.tint(NotchOverlay.service, "msg", Color.rgb(37, 211, 102))
                val text = if (type == "long") "אני כבר בדרך, תגיד לי אם צריך להביא משהו מהסופר?" else "מה קורה?"
                val face = if (NotchPrefs.pillPhoto(s) || type == "photo") demoFace(s) else null
                val thumb = if (type == "photo") demoThumb(s) else null
                val frame = if (face != null && NotchPrefs.pillPhotoColor(s)) vivid(face) ?: green else green
                msgRow("דני", text, frame, null, face, thumb, "com.whatsapp")?.let { closeAfterMarquee(it) }
            }
            "torch" -> {
                // כמו כשהפנס באמת דולק (בלי להדליק אותו)
                val yellow = Color.rgb(255, 213, 74)
                show("torch", 220, yellow, 4000, onTap = { hide() }, long = "הפנס דולק · הקש לכבות", longColor = yellow) { ctx, _, right ->
                    right.addView(LineIcon(ctx, "torch", yellow))
                }
            }
            "charge" -> {
                val green = NotchPrefs.tint(NotchOverlay.service, "charge", Color.rgb(62, 209, 140))
                val b = Battery.read(s, null)
                val text = "מלאה בעוד שעה ו-10 דק׳"
                show("charge", 240, green, 2500, onTap = null, long = text) { ctx, left, right ->
                    right.addView(label(ctx, "${b.percent}%", 14.5f, green, bold = true))
                    right.addView(LineIcon(ctx, "bolt", green))
                    left.addView(label(ctx, text, 13.5f, Color.WHITE))
                }
            }
            "lowbat" -> showLowBattery(15, LowBattery.top(s).ifEmpty { listOf(Triple("com.google.android.youtube", "יוטיוב", 38), Triple("com.waze", "וויז", 21), Triple("com.whatsapp", "וואטסאפ", 9)) })
            "music" -> {
                val purple = NotchPrefs.tint(NotchOverlay.service, "music", Color.rgb(179, 136, 255))
                show("music", 240, purple, 3500, onTap = null, long = "שיר לדוגמא") { ctx, left, right ->
                    right.addView(label(ctx, "♪", 14f, purple, bold = true))
                    left.addView(label(ctx, "שיר לדוגמא", 13.5f, Color.WHITE))
                }
            }
            // הדמיות לכל סוג בגלולה החיה, גם כשהמתג שלו כבוי
            else -> {
                demoMode = true
                try {
                    when (type) {
                        "call" -> {
                            showCall("demo", "אמא", null, null)
                            main.postDelayed({ callNotificationRemoved("demo") }, 4000)
                        }
                        "live" -> {
                            if (kind != null) removeNow()
                            musicLive(null)
                            musicProgress(0.4f)
                            main.postDelayed({ if (kind == "musicLive" && NotchOverlay.playingController(s) == null) hide() }, 4500)
                        }
                        "song" -> {
                            if (kind != "musicLive") {
                                if (kind != null) removeNow()
                                musicLive(null)
                            }
                            main.postDelayed({
                                demoMode = true
                                try { showMusic("שיר לדוגמא") } finally { demoMode = false }
                            }, 700)
                            main.postDelayed({ if (kind == "musicLive" && NotchOverlay.playingController(s) == null) hide() }, 5500)
                        }
                        "nav" -> {
                            if (kind != null) removeNow()
                            showNav("demo", "com.waze", "בעוד 300 מ׳", "פנה ימינה לרחוב הרצל", null, null)
                            main.postDelayed({ navEnded("demo") }, 5000)
                        }
                        "buds" -> showEarbuds("Galaxy Buds", 80)
                        "download" -> showDownloaded("סידור.pdf", null)
                        "shot" -> showScreenshot(null, android.net.Uri.EMPTY)
                        "code" -> showCode("482913")
                        "clip" -> showClip("רחוב הרצל 10, ירושלים")
                        "player", "player_progress", "player_skip", "player_cover" -> {
                            // הנגן צריך שיר אמיתי שמתנגן; אם אין, אומרים את זה בגלולה עצמה
                            val c = NotchOverlay.playingController(s)
                            if (kind != null) removeNow()
                            // בכל הדמיה רק מה שהמתג שלה מוסיף, כדי לראות את ההבדל: נגן בסיסי, או רק הפס, רק קודם/הבא, רק התמונה
                            val only = when (type) {
                                "player_progress" -> Triple(true, false, false)
                                "player_skip" -> Triple(false, true, false)
                                "player_cover" -> Triple(false, false, true)
                                else -> Triple(false, false, false)
                            }
                            if (c != null) showPlayer(c, only)
                            else {
                                val purple = NotchPrefs.tint(s, "music", Color.rgb(179, 136, 255))
                                show("music", 240, purple, 3000, onTap = null, long = "תפעיל שיר, ואז ▶ יראה את הנגן") { ctx, _, right ->
                                    right.addView(label(ctx, "♪", 14f, purple, bold = true))
                                }
                            }
                        }
                    }
                } finally {
                    demoMode = false
                }
            }
        }
        return true
    }

    /** בזמן הדמיה: מראים גם כשהמתג של הסוג כבוי */
    private var demoMode = false

    /** נכנסו לאפליקציה שבה קיצורים כבוי: סוגרים, חוץ משיחה */
    fun hideUnlessCall() {
        if (kind != null && !inCallPill()) hide()
    }

    // ---------- פנס ----------
    private val torchAgain = Runnable { torchChanged(true, again = true) }

    /** הפנס נדלק: גלולה זוהרת שמזכירה (ושוב כל שתי דקות כל עוד הוא דולק). הקשה מכבה. נכבה: הגלולה נסגרת */
    fun torchChanged(on: Boolean, again: Boolean = false) {
        val s = NotchOverlay.service ?: return
        main.removeCallbacks(torchAgain)
        if (!on) {
            if (kind == "torch") hide()
            return
        }
        if (!NotchPrefs.pill(s) || !NotchPrefs.pillTorch(s)) return
        main.postDelayed(torchAgain, 120_000)
        // לא מפריעים לשיחה, לנגן או להודעה שמוצגת עכשיו
        if (inCallPill() || kind == "player" || (again && kind != null)) return
        val yellow = Color.rgb(255, 213, 74)
        show("torch", 220, yellow, if (again) 3500 else 5000, onTap = { TorchCtl.off(s) }, long = "הפנס דולק · הקש לכבות", longColor = yellow) { ctx, _, right ->
            right.addView(LineIcon(ctx, "torch", yellow))
        }
    }

    // ---------- הפוך = שקט ----------
    /** הטלפון הורם אחרי שהיה הפוך: מה הגיע בינתיים (או רק שהצלצול חזר) */
    fun showFaceUp(summary: String?) {
        val s = NotchOverlay.service ?: return
        if (!NotchPrefs.pill(s) || inCallPill()) return
        val blue = Color.rgb(138, 180, 255)
        val text = summary?.let { "בזמן שהיה הפוך · $it" } ?: "הצלצול חזר"
        show("faceup", 280, blue, if (summary != null) 5000 else 2500, onTap = null, long = text) { ctx, _, right ->
            right.addView(LineIcon(ctx, if (summary != null) "phone" else "bell", blue))
        }
    }

    // ---------- קצוות זוהרים ----------
    private var glowView: View? = null

    /** הקצוות של המסך, מסביב לפינות העגולות, זוהרים לרגע בצבע של ההודעה */
    fun edgeGlow(color: Int) {
        val s = NotchOverlay.service ?: return
        val wm = NotchOverlay.wm ?: return
        if (NotchOverlay.offHere() || NotchOverlay.pillBlocked("msg")) return
        glowView?.let { runCatching { wm.removeView(it) } }
        val d = s.resources.displayMetrics.density
        val bounds = if (android.os.Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds
        else android.graphics.Rect(0, 0, s.resources.displayMetrics.widthPixels, s.resources.displayMetrics.heightPixels)
        val radius = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                s.getSystemService(android.hardware.display.DisplayManager::class.java)
                    ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
                    ?.getRoundedCorner(android.view.RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat()
            } else null
        }.getOrNull()?.takeIf { it > 0f } ?: (40 * d)
        val v = object : View(s) {
            val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { style = android.graphics.Paint.Style.STROKE }
            val r = android.graphics.RectF()
            override fun onDraw(c: android.graphics.Canvas) {
                // כמה קווים, מהרחב והשקוף אל הצר והחזק: נראה כמו זוהר רך, בלי עומס על הטלפון
                for (i in 6 downTo 0) {
                    val w = (2.5f + i * 2.2f) * d
                    p.strokeWidth = w
                    p.color = color
                    p.alpha = if (i == 0) 255 else (150 / (i + 1))
                    r.set(w / 2f, w / 2f, width - w / 2f, height - w / 2f)
                    val rr = (radius - w / 2f).coerceAtLeast(0f)
                    c.drawRoundRect(r, rr, rr, p)
                }
            }
        }
        v.alpha = 0f
        val lp = NotchOverlay.params(bounds.width(), bounds.height(), 0, 0, touchable = false)
        runCatching { wm.addView(v, lp) }.onFailure { return }
        glowView = v
        ValueAnimator.ofFloat(0f, 1f, 0.35f, 1f, 0f).apply {
            duration = 1800
            addUpdateListener { v.alpha = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    runCatching { wm.removeView(v) }
                    if (glowView === v) glowView = null
                }
            })
            start()
        }
    }

    // ---------- רכיבים קטנים ----------


    private fun label(ctx: Context, text: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        this.text = text
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        // טקסט בעברית נכתב מימין לשמאל: סימן שאלה ושלוש נקודות בסוף המשפט, לא בתחילתו
        textDirection = View.TEXT_DIRECTION_ANY_RTL
        if (bold) typeface = Typeface.DEFAULT_BOLD
        val d = ctx.resources.displayMetrics.density
        setPadding((4 * d).toInt(), 0, (4 * d).toInt(), 0)
        // צל דק: הכתב נשאר חד גם כשהזכוכית שקופה קצת מעל מסך בהיר
        setShadowLayer(1.5f * d, 0f, 0.5f * d, Color.argb(150, 0, 0, 0))
    }

    /** עיגול עם האות הראשונה של השם */
    private fun letter(ctx: Context, name: String, color: Int): TextView {
        val d = ctx.resources.displayMetrics.density
        return TextView(ctx).apply {
            text = name.trim().take(1)
            setTextColor(Color.BLACK)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams((22 * d).toInt(), (22 * d).toInt())
        }
    }

    private fun button(ctx: Context, symbol: String, color: Int, onClick: () -> Unit): TextView {
        val d = ctx.resources.displayMetrics.density
        return TextView(ctx).apply {
            text = symbol
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
            }
            layoutParams = LinearLayout.LayoutParams((28 * d).toInt(), (28 * d).toInt()).apply {
                marginStart = (2 * d).toInt()
                marginEnd = (2 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }
}

/**
 * חלון של גלולה שאפשר לסגור בהחלקה למעלה: הגלולה עולה עם האצבע,
 * ואם מחליקים מספיק היא נסגרת. החלקה קצרה מדי מחזירה אותה למקום.
 * תופס את ההחלקה לפני הכפתורים שבתוכה, כך שלחיצה רגילה עדיין עובדת.
 */
@SuppressLint("ViewConstructor")
class SwipeUpFrame(ctx: Context, private val onSwipeUp: () -> Unit) : FrameLayout(ctx) {
    /** החלקה לצדדים על הגלולה: עושה מה שהחלקה על החור עושה (למשל שיר הבא), גם כשהגלולה פתוחה */
    var onSideSwipe: ((right: Boolean) -> Unit)? = null
    private var side = false
    private val d = ctx.resources.displayMetrics.density
    private val slop = android.view.ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var done = false

    private fun lift(dy: Float) {
        for (i in 0 until childCount) getChildAt(i).translationY = dy
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; dragging = false; done = false; side = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dy = e.rawY - downY
                val dx = e.rawX - downX
                if (onSideSwipe != null && kotlin.math.abs(dx) > 18 * d && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.2f) {
                    side = true
                    return true
                }
                if (-dy > slop / 2f && -dy > kotlin.math.abs(dx)) {
                    dragging = true
                    return true
                }
            }
        }
        return false
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            // נגיעה בחלק שאין בו כפתור: לוקחים אותה, כדי לקבל את ההחלקה
            MotionEvent.ACTION_DOWN -> {
                downX = e.rawX; downY = e.rawY; dragging = false; done = false; side = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - downX
                val rawDy = e.rawY - downY
                if (!dragging && !side && onSideSwipe != null && kotlin.math.abs(dx) > 18 * d && kotlin.math.abs(dx) > kotlin.math.abs(rawDy) * 1.2f) side = true
                val dy = rawDy.coerceAtMost(0f)
                if (!side && !dragging && -dy > slop / 2f && -dy > kotlin.math.abs(dx)) dragging = true
                if (dragging && !done) lift(dy * 0.6f)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // החלקה לצדדים: כמו החלקה על החור (שיר הבא / הקודם וכו')
                if (side && !done && e.actionMasked == MotionEvent.ACTION_UP) {
                    done = true
                    onSideSwipe?.invoke(e.rawX - downX > 0)
                }
                // כל החלקה למעלה סוגרת, גם קצרה מאוד
                if (dragging && !done) {
                    done = true
                    onSwipeUp()
                }
                dragging = false
                side = false
            }
        }
        return true
    }
}

/**
 * טקסט בשורה אחת שזז פעם אחת: קודם רואים את ההתחלה (בעברית מימין), אחרי רגע הוא זז לאט
 * עד שרואים את הסוף, ונעצר. טקסט קצר שנכנס לא זז. הקצוות נמוגים כדי שהמעבר ייראה רך
 */
@SuppressLint("ViewConstructor")
class MarqueeText(ctx: Context, raw: CharSequence, sp: Float, color: Int) : View(ctx), LensInk {
    private val baseInk = color
    override fun lensInk(light: Boolean, glass: Boolean) {
        paint.color = lensInkFor(baseInk, light)
        (text as? android.text.Spannable)?.let { lensSpans(it, light) }
        paint.setShadowLayer(if (glass) 0f else 1.5f * d, 0f, 0.5f * d, Color.argb(150, 0, 0, 0))
        invalidate()
    }
    // תמיד שורה אחת: כל ירידת שורה (גם בשיר, בניווט או בהודעה) הופכת לנקודה, אף פעם לא שתי שורות זו על זו
    private val text: CharSequence = android.text.SpannableStringBuilder(raw).also { b ->
        var i = b.length - 1
        while (i >= 0) {
            if (b[i] == '\n' || b[i] == '\r' || b[i] == ' ' || b[i] == ' ') {
                var start = i
                while (start > 0 && (b[start - 1].isWhitespace())) start--
                var end = i + 1
                while (end < b.length && b[end].isWhitespace()) end++
                b.replace(start, end, if (start == 0 || end == b.length) "" else " · ")
                i = start - 1
            } else i--
        }
    }
    private val d = ctx.resources.displayMetrics.density
    private val paint = android.text.TextPaint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = sp * ctx.resources.displayMetrics.scaledDensity
        setShadowLayer(1.5f * ctx.resources.displayMetrics.density, 0f, 0.5f * ctx.resources.displayMetrics.density, Color.argb(150, 0, 0, 0))
    }
    private val textW = kotlin.math.ceil(android.text.Layout.getDesiredWidth(text, paint)).toInt() + 2
    // יש עברית: נקרא מימין וזז ימינה. רק אנגלית: נקרא משמאל וזז שמאלה
    private val heb = text.any { it in 'א'..'ת' }
    private val layout: android.text.StaticLayout =
        android.text.StaticLayout.Builder.obtain(text, 0, text.length, paint, textW)
            // תמיד מימין לשמאל: גם כשהשם או השיר באנגלית, הדבר הראשון (השם) מימין וההמשך משמאל
            .setTextDirection(if (heb) android.text.TextDirectionHeuristics.RTL else android.text.TextDirectionHeuristics.LTR)
            .setAlignment(android.text.Layout.Alignment.ALIGN_NORMAL)
            .setMaxLines(1)
            .build()

    // החור של המצלמה: הטקסט "קופץ" מעליו (רווח במקום החור), כך ששום אות לא מוסתרת מאחוריו
    private val holeGap: Int = run {
        val s = NotchOverlay.service
        if (s == null) 0 else holeRoom(max(NotchOverlay.cutout(s).width(), NotchOverlay.cutout(s).height()), d)
    }

    /**
     * הלוך וחזור (הודעה בינונית): הטקסט רציף (בלי רווח בשביל החור), וזז לאט לצד אחד, עוצר רגע וחוזר,
     * שוב ושוב. כל מילה שנופלת מתחת לחור יוצאת ממנו בתנועה. טווח התנועה: מה שלא נכנס, ולפחות רוחב החור
     */
    var pingPong = false
    /** אמצע החור בתוך הטקסט הזה, או -1 = אין חור */
    var holeX = -1f
    private var gapL = -1f // איפה מתחיל הרווח (בתוך הטקסט הזה), או -1 אם החור לא נופל עליו
    private var gap = 0f

    private var offset = 0f
    private var anim: ValueAnimator? = null
    private val fade = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_OUT)
    }

    /** זמן התנועה: תמיד באותה מהירות קריאה (גם בהודעה ארוכה). הגלולה עדיין נסגרת אחרי אותו זמן כמו קודם */
    private fun moveMs(extra: Float): Long = (extra / (90 * d) * 1000).toLong()

    companion object {
        const val MAX_MOVE_MS = 5600L
    }

    /** כמה זמן כל התנועה לוקחת (כדי שהגלולה תיסגר רק אחרי שקראו הכול) */
    /** הלוך וחזור: כמה זמן התנועה לכל כיוון, וכמה עוצרים בכל קצה */
    private fun pingMoveMs(width: Int): Long {
        val (a, b) = pingEnds(width)
        return max(700L, moveMs(kotlin.math.abs(b - a)))
    }

    /**
     * עד איפה מותר לטקסט להגיע מימין: עד סוף השורה. אבל כשהשם ממלא את הצד הימני ונשאר ממש מעט מקום
     * מימין לחור, הטקסט נשאר כולו משמאל לחור (אחרת תחילת ההודעה עומדת מאחורי המצלמה)
     */
    private fun pingRight(w: Int): Float {
        if (holeX <= 0f || holeGap <= 0) return w.toFloat()
        return if (w - (holeX + holeGap / 2f) < 48 * d) holeX - holeGap / 2f - 4 * d else w.toFloat()
    }

    /** איפה הטקסט מתחיל ואיפה הוא נגמר. מתחילים כשרואים את תחילת ההודעה, ומסיימים אחרי שכל אות נראתה */
    private fun pingEnds(w: Int): Pair<Float, Float> {
        val r = pingRight(w)
        // כמה חייבים לזוז כדי שמה שמאחורי החור ייצא ממנו
        val g = if (holeX > 0f && r >= w) holeGap.toFloat() else 0f
        val spare = r - textW
        return if (heb) {
            spare to when {
                spare >= g -> spare - g
                else -> max(spare + g, 0f)
            }
        } else {
            0f to when {
                spare >= g -> g
                else -> min(-g, spare)
            }
        }
    }
    private val pingHoldMs = 700L

    fun durationMs(width: Int): Long {
        // הלוך וחזור: הלוך, חזור ועוד פעם הלוך, ואז נסגרת
        if (pingPong) return 400L + 3 * (pingMoveMs(width) + 2 * pingHoldMs)
        val extra = textW - (width - gap)
        // טקסט שלא ארוך: זמן לתנועה הקטנה הצידה וחזרה (אם החור עליו)
        return if (extra <= 0) 2200L else 400L + moveMs(extra)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // מבקשים גם מקום לרווח של החור, כדי שטקסט בינוני ייכנס שלם בלי לזוז
        val want = textW
        val w = when (MeasureSpec.getMode(widthMeasureSpec)) {
            MeasureSpec.UNSPECIFIED -> want
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(widthMeasureSpec)
            else -> min(want, MeasureSpec.getSize(widthMeasureSpec))
        }
        setMeasuredDimension(w, layout.height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        anim?.cancel()
        // צריך לדעת איפה הטקסט נמצא על המסך כדי לדעת איפה החור: אחרי שהוא מונח
        post { begin(w) }
    }

    private fun begin(w: Int) {
        anim?.cancel()
        gap = 0f
        gapL = -1f
        if (pingPong) {
            // מתחילים מתחילת ההודעה (בעברית מימין), זזים עד הצד השני, עוצרים וחוזרים
            val (startAt, endAt) = pingEnds(w)
            offset = startAt
            invalidate()
            if (kotlin.math.abs(endAt - startAt) < 1f) return
            val move = pingMoveMs(w)
            val total = move + 2 * pingHoldMs
            val holdF = pingHoldMs.toFloat() / total
            val ease = android.view.animation.AccelerateDecelerateInterpolator()
            anim = ValueAnimator.ofFloat(startAt, endAt).apply {
                startDelay = 400
                duration = total
                // עוצרים רגע בכל קצה, ובאמצע תנועה רכה
                interpolator = android.animation.TimeInterpolator { t ->
                    when {
                        t <= holdF -> 0f
                        t >= 1f - holdF -> 1f
                        else -> ease.getInterpolation((t - holdF) / (1f - 2 * holdF))
                    }
                }
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                addUpdateListener {
                    offset = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
            return
        }
        val hx = holeX
        // החור נופל על הטקסט: משאירים בדיוק במקומו רווח, והטקסט "קופץ" מעליו גם בזמן התנועה.
        // כך אף אות לא נעצרת ולא מוסתרת מאחורי המצלמה: היא נעלמת בצד אחד של החור ויוצאת מיד בצד השני
        if (hx > 0f && hx < w && holeGap < w / 2) {
            gap = holeGap.toFloat()
            gapL = hx - gap / 2f
        }
        // הרוחב שבאמת רואים (בלי הרווח של החור)
        val vw = w - gap
        val extra = textW - vw
        if (extra <= 0f) {
            if (gap > 0f) {
                // לא צריך לזוז: מתחלק שווה משני צידי המצלמה, ברווח שבין מילים אם יש אחד קרוב לאמצע
                var cut = textW / 2f
                var best = Float.MAX_VALUE
                for (i in 1 until layout.text.length) {
                    if (layout.text[i] != ' ') continue
                    val x = layout.getPrimaryHorizontal(i)
                    val dist = kotlin.math.abs(x - textW / 2f)
                    if (dist < best && dist < textW * 0.25f) { best = dist; cut = x }
                }
                offset = (gapL - cut).coerceIn(0f, vw - textW)
            } else {
                // אין חור על הטקסט (מסך מסובב): פשוט באמצע
                offset = (w - textW) / 2f
            }
            invalidate()
            return
        }
        // ארוך: עברית מתחילה מימין וזזה ימינה עד שרואים את הסוף משמאל. אנגלית: מתחילה משמאל וזזה שמאלה
        offset = if (heb) vw - textW else 0f
        val endAt = if (heb) 0f else vw - textW
        invalidate()
        anim = ValueAnimator.ofFloat(offset, endAt).apply {
            startDelay = 400
            duration = moveMs(extra)
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener {
                offset = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }


    override fun onDetachedFromWindow() {
        anim?.cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(c: android.graphics.Canvas) {
        val save = c.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        val right = if (pingPong) pingRight(width) else width.toFloat()
        c.clipRect(0f, 0f, right, height.toFloat())
        if (gapL >= 0f && gap > 0f) {
            // משמאל לחור: הטקסט כרגיל. מימין לחור: אותו טקסט, מוזז ברוחב החור
            c.save()
            c.clipRect(0f, 0f, gapL, height.toFloat())
            c.translate(offset, 0f)
            layout.draw(c)
            c.restore()
            c.save()
            c.clipRect(gapL + gap, 0f, width.toFloat(), height.toFloat())
            c.translate(offset + gap, 0f)
            layout.draw(c)
            c.restore()
        } else {
            c.save()
            c.translate(offset, 0f)
            layout.draw(c)
            c.restore()
        }
        // קצוות נמוגים רק בצד שיש בו עוד טקסט
        val fw = 12 * d
        if (offset < -0.5f) {
            fade.shader = android.graphics.LinearGradient(0f, 0f, fw, 0f, Color.BLACK, Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, fw, height.toFloat(), fade)
        }
        if (offset + textW > right - gap + 0.5f) {
            fade.shader = android.graphics.LinearGradient(right - fw, 0f, right, 0f, Color.TRANSPARENT, Color.BLACK, android.graphics.Shader.TileMode.CLAMP)
            c.drawRect(right - fw, 0f, right, height.toFloat(), fade)
        }
        c.restoreToCount(save)
    }
}

/**
 * זכוכית כהה: רקע כהה ושקוף-למחצה (רואים קצת את מה שמתחת), ברק לבן רך בחלק העליון,
 * והמסגרת הצבעונית הדקה כרגיל. זה עדיין GradientDrawable, כך שכל מה שמשנה פינות ומסגרת ממשיך לעבוד.
 * כהה מספיק כדי שכתב לבן יהיה קריא גם מעל מסך לבן לגמרי
 */
class GlassDrawable(private val d: Float) : GradientDrawable() {
    /** בלי מסגרת: שחור לגמרי, בלי צבע, ברק או קו אור (לפי ההגדרה "מסגרת לגלולה") */
    private val plain = NotchOverlay.service?.let { !NotchPrefs.pillFrame(it) } == true

    private var strokeW = 0
    private var strokeC = 0
    override fun setStroke(width: Int, color: Int) {
        strokeW = width; strokeC = color
        applyStroke()
    }
    // זכוכית (כמו באייפון): בלי המסגרת הצבעונית, רק קו אור לבן מסביב
    private fun applyStroke() {
        if (plain || glassOn) super.setStroke(0, Color.TRANSPARENT) else super.setStroke(strokeW, strokeC)
    }

    companion object {
        val TOP = Color.rgb(30, 33, 42)
        val BOTTOM = Color.rgb(8, 9, 13)
        // בלי צילום של מה שמאחור (אפליקציה שחוסמת צילום, טלפון ישן): זכוכית חצי שקופה, רואים דרכה
        val SEE_TOP = Color.argb(185, 30, 33, 42)
        val SEE_BOTTOM = Color.argb(185, 8, 9, 13)
    }

    private val shine = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val edge = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 0.8f * d
    }
    private val rect = android.graphics.RectF()
    private val rim = android.graphics.RectF()
    private val rimPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 1.1f * d
    }
    private val glowPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val clip = android.graphics.Path()

    /** הילה בצבעי תמונת השיר (בנגן). 0 = בלי הילה */
    var glowA = 0
    var glowB = 0

    init {
        orientation = Orientation.TOP_BOTTOM
        colors = if (plain) intArrayOf(Color.BLACK, Color.BLACK) else intArrayOf(SEE_TOP, SEE_BOTTOM)
    }

    override fun onBoundsChange(r: android.graphics.Rect) {
        super.onBoundsChange(r)
        val h = r.height().toFloat().coerceAtLeast(1f)
        rimPaint.shader = android.graphics.LinearGradient(
            0f, r.top.toFloat(), 0f, r.bottom.toFloat(),
            intArrayOf(Color.argb(215, 255, 255, 255), Color.argb(45, 255, 255, 255), Color.argb(140, 255, 255, 255)),
            floatArrayOf(0f, 0.5f, 1f), android.graphics.Shader.TileMode.CLAMP,
        )
        // ברק: לבן שקוף למעלה שנעלם עד האמצע
        shine.shader = android.graphics.LinearGradient(
            0f, r.top.toFloat(), 0f, r.top + h * 0.55f,
            Color.argb(34, 255, 255, 255), Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP,
        )
        // קו אור דק בקצה העליון, כמו השתקפות בזכוכית
        edge.shader = android.graphics.LinearGradient(
            0f, r.top.toFloat(), 0f, r.top + h * 0.5f,
            Color.argb(90, 255, 255, 255), Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP,
        )
    }

    // זכוכית-עדשה: מה שמאחור, מוגדל ומעוקם (כשיש צילום של המסך). אחרת: הזכוכית הכהה הרגילה
    private val lens = Lens.Painter(d)
    private val full = android.graphics.RectF()
    private var glassOn = false
    private var inkLight = false
    private var inkGlass = false
    private var inkAt = 0L

    override fun draw(c: android.graphics.Canvas) {
        if (!plain) {
            full.set(bounds)
            val on = runCatching { lens.draw(c, callback as? android.view.View, full, cornerRadius.coerceAtMost(full.height() / 2f)) }.getOrDefault(false)
            if (on != glassOn) {
                glassOn = on
                colors = if (on) intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT) else intArrayOf(SEE_TOP, SEE_BOTTOM)
                applyStroke()
            }
            // זכוכית בהירה: הכתב הלבן בגלולה נהיה כהה (כמו באייפון), ובחזרה
            val lightNow = on && lens.light
            // (גם כל חצי שנייה, לכתב שנוסף לגלולה אחר כך, כמו זמן שיחה)
            val now = android.os.SystemClock.uptimeMillis()
            if (lightNow != inkLight || on != inkGlass || (on && now - inkAt > 500)) {
                inkLight = lightNow
                inkGlass = on
                inkAt = now
                (callback as? android.view.View)?.let { v -> v.post { lensRecolor(v.rootView, lightNow, on) } }
            }
        }
        super.draw(c)
        if (plain) return
        val inset = 1.6f * d
        rect.set(bounds.left + inset, bounds.top + inset, bounds.right - inset, bounds.bottom - inset)
        if (rect.width() <= 0 || rect.height() <= 0) return
        val r = (cornerRadius - inset).coerceAtLeast(0f).coerceAtMost(rect.height() / 2f)
        // הילה צבעונית: צבע אחד מלמעלה בצד אחד, השני מלמטה בצד השני, בתוך הצורה של הגלולה
        if (glowA != 0) {
            clip.reset()
            clip.addRoundRect(rect, r, r, android.graphics.Path.Direction.CW)
            c.save()
            c.clipPath(clip)
            fun blob(cx: Float, cy: Float, rad: Float, col: Int) {
                glowPaint.shader = android.graphics.RadialGradient(
                    cx, cy, rad.coerceAtLeast(1f),
                    Color.argb(120, Color.red(col), Color.green(col), Color.blue(col)), Color.TRANSPARENT,
                    android.graphics.Shader.TileMode.CLAMP,
                )
                c.drawRect(rect, glowPaint)
            }
            blob(rect.right - rect.width() * 0.1f, rect.top, rect.width() * 0.75f, glowA)
            blob(rect.left, rect.bottom, rect.width() * 0.7f, if (glowB != 0) glowB else glowA)
            c.restore()
        }
        if (glassOn) {
            // קו אור מסביב, חזק למעלה ולמטה (כמו זכוכית עבה באייפון)
            rim.set(bounds.left + 0.6f * d, bounds.top + 0.6f * d, bounds.right - 0.6f * d, bounds.bottom - 0.6f * d)
            val rr = (cornerRadius - 0.6f * d).coerceAtLeast(0f).coerceAtMost(rim.height() / 2f)
            c.drawRoundRect(rim, rr, rr, rimPaint)
            drawRing(c)
            return
        }
        c.drawRoundRect(rect, r, r, shine)
        c.drawRoundRect(rect, r, r, edge)
        drawRing(c)
    }

    /** מסגרת צבעונית שמהבהבת (שיחה נכנסת): גם בזכוכית, שבה אין מסגרת רגילה. 0 = בלי */
    var ring = 0
    private val ringPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = 2f * d
    }
    private fun drawRing(c: android.graphics.Canvas) {
        if (ring == 0) return
        ringPaint.color = ring
        rim.set(bounds.left + d, bounds.top + d, bounds.right - d, bounds.bottom - d)
        val rr = (cornerRadius - d).coerceAtLeast(0f).coerceAtMost(rim.height() / 2f)
        c.drawRoundRect(rim, rr, rr, ringPaint)
    }
}

/**
 * גל קול במקום פס התקדמות: פסים בגבהים שונים, הלבנים עד איפה שהשיר נמצא.
 * גוררים עליו כדי לקפוץ בשיר
 */
@SuppressLint("ViewConstructor")
class WaveBar(ctx: Context, private val onSeek: (Float) -> Unit, private val onDrag: (Boolean) -> Unit) : View(ctx), LensInk {
    // על זכוכית בהירה: פסים כהים
    private var ink = Color.WHITE
    override fun lensInk(light: Boolean, glass: Boolean) {
        val want = if (light) Color.rgb(18, 20, 26) else Color.WHITE
        if (want != ink) { ink = want; invalidate() }
    }
    private val d = ctx.resources.displayMetrics.density
    /** 0 עד 1000 */
    var progress = 0
        set(v) {
            field = v.coerceIn(0, 1000)
            // גרירה ביד: הולך מיד עם האצבע. עדכון מהנגן: נע ברצף ולא קופץ פס אחרי פס
            if (touching) smooth.clear()
            smooth.set(field / 1000f)
            invalidate()
        }
    private var touching = false
    private val smooth = Smooth(follow = true)
    private val glide = Runnable { invalidate() }
    override fun onDetachedFromWindow() {
        removeCallbacks(glide)
        super.onDetachedFromWindow()
    }
    /** לכל שיר צורת גל קצת אחרת */
    var seed = 0f
        set(v) {
            field = v
            invalidate()
        }
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    private val r = android.graphics.RectF()

    override fun onDraw(c: android.graphics.Canvas) {
        val n = 46
        val gap = 2 * d
        val bw = (width - gap * (n - 1)) / n
        if (bw <= 0) return
        val next = smooth.step()
        val done = smooth.shown.takeIf { it >= 0f } ?: (progress / 1000f)
        removeCallbacks(glide)
        if (next != null) { if (next <= 16L) postOnAnimation(glide) else postDelayed(glide, next) }
        // הנקודה שעד אליה מתמלא (בפיקסלים): הפס שבאמצע מתמלא חלקית, כך שהלבן מתקדם ברצף
        val edge = done * width
        for (i in 0 until n) {
            val wave = kotlin.math.abs(kotlin.math.sin(i * 0.7f + seed) * 0.7f + kotlin.math.sin(i * 1.9f + seed * 0.3f) * 0.3f)
            val h = height * (0.22f + 0.78f * wave).coerceIn(0.22f, 1f)
            val x = i * (bw + gap)
            r.set(x, (height - h) / 2, x + bw, (height + h) / 2)
            paint.color = Color.argb(60, Color.red(ink), Color.green(ink), Color.blue(ink))
            c.drawRoundRect(r, bw / 2, bw / 2, paint)
            if (edge > x) {
                paint.color = ink
                c.save()
                c.clipRect(x, 0f, kotlin.math.min(edge, x + bw), height.toFloat())
                c.drawRoundRect(r, bw / 2, bw / 2, paint)
                c.restore()
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                touching = true
                onDrag(true)
                progress = (e.x / width * 1000).toInt()
            }
            MotionEvent.ACTION_MOVE -> progress = (e.x / width * 1000).toInt()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                progress = (e.x / width * 1000).toInt()
                onSeek(progress / 1000f)
                onDrag(false)
                touching = false
            }
        }
        return true
    }
}

/** שני הצבעים הבולטים בתמונת השיר (בשביל ההילה בנגן). null אם התמונה בלי צבע */
fun artColors(bmp: Bitmap?): Pair<Int, Int>? {
    if (bmp == null) return null
    return runCatching {
        val small = Bitmap.createScaledBitmap(bmp, 24, 24, true)
        val bins = FloatArray(12)
        val sumR = FloatArray(12)
        val sumG = FloatArray(12)
        val sumB = FloatArray(12)
        val hsv = FloatArray(3)
        for (y in 0 until 24) for (x in 0 until 24) {
            val p = small.getPixel(x, y)
            Color.colorToHSV(p, hsv)
            if (hsv[1] < 0.25f || hsv[2] < 0.25f) continue
            val b = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)
            val w = hsv[1] * hsv[2]
            bins[b] += w
            sumR[b] += Color.red(p) * w
            sumG[b] += Color.green(p) * w
            sumB[b] += Color.blue(p) * w
        }
        val order = bins.indices.sortedByDescending { bins[it] }
        if (bins[order[0]] <= 0f) return@runCatching null
        fun col(b: Int) = Color.rgb((sumR[b] / bins[b]).toInt(), (sumG[b] / bins[b]).toInt(), (sumB[b] / bins[b]).toInt())
        val a = col(order[0])
        // הצבע השני: הכי חזק שרחוק מספיק מהראשון (לפחות 2 "פלחים" בגלגל הצבעים)
        val second = order.drop(1).firstOrNull { bins[it] > 0f && kotlin.math.abs(it - order[0]).let { dd -> min(dd, 12 - dd) } >= 2 }
        a to (second?.let { col(it) } ?: a)
    }.getOrNull()
}

/** זוג צבעים לשיר בלי תמונה, לפי השם שלו (תמיד אותו זוג לאותו שיר) */
fun songColors(title: String): Pair<Int, Int> {
    val pairs = listOf(
        0xFFFF6A88 to 0xFFFF9A62, 0xFF3A7BD5 to 0xFF6A4CFF, 0xFF2AD49A to 0xFF1A7FA0, 0xFFFFB340 to 0xFFFF6A3D,
        0xFFB388FF to 0xFF6A4CFF, 0xFF4FB3FF to 0xFF2AD49A, 0xFFE5484D to 0xFF8E44AD, 0xFFF7797D to 0xFFC471ED,
    )
    val p = pairs[(title.hashCode() and 0x7fffffff) % pairs.size]
    return p.first.toInt() to p.second.toInt()
}

/** תמונה לשיר בלי תמונה: ריבוע בצבעים של השיר עם האות הראשונה שלו */
fun songArt(title: String, px: Int): Bitmap {
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val c = android.graphics.Canvas(bmp)
    val (a, b) = songColors(title)
    val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    p.shader = android.graphics.LinearGradient(0f, 0f, px.toFloat(), px.toFloat(), a, b, android.graphics.Shader.TileMode.CLAMP)
    c.drawRect(0f, 0f, px.toFloat(), px.toFloat(), p)
    p.shader = null
    p.color = Color.WHITE
    p.textSize = px * 0.46f
    p.typeface = Typeface.DEFAULT_BOLD
    p.textAlign = android.graphics.Paint.Align.CENTER
    val first = title.trim().firstOrNull { it.isLetterOrDigit() }?.toString() ?: "♪"
    c.drawText(first, px / 2f, px / 2f - (p.descent() + p.ascent()) / 2f, p)
    return bmp
}
