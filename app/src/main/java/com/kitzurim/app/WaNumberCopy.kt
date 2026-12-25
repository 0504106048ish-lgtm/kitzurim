package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * לחיצה על מספר בוואטסאפ שפותחת את חלון הפרופיל של האדם (ולא את התפריט "חיוג / הוספה לאנשי הקשר",
 * שבו מטפלת PhoneTapCopy): המספר מועתק גם אז, שמור באנשי הקשר או לא.
 * בחלון הזה לפעמים כתוב רק שם, אז זוכרים אילו מספרים נראו בצ'אט רגע לפני, ומעתיקים את זה ששייך לחלון:
 * המספר עצמו כתוב בו, או השם ששמור אצלך למספר, או שהיה בצ'אט רק מספר אחד.
 * מספר שלא נראה בצ'אט לא מועתק אף פעם (כדי לא להעתיק סתם מחלונות אחרים).
 */
object WaNumberCopy {
    private val pkgs = setOf("com.whatsapp", "com.whatsapp.w4b")
    private val marks = Regex("[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]")

    /** מספר ישראלי (05x, 0x, 972), קו שירות (1700...) או מספר בינלאומי עם + */
    private val phoneRx = Regex(
        "(?<![\\d+])(?:(?:\\+?972[\\- ]?(?:\\(0\\))?|0)(?:[\\-. ()]{0,2}\\d){8,9}|1[-]?[5789]00(?:[\\- ]?\\d){6}|\\+\\d(?:[\\-. ()]{0,2}\\d){7,13})(?!\\d)",
    )
    private val msgWords = listOf("הודע", "צ'אט", "צ׳אט", "צאט", "message", "chat")
    private val callWords = listOf("שיח", "קולי", "וידאו", "התקשר", "חיוג", "call", "audio", "video", "voice")
    private val shareWords = listOf("שיתוף", "שתף", "סטטוס", "העבר", "share", "status", "forward")

    /** תפריט של הודעה מסומנת (שלוש הנקודות): כתוב בו "דיווח על <מספר>", אבל לא לחצו על מספר. לא מעתיקים */
    private val msgMenuWords = listOf(
        "קוד האבטחה", "קוד אבטחה", "תגובה בהודעה פרטית", "תגובה מהירה", "דיווח על",
        "security code", "reply privately", "message privately", "quick reply",
    )

    private val worker by lazy { Handler(HandlerThread("wa-number").apply { start() }.looper) }
    private val main = Handler(Looper.getMainLooper())

    /** המספרים שנראו בצ'אט (כולם נגישים רק מהחוט של worker) */
    private var seen: List<String> = emptyList()
    private var tapped: String? = null
    private var tappedAt = 0L
    private var lastWalk = 0L
    private var lastNum = ""
    private var lastAt = 0L
    private var lastDiag = ""

    /** המספר שכבר הועתק מהחלון שפתוח עכשיו: לא מעתיקים (ולא מודיעים) שוב עד שהחלון נסגר */
    private var doneFor: String? = null
    private val attempts = Any()
    @Volatile private var snapPending = false

    fun onEvent(s: AccessibilityService, e: AccessibilityEvent) {
        val pkg = e.packageName?.toString() ?: return
        if (pkg !in pkgs) return
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_CLICKED -> {
                val n = phones(e.text?.joinToString("\n") ?: "").singleOrNull() ?: return
                worker.post { tapped = n; tappedAt = SystemClock.elapsedRealtime() }
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                snapshotSoon(s, pkg)
                // החלון נטען בשלבים (קודם ריק, אחר כך השם והכפתורים): בודקים כמה פעמים
                worker.removeCallbacksAndMessages(attempts)
                val start = SystemClock.uptimeMillis()
                val waits = longArrayOf(150, 500, 1000, 1800)
                waits.forEachIndexed { i, w ->
                    worker.postAtTime({ runCatching { check(s, pkg, first = i == 0, last = i == waits.lastIndex) } }, attempts, start + w)
                }
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> snapshotSoon(s, pkg)
        }
    }

    private fun phones(t: String): List<String> =
        phoneRx.findAll(t.replace(marks, "")).map { m -> m.value.filter { it.isDigit() || it == '+' } }
            .distinctBy { CallerId.key(it) }.toList()

