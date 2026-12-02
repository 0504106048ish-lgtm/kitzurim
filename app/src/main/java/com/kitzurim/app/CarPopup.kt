package com.kitzurim.app

import android.app.Activity
import android.app.NotificationManager
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.content.Context
import android.content.IntentSender
import android.os.Build
import android.service.notification.NotificationListenerService

/**
 * ברכב ההודעות של וואטסאפ קופצות, ובטלפון לא.
 * אנדרואיד אוטו מקפיץ הודעה רק אם החלון הקופץ שלה דלוק בטלפון. אצלך הוא כבוי (בטלפון רק הגלולה של קיצורים),
 * אז כשמתחברים לרכב קיצורים מדליקה את החלון הקופץ של ההודעות בוואטסאפ, וכשמתנתקים מחזירה בדיוק כמו שהיה.
 * אנדרואיד מרשה לשנות הגדרות התראה של אפליקציה אחרת רק אחרי אישור חד-פעמי של מכשיר מחובר (כאן: הרכב).
 */
object CarPopup {
    private val apps = listOf("com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.telegram.messenger.web")

    /** אפליקציה שהחלון הקופץ שלה נשלט כאן (ברכב קופץ, בטלפון רק הגלולה) */
    fun handles(pkg: String) = pkg in apps
    private fun sp(c: Context) = c.getSharedPreferences("car_popup", Context.MODE_PRIVATE)

    /** המאזין להתראות של קיצורים (רק הוא יכול לשנות את ההגדרות של וואטסאפ) */
    @Volatile var listener: NotificationListenerService? = null

    fun on(c: Context) = sp(c).getBoolean("on", true)
    fun setOn(c: Context, v: Boolean) {
        sp(c).edit().putBoolean("on", v).apply()
        listener?.let { l -> if (!v) { restore(l); unCalm(l) } else sync(l) }
    }

    /** האם כבר אישרת פעם אחת (מכשיר מקושר לקיצורים) */
    fun approved(c: Context): Boolean = runCatching {
        val cdm = c.getSystemService(CompanionDeviceManager::class.java) ?: return false
        if (Build.VERSION.SDK_INT >= 33) cdm.myAssociations.isNotEmpty()
        else @Suppress("DEPRECATION") cdm.associations.isNotEmpty()
    }.getOrDefault(false)

    /** האישור החד-פעמי: אנדרואיד מראה רשימת מכשירי בלוטות', בוחרים את הרכב */
    fun approve(a: Activity, done: () -> Unit) {
        val cdm = a.getSystemService(CompanionDeviceManager::class.java) ?: run {
            Actions.toast(a, "הטלפון לא מאפשר את זה"); return
        }
        // הרשימה מראה כל מה שבסביבה: בלוטות' רגיל, בלוטות' חסכוני (שעונים, אוזניות, טלוויזיות) ורשתות Wi-Fi.
        // לא משנה מה בוחרים: האישור עצמו הוא מה שחשוב (רכב שכבר מחובר לא תמיד מופיע, כי הוא לא "מחפש")
        val req = AssociationRequest.Builder()
            .addDeviceFilter(BluetoothDeviceFilter.Builder().build())
            .addDeviceFilter(android.companion.BluetoothLeDeviceFilter.Builder().build())
            .addDeviceFilter(android.companion.WifiDeviceFilter.Builder().build())
            .build()
        val cb = object : CompanionDeviceManager.Callback() {
            private fun ask(sender: IntentSender) {
                runCatching { a.startIntentSenderForResult(sender, 4710, null, 0, 0, 0) }
                    .onFailure { Actions.toast(a, "לא הצלחתי לפתוח את החלון של האישור") }
            }
            @Deprecated("Deprecated in Java")
            override fun onDeviceFound(sender: IntentSender) = ask(sender)
            override fun onAssociationPending(sender: IntentSender) = ask(sender)
            override fun onAssociationCreated(info: AssociationInfo) {
                Actions.toast(a, "אושר. ברכב ההודעות של וואטסאפ יקפצו")
                listener?.let { l -> if (CarMirror.connected(l)) boost(l) }
                done()
            }
            override fun onFailure(error: CharSequence?) {
                Actions.toast(a, "לא אושר" + (error?.let { ": $it" } ?: ""))
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) cdm.associate(req, a.mainExecutor, cb)
            else @Suppress("DEPRECATION") cdm.associate(req, cb, null)
        }.onFailure { Actions.toast(a, "הטלפון לא מאפשר את זה") }
    }

