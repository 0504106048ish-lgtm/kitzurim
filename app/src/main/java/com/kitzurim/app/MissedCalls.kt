package com.kitzurim.app

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.telecom.TelecomManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * שיחות שלא נענו: כשקיצורים היא אפליקציית הטלפון, אנדרואיד שולח לה כמה שיחות לא נענו,
 * והיא מראה התראה עם המספר. ככה על הסמל של קיצורים במסך הבית מופיע מספר השיחות שלא נענו.
 * כשפותחים את החייגן, ההתראה והמספר על הסמל נעלמים.
 * כמה אנשים: כולם מופיעים בהתראה, ולחיצה על כפתור פותחת חלון "למי?"
 */
object MissedCalls {
    private const val CH = "missed_calls"
    private const val ID = 8800

    /** מי שהתקשר ולא ענית: שם, מספר, כמה פעמים, ומתי הפעם האחרונה */
    data class Who(val name: String, val number: String, val times: Int, val last: Long)

    // אנדרואיד שולח שוב את אותן שיחות שלא נענו בכל הפעלה של הטלפון. זוכרים מה כבר ראית ועל מה כבר התרענו
    private fun sp(c: Context) = c.getSharedPreferences("kitz_missed", Context.MODE_PRIVATE)
    private fun canRead(c: Context) =
        ContextCompat.checkSelfPermission(c, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    /** עכשיו הסתיימה שיחה שלא נענתה (לפי השעון של הטלפון מאז ההפעלה). 0 = אין */
    @Volatile private var justMissed = 0L
    fun noteMissed() { justMissed = android.os.SystemClock.elapsedRealtime() }

    /** השיחות החדשות שלא נענו מיומן השיחות (מהחדשה), מקובצות לפי אדם */
    private fun recent(c: Context, count: Int): List<Who> {
        if (!canRead(c)) return emptyList()
        val after = sp(c).getLong("seen_at", 0L)
        val rows = ArrayList<Pair<String, Long>>()
        runCatching {
            c.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE),
                "${CallLog.Calls.TYPE} = ? AND ${CallLog.Calls.NEW} = 1 AND ${CallLog.Calls.DATE} > ?",
                arrayOf(CallLog.Calls.MISSED_TYPE.toString(), after.toString()),
                "${CallLog.Calls.DATE} DESC",
            )?.use { cur ->
                while (cur.moveToNext() && rows.size < count.coerceAtLeast(1)) {
                    rows.add((cur.getString(0) ?: "") to cur.getLong(1))
                }
            }
        }
        val out = LinkedHashMap<String, Who>()
        for ((n, at) in rows) {
            val key = CallerId.key(n) ?: n.ifBlank { "?" }
            val old = out[key]
            if (old != null) { out[key] = old.copy(times = old.times + 1); continue }
            val name = if (n.isBlank()) "מספר חסוי" else Calls.lookup(c, n)?.first ?: CallerId.nameFor(c, n) ?: n
            out[key] = Who(name, n, 1, at)
        }
        return out.values.toList()
    }

    private fun photo(c: Context, number: String, name: String): Bitmap {
        Calls.lookup(c, number)?.second?.let { p ->
            runCatching { c.contentResolver.openInputStream(Uri.parse(p))?.use { BitmapFactory.decodeStream(it) } }.getOrNull()?.let { return it }
        }
        WaPhotos.photo(c, number)?.let { return it }
        return CallNotif.avatar(c, name)
    }

    fun show(c: Context, count: Int, number: String?) {
        // הסימן האדום מופיע על סמל אמיתי של קיצורים: מוודאים שהסמל "טלפון" דלוק
        runCatching { DialerHome.ensureIcon(c) }
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (count <= 0) { nm.cancel(ID); return }
        runCatching {
            nm.createNotificationChannel(
                NotificationChannel(CH, "שיחות שלא נענו", NotificationManager.IMPORTANCE_DEFAULT).apply { setShowBadge(true) },
            )
        }
        var people = recent(c, count)
        // שיחה שלא נענתה ממש עכשיו, או אותן שיחות ישנות שאנדרואיד שלח שוב (למשל אחרי הפעלה מחדש)
        val fresh = justMissed != 0L && android.os.SystemClock.elapsedRealtime() - justMissed < 60_000
        if (people.isEmpty() && !fresh && canRead(c)) {
            // כבר ראית את כולן: בלי התראה ובלי מספר על הסמל
            nm.cancel(ID)
            return
        }
        val newest = people.maxOfOrNull { it.last } ?: System.currentTimeMillis()
        val alert = fresh || newest > sp(c).getLong("alert_at", 0L)
        if (alert) sp(c).edit().putLong("alert_at", newest).apply()
        justMissed = 0L
        val total = if (people.isEmpty()) count else people.sumOf { it.times }
        // היומן עוד לא עודכן: לפחות מי שהתקשר אחרון
        if (people.isEmpty() && !number.isNullOrBlank()) {
            val name = Calls.lookup(c, number)?.first ?: CallerId.nameFor(c, number) ?: number
            people = listOf(Who(name, number, 1, System.currentTimeMillis()))
        }
        val title = if (total == 1) "שיחה שלא נענתה" else "$total שיחות שלא נענו"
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
            // על אותה שיחה מתריעים פעם אחת. אחרי הפעלה מחדש היא חוזרת בשקט, רק אם עוד לא ראית
            .setSilent(!alert)
            // העפת את ההתראה: ראית
            .setDeleteIntent(CallNotif.pi(c, "missed_seen", 7))
            // המספר שמופיע על הסמל במסך הבית
            .setNumber(total)
            .setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL)
        fun label(w: Who) = if (w.times > 1) "${w.name} (${w.times})" else w.name
        if (people.isNotEmpty()) {
            b.setContentText(people.joinToString(", ") { label(it) })
            // התמונה של מי שהתקשר אחרון (במקום שסמסונג ישים את הסמל של האפליקציה בצד)
            runCatching { b.setLargeIcon(photo(c, people[0].number, people[0].name)) }
            // פתוח: כל אחד בשורה משלו, עם השעה
            if (people.size > 1 || total > 1) {
                val tf = android.text.format.DateFormat.getTimeFormat(c)
                val st = NotificationCompat.InboxStyle().setBigContentTitle(title)
                people.take(7).forEach { st.addLine("${label(it)} · ${tf.format(java.util.Date(it.last))}") }
                if (people.size > 7) st.setSummaryText("ועוד ${people.size - 7}")
                b.setStyle(st)
            }
        }
        // כפתורים: חזרה, הודעה, וואטסאפ (ואם אין וואטסאפ: תזכורת בעוד שעה).
        // אדם אחד: ישר אליו. כמה אנשים: נפתח חלון "למי?"
        val withNum = people.filter { p -> p.number.any { it.isDigit() } }
        if (withNum.isNotEmpty()) {
            fun act(code: Int, extra: String): PendingIntent =
                if (withNum.size == 1) PendingIntent.getActivity(
                    c, ID + code,
                    Intent(c, DialActivity::class.java).putExtra(extra, withNum[0].number).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ) else PendingIntent.getActivity(
                    c, ID + 10 + code,
                    Intent(c, MissedPickActivity::class.java)
                        .putExtra(MissedPickActivity.EXTRA_ACTION, extra)
                        .putExtra(MissedPickActivity.EXTRA_NAMES, withNum.map { label(it) }.toTypedArray())
                        .putExtra(MissedPickActivity.EXTRA_NUMBERS, withNum.map { it.number }.toTypedArray())
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            b.addAction(0, "📞 חזרה", act(1, DialActivity.EXTRA_CALL))
            b.addAction(0, "💬 הודעה", act(2, DialActivity.EXTRA_SMS))
            val wa = listOf("com.whatsapp", "com.whatsapp.w4b").any { c.packageManager.getLaunchIntentForPackage(it) != null }
            if (wa) b.addAction(0, "וואטסאפ", act(3, DialActivity.EXTRA_WA))
            else b.addAction(0, "⏰ תזכיר בעוד שעה", act(4, DialActivity.EXTRA_REMIND))
        }
        runCatching { nm.notify(ID, b.build()) }
    }

    /** פתחו את החייגן: ראית, אז ההתראה והמספר על הסמל יורדים */
    @android.annotation.SuppressLint("MissingPermission")
    fun seen(c: Context) {
        sp(c).edit().putLong("seen_at", System.currentTimeMillis()).apply()
        runCatching { c.getSystemService(NotificationManager::class.java)?.cancel(ID) }
        // גם אנדרואיד מאפס את הספירה (אחרת בשיחה הבאה שלא נענתה הוא היה סופר גם את הישנות)
        runCatching { c.getSystemService(TelecomManager::class.java)?.cancelMissedCallsNotification() }
    }
}