    /** הטקסט הוא המספר עצמו, ולא משפט שיש בו מספר ("דיווח על +972...") */
    private fun onlyPhone(t: String) = phoneRx.replace(t.replace(marks, ""), "").none { it.isLetterOrDigit() }

    private fun roots(s: AccessibilityService, pkg: String): List<AccessibilityNodeInfo> =
        runCatching { s.windows }.getOrNull().orEmpty()
            .mapNotNull { w -> runCatching { w.root }.getOrNull() }
            .filter { it.packageName?.toString() == pkg }

    private fun messages(r: AccessibilityNodeInfo, pkg: String): List<AccessibilityNodeInfo> =
        runCatching { r.findAccessibilityNodeInfosByViewId("$pkg:id/message_text") }.getOrNull().orEmpty()

    /** זוכרים אילו מספרים נראים עכשיו בצ'אט (לכל היותר פעם ב-0.7 שנייה, לא על החוט הראשי) */
    private fun snapshotSoon(s: AccessibilityService, pkg: String) {
        if (snapPending) return
        snapPending = true
        worker.postDelayed({
            snapPending = false
            runCatching { snapshot(s, pkg) }
        }, 700)
    }

    private fun snapshot(s: AccessibilityService, pkg: String) {
        val all = roots(s, pkg)
        for (r in all) {
            val msgs = messages(r, pkg)
            if (msgs.isNotEmpty()) {
                // רק הצ'אט על המסך: החלון הקופץ נסגר, ולחיצה חדשה תעתיק שוב
                if (all.size == 1 && inner(r, pkg) == null) doneFor = null
                val names = runCatching { r.findAccessibilityNodeInfosByViewId("$pkg:id/name_in_group") }.getOrNull().orEmpty()
                seen = (msgs + names).flatMap { phones(it.text?.toString() ?: "") }.distinctBy { CallerId.key(it) }
                return
            }
            // וואטסאפ שינתה את המזהים: עוברים על המסך עצמו, אבל רק מסך עם שורת כתיבה, ולא לעיתים קרובות
            val now = SystemClock.elapsedRealtime()
            if (now - lastWalk < 2500) continue
            lastWalk = now
            val w = readTexts(r, 400)
            if (w.editable) {
                seen = w.texts.flatMap { phones(it) }.distinctBy { CallerId.key(it) }
                return
            }
        }
    }

    /** הטקסטים בחלון, האם יש בו שורת כתיבה (כלומר זה הצ'אט עצמו), ובאיזה גובה במסך מתחיל התוכן */
    private class Win(val texts: List<String>, val editable: Boolean, val top: Int)