    /** ערוצי ההודעות של וואטסאפ (צ'אט וקבוצה), לא שיחות ולא שקטים */
    private fun isChat(id: String) = !id.contains("silent", true) && !id.contains("call", true) &&
        !id.contains("voip", true) && !id.contains("other", true) &&
        // וואטסאפ: ערוצי צ'אט. טלגרם: ערוצי פרטי / קבוצות / ערוצים (לטלגרם אין "chat" בשם)
        (id.contains("chat", true) || id.contains("group", true) || id.contains("channel", true) || id.contains("private", true))

    /** ערוץ שאסור לגעת בו: שקט בכוונה (צ'אט מושתק), או לא הודעות (גיבוי, סטטוסים, פרסומות) */
    private fun quietId(id: String) = listOf("silent", "mute", "backup", "status", "call", "voip", "other", "sale", "promo", "internal", "critical", "media")
        .any { id.contains(it, true) }

    /**
     * כל אפליקציה שקיצורים מראה ממנה הודעה בגלולה: זוכרים את ערוץ ההתראה שלה (בדיוק אותו ערוץ, לא לפי שם),
     * ומעכשיו גם הוא קופץ רק ברכב ובטלפון יש רק את הגלולה.
     * רק ערוץ שבאמת מתריע (עם צליל / קופץ). ערוץ שקט נשאר שקט, גם ברכב
     */
    fun seen(l: NotificationListenerService, pkg: String, channel: String?) {
        if (channel == null || pkg == l.packageName || !on(l) || quietId(channel)) return
        val ch = runCatching { l.getNotificationChannels(pkg, android.os.Process.myUserHandle()) }.getOrNull()
            ?.firstOrNull { it.id == channel } ?: return
        if (ch.importance < NotificationManager.IMPORTANCE_DEFAULT) return
        val key = "$pkg|$channel"
        val known = sp(l).getStringSet("known", emptySet()) ?: emptySet()
        if (key !in known) sp(l).edit().putStringSet("known", known + key).apply()
        runCatching { if (inCar(l)) boost(l) else calm(l) }
    }

    /**
     * ברכב, וההודעה הזאת עצמה באמת קפצה בטלפון (אז אין צורך בגלולה).
     * חשיבות גבוהה לבד לא מספיקה: המסך כבוי או נעול, "נא לא להפריע" / מצב נהיגה, הודעה שמתריעה רק פעם אחת,
     * או קבוצה שרק הסיכום שלה מתריע: בכל אלה החלון הקופץ לא מופיע, ובלי הגלולה לא היה מופיע בטלפון כלום
     */
    fun popsNow(l: NotificationListenerService, sbn: android.service.notification.StatusBarNotification): Boolean {
        if (!on(l) || !inCar(l)) return false
        val r = NotificationListenerService.Ranking()
        if (!l.currentRanking.getRanking(sbn.key, r)) return false
        if (r.importance < NotificationManager.IMPORTANCE_HIGH) return false
        if (!r.matchesInterruptionFilter()) return false
        if (r.suppressedVisualEffects and NotificationManager.Policy.SUPPRESSED_EFFECT_PEEK != 0) return false
        if (runCatching { l.currentInterruptionFilter }.getOrDefault(0) > NotificationListenerService.INTERRUPTION_FILTER_ALL) return false
        val power = l.getSystemService(android.os.PowerManager::class.java)
        if (power?.isInteractive != true) return false
        if (l.getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked == true) return false
        val n = sbn.notification
        if (n.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0) return false
        if (n.group != null && n.groupAlertBehavior == android.app.Notification.GROUP_ALERT_SUMMARY) return false
        return true
    }

