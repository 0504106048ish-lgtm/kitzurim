package com.kitzurim.app

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import android.telecom.Call
import android.telecom.CallAudioState
import android.telecom.InCallService
import android.telecom.TelecomManager
import android.telecom.VideoProfile
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * קיצורים כאפליקציית הטלפון: כשבוחרים בה בהגדרות, כל השיחות (נכנסות ויוצאות) עוברות כאן,
 * והמסך שלהן הוא מסך הניאון של קיצורים. אנשי קשר והיסטוריה נשארים באפליקציית הטלפון של סמסונג.
 */
@Suppress("DEPRECATION")
object Calls {
    var service: KitzInCallService? = null
    val list = mutableStateListOf<Call>()

    /** עולה בכל שינוי, כדי שהמסך יתעדכן */
    var version by mutableIntStateOf(0)
    var muted by mutableStateOf(false)
    var route by mutableIntStateOf(CallAudioState.ROUTE_EARPIECE)

    /** לאן אפשר להעביר את הקול עכשיו (אוזנייה, רמקול, בלוטוס...) */
    var routes by mutableIntStateOf(0)

    /** יש אוזניות או רכב בבלוטוס מחוברים */
    fun hasBluetooth() = routes and CallAudioState.ROUTE_BLUETOOTH != 0

    /** מתי כל שיחה התחילה באמת (אחרי שענו), בשעון רגיל */
    val answeredAt = HashMap<Call, Long>()

    fun changed() {
        version++
    }

    fun state(c: Call): Int = c.state

    /** השיחה שמוצגת במסך: קודם זו שמצלצלת, אחר כך הפעילה, אחר כך זו שמחייגים */
    fun main(): Call? =
        list.firstOrNull { state(it) == Call.STATE_RINGING }
            ?: list.firstOrNull { state(it) == Call.STATE_ACTIVE }
            ?: list.firstOrNull { state(it) == Call.STATE_DIALING || state(it) == Call.STATE_CONNECTING }
            ?: list.firstOrNull { state(it) == Call.STATE_HOLDING }
            ?: list.firstOrNull()

    fun number(c: Call): String? = c.details?.handle?.schemeSpecificPart

    /**
     * הגלולה של שיחה נכנסת כשאתה במסך אחר. "מי מתקשר?": השם (מאנשי הקשר, Truecaller או וואטסאפ),
     * המספר (ואם לא שמור, שהוא לא שמור), התמונה (מאנשי הקשר, ואם אין מוואטסאפ), וההודעה האחרונה שלו בוואטסאפ.
     * נקרא שוב כש-Truecaller מזהה את השם אחרי שהשיחה כבר התחילה לצלצל, כדי שהשם יתעדכן
     */
    fun showRingPill(ctx: Context, call: Call, expanded: Boolean = true, force: Boolean = false) {
        val num = number(call)
        val raw = name(ctx, call)
        val saved = lookup(ctx, num) != null
        val contactPic = runCatching {
            lookup(ctx, num)?.second?.let { p -> ctx.contentResolver.openInputStream(Uri.parse(p))?.use { BitmapFactory.decodeStream(it) } }
        }.getOrNull()
        val waPic = if (contactPic == null) runCatching { WaPhotos.photo(ctx, num) }.getOrNull() else null
        val pretty = num?.takeIf { it.any(Char::isDigit) }?.let { n ->
            runCatching { android.telephony.PhoneNumberUtils.formatNumber(n, "IL") }.getOrNull() ?: n
        }
        // עוד אין שם (רק המספר): המספר בגדול, ומתחת "לא שמור"
        val noName = raw.none { it.isLetter() }
        val name = if (noName) pretty ?: raw else raw
        // המספר עצמו מופיע בכרטיס ליד השם, במסגרת
        val sub = if (pretty == null || saved) "שיחה נכנסת" else "לא שמור"
        val last = runCatching { LastChat.forCall(ctx, num, raw)?.second }.getOrNull()
        LivePill.showCall(
            RING_KEY, name,
            CallNotif.pi(ctx, "decline", 2), CallNotif.pi(ctx, "answer", 3),
            contactPic ?: waPic, expanded = expanded, force = force,
            sub = sub, lastMsg = last, waPhoto = waPic != null, number = if (noName) null else pretty,
        )
    }

