package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * לחיצה על מספר טלפון בוואטסאפ (או באפליקציה אחרת שפותחת תפריט משלה, למשל
 * "חיוג למספר +972... / הוספה לאנשי הקשר / הזמנה ל-WhatsApp"): ברגע שהתפריט נפתח, המספר כבר מועתק.
 * התפריט נשאר פתוח כרגיל. מזהים תפריט קטן שיש בו מספר טלפון ואפשרות של חיוג, הוספה לאנשי קשר או העתקה
 */
object PhoneTapCopy {
    private val phoneRx = Regex("""\+?\d[\d\-\s().‎‏‑ ]{5,}\d""")
    // רק מילים של תפריט מספר טלפון (חיוג / הוספה לאנשי קשר). "העתק" או "שליחת הודעה" לבד לא מספיקים:
    // הם מופיעים גם בתפריטי שיתוף
    private val menuWords = listOf(
        "חיוג", "התקשר", "שיחה ל", "הוספה לאנשי", "הוסף לאנשי",
        "call", "dial", "add to contacts",
    )
    // תפריטי שיתוף (סטטוס, קישור, קובץ): לא נוגעים
    private val shareWords = listOf("שיתוף", "שתף", "שיתפת", "סטטוס", "share", "status", "forward", "העבר")
    private val skipPkgs = setOf("com.android.systemui", "com.truecaller")
    @Volatile private var lastNum: String? = null
    @Volatile private var lastAt = 0L

    /** המספר הזה כבר הועתק עכשיו מהתפריט (שלא תופיע ההודעה "הועתק" פעמיים) */
    fun justCopied(num: String) = lastNum?.let { CallerId.key(it) == CallerId.key(num) } == true && SystemClock.elapsedRealtime() - lastAt < 4000

    fun onEvent(s: AccessibilityService, e: AccessibilityEvent) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (pkg == s.packageName || pkg in skipPkgs) return
        // התפריט: המקור של האירוע, ואם אין, החלונות שעל המסך (מהעליון), רק של אותה אפליקציה
        val roots = buildList {
            e.source?.let { add(it) }
            runCatching { s.windows }.getOrNull()?.reversed()?.forEach { w ->
                val r = runCatching { w.root }.getOrNull() ?: return@forEach
                if (r.packageName?.toString() == pkg) add(r)
            }
        }
        for (r in roots) if (tryMenu(s, r)) return
    }

    private fun tryMenu(s: AccessibilityService, top: AccessibilityNodeInfo): Boolean {
        val texts = ArrayList<String>()
        var count = 0
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 12 || count > 60) return
            count++
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), depth + 1)
        }
        walk(top, 0)
        // רק תפריט קטן (לא מסך שלם של צ'אט, שיש בו הרבה טקסט ומספרים)
        if (count > 60 || texts.isEmpty() || texts.size > 10) return false
        if (texts.none { t -> menuWords.any { t.contains(it, ignoreCase = true) } }) return false
        if (texts.any { t -> shareWords.any { t.contains(it, ignoreCase = true) } }) return false
        // המספר: טקסט שהוא רק מספר, או משפט חיוג/הוספה שיש בו מספר ("חיוג למספר +972...")
        val num = texts.firstNotNullOfOrNull { t ->
            val m = phoneRx.find(t) ?: return@firstNotNullOfOrNull null
            val rest = t.removeRange(m.range)
            val onlyNum = rest.none { it.isLetterOrDigit() }
            val inPhrase = menuWords.any { rest.contains(it, ignoreCase = true) }
            if (!onlyNum && !inPhrase) return@firstNotNullOfOrNull null
            val digits = m.value.count(Char::isDigit)
            if (digits in 7..15) m.value.filter { it.isDigit() || it == '+' } else null
        } ?: return false
        val now = SystemClock.elapsedRealtime()
        if (num == lastNum && now - lastAt < 3000) return true
        lastNum = num
        lastAt = now
        runCatching {
            s.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("מספר טלפון", num))
            Actions.toast(s, "📋 המספר הועתק")
        }
        return true
    }
}