    private fun known(c: Context) = sp(c).getStringSet("known", emptySet()) ?: emptySet()
    private fun packages(c: Context) = (apps + known(c).map { it.substringBefore("|") }).distinct()
    /** הערוץ הזה בשליטה כאן: ערוצי הודעות של וואטסאפ וטלגרם, או ערוץ שכבר הראינו ממנו גלולה */
    private fun mine(c: Context, pkg: String, id: String) =
        !quietId(id) && ("$pkg|$id" in known(c) || (pkg in apps && isChat(id)))

    /** מחוברים לרכב: מדליקים את החלון הקופץ להודעות של וואטסאפ (רק מה שהיה "התראה" בלי חלון קופץ) */
    fun boost(l: NotificationListenerService) {
        if (!on(l)) return
        if (!approved(l)) { note(l, "❌ אין אישור חד-פעמי"); return }
        val user = android.os.Process.myUserHandle()
        val saved = (sp(l).getStringSet("saved", emptySet()) ?: emptySet()).toMutableSet()
        // כל ערוץ מודלק רק פעם אחת בכל נסיעה: אם וואטסאפ מחזיר אותו בעצמו, לא נלחמים בו (כל שינוי גורם לוואטסאפ לשלוח שוב את ההודעה האחרונה)
        val drive = (sp(l).getStringSet("drive", emptySet()) ?: emptySet()).toMutableSet()
        var changed = 0
        var high = 0
        var err: String? = null
        packages(l).forEach { pkg ->
            val chans = runCatching { l.getNotificationChannels(pkg, user) }
                .onFailure { err = it.javaClass.simpleName + ": " + it.message }
                .getOrNull() ?: return@forEach
            chans.filter { mine(l, pkg, it.id) }.forEach { ch ->
                when {
                    ch.importance >= NotificationManager.IMPORTANCE_HIGH -> high++
                    // רק "התראה בלי קפיצה" עולה לקפיצה. שקט וחסום נשארים כמו שהם
                    ch.importance == NotificationManager.IMPORTANCE_DEFAULT && drive.add("$pkg|${ch.id}") -> {
                        // זוכרים מה היה, כדי להחזיר בדיוק את זה
                        if (saved.none { it.startsWith("$pkg|${ch.id}|") }) saved += "$pkg|${ch.id}|${ch.importance}"
                        ch.importance = NotificationManager.IMPORTANCE_HIGH
                        runCatching { l.updateNotificationChannel(pkg, user, ch) }
                            .onSuccess { changed++ }
                            .onFailure { err = it.javaClass.simpleName + ": " + it.message }
                    }
                }
            }
        }
        sp(l).edit().putStringSet("saved", saved).putStringSet("drive", drive).apply()
        note(l, when {
            err != null -> "❌ אנדרואיד לא נתן לשנות: $err"
            changed > 0 -> "✅ הודלק חלון קופץ ל-$changed ערוצי הודעות"
            high > 0 -> "✅ החלון הקופץ של ההודעות דלוק ($high ערוצים)"
            else -> "❌ לא נמצאו ערוצי הודעות"
        })
        if (changed > 0) ActivityLog.add(l, "🚗", "ברכב: ההודעות קופצות")
    }

    /** מה קרה בפעם האחרונה (מוצג במסך, כדי לדעת מה עובד ומה לא) */
    private fun note(c: Context, s: String) {
        val t = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        sp(c).edit().putString("last", "$t  $s").apply()
    }

