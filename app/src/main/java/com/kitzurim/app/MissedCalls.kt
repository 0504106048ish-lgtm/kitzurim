package com.kitzurim.app

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat

/**
 * שיחות שלא נענו: כשקיצורים היא אפליקציית הטלפון, אנדרואיד שולח לה כמה שיחות לא נענו,
 * והיא מראה התראה עם המספר. ככה על הסמל של קיצורים במסך הבית מופיע מספר השיחות שלא נענו.
 * כשפותחים את החייגן, ההתראה והמספר על הסמל נעלמים.
 */
object MissedCalls {
    private const val CH = "missed_calls"
    private const val ID = 8800

    fun show(c: Context, count: Int, number: String?) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (count <= 0) { nm.cancel(ID); return }
        runCatching {
            nm.createNotificationChannel(
                NotificationChannel(CH, "שיחות שלא נענו", NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(true) },
            )
        }
        val who = number?.takeIf { it.isNotBlank() }?.let { n -> Calls.lookup(c, n)?.first ?: CallerId.nameFor(c, n) ?: n }
        val title = if (count == 1) "שיחה שלא נענתה" else "$count שיחות שלא נענו"
        val open = PendingIntent.getActivity(
            c, ID,
            Intent(c, DialActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val b = NotificationCompat.Builder(c, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
            .setContentIntent(open)
            .setAutoCancel(true)
            // המספר שמופיע על הסמל במסך הבית
            .setNumber(count)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
        if (who != null) b.setContentText(if (count == 1) who else "האחרונה: $who")
        // כפתורים (למי שהתקשר אחרון): חזרה, הודעה, וואטסאפ (ואם אין וואטסאפ: תזכורת בעוד שעה)
        val num = number?.takeIf { n -> n.any { it.isDigit() } }
        if (num != null) {
            fun dial(code: Int, extra: String) = PendingIntent.getActivity(
                c, ID + code,
                Intent(c, DialActivity::class.java).putExtra(extra, num).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            b.addAction(0, "📞 חזרה", dial(1, DialActivity.EXTRA_CALL))
            b.addAction(0, "💬 הודעה", dial(2, DialActivity.EXTRA_SMS))
            val wa = listOf("com.whatsapp", "com.whatsapp.w4b").any { c.packageManager.getLaunchIntentForPackage(it) != null }
            if (wa) b.addAction(0, "וואטסאפ", dial(3, DialActivity.EXTRA_WA))
            else b.addAction(0, "⏰ תזכיר בעוד שעה", dial(4, DialActivity.EXTRA_REMIND))
        }
        runCatching { nm.notify(ID, b.build()) }
    }

    /** פתחו את החייגן: ראית, אז ההתראה והמספר על הסמל יורדים */
    @android.annotation.SuppressLint("MissingPermission")
    fun seen(c: Context) {
        runCatching { c.getSystemService(NotificationManager::class.java)?.cancel(ID) }
        // גם אנדרואיד מאפס את הספירה (אחרת בשיחה הבאה שלא נענתה הוא היה סופר גם את הישנות)
        runCatching { c.getSystemService(TelecomManager::class.java)?.cancelMissedCallsNotification() }
    }
}

/** אנדרואיד מודיע לאפליקציית הטלפון כמה שיחות לא נענו (ו-0 כשאין) */
class MissedCallsReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != TelecomManager.ACTION_SHOW_MISSED_CALLS_NOTIFICATION) return
        val count = i.getIntExtra(TelecomManager.EXTRA_NOTIFICATION_COUNT, 0)
        val number = i.getStringExtra(TelecomManager.EXTRA_NOTIFICATION_PHONE_NUMBER)
        MissedCalls.show(c, count, number)
    }
}
