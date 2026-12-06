package com.kitzurim.app

import android.app.NotificationManager
import android.content.Context
import android.net.Uri

/**
 * אנדרואיד אוטו: רק בודקים אם הטלפון מחובר עכשיו לרכב.
 * (קיצורים כבר לא שולחת עותקים של הודעות לרכב: כל אפליקציה מגיעה לרכב לבד, והעותקים הופיעו פעמיים)
 */
object CarMirror {
    /** הערוץ של העותקים מגרסאות קודמות: מוחקים אותו ואת מה שנשאר בו */
    private const val OLD_CH = "car_messages"

    /** האם הטלפון מחובר עכשיו לאנדרואיד אוטו */
    fun connected(c: Context): Boolean {
        // הדרך הרשמית של אנדרואיד אוטו (2 = מחובר דרך הטלפון).
        // "מצב רכב" / "נהיגה" של הטלפון לא נחשב: הוא נדלק גם בלי רכב
        val state = runCatching {
            c.contentResolver.query(Uri.parse("content://androidx.car.app.connection"), arrayOf("CarConnectionState"), null, null, null)
                ?.use { cur -> if (cur.moveToFirst()) cur.getInt(0) else 0 }
        }.getOrNull()
        return state == 2
    }

    /** פעם אחת: מורידים עותקים ישנים שנשארו מגרסאות קודמות, ואת הערוץ שלהם */
    fun cleanupOld(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.activeNotifications.filter { it.notification.channelId == OLD_CH }.forEach { nm.cancel(it.id) } }
        runCatching { nm.deleteNotificationChannel(OLD_CH) }
    }
}