    /**
     * ההודעה האחרונה מוואטסאפ: כל מה שקובע אם היא קופצת (גם בטלפון וגם ברכב).
     * אנדרואיד אוטו מקפיץ רק הודעה ש"מתריעה": חשיבות גבוהה, לא נחסמת ב"נא לא להפריע", לא שקטה בכוונה,
     * ולא "התראה בתוך קבוצה" שוואטסאפ ביקש שרק הסיכום שלה יתריע
     */
    fun inspect(l: NotificationListenerService, sbn: android.service.notification.StatusBarNotification) {
        val n = sbn.notification
        val r = NotificationListenerService.Ranking()
        val ok = runCatching { l.currentRanking.getRanking(sbn.key, r) }.getOrDefault(false)
        val parts = mutableListOf<String>()
        if (ok) {
            parts += "חשיבות ${r.importance}"
            if (!r.matchesInterruptionFilter()) parts += "❌ נחסמה ב'נא לא להפריע'"
            if (r.suppressedVisualEffects != 0) parts += "❌ הסתרה ${r.suppressedVisualEffects}"
            if (Build.VERSION.SDK_INT >= 29 && r.isSuspended) parts += "❌ מושהית"
            r.channel?.let { ch -> parts += "ערוץ ${ch.name}" + (if (ch.sound == null && !ch.shouldVibrate()) " (בלי צליל ורטט)" else "") }
        } else parts += "אין דירוג"
        val filter = runCatching { l.currentInterruptionFilter }.getOrDefault(0)
        if (filter > NotificationListenerService.INTERRUPTION_FILTER_ALL) parts += "❌ 'נא לא להפריע' דלוק ($filter)"
        if (n.flags and android.app.Notification.FLAG_ONLY_ALERT_ONCE != 0) parts += "מתריעה פעם אחת"
        if (Build.VERSION.SDK_INT >= 26 && n.group != null && n.groupAlertBehavior == android.app.Notification.GROUP_ALERT_SUMMARY) parts += "❌ רק הסיכום מתריע"
        if (Build.VERSION.SDK_INT >= 26 && n.group != null && n.groupAlertBehavior == android.app.Notification.GROUP_ALERT_CHILDREN) parts += "הודעה מתריעה"
        if (n.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0) parts += "סיכום"
        val t = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
        sp(l).edit().putString("diag", "$t  " + parts.joinToString(" · ")).apply()
    }

    /** מצב מלא, בשביל השורה במסך: אישור, רכב, ומה מצב כל ערוץ של וואטסאפ עכשיו */
    fun status(c: Context): String {
        val l = listener
        val lines = mutableListOf<String>()
        lines += (if (approved(c)) "✅" else "❌") + " אישור חד-פעמי"
        lines += (if (CarMirror.connected(c)) "✅ מחובר לרכב" else "⚪ לא מחובר לרכב עכשיו")
        if (l == null) lines += "❌ גישה להתראות לא פעילה"
        else packages(c).forEach { pkg ->
            val chans = runCatching { l.getNotificationChannels(pkg, android.os.Process.myUserHandle()) }
            chans.onFailure { lines += "❌ אין גישה לערוצים: ${it.javaClass.simpleName}" }
            chans.getOrNull()?.filter { mine(c, pkg, it.id) }?.forEach { ch ->
                val imp = when (ch.importance) {
                    NotificationManager.IMPORTANCE_HIGH, NotificationManager.IMPORTANCE_MAX -> "קופץ"
                    NotificationManager.IMPORTANCE_DEFAULT -> "בלי קפיצה"
                    NotificationManager.IMPORTANCE_LOW, NotificationManager.IMPORTANCE_MIN -> "שקט"
                    NotificationManager.IMPORTANCE_NONE -> "חסום"
                    else -> ch.importance.toString()
                }
                lines += "• ${ch.name ?: ch.id}: $imp"
            }
        }
        sp(c).getString("last", null)?.let { lines += "פעם אחרונה: $it" }
        sp(c).getString("diag", null)?.let { lines += "הודעה אחרונה מוואטסאפ: $it" }
        val filter = l?.let { runCatching { it.currentInterruptionFilter }.getOrNull() }
        if (filter != null && filter > NotificationListenerService.INTERRUPTION_FILTER_ALL) lines += "❌ 'נא לא להפריע' דלוק עכשיו"
        return lines.joinToString("\n")
    }