    /** Truecaller זיהתה שם בזמן שהגלולה מצלצלת: מעדכנים אותה (באותו מצב: כרטיס או עיגול) */
    fun ringNameChanged(ctx: Context) {
        val c = ringPill ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            if (ringPill === c && state(c) == Call.STATE_RINGING) runCatching { showRingPill(ctx, c, expanded = LivePill.ringExpanded(), force = true) }
        }
    }

    /** השם של מי שבשיחה: מאנשי הקשר, ואם אין אז המספר */
    fun name(ctx: Context, c: Call): String {
        val d = c.details
        if (Build.VERSION.SDK_INT >= 30) d?.contactDisplayName?.takeIf { it.isNotBlank() }?.let { return it }
        d?.callerDisplayName?.takeIf { it.isNotBlank() }?.let { return it }
        val n = number(c)
        lookup(ctx, n)?.first?.let { return it }
        // לא שמור אצלך: השם ש-Truecaller הראתה
        CallerId.nameFor(ctx, n)?.let { return it }
        // השם שלו בוואטסאפ (אם כתב לך פעם)
        WaPhotos.name(ctx, n)?.let { return it }
        // השם שרשום ברשימת השיחות של הטלפון (למשל ש-Me או סמסונג זיהו)
        logName(ctx, n)?.let { return it }
        return n?.takeIf { it.isNotBlank() } ?: "מספר חסוי"
    }

    /** השם האחרון שנרשם למספר ברשימת השיחות (גם למספר שלא שמור) */
    fun logName(ctx: Context, number: String?): String? {
        val k = CallerId.key(number) ?: return null
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            ctx.contentResolver.query(
                android.provider.CallLog.Calls.CONTENT_URI,
                arrayOf(android.provider.CallLog.Calls.CACHED_NAME),
                android.provider.CallLog.Calls.NUMBER + " LIKE ? AND " + android.provider.CallLog.Calls.CACHED_NAME + " <> ''",
                arrayOf("%$k"),
                android.provider.CallLog.Calls.DATE + " DESC",
            )?.use { c -> if (c.moveToFirst()) c.getString(0)?.takeIf { it.isNotBlank() } else null }
        }.getOrNull()
    }

    /** שם ותמונה מאנשי הקשר לפי המספר */
    fun lookup(ctx: Context, number: String?): Pair<String?, String?>? {
        if (number.isNullOrBlank()) return null
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
        return runCatching {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            ctx.contentResolver.query(
                uri,
                arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME, ContactsContract.PhoneLookup.PHOTO_URI),
                null, null, null,
            )?.use { cur -> if (cur.moveToFirst()) cur.getString(0) to cur.getString(1) else null }
        }.getOrNull()
    }

    fun photo(ctx: Context, c: Call): Bitmap? {
        val p = lookup(ctx, number(c))?.second
        if (p != null) runCatching { ctx.contentResolver.openInputStream(Uri.parse(p))?.use { BitmapFactory.decodeStream(it) } }.getOrNull()?.let { return it }
        // לא שמור אצלך (או בלי תמונה): תמונת הפרופיל שלו מוואטסאפ, אם כתב לך פעם
        return WaPhotos.photo(ctx, number(c))
    }

    fun answer(c: Call) = c.answer(VideoProfile.STATE_AUDIO_ONLY)
    fun reject(c: Call) = c.reject(false, null)
    fun hangup(c: Call) = c.disconnect()

    fun toggleMute() {
        service?.setMuted(!muted)
    }

    /**
     * בחרת רמקול: נשאר על רמקול עד סוף השיחה. (בבלוטוס, כשהצד השני עונה, הטלפון מעביר לבד חזרה לבלוטוס.
     *  אז מחזירים לרמקול, עד שאתה עצמך בוחר משהו אחר)
     */
    var wantSpeaker = false
    /** כמה פעמים כבר החזרנו לרמקול בשיחה הזו (שלא ניתקע בלולאה אם הטלפון מסרב) */
    var speakerFixes = 0

    fun toggleSpeaker() {
        val on = route != CallAudioState.ROUTE_SPEAKER
        wantSpeaker = on
        service?.setAudioRoute(if (on) CallAudioState.ROUTE_SPEAKER else CallAudioState.ROUTE_WIRED_OR_EARPIECE)
    }

    /** הקול עבר למקום אחר בלי שבחרת (למשל לבלוטוס כשענו): אם בחרת רמקול, מחזירים אליו */
    fun keepSpeaker() {
        if (!wantSpeaker || list.isEmpty() || route == CallAudioState.ROUTE_SPEAKER || speakerFixes >= 6) return
        speakerFixes++
        service?.setAudioRoute(CallAudioState.ROUTE_SPEAKER)
    }

    /** הצלצול של השיחה הנכנסת הושתק (השיחה ממשיכה לצלצל בשקט) */
    var silenced by mutableStateOf(false)

    /**
     * שיחה נכנסת שמוצגת רק בגלולה המהבהבת (היית באפליקציה אחרת, לא בחייגן): בלי מסך שיחה מלא
     * ובלי התראה קופצת. נגמר כשהשיחה כבר לא מצלצלת
     */
    @Volatile var ringPill: Call? = null
    const val RING_KEY = "kitz-ring"

    fun silence(ctx: Context) {
        @Suppress("MissingPermission")
        runCatching { ctx.getSystemService(android.telecom.TelecomManager::class.java)?.silenceRinger() }
        silenced = true
    }

    /** בלוטוס: מעבירים את השיחה לאוזניות/לרכב, או מחזירים לטלפון */
    fun toggleBluetooth() {
        wantSpeaker = false
        service?.setAudioRoute(
            if (route == CallAudioState.ROUTE_BLUETOOTH) CallAudioState.ROUTE_WIRED_OR_EARPIECE else CallAudioState.ROUTE_BLUETOOTH
        )
    }

    /** שתי שיחות שאפשר לחבר לשיחת ועידה */
    fun canMerge(): Boolean = list.size >= 2 && list.any { it.conferenceableCalls.isNotEmpty() }

    /** מחברים את השיחות לשיחה אחת (ועידה) */
    fun merge() {
        val active = list.firstOrNull { state(it) == Call.STATE_ACTIVE } ?: return
        val other = active.conferenceableCalls.firstOrNull() ?: list.firstOrNull { it != active } ?: return
        active.conference(other)
    }

    fun toggleHold(c: Call) {
        if (state(c) == Call.STATE_HOLDING) c.unhold() else c.hold()
    }

    /** הספרות שהוקשו בכל שיחה (נשמרות גם כשסוגרים ופותחים את המקלדת, עד שהשיחה נגמרת) */
    val typed = androidx.compose.runtime.mutableStateMapOf<Call, String>()
    fun typedFor(c: Call?): String = c?.let { typed[it] } ?: ""

    fun dtmf(c: Call, ch: Char) {
        c.playDtmfTone(ch)
        c.stopDtmfTone()
        typed[c] = (typed[c] ?: "") + ch
    }

    /** שתי שיחות: מחליפים בין הפעילה לזו שבהמתנה */
    fun swap() {
        val held = list.firstOrNull { state(it) == Call.STATE_HOLDING } ?: return
        held.unhold()
    }

    // ---------- האם קיצורים היא אפליקציית הטלפון ----------

    fun isDefault(ctx: Context): Boolean =
        ctx.getSystemService(TelecomManager::class.java)?.defaultDialerPackage == ctx.packageName

    /** מבקש מהטלפון להפוך את קיצורים לאפליקציית הטלפון (הטלפון שואל אותך) */
    fun requestDefault(a: Activity) {
        val i = if (Build.VERSION.SDK_INT >= 29) {
            a.getSystemService(RoleManager::class.java)?.createRequestRoleIntent(RoleManager.ROLE_DIALER)
        } else {
            Intent(TelecomManager.ACTION_CHANGE_DEFAULT_DIALER)
                .putExtra(TelecomManager.EXTRA_CHANGE_DEFAULT_DIALER_PACKAGE_NAME, a.packageName)
        }
        runCatching { a.startActivityForResult(i, 77) }
    }

    /** אנדרואיד לא נותן לאפליקציה לוותר לבד: פותחים את המסך של אפליקציות ברירת מחדל */
    fun openDefaultApps(ctx: Context) {
        runCatching {
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            runCatching { ctx.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}

/** השירות שהטלפון מפעיל לכל שיחה, כשקיצורים היא אפליקציית הטלפון */
@Suppress("DEPRECATION")
class KitzInCallService : InCallService() {
    private val cb = object : Call.Callback() {
        override fun onStateChanged(call: Call, state: Int) = onState(call)
        override fun onDetailsChanged(call: Call, details: Call.Details) {
            Calls.changed()
            CallNotif.update(this@KitzInCallService)
        }
    }

    /** אפשר להראות את השיחה הנכנסת רק בגלולה: יש גלולה, המסך דלוק ופתוח, ולא בחייגן או במסך השיחה */
    private fun ringInPill(): Boolean = runCatching {
        val s = NotchOverlay.service ?: return false
        if (!NotchPrefs.pill(s) || !NotchPrefs.pillCalls(s)) return false
        if (DialActivity.visible || CallActivity.visible || Calls.list.size > 1) return false
        val pm = getSystemService(android.os.PowerManager::class.java)
        val km = getSystemService(android.app.KeyguardManager::class.java)
        pm?.isInteractive == true && km?.isKeyguardLocked == false
    }.getOrDefault(false)

    private fun onState(call: Call) {
        // השיחה שהייתה רק בגלולה כבר לא מצלצלת (ענית, דחית, נותקה): הגלולה המהבהבת יורדת
        if (Calls.ringPill === call && Calls.state(call) != Call.STATE_RINGING) {
            Calls.ringPill = null
            LivePill.callNotificationRemoved(Calls.RING_KEY)
        }
        if (Calls.state(call) == Call.STATE_ACTIVE && call !in Calls.answeredAt) {
            Calls.answeredAt[call] = System.currentTimeMillis()
        }
        // ענו: הטלפון מעביר לפעמים את הקול לבלוטוס. אם בחרת רמקול, חוזר לרמקול
        if (Calls.state(call) == Call.STATE_ACTIVE) Calls.keepSpeaker()
        Calls.changed()
        CallNotif.update(this)
        Proximity.update(this)
    }

    override fun onCallAdded(call: Call) {
        Calls.service = this
        Calls.silenced = false
        Calls.list.add(call)
        CallerId.callSeen(Calls.number(call))
        call.registerCallback(cb)
        // שיחה נכנסת כשאתה באפליקציה אחרת (לא בחייגן, מסך דלוק ופתוח): רק הגלולה עם השם מהבהבת,
        // והקשה עליה פותחת למעלה את כרטיס השיחה. אם הגלולה לא הופיעה: מסך השיחה המלא, כרגיל
        if (Calls.state(call) == Call.STATE_RINGING && ringInPill()) {
            Calls.ringPill = call
            Calls.showRingPill(this, call)
            if (LivePill.ringShown(Calls.RING_KEY)) {
                onState(call)
                return
            }
            Calls.ringPill = null
        }
        onState(call)
        // מסך השיחה בניאון
        runCatching {
            startActivity(
                Intent(this, CallActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                // נכנס בהדרגה, מעל העיגול שהחייגן פתח (מעבר רציף מהחייגן לשיחה)
                android.app.ActivityOptions.makeCustomAnimation(this, android.R.anim.fade_in, android.R.anim.fade_out).toBundle(),
            )
        }
    }

    override fun onCallRemoved(call: Call) {
        call.unregisterCallback(cb)
        if (call.details?.disconnectCause?.code == android.telecom.DisconnectCause.MISSED) MissedCalls.noteMissed()
        if (Calls.ringPill === call) {
            Calls.ringPill = null
            LivePill.callNotificationRemoved(Calls.RING_KEY)
        }
        Calls.list.remove(call)
        Calls.answeredAt.remove(call)
        Calls.typed.remove(call)
        // "מה קרה היום": אם Truecaller לא הקפיצה חלון בשיחה עם מספר לא שמור
        runCatching { CallerId.callEnded(this, Calls.number(call)) }
        Calls.changed()
        Proximity.update(this)
        if (Calls.list.isEmpty()) {
            Calls.wantSpeaker = false
            Calls.speakerFixes = 0
            // השיחה נגמרה: ההקלטה נעצרת ונשמרת
            CallRecorder.stop(this)
            CallNotif.cancel(this)
            LivePill.callEnded()
            CallMorph.drop()
            CallShared.clear()
        } else {
            CallNotif.update(this)
        }
    }

    override fun onCallAudioStateChanged(audioState: CallAudioState) {
        Calls.muted = audioState.isMuted
        Calls.route = audioState.route
        Calls.routes = audioState.supportedRouteMask
        Calls.keepSpeaker()
        Proximity.update(this)
        Calls.changed()
        // ההשתקה או הרמקול השתנו: הכפתורים בהתראה נצבעים לפי המצב החדש
        CallNotif.update(this)
    }

    override fun onDestroy() {
        if (Calls.service === this) Calls.service = null
        // החזירו את אפליקציית הטלפון של סמסונג באמצע שיחה: השיחה כבר לא אצלנו. מנקים הכל,
        // כדי שמסך השיחה, ההתראה והגלולה לא יישארו תקועים
        Calls.list.forEach { runCatching { it.unregisterCallback(cb) } }
        Calls.list.clear()
        Calls.answeredAt.clear()
        Calls.changed()
        Proximity.update(this)
        CallNotif.cancel(this)
        LivePill.callEnded()
        CallMorph.drop()
        CallShared.clear()
        super.onDestroy()
    }
}

/** ההתראה של השיחה: שם, זמן, וכפתורים (השתק / רמקול / נתק). לחיצה מחזירה למסך השיחה */
@Suppress("DEPRECATION")
object CallNotif {
    private const val CH_RING = "calls_ring"
    private const val CH_ON_OLD = "calls_on"
    private const val CH_ON = "calls_on_top"
    private const val ID = 4711

    fun pi(ctx: Context, action: String, code: Int): PendingIntent = PendingIntent.getBroadcast(
        ctx, code, Intent(ctx, CallActionReceiver::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    // שיחה נכנסת: ההתראה הקופצת (והמסך המלא שלה) רק אם המסך הגדול של קיצורים לא נפתח תוך רגע.
    // ככה כשהמסך הגדול מופיע אין גם שורה קופצת למעלה
    private var lastLoud = false
    private var ringSince = 0L

    fun update(ctx: Context) {
        if (!Notify.allowed(ctx)) return
        val c = Calls.main() ?: return cancel(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CH_RING, "שיחה נכנסת", NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) })
        // שיחה פעילה: חשיבות רגילה (לא "שקטה"), כדי שתהיה בשורה הראשונה במסך ההתראות. בלי צליל ובלי רטט.
        // (לערוץ קיים אי אפשר לשנות חשיבות, אז ערוץ חדש, והישן נמחק)
        runCatching { nm.deleteNotificationChannel(CH_ON_OLD) }
        nm.createNotificationChannel(NotificationChannel(CH_ON, "שיחה פעילה", NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        })
        val open = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, CallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val st = Calls.state(c)
        val ringing = st == Call.STATE_RINGING
        if (!ringing) ringSince = 0L
        else if (ringSince == 0L) {
            ringSince = android.os.SystemClock.elapsedRealtime()
            val app = ctx.applicationContext
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ update(app) }, 1300)
        }
        // שיחה שמוצגת בגלולה המהבהבת: בלי התראה קופצת מעליה (הגלולה היא הסימן)
        val loud = ringing && !CallActivity.visible && Calls.ringPill !== c && android.os.SystemClock.elapsedRealtime() - ringSince >= 1200
        // הייתה קופצת ועכשיו לא צריך: מורידים אותה (אחרת היא נשארת למעלה)
        if (lastLoud && !loud) runCatching { nm.cancel(ID) }
        lastLoud = loud
        // סימן כיוון מימין לשמאל בהתחלה: מספר כמו *8787 לא בורח הצידה ולא נכנס מתחת לסמל
        val name = "‏" + Calls.name(ctx, c)
        val pic = avatar(ctx, Calls.name(ctx, c))
        fun base() = NotificationCompat.Builder(ctx, if (loud) CH_RING else CH_ON)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(name)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            // בשיחה: ראשונה ברשימת ההתראות
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setOngoing(true)
            .setContentIntent(open)
            .setOnlyAlertOnce(true)
            .apply {
                if (ringing) setContentText("שיחה נכנסת")
                else {
                    val at = Calls.answeredAt[c]
                    if (at != null) {
                        setWhen(at).setShowWhen(true).setUsesChronometer(true)
                            .setContentText(if (st == Call.STATE_HOLDING) "בהמתנה" else "בשיחה")
                    } else {
                        setContentText("מחייג…")
                    }
                }
            }

        // עיצוב משלנו (סמסונג מראה בסגנון השיחה של אנדרואיד רק שני כפתורים, והשם נכנס מתחת לסמל):
        // שורה אחת: העיגול עם האות, השם והזמן, ומשמאל השתק, רמקול ונתק
        val styled = runCatching {
            val v = android.widget.RemoteViews(ctx.packageName, R.layout.notif_call)
            v.setImageViewBitmap(R.id.n_av, pic)
            v.setTextViewText(R.id.n_name, name)
            val at = Calls.answeredAt[c]
            if (!ringing && at != null && st != Call.STATE_HOLDING) {
                v.setViewVisibility(R.id.n_state, android.view.View.GONE)
                v.setViewVisibility(R.id.n_timer, android.view.View.VISIBLE)
                v.setChronometer(R.id.n_timer, android.os.SystemClock.elapsedRealtime() - (System.currentTimeMillis() - at), null, true)
            } else {
                v.setTextViewText(R.id.n_state, if (ringing) "שיחה נכנסת" else if (st == Call.STATE_HOLDING) "בהמתנה" else "מחייג…")
            }
            // עיגולים רכים: הצבעים לפי מצב הטלפון (בהיר או כהה), כדי שייראו טוב בווילון בשני המצבים
            val night = (ctx.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            val softBg = if (night) R.drawable.nb_soft_dark else R.drawable.nb_soft_light
            // כפתור דלוק (השתקה או רמקול פועלים): ירוק עם סמל לבן, כדי שיהיה ברור שהוא פועל
            val onBg = R.drawable.nb_green
            val softIcon = if (night) android.graphics.Color.rgb(233, 236, 242) else android.graphics.Color.rgb(42, 47, 58)
            val onIcon = android.graphics.Color.WHITE
            fun soft(id: Int, icon: Int, on: Boolean) {
                v.setImageViewResource(id, icon)
                v.setInt(id, "setBackgroundResource", if (on) onBg else softBg)
                v.setInt(id, "setColorFilter", if (on) onIcon else softIcon)
            }
            fun solid(id: Int, icon: Int, bg: Int) {
                v.setImageViewResource(id, icon)
                v.setInt(id, "setBackgroundResource", bg)
                v.setInt(id, "setColorFilter", android.graphics.Color.WHITE)
            }
            if (ringing) {
                // שיחה נכנסת: דחה באדום וענה בירוק
                v.setViewVisibility(R.id.n_b1, android.view.View.GONE)
                solid(R.id.n_b2, R.drawable.ic_c_hang, R.drawable.nb_red)
                v.setOnClickPendingIntent(R.id.n_b2, pi(ctx, "decline", 2))
                solid(R.id.n_b3, R.drawable.ic_c_phone, R.drawable.nb_green)
                v.setOnClickPendingIntent(R.id.n_b3, pi(ctx, "answer", 3))
            } else {
                val speaker = Calls.route == CallAudioState.ROUTE_SPEAKER
                soft(R.id.n_b1, R.drawable.ic_c_mute, Calls.muted)
                v.setOnClickPendingIntent(R.id.n_b1, pi(ctx, "mute", 4))
                soft(R.id.n_b2, R.drawable.ic_c_speaker, speaker)
                v.setOnClickPendingIntent(R.id.n_b2, pi(ctx, "speaker", 5))
                solid(R.id.n_b3, R.drawable.ic_c_hang, R.drawable.nb_red)
                v.setOnClickPendingIntent(R.id.n_b3, pi(ctx, "hangup", 6))
            }
            // הזמן בירוק כהה יותר במצב בהיר, כדי שיהיה קריא על רקע לבהיר
            val timeColor = if (night) android.graphics.Color.rgb(42, 212, 154) else android.graphics.Color.rgb(20, 168, 116)
            v.setTextColor(R.id.n_state, timeColor)
            v.setTextColor(R.id.n_timer, timeColor)
            base()
                .setStyle(NotificationCompat.DecoratedCustomViewStyle())
                .setCustomContentView(v)
                .setCustomBigContentView(v)
                .setCustomHeadsUpContentView(v)
                .apply { if (loud) setFullScreenIntent(open, true) }
                .build()
        }.getOrNull()

        // אם הטלפון לא תומך: ההתראה הרגילה עם שלושה כפתורים
        fun plain() = base().setLargeIcon(pic).apply {
            if (ringing) {
                if (loud) setFullScreenIntent(open, true)
                addAction(0, "דחה", pi(ctx, "decline", 2))
                    .addAction(0, "ענה", pi(ctx, "answer", 3))
            } else {
                addAction(0, if (Calls.muted) "בטל השתקה" else "השתק", pi(ctx, "mute", 4))
                    .addAction(0, "רמקול", pi(ctx, "speaker", 5))
                    .addAction(0, "נתק", pi(ctx, "hangup", 6))
            }
        }.build()
        runCatching { nm.notify(ID, styled ?: plain()) }.onFailure {
            // אם אנדרואיד דחה את התראת השיחה המיוחדת: שולחים את הרגילה
            if (styled != null) runCatching { nm.notify(ID, plain()) }
        }
    }


    /** עיגול ירוק עם האות הראשונה (או סמל טלפון למספר), במקום התמונה בהתראה */
    internal fun avatar(ctx: Context, name: String): Bitmap {
        val px = (64 * ctx.resources.displayMetrics.density).toInt()
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val cv = android.graphics.Canvas(bmp)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        p.color = android.graphics.Color.rgb(42, 212, 154)
        cv.drawCircle(px / 2f, px / 2f, px / 2f, p)
        val first = name.trim().firstOrNull { it.isLetter() }?.toString() ?: "✆"
        p.color = android.graphics.Color.rgb(4, 38, 26)
        p.textSize = px * 0.45f
        p.typeface = android.graphics.Typeface.DEFAULT_BOLD
        p.textAlign = android.graphics.Paint.Align.CENTER
        cv.drawText(first, px / 2f, px / 2f - (p.descent() + p.ascent()) / 2f, p)
        return bmp
    }
    fun cancel(ctx: Context) {
        ctx.getSystemService(NotificationManager::class.java)?.cancel(ID)
    }
}

/** הכפתורים שבהתראה של השיחה */
class CallActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, i: Intent) {
        if (i.action == "missed_seen") { MissedCalls.seen(ctx); return }
        val c = Calls.main() ?: return
        when (i.action) {
            "answer" -> Calls.answer(c)
            "decline" -> Calls.reject(c)
            "hangup" -> Calls.hangup(c)
            "mute" -> Calls.toggleMute()
            "speaker" -> Calls.toggleSpeaker()
        }
        CallNotif.update(ctx)
    }
}

