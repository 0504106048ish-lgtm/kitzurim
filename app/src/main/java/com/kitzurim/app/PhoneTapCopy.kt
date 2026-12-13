package com.kitzurim.app

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * לחיצה על מספר טלפון בוואטסאפ (או באפליקציה אחרת שפותחת תפריט משלה: "התקשר / העתק / הוסף"):
 * ברגע שהתפריט נפתח, המספר כבר מועתק. התפריט נשאר פתוח כרגיל.
 * מזהים תפריט קטן שיש בו גם מספר טלפון וגם אפשרות "העתק"
 */
object PhoneTapCopy {
    private val phoneRx = Regex("""\+?\d[\d\-\s().‎‏‑ ]{5,}\d""")
    private val copyWords = listOf("העתק", "העתקת", "copy")
    private var lastNum: String? = null
    private var lastAt = 0L

    fun onEvent(c: Context, e: AccessibilityEvent, root: () -> AccessibilityNodeInfo?) {
        if (e.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = e.packageName?.toString() ?: return
        if (pkg == c.packageName || pkg == "com.android.systemui") return
        val top = e.source ?: root() ?: return
        val texts = ArrayList<String>()
        var count = 0
        fun walk(n: AccessibilityNodeInfo?, depth: Int) {
            if (n == null || depth > 12 || count > 80) return
            count++
            n.text?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
            n.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let { texts.add(it) }
            for (i in 0 until n.childCount) walk(runCatching { n.getChild(i) }.getOrNull(), depth + 1)
        }
        walk(top, 0)
        // רק תפריט קטן (לא מסך שלם של צ'אט, שיש בו הרבה טקסט ומספרים)
        if (count > 80 || texts.isEmpty() || texts.size > 14) return
        if (texts.none { t -> copyWords.any { t.contains(it, ignoreCase = true) } }) return
        val num = texts.firstNotNullOfOrNull { t ->
            phoneRx.find(t)?.value?.let { raw ->
                val digits = raw.count(Char::isDigit)
                if (digits in 7..15) raw.filter { it.isDigit() || it == '+' } else null
            }
        } ?: return
        val now = SystemClock.elapsedRealtime()
        if (num == lastNum && now - lastAt < 3000) return
        lastNum = num
        lastAt = now
        runCatching {
            c.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("מספר טלפון", num))
            Actions.toast(c, "📋 המספר הועתק")
        }
    }
}