    /** התנתקו מהרכב (או כיבית): מחזירים את ההגדרות של וואטסאפ בדיוק כמו שהיו */
    fun restore(l: NotificationListenerService) {
        val saved = sp(l).getStringSet("saved", emptySet()) ?: emptySet()
        if (saved.isEmpty()) return
        val user = android.os.Process.myUserHandle()
        val left = saved.toMutableSet()
        saved.forEach { e ->
            val parts = e.split("|")
            if (parts.size != 3) { left -= e; return@forEach }
            val (pkg, id, imp) = parts
            val ch = runCatching { l.getNotificationChannels(pkg, user) }.getOrNull()?.firstOrNull { it.id == id }
            if (ch == null) { left -= e; return@forEach }
            // שינית בעצמך בזמן הנסיעה? משאירים את מה שבחרת
            if (ch.importance == NotificationManager.IMPORTANCE_HIGH) {
                ch.importance = imp.toIntOrNull() ?: NotificationManager.IMPORTANCE_DEFAULT
                if (runCatching { l.updateNotificationChannel(pkg, user, ch) }.isFailure) return@forEach
            }
            left -= e
        }
        sp(l).edit().putStringSet("saved", left).apply()
    }

    /**
     * בטלפון (לא ברכב): ההודעות של וואטסאפ לא קופצות, כדי שתופיע רק הגלולה של קיצורים.
     * הצליל והרטט נשארים כמו שהם, רק החלון הקופץ יורד. ברכב הוא עולה שוב (boost)
     */
    fun calm(l: NotificationListenerService) {
        if (!on(l) || !approved(l)) return
        val user = android.os.Process.myUserHandle()
        val lowered = (sp(l).getStringSet("lowered", emptySet()) ?: emptySet()).toMutableSet()
        packages(l).forEach { pkg ->
            val chans = runCatching { l.getNotificationChannels(pkg, user) }.getOrNull() ?: return@forEach
            chans.filter { mine(l, pkg, it.id) && it.importance >= NotificationManager.IMPORTANCE_HIGH }.forEach { ch ->
                ch.importance = NotificationManager.IMPORTANCE_DEFAULT
                if (runCatching { l.updateNotificationChannel(pkg, user, ch) }.isSuccess) lowered += "$pkg|${ch.id}"
            }
        }
        sp(l).edit().putStringSet("lowered", lowered).apply()
    }

    /** כיבית את האפשרות: מחזירים את החלון הקופץ שהורדנו בטלפון */
    private fun unCalm(l: NotificationListenerService) {
        val lowered = sp(l).getStringSet("lowered", emptySet()) ?: emptySet()
        val user = android.os.Process.myUserHandle()
        lowered.forEach { e ->
            val parts = e.split("|")
            if (parts.size != 2) return@forEach
            val ch = runCatching { l.getNotificationChannels(parts[0], user) }.getOrNull()?.firstOrNull { it.id == parts[1] } ?: return@forEach
            if (ch.importance == NotificationManager.IMPORTANCE_DEFAULT) {
                ch.importance = NotificationManager.IMPORTANCE_HIGH
                runCatching { l.updateNotificationChannel(parts[0], user, ch) }
            }
        }
        sp(l).edit().remove("lowered").apply()
    }