/**
 * חיישן הקרבה בזמן שיחה: צמוד לאוזן המסך נכבה, ומרחיקים הוא נדלק שוב.
 * עובד כל זמן שיש שיחה פעילה (לא רק כשמסך השיחה פתוח), רק כשהקול באפרכסת:
 * לא בצלצול, לא ברמקול ולא באוזניות (בלוטוס או חוט), שאז הטלפון ביד והמסך צריך להישאר דלוק
 */
object Proximity {
    private var lock: android.os.PowerManager.WakeLock? = null

    /** הקול יוצא מהאפרכסת (ליד האוזן), לא מרמקול ולא מאוזניות */
    private fun onEarpiece(ctx: Context): Boolean {
        if (Calls.route != CallAudioState.ROUTE_EARPIECE) return false
        val am = ctx.getSystemService(android.media.AudioManager::class.java) ?: return true
        return runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                val t = am.communicationDevice?.type
                t == null || t == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
            } else {
                @Suppress("DEPRECATION")
                !am.isSpeakerphoneOn && !am.isBluetoothScoOn && !am.isWiredHeadsetOn
            }
        }.getOrDefault(true)
    }

    fun update(ctx: Context) {
        val c = Calls.main()
        val want = c != null && Calls.state(c) != Call.STATE_RINGING && onEarpiece(ctx)
        val pm = ctx.getSystemService(android.os.PowerManager::class.java) ?: return
        if (lock == null && pm.isWakeLockLevelSupported(android.os.PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            lock = runCatching { pm.newWakeLock(android.os.PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "kitzurim:ear") }.getOrNull()
        }
        val w = lock ?: return
        runCatching {
            if (want && !w.isHeld) w.acquire(3 * 60 * 60 * 1000L)
            // השיחה נגמרה: משחררים רק כשהטלפון כבר לא ליד האוזן, כדי שהמסך יידלק כשמרחיקים.
            // עבר לרמקול או לאוזניות באמצע שיחה: המסך נדלק מיד
            if (!want && w.isHeld) w.release(if (c == null) android.os.PowerManager.RELEASE_FLAG_WAIT_FOR_NO_PROXIMITY else 0)
        }
    }
}