    private fun readTexts(top: AccessibilityNodeInfo, max: Int, screenH: Int = 0): Win {
        val out = ArrayList<String>()
        var count = 0
        var editable = false
        var minTop = Int.MAX_VALUE
        val b = android.graphics.Rect()
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 25 || count >= max) return
            count++
            if (n.isEditable) editable = true
            val t = n.text?.toString()?.takeIf { it.isNotBlank() } ?: n.contentDescription?.toString()?.takeIf { it.isNotBlank() }
            if (t != null) {
                out += t.replace(marks, "").trim()
                // הרקע הכהה שמאחורי החלון ("סגירה") מכסה את כל המסך: לא נחשב תוכן
                n.getBoundsInScreen(b)
                if (b.height() > 0 && (screenH == 0 || b.height() < screenH / 2)) minTop = minOf(minTop, b.top)
            }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), depth + 1)
        }
        walk(top, 0)
        return Win(out, editable, minTop)
    }

    /** חלון קופץ מלמטה שנפתח בתוך החלון של הצ'אט (ולא כחלון נפרד) */
    private fun inner(root: AccessibilityNodeInfo, pkg: String): AccessibilityNodeInfo? =
        listOf("design_bottom_sheet", "bottom_sheet", "bottom_sheet_container").firstNotNullOfOrNull { id ->
            runCatching { root.findAccessibilityNodeInfosByViewId("$pkg:id/$id") }.getOrNull()?.firstOrNull { it.isVisibleToUser }
        }

    /** השם בחלון הוא השם ששמור אצלך, גם אם וואטסאפ הוסיפה לידו משהו (אימוג'י, "~", תיאור) */
    private fun sameName(text: String, saved: String?): Boolean {
        fun clean(t: String) = t.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
        val a = clean(text)
        val b = clean(saved ?: return false)
        return b.isNotEmpty() && (a == b || b.length >= 4 && text.length <= 60 && " $a ".contains(" $b "))
    }

    private fun check(s: AccessibilityService, pkg: String, first: Boolean, last: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val tap = tapped?.takeIf { now - tappedAt < 5000 }
        val candidates = if (tap != null) listOf(tap) else seen
        if (candidates.isEmpty()) return
        val screenH = s.resources.displayMetrics.heightPixels
        for (root in roots(s, pkg)) {
            // הצ'אט עצמו לא החלון שמחפשים, אלא אם החלון הקופץ נפתח בתוכו
            val r = if (messages(root, pkg).isEmpty()) root else inner(root, pkg) ?: continue
            val w = readTexts(r, 250, screenH)
            val texts = w.texts
            // הפרופיל נפתח כחלון קופץ על כשלושת רבעי מסך: התוכן שלו לא מתחיל בראש המסך.
            // מסך שלם (רשימת הצ'אטים, הגדרות) מתחיל למעלה: לא
            val sheet = w.top != Int.MAX_VALUE && w.top > screenH * 0.12f
            // צ'אט או קבוצה שנפתחים עכשיו: לרגע אין בהם הודעות, אבל יש שורת כתיבה. זה לא חלון הפרופיל
            if (w.editable) continue
            if (!sheet) {
                // מסך אחר של וואטסאפ (כמו רשימת הצ'אטים): יצאת מהצ'אט, והמספרים שהיו בו כבר לא רלוונטיים
                if (w.top != Int.MAX_VALUE) { seen = emptyList(); tapped = null; doneFor = null }
                continue
            }
            fun has(words: List<String>, list: List<String> = texts) =
                list.any { t -> t.length <= 30 && words.any { t.contains(it, ignoreCase = true) } }
            // "שיתוף" בכותרת = תפריט שיתוף. למטה בפרופיל זה סתם כפתור ("שיתוף איש קשר")
            if (has(shareWords, texts.take(3))) continue
            // תפריט קטן של הודעה: בפרופיל יש תמיד יותר טקסטים וכפתורים
            if (texts.size <= 10 && has(msgMenuWords)) continue
            val msg = has(msgWords)
            val call = has(callWords)
            // השם או המספר כתובים בראש החלון
            val head = texts.take(12)
            val match = if (!msg && !call) null else candidates.firstOrNull { c ->
                val k = CallerId.key(c)
                val saved = Calls.lookup(s, c)?.first?.trim()
                head.any { t -> onlyPhone(t) && phones(t).any { CallerId.key(it) == k } || sameName(t, saved) }
            } ?: candidates.singleOrNull()?.takeIf {
                // בלי התאמה לשם או למספר (שמור אצלך או לא): המספר היחיד שבצ'אט, רק כשלא כתוב בחלון מספר אחר,
                // ורק אחרי שהחלון הספיק להיטען
                !first && msg && call && !has(shareWords) && head.all { t -> phones(t).isEmpty() }
            }
            if (match != null) {
                worker.removeCallbacksAndMessages(attempts)
                if (doneFor != match) copy(s, match)
                doneFor = match
                return
            }
            // אי אפשר לצלם את החלון הזה, אז רושמים ב"מה קרה היום" מה ראינו בו, כדי שאפשר יהיה לשפר
            if (last && (msg || texts.isEmpty())) {
                val what = texts.take(10).joinToString(" | ") { it.replace('\n', ' ').take(30) }.ifBlank { "(ריק)" }
                if (what != lastDiag) {
                    lastDiag = what
                    runCatching { ActivityLog.add(s, "📋", "וואטסאפ: נפתח חלון ולא הועתק מספר. בחלון: $what") }
                }
            }
        }
    }

    private fun copy(s: AccessibilityService, num: String) {
        val now = SystemClock.elapsedRealtime()
        tapped = null
        if (num == lastNum && now - lastAt < 3000 || PhoneTapCopy.justCopied(num)) return
        lastNum = num
        lastAt = now
        main.post {
            runCatching {
                s.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("מספר טלפון", num))
                Actions.toast(s, "📋 המספר הועתק")
            }
        }
    }
}