    /**
     * תיקון חד-פעמי: גרסאות קודמות הדליקו קפיצה גם לערוצים שקטים (צ'אט מושתק, גיבוי, סטטוסים, פרסומות).
     * מחזירים אותם בדיוק כמו שהיו, ושוכחים אותם
     */
    private fun repair(l: NotificationListenerService) {
        if (sp(l).getBoolean("repair2", false)) return
        val user = android.os.Process.myUserHandle()
        val saved = (sp(l).getStringSet("saved", emptySet()) ?: emptySet()).toMutableSet()
        val bad = mutableSetOf<String>()
        saved.toList().forEach { e ->
            val parts = e.split("|")
            if (parts.size != 3) return@forEach
            val (pkg, id, imp) = parts
            val orig = imp.toIntOrNull() ?: return@forEach
            if (orig >= NotificationManager.IMPORTANCE_DEFAULT && !quietId(id)) return@forEach
            val ch = runCatching { l.getNotificationChannels(pkg, user) }.getOrNull()?.firstOrNull { it.id == id }
            if (ch != null && ch.importance >= NotificationManager.IMPORTANCE_HIGH) {
                ch.importance = orig
                runCatching { l.updateNotificationChannel(pkg, user, ch) }
            }
            saved -= e
            bad += "$pkg|$id"
        }
        // ערוצים "חשובים" (למשל התראות קריטיות) שהורדנו בטלפון: חוזרים לקפוץ
        val lowered = (sp(l).getStringSet("lowered", emptySet()) ?: emptySet()).toMutableSet()
        lowered.toList().filter { quietId(it.substringAfter("|")) }.forEach { e ->
            val pkg = e.substringBefore("|"); val id = e.substringAfter("|")
            val ch = runCatching { l.getNotificationChannels(pkg, user) }.getOrNull()?.firstOrNull { it.id == id }
            if (ch != null && ch.importance == NotificationManager.IMPORTANCE_DEFAULT) {
                ch.importance = NotificationManager.IMPORTANCE_HIGH
                runCatching { l.updateNotificationChannel(pkg, user, ch) }
            }
            lowered -= e
        }
        val known = (sp(l).getStringSet("known", emptySet()) ?: emptySet()).filter { it !in bad && !quietId(it.substringAfter("|")) }.toSet()
        sp(l).edit().putStringSet("saved", saved).putStringSet("lowered", lowered).putStringSet("known", known)
            .putBoolean("repair2", true).apply()
    }

    /** כל בדיקה של מצב הרכב: מחוברים = קופץ ברכב, לא מחוברים = בטלפון רק הגלולה */
    fun sync(l: NotificationListenerService) {
        runCatching { repair(l) }
        runCatching {
            if (inCar(l)) {
                boost(l)
                // הרכב "נעלם" לרגע: בודקים שוב אחרי 3 דקות אם באמת התנתקנו
                if (!CarMirror.connected(l)) android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ listener?.let { sync(it) } }, 185_000)
            } else { sp(l).edit().remove("drive").apply(); restore(l); calm(l) }
        }
    }

    /**
     * ברכב: אנדרואיד אוטו "מתנתק" לפעמים לכמה שניות באמצע נסיעה. כל ניתוק כזה הוריד והעלה מחדש את הקפיצה של וואטסאפ,
     * ווואטסאפ שלח שוב את ההודעה האחרונה (שוב ושוב בטלפון, וריקה עם צפצוף ברכב). לכן נחשבים מנותקים רק אחרי 3 דקות בלי רכב
     */
    private fun inCar(c: Context): Boolean {
        val p = sp(c)
        if (CarMirror.connected(c)) { p.edit().putBoolean("wasCar", true).remove("offSince").apply(); return true }
        if (!p.getBoolean("wasCar", false)) return false
        val now = System.currentTimeMillis()
        val off = p.getLong("offSince", 0L).takeIf { it > 0 } ?: now.also { p.edit().putLong("offSince", it).apply() }
        if (now - off < 180_000) return true
        p.edit().putBoolean("wasCar", false).remove("offSince").apply()
        return false
    }
}