/** כפתור בהתראה של כמה שיחות שלא נענו: חלון קטן "למי?", ובחירה מבצעת (חזרה / הודעה / וואטסאפ / תזכורת) */
class MissedPickActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val action = intent.getStringExtra(EXTRA_ACTION)
        val names = intent.getStringArrayExtra(EXTRA_NAMES)
        val numbers = intent.getStringArrayExtra(EXTRA_NUMBERS)
        if (action == null || names == null || numbers == null || names.size != numbers.size || names.isEmpty()) { finish(); return }
        // סוגרים את מגירת ההתראות כדי שהחלון ייראה
        runCatching { @Suppress("DEPRECATION") sendBroadcast(Intent(Intent.ACTION_CLOSE_SYSTEM_DIALOGS)) }
        val title = when (action) {
            DialActivity.EXTRA_CALL -> "📞 לחזור אל..."
            DialActivity.EXTRA_SMS -> "💬 הודעה אל..."
            DialActivity.EXTRA_WA -> "וואטסאפ אל..."
            else -> "⏰ להזכיר לחזור אל..."
        }
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setItems(names) { _, i ->
                startActivity(
                    Intent(this, DialActivity::class.java).putExtra(action, numbers[i]).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
                finish()
            }
            .setNegativeButton("ביטול") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .create()
        dlg.show()
    }

    companion object {
        const val EXTRA_ACTION = "action"
        const val EXTRA_NAMES = "names"
        const val EXTRA_NUMBERS = "numbers"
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
