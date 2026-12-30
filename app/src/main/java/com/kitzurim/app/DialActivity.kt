package com.kitzurim.app

import android.Manifest
import android.content.Context
import androidx.activity.enableEdgeToEdge
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.TelecomManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** איש קשר או מספר מהיסטוריה */
data class PhoneEntry(val name: String, val number: String, val starred: Boolean = false, val type: Int = 0, val date: Long = 0)

/** היסטוריית החיפוש בחייגן: אנשים שפתחת מתוך חיפוש (עיגולים), והחיפושים עצמם */
object DialHist {
    private const val SEP = "\u001F"
    private fun sp(c: Context) = c.getSharedPreferences("dial_hist", Context.MODE_PRIVATE)
    private fun k(n: String) = n.filter(Char::isDigit).takeLast(9).ifEmpty { n }
    private fun clean(s: String) = s.replace('\n', ' ').replace(SEP, " ").trim()

    /** שם ומספר, מהאחרון לראשון */
    fun people(c: Context): List<Pair<String, String>> =
        (sp(c).getString("people", "") ?: "").split("\n").filter { it.contains(SEP) }
            .map { it.substringBefore(SEP) to it.substringAfter(SEP) }

    fun searches(c: Context): List<String> = (sp(c).getString("q", "") ?: "").split("\n").filter { it.isNotBlank() }

    private fun savePeople(c: Context, l: List<Pair<String, String>>) =
        sp(c).edit().putString("people", l.take(10).joinToString("\n") { "${clean(it.first)}$SEP${clean(it.second)}" }).apply()

    fun addPerson(c: Context, name: String, number: String) {
        if (number.isBlank()) return
        savePeople(c, listOf(name to number) + people(c).filter { k(it.second) != k(number) })
    }

    fun removePerson(c: Context, number: String) = savePeople(c, people(c).filter { k(it.second) != k(number) })

    fun addSearch(c: Context, q: String) {
        val t = clean(q)
        if (t.length < 2) return
        sp(c).edit().putString("q", (listOf(t) + searches(c).filter { !it.equals(t, true) }).take(6).joinToString("\n")).apply()
    }

    fun removeSearch(c: Context, q: String) =
        sp(c).edit().putString("q", searches(c).filter { it != q }.joinToString("\n")).apply()

    fun clear(c: Context) = sp(c).edit().clear().apply()
}

/** קריאת אנשי קשר והיסטוריית שיחות (רק אם יש הרשאה) */
object PhoneBook {
    private fun can(ctx: Context, p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun contacts(ctx: Context): List<PhoneEntry> {
        if (!can(ctx, Manifest.permission.READ_CONTACTS)) return emptyList()
        val out = LinkedHashMap<String, PhoneEntry>()
        runCatching {
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER,
                    ContactsContract.CommonDataKinds.Phone.STARRED,
                ),
                null, null,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME + " ASC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue
                    val num = c.getString(1) ?: continue
                    val key = name + "|" + num.filter { it.isDigit() }.takeLast(9)
                    if (key !in out) out[key] = PhoneEntry(name, num, c.getInt(2) == 1)
                }
            }
        }
        return out.values.toList()
    }

    fun favorites(ctx: Context): List<PhoneEntry> = contacts(ctx).filter { it.starred }.distinctBy { it.name }

    // כל ההיסטוריה שהטלפון שומר (לא רק האחרונות). הגבלה גבוהה רק כדי שלא ייתקע ביומן ענק
    fun recents(ctx: Context): List<PhoneEntry> = log(ctx, null, null, 3000)

    /** השיחות האחרונות עם מספר אחד: (סוג, זמן, משך בשניות) */
    fun withNumber(ctx: Context, number: String, max: Int = 100): List<Triple<Int, Long, Long>> {
        val d = number.filter { it.isDigit() }.takeLast(9)
        if (d.length < 5 || !can(ctx, Manifest.permission.READ_CALL_LOG)) return emptyList()
        val out = ArrayList<Triple<Int, Long, Long>>()
        runCatching {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.TYPE, CallLog.Calls.DATE, CallLog.Calls.DURATION),
                CallLog.Calls.NUMBER + " LIKE ?", arrayOf("%$d"),
                CallLog.Calls.DATE + " DESC",
            )?.use { c -> while (c.moveToNext() && out.size < max) out += Triple(c.getInt(0), c.getLong(1), c.getLong(2)) }
        }
        return out
    }

    /** כל השיחות בין שני זמנים (בשביל חיפוש לפי תאריך: מכל ההיסטוריה) */
    fun between(ctx: Context, from: Long, to: Long): List<PhoneEntry> =
        log(ctx, CallLog.Calls.DATE + " >= ? AND " + CallLog.Calls.DATE + " < ?", arrayOf(from.toString(), to.toString()), 1500)

    private fun log(ctx: Context, where: String?, args: Array<String>?, max: Int): List<PhoneEntry> {
        if (!can(ctx, Manifest.permission.READ_CALL_LOG)) return emptyList()
        val out = ArrayList<PhoneEntry>()
        runCatching {
            ctx.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.CACHED_NAME, CallLog.Calls.TYPE, CallLog.Calls.DATE),
                where, args,
                CallLog.Calls.DATE + " DESC",
            )?.use { c ->
                while (c.moveToNext() && out.size < max) {
                    val num = c.getString(0) ?: ""
                    val name = c.getString(1)?.takeIf { it.isNotBlank() } ?: CallerId.nameFor(ctx, num) ?: WaPhotos.name(ctx, num) ?: num.ifBlank { "מספר חסוי" }
                    out += PhoneEntry(name, num, type = c.getInt(2), date = c.getLong(3))
                }
            }
        }
        return out
    }

    /** מוחק שיחה אחת מהרשימה (לפי המספר והזמן שלה) */
    fun delete(ctx: Context, e: PhoneEntry): Boolean {
        if (!can(ctx, Manifest.permission.WRITE_CALL_LOG)) {
            (ctx as? android.app.Activity)?.requestPermissions(arrayOf(Manifest.permission.WRITE_CALL_LOG), 10)
            return false
        }
        return runCatching {
            ctx.contentResolver.delete(
                CallLog.Calls.CONTENT_URI,
                CallLog.Calls.NUMBER + "=? AND " + CallLog.Calls.DATE + "=?",
                arrayOf(e.number, e.date.toString()),
            ) > 0
        }.getOrDefault(false)
    }

    /** מחייג מיד (צריך הרשאת חיוג; לאפליקציית הטלפון יש אותה) */
    fun call(ctx: Context, number: String): Boolean {
        if (!can(ctx, Manifest.permission.CALL_PHONE)) return false
        return runCatching {
            ctx.getSystemService(TelecomManager::class.java)?.placeCall(Uri.fromParts("tel", number, null), Bundle())
            true
        }.getOrDefault(false)
    }
}

/**
 * החייגן של קיצורים (כשקיצורים היא אפליקציית הטלפון): מקלדת, שיחות אחרונות, אנשי קשר ומועדפים.
 * נפתח מהקיצור "טלפון" במסך הבית.
 */
class DialActivity : ComponentActivity() {
    private var pending: String? = null
    private var reload by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // מהווידג'ט של המועדפים: מחייגים מיד
        intent?.getStringExtra(EXTRA_CALL)?.let { n ->
            call(n)
            return
        }
        if (missedAction(intent)) return
        // בהיר או כהה (לפי הטלפון או לפי המתג), וסמלי שורת המצב בהתאם
        dialLight = DialTheme.light(this)
        if (dialLight) enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        ) else neonBars()
        askPermissions()
        start = intent?.data?.schemeSpecificPart ?: ""
        if (savedInstanceState == null && start.isNotBlank()) copyLink(start)
        if (intent?.getBooleanExtra(EXTRA_KEYPAD, false) == true) padReq++
        ui = true
        setContent {
            KitzurimTheme {
            // הגופן של החייגן: Rubik (עגול ומודרני)
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalTextStyle provides androidx.compose.material3.LocalTextStyle.current.copy(fontFamily = RubikFont)) {
                Box(
                    Modifier
                        .fillMaxSize()
                        // זוכרים איפה נגעו לאחרונה: משם העיגול של המעבר למסך השיחה יוצא
                        .pointerInput(Unit) {
                            awaitPointerEventScope {
                                while (true) {
                                    val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                    e.changes.firstOrNull()?.let { lastTouch = it.position }
                                }
                            }
                        },
                ) {
                    // מספר חדש (מקישור או מאפליקציה אחרת): החייגן נפתח מחדש עם המספר
                    androidx.compose.runtime.key(start, padReq) {
                        DialerUi(start, reload, openPad = padReq > 0) { call(it) }
                    }
                    CallReveal(reveal)
                }
                        }
}
        }
    }

    // מספר החיוג שהגיע מבחוץ (קישור טלפון). מתחלף כשהחייגן כבר פתוח ומגיע מספר חדש
    private var start by mutableStateOf("")

    // "הוסף שיחה" ממסך השיחה: החייגן נפתח ישר על המקלדת (כל בקשה חדשה פותחת אותה מחדש)
    private var padReq by mutableIntStateOf(0)

    /**
     * החייגן כבר פתוח: לא פותחים עוד עותק מעליו (אחרת צריך ללחוץ "חזור" שוב ושוב),
     * רק מעדכנים לפי מה שהגיע
     */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(EXTRA_CALL)?.let { n ->
            call(n)
            return
        }
        if (missedAction(intent, keep = true)) return
        intent.data?.schemeSpecificPart?.takeIf { it.isNotBlank() }?.let { start = it; copyLink(it) }
        if (intent.getBooleanExtra(EXTRA_KEYPAD, false)) padReq++
    }

    /** לחצת על מספר טלפון (בוואטסאפ, בהודעה, באתר...): המספר מועתק מיד, תמיד */
    private fun copyLink(n: String) {
        val num = Uri.decode(n).trim()
        if (num.none { it.isDigit() }) return
        runCatching {
            getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText("מספר טלפון", num))
        }
    }

    /** כפתור בהתראה של שיחה שלא נענתה: הודעה / וואטסאפ / תזכורת. ההתראה יורדת, והחייגן לא נפתח */
    private fun missedAction(i: android.content.Intent?, keep: Boolean = false): Boolean {
        i ?: return false
        val sms = i.getStringExtra(EXTRA_SMS)
        val wa = i.getStringExtra(EXTRA_WA)
        val remind = i.getStringExtra(EXTRA_REMIND)
        if (sms == null && wa == null && remind == null) return false
        MissedCalls.seen(this)
        when {
            sms != null -> runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO, Uri.parse("smsto:$sms"))) }
            wa != null -> Actions.openWhatsApp(this, wa, null)
            remind != null -> {
                val name = Calls.lookup(this, remind)?.first ?: CallerId.nameFor(this, remind) ?: remind
                CallBackReminder.schedule(this, name, remind, 60)
                android.widget.Toast.makeText(this, "⏰ אזכיר לך לחזור בעוד שעה", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        if (!keep) finish()
        return true
    }

    override fun onPause() {
        visible = false
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        visible = true
        // שינית בהגדרות בהיר / כהה: החייגן מתחלף
        if (ui && DialTheme.light(this) != dialLight) { recreate(); return }
        reload++
        FavoritesWidget.refresh(this)
        // פתחת את החייגן: המספר של השיחות שלא נענו יורד מהסמל
        MissedCalls.seen(this)
    }

    private fun askPermissions() {
        val need = listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.READ_CALL_LOG, Manifest.permission.WRITE_CALL_LOG, Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 8)
    }

    // המעבר למסך השיחה: עיגול שגדל מהמקום שנגעו בו והופך לרקע של מסך השיחה
    private var ui = false
    private var lastTouch: androidx.compose.ui.geometry.Offset? = null
    private var reveal by mutableStateOf<Reveal?>(null)

    private fun call(number: String) {
        if (number.isBlank() || reveal != null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
            pending = number
            requestPermissions(arrayOf(Manifest.permission.CALL_PHONE), 9)
            return
        }
        // מהווידג'ט (אין חייגן על המסך): מחייגים ישר
        if (!ui) {
            if (PhoneBook.call(this, number)) finish()
            return
        }
        // אותם צבעים כמו במסך השיחה, כדי שהמעבר יהיה רציף
        val name = Calls.lookup(this, number)?.first ?: CallerId.nameFor(this, number) ?: number
        val (a, b) = dialColors(name)
        val dm = resources.displayMetrics
        reveal = Reveal(lastTouch ?: androidx.compose.ui.geometry.Offset(dm.widthPixels / 2f, dm.heightPixels * 0.8f), a, b)
        // מחייגים כשהעיגול כמעט מילא את המסך, ומסך השיחה נפתח מעליו בהדרגה
        window.decorView.postDelayed({
            if (!PhoneBook.call(this, number)) {
                reveal = null
                return@postDelayed
            }
            // החייגן נשאר פתוח מתחת (ובאפליקציות האחרונות), כמו בסמסונג: כשהשיחה נגמרת חוזרים אליו.
            // רק מורידים את העיגול, אחרי שמסך השיחה כבר מכסה
            window.decorView.postDelayed({ reveal = null }, 900)
        }, 380)
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        reload++
        val n = pending ?: return
        pending = null
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) call(n)
    }

    companion object {
        const val EXTRA_CALL = "call_number"
        // מהכפתורים בהתראה של שיחה שלא נענתה
        const val EXTRA_SMS = "sms_number"
        const val EXTRA_WA = "wa_number"
        const val EXTRA_REMIND = "remind_number"
        const val EXTRA_KEYPAD = "open_keypad"
        /** החייגן פתוח מולך עכשיו (אז שיחה נכנסת פותחת את מסך השיחה המלא, ולא רק את הגלולה) */
        @Volatile var visible = false
    }
}

private val G = Color(0xFF2AD49A)

// החייגן: כהה (כמו קיצורים) או בהיר (אפור-בהיר רך). לפי הטלפון, או מתג בהגדרות
internal var dialLight = false
private val DBg get() = if (dialLight) Color(0xFFECEEF2) else Color(0xFF0B0D13)
private val DFg get() = if (dialLight) Color(0xFF14171F) else Color.White
private val DSurf get() = if (dialLight) Color.White else Color(0xFF1C212B)
private val DChip get() = if (dialLight) Color.White else Color(0xFF1A1E27)
private val DSub get() = if (dialLight) Color(0xFF353B47) else Color(0xFFC3C8D2)
private val DNum get() = if (dialLight) Color(0xFF454D5C) else Color(0xFFA9B2C0)

/** מצב התצוגה של החייגן: "auto" (לפי הטלפון), "light", "dark" */
object DialTheme {
    private fun sp(c: Context) = c.getSharedPreferences("dial_theme", Context.MODE_PRIVATE)
    fun mode(c: Context): String = sp(c).getString("mode", "auto") ?: "auto"
    fun setMode(c: Context, m: String) = sp(c).edit().putString("mode", m).apply()
    fun light(c: Context): Boolean = when (mode(c)) {
        "light" -> true
        "dark" -> false
        else -> (c.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) != android.content.res.Configuration.UI_MODE_NIGHT_YES
    }
}
// בבהיר: כהה יותר, כדי שהטקסט המשני לא ייראה חיוור
private val Muted get() = if (dialLight) Color(0xFF5F6879) else Color(0xFF8B95A7)
private val Red = Color(0xFFFF4D5E)

/** הלשוניות של החייגן */
private val DialTabs = listOf("אחרונות", "אנשי קשר", "מועדפים", "לא נענו")

@Composable
private fun DialerUi(start: String, reload: Int, openPad: Boolean = false, onCall: (String) -> Unit) {
    val ctx = LocalContext.current
    var tab by remember { mutableIntStateOf(0) }
    var keypad by remember { mutableStateOf(start.isNotEmpty() || openPad) }
    var q by remember { mutableStateOf("") }
    // היסטוריית החיפוש (נטענת מחדש כשמשהו בה משתנה)
    var histV by remember { mutableIntStateOf(0) }
    // נגיעה בעיגול של איש מההיסטוריה: מראים רק אותו, פתוח כמו כרטיס בשיחות אחרונות
    var pick by remember { mutableStateOf<PhoneEntry?>(null) }
    // אחרי מחיקת שיחה: טוענים את הרשימה מחדש
    var changed by remember { mutableIntStateOf(0) }
    val contacts = remember(reload) { PhoneBook.contacts(ctx) }
    // המספרים ששמורים באנשי הקשר, והשמות שלהם. בלי הרשאה לאנשי הקשר אי אפשר לדעת מי שמור (null)
    val savedNames = remember(contacts) {
        if (contacts.isEmpty()) null
        else contacts.filter { CallerId.key(it.number) != null }.groupBy({ CallerId.key(it.number)!! }, { it.name })
    }
    // מי ששמור מופיע בשם שבאנשי הקשר (גם מיד אחרי "הוספה", כשביומן עוד רשום השם שזוהה)
    val recents = remember(reload, changed) {
        PhoneBook.recents(ctx).map { e ->
            val names = savedNames?.get(CallerId.key(e.number))
            if (names == null || e.name in names) e else e.copy(name = names.first())
        }
    }
    val missed = remember(recents) { recents.filter { it.type == CallLog.Calls.MISSED_TYPE } }
    // שיחות שנוספו מאז הטעינה הקודמת: השורה שלהן נפתחת בתנועה עם זוהר ירוק
    val newest = remember { longArrayOf(0L) }
    val fresh = remember(recents) {
        val before = newest[0]
        recents.firstOrNull()?.let { newest[0] = maxOf(before, it.date) }
        if (before == 0L) emptySet() else recents.takeWhile { it.date > before }.map { rowId(it) }.toSet()
    }
    // יומן השיחות השתנה בזמן שהחייגן פתוח (הטלפון רושם את השיחה קצת אחרי שהיא נגמרת): הרשימה מתעדכנת לבד
    androidx.compose.runtime.DisposableEffect(Unit) {
        val h = android.os.Handler(android.os.Looper.getMainLooper())
        val update = Runnable { changed++ }
        val obs = object : android.database.ContentObserver(h) {
            override fun onChange(selfChange: Boolean) {
                if (!DialActivity.visible) return
                h.removeCallbacks(update)
                h.postDelayed(update, 700)
            }
        }
        runCatching { ctx.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, obs) }
        onDispose {
            h.removeCallbacks(update)
            runCatching { ctx.contentResolver.unregisterContentObserver(obs) }
        }
    }
    // מעבר בין לשוניות: הירוק מחליק ללשונית החדשה, והשמות מחליקים החוצה ונכנסים מהצד השני
    val slide = remember { TabSlide() }
    val tabScope = androidx.compose.runtime.rememberCoroutineScope()
    val mainList = androidx.compose.foundation.lazy.rememberLazyListState()
    // הלשונית הבאה נמצאת משמאל (בעברית), ולכן גוררים אותה פנימה ימינה
    val nextSide = if (androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    fun goTab(to: Int) {
        slide.job?.cancel()
        slide.job = tabScope.launch {
            launch {
                androidx.compose.animation.core.animate(slide.pos, to.toFloat(), animationSpec = androidx.compose.animation.core.tween(300, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { v, _ -> slide.pos = v }
            }
            if (to != tab) {
                val out = nextSide * (if (to > tab) 1f else -1f) * slide.width * 0.5f
                androidx.compose.animation.core.animate(slide.x, out, animationSpec = androidx.compose.animation.core.tween(110)) { v, _ -> slide.x = v }
                // היו עמוק ברשימה: הלשונית החדשה מתחילה מלמעלה
                if (mainList.firstVisibleItemIndex > 0) mainList.requestScrollToItem(0)
                tab = to
                slide.x = -out
            }
            androidx.compose.animation.core.animate(slide.x, 0f, animationSpec = androidx.compose.animation.core.tween(260, easing = androidx.compose.animation.core.LinearOutSlowInEasing)) { v, _ -> slide.x = v }
        }
    }
    // מספר הפתיחה (מקישור / "חזור" מהתראה) נכנס למקלדת רק בפעם הראשונה.
    // אחרי שסוגרים אותה, פתיחה חוזרת מתחילה ריקה ולא מחזירה מספר שנמחק
    var padSeed by remember { mutableStateOf(start) }
    androidx.compose.runtime.LaunchedEffect(keypad) { if (!keypad) padSeed = "" }
    androidx.activity.compose.BackHandler(enabled = keypad) { keypad = false }
    // חזור בלשונית אחרת (אנשי קשר, מועדפים, לא נענו): קודם חוזרים ל"אחרונות", ורק משם יוצאים
    androidx.activity.compose.BackHandler(enabled = !keypad && tab != 0) { goTab(0) }
    // חזור בזמן חיפוש: מבטל את החיפוש (ולא יוצא מהאפליקציה)
    val backFocus = androidx.compose.ui.platform.LocalFocusManager.current
    androidx.activity.compose.BackHandler(enabled = !keypad && q.isNotEmpty()) {
        if (pick?.name != q) DialHist.addSearch(ctx, q)
        histV++
        q = ""
        backFocus.clearFocus()
    }

    // יד אחת (כמו בסמסונג): למעלה כותרת גדולה ומה שחשוב עכשיו, והרשימה מתחילה נמוך.
    // כשגוללים למעלה הכותרת מתכווצת לשורה קטנה, וכשחוזרים לראש הרשימה היא נפתחת שוב
    // יד אחת: תמיד (כמו בסמסונג)
    val low = true
    val density = androidx.compose.ui.platform.LocalDensity.current
    val screenH = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
    // מקופלת לגמרי: לא נשאר כלום מהכותרת, רק שורת החיפוש
    val smallPx = 0f
    val rangePx = with(density) { (screenH * 0.27f).dp.toPx() } - smallPx
    var headPx by remember { androidx.compose.runtime.mutableFloatStateOf(rangePx) }
    // בזמן הנגיעה הנוכחית הרשימה כבר זזה? (אז כשמגיעים לראש היא נעצרת, והכותרת נפתחת רק במשיכה נוספת)
    val moved = remember { BooleanArray(1) }
    // ההשלמה של הכותרת (נפתחת/נסגרת עד הסוף) רצה בצד: לא עוצרת את הגלילה, ונגיעה חדשה עוצרת אותה מיד
    val snapScope = androidx.compose.runtime.rememberCoroutineScope()
    val snapJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val shrink = remember(low, rangePx) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            private fun take(dy: Float): androidx.compose.ui.geometry.Offset {
                snapJob[0]?.cancel()
                val old = headPx
                headPx = (headPx + dy).coerceIn(0f, rangePx)
                return androidx.compose.ui.geometry.Offset(0f, headPx - old)
            }
            // גוללים למעלה: קודם הכותרת מתכווצת, ורק אז הרשימה זזה
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource) =
                if (!low || available.y >= 0) androidx.compose.ui.geometry.Offset.Zero else take(available.y)
            // גוללים למטה: כשהרשימה הגיעה לראש, הכותרת נפתחת
            override fun onPostScroll(
                consumed: androidx.compose.ui.geometry.Offset,
                available: androidx.compose.ui.geometry.Offset,
                source: androidx.compose.ui.input.nestedscroll.NestedScrollSource,
            ): androidx.compose.ui.geometry.Offset {
                if (consumed.y != 0f) moved[0] = true
                // רק משיכה חדשה של האצבע (לא המשך של גלילה או תנופה) פותחת את הכותרת
                if (!low || available.y <= 0 || moved[0] || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return androidx.compose.ui.geometry.Offset.Zero
                return take(available.y)
            }
            // עזבו את האצבע באמצע: הכותרת לא נשארת תקועה באמצע, אלא נפתחת עד הסוף או נסגרת, לפי הכיוון
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (!low || headPx <= 0.5f || headPx >= rangePx - 0.5f) return androidx.compose.ui.unit.Velocity.Zero
                val open = when {
                    available.y > 300f -> true
                    available.y < -300f -> false
                    else -> headPx > rangePx / 2f
                }
                // (קודם האנימציה רצה בתוך התנופה: הרשימה לא הגיבה לאצבע עד שנגמרה, ונראתה תקועה)
                snapJob[0]?.cancel()
                snapJob[0] = snapScope.launch {
                    androidx.compose.animation.core.animate(headPx, if (open) rangePx else 0f,
                        animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.9f, stiffness = 380f)) { v, _ -> headPx = v }
                }
                // נסגרת: הרשימה ממשיכה בתנופה (לא נעצרת). נפתחת: הרשימה כבר בראש, אין לאן להמשיך
                return if (open) available else androidx.compose.ui.unit.Velocity.Zero
            }
        }
    }
    // המקלדת של החיפוש יורדת כשגוללים את הרשימה, או כשנוגעים במסך מתחת לשורת החיפוש
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var searchBottom by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var rootTop by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    val hideKb = remember(focus) {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (source == androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput && available.y != 0f) focus.clearFocus()
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(DBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            // איפה הרשימה מתחילה בחלון (כדי לדעת איפה נגמרת שורת החיפוש, שצפה מעל הרשימה)
            .onGloballyPositioned { rootTop = it.positionInWindow().y }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        val p = e.changes.firstOrNull() ?: continue
                        if (p.pressed && !p.previousPressed) moved[0] = false
                        if (p.pressed && !p.previousPressed && p.position.y > searchBottom) focus.clearFocus()
                    }
                }
            }
            .nestedScroll(hideKb)
            .then(if (low) Modifier.nestedScroll(shrink) else Modifier),
    ) {
        // המקלדת נפתחת מתוך הכפתור הירוק (עיגול שגדל ממנו) מעל הרשימה המטושטשת, ונסגרת בחזרה לתוכו. מהר
        val padP by androidx.compose.animation.core.animateFloatAsState(
            if (keypad) 1f else 0f,
            androidx.compose.animation.core.tween(if (keypad) 230 else 190, easing = androidx.compose.animation.core.FastOutSlowInEasing),
            label = "pad",
        )
        val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
        if (padP < 0.999f) Box(
            Modifier
                .fillMaxSize()
                // הרשימה מאחור מיטשטשת (זכוכית)
                .then(if (padP > 0.01f) Modifier.blur((14 * padP).dp) else Modifier),
        ) {
            Column(Modifier.fillMaxSize()) {
                if (low) {
                    // 1 = פתוחה לגמרי, 0 = שורה קטנה
                    val f = if (rangePx > 0) headPx / rangePx else 0f
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(with(density) { (smallPx + headPx).toDp() })
                            .clipToBounds()
                            .padding(horizontal = 20.dp),
                    ) {
                        // מקופלת: "שיחות" קטן בשורה העליונה
                        Text(
                            "שיחות",
                            color = DFg.copy(alpha = (1f - f * 2f).coerceIn(0f, 1f)),
                            fontSize = 18.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.CenterStart),
                        )
                        // פתוחה: "שיחות" בגדול, ומתחת מה שחשוב עכשיו
                        Column(
                            Modifier
                                .align(Alignment.BottomStart)
                                .padding(bottom = 10.dp)
                                .graphicsLayer {
                                    alpha = ((f - 0.35f) / 0.65f).coerceIn(0f, 1f)
                                    val s = 0.85f + 0.15f * f
                                    scaleX = s
                                    scaleY = s
                                },
                        ) {
                            Text("שיחות", color = DFg, fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                            Spacer(Modifier.height(8.dp))
                            // שיחות שלא נענו שעוד מחכות לך: מהיממה האחרונה, ורק אם עוד לא דיברתם אחר כך
                            // (התקשרת בחזרה או שהוא התקשר שוב וענית: נעלמת מכאן). אפשר גם להסתיר ב-✕
                            var dismissedAt by remember { androidx.compose.runtime.mutableLongStateOf(ctx.getSharedPreferences("dial", 0).getLong("missed_seen", 0L)) }
                            val fresh = remember(missed, recents, dismissedAt) {
                                fun k(e: PhoneEntry) = e.number.filter(Char::isDigit).takeLast(9)
                                missed.filter { m ->
                                    m.date > System.currentTimeMillis() - 24L * 60 * 60 * 1000 && m.date > dismissedAt &&
                                        recents.none { it.date > m.date && it.type != CallLog.Calls.MISSED_TYPE && k(it) == k(m) }
                                }
                            }
                            if (fresh.isNotEmpty()) {
                                // שיחות שלא נענו: הקשה פותחת את הלשונית "לא נענו"
                                val names = fresh.map { it.name }.distinct().take(2).joinToString(", ")
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "↙ ${if (fresh.size == 1) "שיחה אחת שלא נענתה" else "${fresh.size} שיחות שלא נענו"} · $names",
                                    // ברקע בהיר: אדום כהה וקריא (הוורוד הבהיר כמעט לא נראה)
                                    color = if (dialLight) Color(0xFFB3202E) else Color(0xFFFFB3B5),
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 13.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(if (dialLight) Color(0x1FE5303F) else Color(0x26FF5A5F))
                                        .border(1.dp, if (dialLight) Color(0x99E5303F) else Color(0x66FF5A5F), RoundedCornerShape(14.dp))
                                        .clickable { goTab(3) }
                                        .padding(horizontal = 12.dp, vertical = 7.dp),
                                )
                                // ✕: ראיתי, להסתיר (שיחה חדשה שלא נענתה תופיע שוב)
                                Text(
                                    "✕",
                                    color = Muted,
                                    fontSize = 15.sp,
                                    modifier = Modifier
                                        .padding(start = 6.dp)
                                        .clip(CircleShape)
                                        .clickable {
                                            val now = System.currentTimeMillis()
                                            ctx.getSharedPreferences("dial", 0).edit().putLong("missed_seen", now).apply()
                                            dismissedAt = now
                                        }
                                        .padding(8.dp),
                                )
                                }
                            } else {
                                // אין מה להשלים: כמה שיחות היו היום
                                val dayStart = remember(recents) {
                                    java.util.Calendar.getInstance().apply {
                                        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
                                        set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
                                    }.timeInMillis
                                }
                                val today = recents.count { it.date >= dayStart }
                                Text(
                                    when (today) {
                                        0 -> "אין שיחות שלא נענו 👍"
                                        1 -> "שיחה אחת היום · אין שיחות שלא נענו"
                                        else -> "$today שיחות היום · אין שיחות שלא נענו"
                                    },
                                    color = Muted,
                                    fontSize = 13.sp,
                                )
                            }
                        }
                    }
                }
                // חיפוש לפי שם או מספר, בכל לשונית
                // בולטת: רקע בהיר יותר ומסגרת, שנצבעת ירוק כשכותבים; ✕ מנקה
                var searchFocused by remember { mutableStateOf(false) }
                val active = searchFocused || q.isNotEmpty()
                // היסטוריית החיפוש פתוחה: נפתחת כשנוגעים בחיפוש הריק, ונשארת גם כשהמקלדת יורדת
                // (כדי שהנגיעה בעיגול או בחיפוש לא תעלים אותה). נסגרת כשכותבים, או ב"חזור"
                var histOn by remember { mutableStateOf(false) }
                androidx.compose.runtime.LaunchedEffect(q, searchFocused) {
                    if (q.isNotEmpty()) histOn = false else if (searchFocused) histOn = true
                }
                androidx.activity.compose.BackHandler(enabled = histOn && q.isEmpty() && !keypad) {
                    histOn = false
                    focus.clearFocus()
                }
                // מחפשים: הכותרת מתקפלת והחיפוש עולה עד למעלה (לא נשאר באמצע המסך)
                androidx.compose.runtime.LaunchedEffect(active) {
                    if (active && headPx > 0.5f) androidx.compose.animation.core.animate(headPx, 0f,
                        animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.9f, stiffness = 420f)) { v, _ -> headPx = v }
                }
                // שורת החיפוש צפה מעל הרשימה (זכוכית): השיחות, הלשוניות והכותרת עוברות מתחתיה ונעלמות
                val searchBar: @Composable () -> Unit = {
                Row(
                    Modifier
                        .fillMaxWidth()
                        // איפה נגמרת שורת החיפוש: נגיעה מתחתיה מורידה את המקלדת
                        .onGloballyPositioned { searchBottom = it.positionInWindow().y + it.size.height - rootTop }
                        // מקום מתחת לצל, כדי שלא ייחתך בפס חד
                        .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 8.dp)
                        .shadow(if (dialLight) 4.dp else 10.dp, RoundedCornerShape(18.dp))
                        .clip(RoundedCornerShape(18.dp))
                        // רקע אטום: בשקוף הצל נראה דרכו, ויצר פסים לבנים ואפורים בתוך החיפוש
                        .background(DSurf)
                        .then(
                            if (dialLight) Modifier
                            else Modifier.background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(DFg.copy(alpha = 0.10f), DFg.copy(alpha = 0.02f)))),
                        )
                        .border(
                            if (active) 1.5.dp else 1.dp,
                            if (active) G else DFg.copy(alpha = if (dialLight) 0.12f else 0.16f),
                            RoundedCornerShape(18.dp),
                        )
                        .padding(start = 14.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("🔍", fontSize = 16.sp)
                    Spacer(Modifier.width(10.dp))
                    Box(Modifier.weight(1f).padding(vertical = 14.dp)) {
                        if (q.isEmpty()) Text("חיפוש שם, מספר או תאריך…", color = DFg.copy(alpha = 0.62f), fontSize = 16.sp)
                        BasicTextField(
                            value = q,
                            onValueChange = { q = it },
                            singleLine = true,
                            textStyle = TextStyle(color = DFg, fontSize = 16.sp),
                            cursorBrush = SolidColor(G),
                            modifier = Modifier.fillMaxWidth().onFocusChanged { searchFocused = it.isFocused },
                        )
                    }
                    if (q.isNotEmpty()) Text(
                        "✕",
                        color = DFg.copy(alpha = 0.8f),
                        fontSize = 16.sp,
                        modifier = Modifier.clip(CircleShape).clickable { if (pick?.name != q) DialHist.addSearch(ctx, q); histV++; q = "" }.padding(10.dp),
                    )
                }
                }
                // לשוניות: פסים מעוגלים, הנבחר ירוק. בראש הרשימה, ונגללות מתחת לחיפוש
                val tabsRow: @Composable () -> Unit = {
                val chipBg = DChip
                // בבהיר: מסגרת עדינה, כדי שהלשונית הלבנה לא תיבלע ברקע
                val chipLine = if (dialLight) DFg.copy(alpha = 0.10f) else Color.Transparent
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp)
                        // הרקעים מצוירים כאן, כדי שהירוק יוכל להחליק בין לשונית ללשונית
                        .drawBehind {
                            val r = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx())
                            slide.chips.values.forEach { b ->
                                drawRoundRect(chipBg, b.topLeft, b.size, r)
                                drawRoundRect(chipLine, b.topLeft, b.size, r, androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
                            }
                            val i = slide.pos.toInt()
                            val a = slide.chips[i]
                            if (a != null) {
                                val g = androidx.compose.ui.geometry.lerp(a, slide.chips[i + 1] ?: a, slide.pos - i)
                                drawRoundRect(G, g.topLeft, g.size, r)
                            }
                        },
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    DialTabs.forEachIndexed { i, name ->
                        // כמה הירוק כבר על הלשונית הזאת (0 עד 1): גם הצבע של הכתב מתחלף בהדרגה
                        val near = (1f - kotlin.math.abs(i - slide.pos)).coerceIn(0f, 1f)
                        val on = near > 0.5f
                        Row(
                            Modifier
                                .onGloballyPositioned { slide.chips[i] = it.boundsInParent() }
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { goTab(i) }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(name, color = androidx.compose.ui.graphics.lerp(DSub, Color(0xFF04261A), near), fontSize = 12.5.sp, fontWeight = if (on) FontWeight.Bold else null)
                            if (i == 3 && missed.isNotEmpty()) {
                                Text(" ${missed.size}", color = if (on) Color(0xFF04261A) else Red, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
                }
                val base = when (tab) {
                    0 -> recents
                    1 -> contacts
                    2 -> contacts.filter { it.starred }.distinctBy { it.name }
                    else -> missed
                }
                // חיפוש: תמיד בכל מקום, לא רק בלשונית הפתוחה. קודם שיחות אחרונות, ואחר כך אנשי קשר.
                // שם, מספר, וגם ספרות לפי האותיות שעל המקשים (כמו במקלדת)
                val searching = q.isNotBlank()
                // נבחר איש מההיסטוריה (והחיפוש עוד מראה את השם שלו): רק הוא, פתוח
                val picked = pick?.takeIf { searching && q == it.name }
                val shown = if (!searching) base else if (picked != null) listOf(picked) else remember(q, contacts, recents) {
                    val digits = q.filter { it.isDigit() }
                    val onlyDigits = q.trim().all { it.isDigit() || it == '-' || it == ' ' || it == '+' }
                    // שם: גם באמצע מילה ובשם שני ("יהו" מוצא את אליהו), ואחר כך גם עם טעות הקלדה אחת ("מיכאך" = מיכאל)
                    fun exact(e: PhoneEntry) = SmartName.exact(e.name, q) ||
                        (digits.length >= 2 && e.number.filter { c -> c.isDigit() }.contains(digits))
                    fun hit(e: PhoneEntry) = exact(e) || (!onlyDigits && SmartName.fuzzy(e.name, q))
                    // תאריך: "היום", "אתמול", "יום שלישי", "17/11", "נובמבר": השיחות של אותו יום (או חודש) קודם
                    val day = SmartName.dateRange(q)
                    // מכל ההיסטוריה (לא רק 80 השיחות האחרונות שברשימה), עם השם מאנשי הקשר
                    val byName = contacts.associateBy({ it.number.filter(Char::isDigit).takeLast(9) }, { it.name })
                    fun named(l: List<PhoneEntry>) = l.map { e -> byName[e.number.filter(Char::isDigit).takeLast(9)]?.let { e.copy(name = it) } ?: e }
                    val byDate = if (day == null) emptyList() else named(PhoneBook.between(ctx, day.first, day.second))
                    val smart = if (onlyDigits && digits.isNotEmpty()) smartSearch(digits, contacts, 50) else emptyList()
                    // קודם השיחות האחרונות (מהחדשה לישנה), ואחר כך אנשי קשר שלא הופיעו בהן
                    fun key(e: PhoneEntry) = e.number.filter(Char::isDigit)
                    val smartRecent = if (onlyDigits && digits.isNotEmpty()) smartSearch(digits, recents, 500).map { key(it) }.toSet() else emptySet()
                    // קודם מה שמתאים בדיוק, ואחר כך מה שמתאים עם טעות הקלדה
                    val recent = (recents.filter { exact(it) || key(it) in smartRecent } + recents.filter { hit(it) }).distinctBy { key(it) }
                    val seen = recent.map { key(it) }.toSet()
                    val people = (contacts.filter { exact(it) } + smart + contacts.filter { hit(it) })
                        .distinctBy { key(it) }.filter { key(it) !in seen }
                    // לפי תאריך: כל השיחות של אותו יום, בסדר שלהן (בלי לאחד שיחות של אותו אחד)
                    val dateSet = byDate.toSet()
                    // שם ותאריך יחד ("אליהו אתמול"): רק השיחות של אותו אחד באותו יום
                    val combo = if (day == null) splitDate(q) else null
                    if (combo != null) {
                        val (range, who) = combo
                        val whoDigits = who.filter { it.isDigit() }
                        fun isWho(e: PhoneEntry) = SmartName.exact(e.name, who) || SmartName.fuzzy(e.name, who) ||
                            (whoDigits.length >= 2 && e.number.filter { c -> c.isDigit() }.contains(whoDigits))
                        val both = named(PhoneBook.between(ctx, range.first, range.second)).filter { isWho(it) }
                        // לא דיברתם באותו יום: מראים לפחות אותו (השיחות האחרונות איתו ואיש הקשר)
                        both.ifEmpty { (recents + contacts).filter { isWho(it) }.distinctBy { key(it) } }
                    } else if (byDate.isNotEmpty()) byDate + (recent + people).filter { it !in dateSet } else recent + people
                }
                val empty = if (searching) "לא נמצא כלום" else when (tab) {
                    0 -> "אין עדיין שיחות"
                    1 -> "לא נמצאו אנשי קשר"
                    2 -> "אין מועדפים. מסמנים ⭐ באנשי הקשר של סמסונג"
                    else -> "אין שיחות שלא נענו 👍"
                }
                // מספרים בלי שם ברשימה: כפתור שמזהה את כולם ב-Truecaller (רק מהיום האחרון, 24 שעות)
                val unknownNums = remember(recents) {
                    val since = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
                    recents.filter { it.number.isNotBlank() && it.name == it.number && it.date >= since }.map { it.number }.distinctBy { CallerId.key(it) }
                }
                val hasTc = remember { CallerId.installed(ctx) }
                // התקנה חדשה: אנדרואיד חוסם את היסטוריית השיחות עד שקיצורים היא אפליקציית הטלפון.
                // אז בלי הכפתור הזה, באחרונות ובחיפוש מופיעים רק אנשי קשר
                val noLog = remember(reload) {
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED
                }
                val logButton: @Composable () -> Unit = {
                    if (noLog && (tab == 0 || tab == 3 || searching)) Text(
                        "📞 להצגת היסטוריית השיחות: להפוך את קיצורים לאפליקציית הטלפון",
                        color = Color(0xFF04261A),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(G)
                            .clickable {
                                val a = ctx as? android.app.Activity ?: return@clickable
                                if (!Calls.isDefault(ctx)) Calls.requestDefault(a)
                                else runCatching {
                                    a.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:" + ctx.packageName)))
                                }
                            }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                }
                val idButton: @Composable () -> Unit = {
                logButton()
                if (!searching && tab == 0 && hasTc && unknownNums.isNotEmpty()) {
                    val busy = CallerId.batchText
                    Text(
                        busy ?: "🔎 זהה ${unknownNums.size} מספרים עם ${CallerId.appName(ctx)}",
                        color = Color(0xFF64B5F6),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFF64B5F6).copy(alpha = 0.14f))
                            .clickable(enabled = busy == null) { CallerId.identifyAll(ctx, unknownNums) }
                            .padding(horizontal = 14.dp, vertical = 7.dp),
                    )
                }
                }
                // הרשימה (עם הלשוניות בראשה) מתחילה מתחת לחיפוש, ובגלילה עוברת מתחתיו
                var searchH by remember { mutableIntStateOf(0) }
                // נגעו בחיפוש ועוד לא כתבו: היסטוריית החיפוש (אנשים שחיפשת, ומתחת החיפושים)
                val histPeople = remember(histV) { DialHist.people(ctx) }
                val histQ = remember(histV) { DialHist.searches(ctx) }
                val showHist = histOn && q.isEmpty() && (histPeople.isNotEmpty() || histQ.isNotEmpty())
                // החלקה ימינה או שמאלה על הרשימה: עוברים לשונית. השמות והירוק הולכים אחרי האצבע
                var picking by remember { mutableStateOf(false) }
                val canSwipe = !searching && !showHist && !picking
                // ההחלקה נעצרה באמצע (התחילו לחפש או לבחור): השמות חוזרים למקום
                androidx.compose.runtime.LaunchedEffect(canSwipe) { if (!canSwipe && slide.x != 0f) goTab(tab) }
                Box(
                    Modifier
                        .weight(1f)
                        .onSizeChanged { slide.width = it.width.toFloat().coerceAtLeast(1f) }
                        .pointerInput(canSwipe, nextSide) {
                            if (!canSwipe) return@pointerInput
                            val speed = androidx.compose.ui.input.pointer.util.VelocityTracker()
                            var raw = 0f
                            fun target() = tab + (if (raw * nextSide > 0) 1 else -1)
                            detectHorizontalDragGestures(
                                onDragStart = { slide.job?.cancel(); speed.resetTracking(); raw = slide.x / 0.6f },
                                onDragCancel = { goTab(tab) },
                                onDragEnd = {
                                    val v = speed.calculateVelocity().x
                                    val far = kotlin.math.abs(raw) > slide.width * 0.22f && v * raw > -300f * kotlin.math.abs(raw)
                                    val quick = kotlin.math.abs(v) > 700f && v * raw > 0
                                    val to = target()
                                    goTab(if ((far || quick) && to in DialTabs.indices) to else tab)
                                },
                            ) { c, d ->
                                c.consume()
                                speed.addPosition(c.uptimeMillis, c.position)
                                raw += d
                                val to = target()
                                // אין לשונית בצד הזה: זז רק קצת וחוזר
                                val ok = to in DialTabs.indices
                                slide.x = if (ok) raw * 0.6f else raw * 0.15f
                                slide.pos = if (ok) tab + (to - tab) * (kotlin.math.abs(raw) / slide.width).coerceAtMost(1f) else tab.toFloat()
                            }
                        },
                ) {
                    EntryList(
                        shown, empty, showTime = searching || tab == 0 || tab == 3, onCall = onCall, onChanged = { changed++ },
                        days = !searching && (tab == 0 || tab == 3), hl = if (searching) splitDate(q)?.second ?: q else "",
                        openFirst = picked != null,
                        listState = mainList, slide = slide, fresh = fresh, searching = searching, onSelecting = { picking = it },
                        saved = savedNames?.keys,
                        searchOn = searchFocused,
                        // פתחו תוצאה מתוך חיפוש: נשמרים האיש והחיפוש
                        onOpen = { e ->
                            if (searching) {
                                DialHist.addPerson(ctx, e.name, e.number)
                                if (picked == null) DialHist.addSearch(ctx, q)
                                histV++
                            }
                        },
                        header = {
                            if (showHist) SearchHistory(
                                histPeople, histQ,
                                onPerson = { (name, number) ->
                                    fun k(n: String) = n.filter(Char::isDigit).takeLast(9)
                                    val e = recents.firstOrNull { k(it.number) == k(number) }?.let { r -> if (r.name == r.number) r.copy(name = name) else r }
                                        ?: contacts.firstOrNull { k(it.number) == k(number) }
                                        ?: PhoneEntry(name, number)
                                    DialHist.addPerson(ctx, e.name, e.number)
                                    histV++
                                    pick = e
                                    q = e.name
                                    focus.clearFocus()
                                },
                                onSearch = { s -> pick = null; q = s; focus.clearFocus() },
                                onRemovePerson = { DialHist.removePerson(ctx, it); histV++ },
                                onRemoveSearch = { DialHist.removeSearch(ctx, it); histV++ },
                                onClear = { DialHist.clear(ctx); histV++ },
                            ) else { tabsRow(); idButton() }
                        },
                        // קצת רווח מתחת לחיפוש, כדי שהדעיכה לא תכסה את הלשוניות (רק מה שנגלל עובר מתחתיה)
                        topPad = with(density) { searchH.toDp() } + 18.dp,
                        sections = if (!searching) emptyMap() else buildMap {
                            val r = shown.indexOfFirst { it.date > 0 }
                            val p = shown.indexOfFirst { it.date == 0L }
                            if (r >= 0) put(r, "📞 שיחות אחרונות")
                            if (p >= 0) put(p, "👤 אנשי קשר")
                        },
                    )
                    // החיפוש צף למעלה: רקע כהה שקוף מאחוריו, ומתחתיו דעיכה רכה, כך שמה שנגלל לא נראה מעליו
                    Column(Modifier.fillMaxWidth()) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .onGloballyPositioned { searchH = it.size.height }
                                .background(DBg.copy(alpha = if (dialLight) 0.97f else 0.9f)),
                        ) { searchBar() }
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(18.dp)
                                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(DBg.copy(alpha = if (dialLight) 0.97f else 0.9f), Color.Transparent))),
                        )
                    }
                }
            }
            // כפתור המקלדת, בפינה
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(18.dp)
                    .size(66.dp)
                    .graphicsLayer {
                        // נבלע בתוך המקלדת שיוצאת ממנו
                        alpha = 1f - padP
                        scaleX = 1f - 0.3f * padP
                        scaleY = 1f - 0.3f * padP
                    }
                    .clip(RoundedCornerShape(22.dp))
                    .background(G)
                    .clickable { keypad = true },
                contentAlignment = Alignment.Center,
            ) {
                // 9 נקודות של מקשים (3x3), כמו בסמסונג
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(3) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            repeat(3) {
                                Box(Modifier.size(7.dp).clip(CircleShape).background(Color(0xFF04261A)))
                            }
                        }
                    }
                }
            }
        }
        if (padP > 0.001f) Box(
            Modifier
                .fillMaxSize()
                // עיגול שגדל ממרכז הכפתור הירוק עד שהוא ממלא את המסך
                .drawWithContent {
                    val c = androidx.compose.ui.geometry.Offset(
                        if (rtl) size.width - 51.dp.toPx() else 51.dp.toPx(),
                        size.height - 51.dp.toPx(),
                    )
                    val far = kotlin.math.hypot(kotlin.math.max(c.x, size.width - c.x), c.y)
                    val r = 33.dp.toPx() + (far - 33.dp.toPx()) * padP
                    val path = androidx.compose.ui.graphics.Path().apply { addOval(androidx.compose.ui.geometry.Rect(c, r)) }
                    clipPath(path) { this@drawWithContent.drawContent() }
                }
                // רקע מלא מהרגע הראשון: העיגול שגדל מכסה מיד את מה שמאחור (ולא רק בסוף הפתיחה)
                .background(DBg),
        ) {
            Column(Modifier.fillMaxSize()) {
                Text(
                    "→ חזרה לרשימה",
                    color = Muted,
                    fontSize = 14.sp,
                    modifier = Modifier.clickable { keypad = false }.padding(18.dp),
                )
                Box(Modifier.weight(1f)) { Keypad(padSeed, contacts, recents, onCall) { keypad = false } }
            }
        }
    }
}

/** ההחלקה בין הלשוניות: כמה השמות זזו הצידה (x), ואיפה הירוק נמצא (pos: 0 = הלשונית הראשונה) */
private class TabSlide {
    var x by androidx.compose.runtime.mutableFloatStateOf(0f)
    var pos by androidx.compose.runtime.mutableFloatStateOf(0f)
    var width = 1f
    var job: kotlinx.coroutines.Job? = null
    val chips = androidx.compose.runtime.mutableStateMapOf<Int, androidx.compose.ui.geometry.Rect>()
    // שורות של שיחות חדשות שכבר נפתחו בתנועה (לא חוזרים עליה כשגוללים)
    val opened = HashSet<String>()
    // התוצאות שהיו בחיפוש עד עכשיו: רק מי שנוסף נכנס בתנועה, ומי שנשאר לא זז בכל אות
    var hits = emptySet<String>()
}

/** מה שמחליק עם האצבע: זז הצידה ונמוג */
private fun Modifier.sliding(s: TabSlide) = graphicsLayer {
    translationX = s.x
    alpha = 1f - (kotlin.math.abs(s.x) / (s.width * 0.5f)).coerceIn(0f, 1f)
}

/** שיחה אחת ביומן */
private fun rowId(e: PhoneEntry) = "${e.number}|${e.date}"

/** המעבר למסך השיחה: מאיפה העיגול יוצא, ובאיזה צבעים (של איש הקשר) */
private class Reveal(val at: androidx.compose.ui.geometry.Offset, val a: Color, val b: Color)

/**
 * עיגול שגדל מהכפתור שנלחץ עד שהוא ממלא את המסך, וכבר נראה כמו הרקע של מסך השיחה
 * (כהה עם הילות בצבעי איש הקשר), עם טבעת ירוקה דקה בקצה שנעלמת. ככה החייגן "נפתח" לתוך מסך השיחה
 */
@Composable
private fun CallReveal(r: Reveal?) {
    if (r == null) return
    val p = remember(r) { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(r) {
        p.animateTo(1f, androidx.compose.animation.core.tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
        val c = r.at
        val far = kotlin.math.hypot(kotlin.math.max(c.x, size.width - c.x), kotlin.math.max(c.y, size.height - c.y))
        val rad = far * p.value
        val clip = androidx.compose.ui.graphics.Path().apply {
            addOval(androidx.compose.ui.geometry.Rect(c, rad.coerceAtLeast(0.1f)))
        }
        clipPath(clip) {
            drawRect(Color(0xFF0B0D13))
            drawRect(
                androidx.compose.ui.graphics.Brush.radialGradient(
                    listOf(r.a.copy(alpha = 0.62f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(size.width * 0.85f, 0f),
                    radius = size.width * 1.15f,
                ),
            )
            drawRect(
                androidx.compose.ui.graphics.Brush.radialGradient(
                    listOf(r.b.copy(alpha = 0.5f), Color.Transparent),
                    center = androidx.compose.ui.geometry.Offset(0f, size.height),
                    radius = size.width * 1.1f,
                ),
            )
        }
        if (p.value < 1f) {
            drawCircle(
                G.copy(alpha = 1f - p.value),
                radius = rad,
                center = c,
                style = androidx.compose.ui.graphics.drawscope.Stroke(3.dp.toPx()),
            )
        }
    }
}

/** שני צבעים לאיש קשר לפי השם (תמיד אותו צבע לאותו אדם) */
private fun dialColors(name: String): Pair<Color, Color> {
    val pairs = listOf(
        0xFF3A7BD5 to 0xFF6A4CFF, 0xFFFF6A88 to 0xFFFF9A62, 0xFF2AD49A to 0xFF1A7FA0, 0xFFFFB340 to 0xFFFF6A3D,
        0xFFB388FF to 0xFF6A4CFF, 0xFF4FB3FF to 0xFF2AD49A, 0xFFE5484D to 0xFF8E44AD,
    )
    val p = pairs[(name.hashCode() and 0x7fffffff) % pairs.size]
    return Color(p.first) to Color(p.second)
}

/** כל אות לאיזה מקש היא שייכת, כמו במקלדת טלפון (עברית ואנגלית). ככה מקלידים "476" ומוצאים את "משה" */
private val T9: Map<Char, Char> = buildMap {
    fun add(key: Char, letters: String) = letters.forEach { put(it, key) }
    add('2', "abcדהו"); add('3', "defאבג"); add('4', "ghiמנםן"); add('5', "jklיכלך")
    add('6', "mnoזחט"); add('7', "pqrsרשת"); add('8', "tuvצקץ"); add('9', "wxyzסעפף")
}

/** מה כתוב מתחת לכל מקש */
private val KeyLetters = mapOf(
    '2' to "דהו ABC", '3' to "אבג DEF", '4' to "מנ GHI", '5' to "יכל JKL",
    '6' to "זחט MNO", '7' to "רשת PQRS", '8' to "צק TUV", '9' to "סעפ WXYZ",
)

private fun t9(s: String) = buildString { s.lowercase().forEach { ch -> if (ch.isDigit()) append(ch) else T9[ch]?.let { append(it) } ?: append(' ') } }

/**
 * חיפוש חכם במקלדת: אנשי הקשר שהמספר שלהם מכיל את הספרות, או שהשם שלהם מתאים לאותיות של המקשים.
 * קודם מי ששם (או מילה בשם) מתחיל בזה, אחר כך מי שזה באמצע השם, ואחר כך לפי המספר
 */
private fun smartSearch(digits: String, contacts: List<PhoneEntry>, limit: Int = 3): List<PhoneEntry> {
    if (digits.isEmpty() || digits.any { !it.isDigit() }) return emptyList()
    return contacts.distinctBy { it.number.filter(Char::isDigit) }.mapNotNull { e ->
        val words = e.name.split(' ').filter { it.isNotBlank() }.map { t9(it) }
        val whole = words.joinToString("")
        val score = when {
            words.any { it.startsWith(digits) } || whole.startsWith(digits) -> 0
            whole.contains(digits) -> 1
            e.number.filter(Char::isDigit).contains(digits) -> 2
            else -> return@mapNotNull null
        }
        score to e
    }.sortedWith(compareBy({ it.first }, { it.second.name })).map { it.second }.take(limit)
}

/**
 * איפה לשים קווים במספר (רק לתצוגה): אחרי אילו ספרות. 050-123-4567, 03-123-4567, 1-800-123-456, +972-50-123-4567.
 * מספר עם * או #, או מספר מחו"ל: בלי קווים
 */
private fun dialDashes(n: String): Set<Int> {
    if (n.any { it == '*' || it == '#' }) return emptySet()
    val groups = when {
        n.startsWith("+972") -> {
            val rest = n.drop(4)
            listOf(4, if (rest.startsWith("5") || rest.startsWith("7")) 2 else 1, 3, 4)
        }
        n.startsWith("+") -> return emptySet()
        n.startsWith("05") || n.startsWith("07") -> listOf(3, 3, 4)
        n.startsWith("1800") || n.startsWith("1700") || n.startsWith("1599") || n.startsWith("1801") -> listOf(1, 3, 3, 3)
        n.startsWith("0") -> listOf(2, 3, 4)
        else -> return emptySet()
    }
    val out = HashSet<Int>()
    var end = 0
    for (g in groups.dropLast(1)) {
        end += g
        // קו רק אם יש עוד ספרות אחריו
        if (end < n.length) out.add(end - 1)
    }
    return out
}

/** מספר לתצוגה ברשימות, עם קווים כמו במקלדת: 050-123-4567 (מספר עם * או #, או מחו"ל: כמו שהוא) */
internal fun fmtPhone(raw: String): String {
    if (raw.any { it.isLetter() }) return raw
    val n = raw.filter { it.isDigit() || it == '+' }
    if (n.length < 7 || raw.any { it == '*' || it == '#' }) return raw
    val d = dialDashes(n)
    if (d.isEmpty()) return raw
    return buildString { n.forEachIndexed { i, c -> append(c); if (i in d) append('-') } }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun Keypad(start: String, contacts: List<PhoneEntry>, recents: List<PhoneEntry>, onCall: (String) -> Unit, onClose: () -> Unit = {}) {
    val ctx = LocalContext.current
    // רטט קל בכל הקשה, כמו במקלדת של הטלפון
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    fun buzz() = haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
    var number by remember { mutableStateOf(start) }
    // איפה הסמן בתוך המספר (-1 = בסוף). הקשה ליד ספרה מעבירה את הסמן לשם:
    // מה שמקלידים נכנס שם, ו-⌫ מוחק את הספרה שלפני הסמן
    var cursor by remember { mutableIntStateOf(-1) }
    fun at() = if (cursor < 0 || cursor > number.length) number.length else cursor
    // הספרה שהוקלדה עכשיו: קופצת למקום כשהיא מופיעה
    var typedAt by remember { mutableIntStateOf(-1) }
    fun type(s: String) {
        val c = at()
        typedAt = c
        val end = c == number.length
        number = number.substring(0, c) + s + number.substring(c)
        cursor = if (end) -1 else c + s.length
    }
    fun erase() {
        val c = at()
        if (c == 0) return
        val end = c == number.length
        number = number.removeRange(c - 1, c)
        cursor = if (end) -1 else c - 1
    }
    fun setNumber(s: String) { number = s; cursor = -1 }
    // המקשים פתוחים. גוררים את התוצאות: המקשים יורדים, ויש מקום לגלול בכל התוצאות
    // כמה המקשים פתוחים: 1 = פתוחים, 0 = מקופלים. הגלילה מקפלת אותם יחד עם האצבע (בלי קפיצה),
    // וכשעוזבים הם נסגרים עד הסוף בתנועה רכה
    var frac by remember { androidx.compose.runtime.mutableFloatStateOf(1f) }
    val pad = frac > 0.02f
    val fullH = remember { floatArrayOf(0f) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val anim = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    fun settle(to: Float) {
        anim[0]?.cancel()
        anim[0] = scope.launch {
            androidx.compose.animation.core.animate(frac, to, animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.9f, stiffness = 300f)) { v, _ -> frac = v }
        }
    }
    fun openPad() = settle(1f)
    // תוצאה שפתוחה עם הפעולות שלה (חיוג, הודעה, וואטסאפ...)
    var openNum by remember { mutableStateOf<String?>(null) }
    // חיפוש חכם: תוך כדי הקלדה מופיעים אנשי הקשר שמתאימים (לפי המספר או לפי האותיות שעל המקשים)
    // וגם מספרים מהשיחות האחרונות שאינם שמורים כאנשי קשר
    val found = remember(number, contacts, recents) {
        val people = smartSearch(number, contacts, 50)
        val known = people.map { it.number.filter(Char::isDigit) }.toSet() + contacts.map { it.number.filter(Char::isDigit) }
        val digits = number.filter(Char::isDigit)
        val strangers = if (digits.length < 2) emptyList() else recents
            .filter { val k = it.number.filter(Char::isDigit); k.contains(digits) && k !in known }
            .distinctBy { it.number.filter(Char::isDigit) }.take(20)
        people + strangers
    }
    // מספר שהוקלד ואינו שמור: אפשר להוסיף אותו לאנשי הקשר
    val digitsNow = number.filter(Char::isDigit)
    val unknown = digitsNow.length >= 6 && contacts.none { it.number.filter(Char::isDigit).takeLast(9) == digitsNow.takeLast(9) }
    // אין מספר (ואין רשימה מעל המקשים): הקשה או גרירה מעל המקשים סוגרת את המקלדת, ולא מקטינה אותה
    val emptyNow by androidx.compose.runtime.rememberUpdatedState(number.isEmpty())
    val close by androidx.compose.runtime.rememberUpdatedState(onClose)
    val foldPad = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            // גוללים: קודם המקשים מתקפלים לפי התנועה של האצבע, ורק אחר כך הרשימה זזה
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                if (available.y == 0f || source != androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput) return androidx.compose.ui.geometry.Offset.Zero
                if (emptyNow) { close(); return androidx.compose.ui.geometry.Offset.Zero }
                val full = fullH[0]
                if (frac <= 0f || full <= 0f) return androidx.compose.ui.geometry.Offset.Zero
                anim[0]?.cancel()
                val d = kotlin.math.abs(available.y)
                val next = (frac - d / full).coerceAtLeast(0f)
                val used = (frac - next) * full
                frac = next
                return androidx.compose.ui.geometry.Offset(0f, if (available.y > 0) used else -used)
            }
            // עזבו את האצבע באמצע: נסגרים עד הסוף, ברכות
            override suspend fun onPreFling(available: androidx.compose.ui.unit.Velocity): androidx.compose.ui.unit.Velocity {
                if (frac > 0f && frac < 1f) settle(0f)
                return androidx.compose.ui.unit.Velocity.Zero
            }
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().nestedScroll(foldPad)
                .pointerInput(Unit) { detectTapGestures { if (emptyNow) close() } },
            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom),
        ) {
            items(found.size) { i ->
                val e = found[i]
                val (c1, c2) = dialColors(e.name)
                val isOpen = openNum == e.number
                // הקשה על איש קשר: המספר שלו נכנס לשורה (לא מחייג), ונפתחות הפעולות שלו
                // (חיוג, הודעה, וואטסאפ, העתקה, איש קשר). הקשה נוספת סוגרת
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(DFg.copy(alpha = if (isOpen) 0.08f else 0.05f))
                        .animateContentSize(androidx.compose.animation.core.spring(dampingRatio = 0.85f, stiffness = 420f)),
                ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable {
                            setNumber(e.number.filter { c -> c.isDigit() || c == '+' || c == '*' || c == '#' })
                            openNum = if (isOpen) null else e.number

                            // המקשים נשארים פתוחים (הפעולות נפתחות ברשימה שמעליהם)
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(c1, c2))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(e.name.trim().take(1), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(e.name, color = DFg, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(fmtPhone(e.number), color = DNum, fontSize = 14.sp, maxLines = 1)
                    }
                    Text(if (isOpen) "˄" else "˅", color = Muted, fontSize = 14.sp)
                }
                if (isOpen) {
                    Box(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 10.dp)) { ContactActions(e.number, onCall) }
                }
                }
            }
        }
        // המספר שהוקלד. הקשה עליו מחזירה את המקשים, ולחיצה ארוכה מדביקה מספר שהועתק
        // פס מהבהב בסוף המספר (כמו בשדה כתיבה): רואים איפה המספר נכתב ולאן אפשר להדביק
        val blink = androidx.compose.animation.core.rememberInfiniteTransition(label = "caret").animateFloat(
            1f, 0f,
            androidx.compose.animation.core.infiniteRepeatable(
                androidx.compose.animation.core.keyframes { durationMillis = 1000; 1f at 0; 1f at 499; 0f at 500; 0f at 999 },
            ),
            label = "caret",
        )
        // קווים בין חלקי המספר (050-123-4567), רק לתצוגה: המספר עצמו נשאר ספרות בלבד
        val dashes = remember(number) { dialDashes(number) }
        val shownLen = number.length + dashes.size
        val numSize = when { shownLen > 16 -> 24.sp; shownLen > 13 -> 28.sp; else -> 36.sp }
        val caretH = when { shownLen > 16 -> 28.dp; shownLen > 13 -> 32.dp; else -> 40.dp }
        fun paste() {
            val clip = runCatching {
                ctx.getSystemService(android.content.ClipboardManager::class.java)?.primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()
            }.getOrNull().orEmpty()
            val pasted = clip.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
            if (pasted.isNotEmpty()) { setNumber(pasted); openPad(); buzz() } else Actions.toast(ctx, "אין מספר להדביק")
        }
        // לחיצה ארוכה על המספר: תפריט קטן עם "העתק" ו"הדבק"
        var numMenu by remember { mutableStateOf(false) }
        fun copyNumber() {
            runCatching {
                ctx.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("מספר טלפון", number))
            }
            Actions.toast(ctx, "המספר הועתק")
        }
        // לחיצה ארוכה: אין מספר = מדביקים מיד. יש מספר = תפריט העתק / הדבק
        fun longPress() {
            if (number.isEmpty()) paste() else { numMenu = true; buzz() }
        }
        // מזהים את המספר כבר תוך כדי הקלדה: איש קשר, ואם לא שמור, השם מ-Truecaller, מוואטסאפ או מהשיחות האחרונות
        // (batchText בתוך המפתח: אחרי זיהוי ב-Truecaller השם מתעדכן לבד)
        val idBusy = CallerId.batchText
        val who = remember(digitsNow, contacts, recents, idBusy) {
            if (digitsNow.length < 7) null else {
                val k = digitsNow.takeLast(9)
                fun same(n: String) = n.filter(Char::isDigit).takeLast(9) == k
                fun real(s: String?) = s?.trim()?.takeIf { it.isNotBlank() && it.any(Char::isLetter) }
                (contacts.firstOrNull { same(it.number) }?.name ?: real(runCatching { Calls.lookup(ctx, number)?.first }.getOrNull()))
                    ?.let { it to false }
                    ?: (real(CallerId.nameFor(ctx, digitsNow)) ?: real(WaPhotos.name(ctx, digitsNow))
                        ?: real(recents.firstOrNull { same(it.number) && real(it.name) != null }?.name)
                        ?: real(runCatching { Calls.logName(ctx, number) }.getOrNull()))?.let { it to true }
            }
        }
        // השם (או "מי זה?") מעל המספר, בשורה בגובה קבוע: המספר נשאר בדיוק באותו מקום, גם כשהשם מופיע או נעלם
        Box(Modifier.fillMaxWidth().height(30.dp), contentAlignment = Alignment.BottomCenter) {
            if (who != null) Text(
                if (who.second) "🔎 ${who.first}" else who.first,
                color = if (who.second) Color(0xFF64B5F6) else G,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // מספר מלא שאף אחד עוד לא זיהה: כפתור לזהות אותו ב-Truecaller
            else if (digitsNow.length >= 9 && unknown && CallerId.installed(ctx)) Text(
                if (idBusy != null) "🔎 מזהה…" else "🔎 מי זה? זהה ב-${CallerId.appName(ctx)}",
                color = Color(0xFF64B5F6),
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(enabled = idBusy == null) { CallerId.identifyAll(ctx, listOf(number)) }
                    .padding(horizontal = 12.dp, vertical = 3.dp),
            )
        }
        Row(
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
            // הקשה ליד המספר (לא על ספרה): הסמן חוזר לסוף. לחיצה ארוכה: הדבקה (או תפריט העתק / הדבק)
            // גובה קבוע: גם כשהמספר מתארך והכתב קטן, השורה לא זזה
            modifier = Modifier.fillMaxWidth().height(52.dp).combinedClickable(
                onClick = { cursor = -1; openPad() },
                onLongClick = { longPress() },
            ),
        ) {
            // המספר נכתב משמאל לימין
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val caretAt = at()
                    val caret: @Composable () -> Unit = {
                        Box(
                            Modifier.padding(horizontal = 1.dp).width(2.5.dp).height(caretH)
                                .graphicsLayer { alpha = blink.value }
                                .background(Color(0xFF4FB3FF), RoundedCornerShape(2.dp))
                        )
                    }
                    for (i in number.indices) {
                        if (i == caretAt) caret()
                        val pop = remember { androidx.compose.animation.core.Animatable(if (i == typedAt) 0f else 1f) }
                        androidx.compose.runtime.LaunchedEffect(Unit) { pop.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 700f)) }
                        // כל ספרה לחוד: הקשה על החצי השמאלי שלה שמה את הסמן לפניה, על הימני אחריה
                        Text(
                            number[i].toString(),
                            color = DFg,
                            fontSize = numSize,
                            maxLines = 1,
                            modifier = Modifier.graphicsLayer {
                                val v = pop.value
                                alpha = v.coerceIn(0f, 1f)
                                scaleX = 0.6f + 0.4f * v
                                scaleY = scaleX
                                translationY = 10.dp.toPx() * (1f - v)
                            }.pointerInput(i, number) {
                                detectTapGestures(
                                    onTap = { o ->
                                        val c = if (o.x < size.width / 2f) i else i + 1
                                        cursor = if (c >= number.length) -1 else c
                                        openPad()
                                        buzz()
                                    },
                                    onLongPress = { longPress() },
                                )
                            },
                        )
                        if (i in dashes) Text(
                            "-",
                            color = Muted,
                            fontSize = numSize,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 1.dp).pointerInput(i, number) {
                                detectTapGestures(onTap = { cursor = i + 1; openPad(); buzz() })
                            },
                        )
                    }
                    if (caretAt >= number.length) caret()
                }
            }
            androidx.compose.material3.DropdownMenu(expanded = numMenu, onDismissRequest = { numMenu = false }) {
                if (number.isNotEmpty()) androidx.compose.material3.DropdownMenuItem(
                    text = { Text("📋 העתק את המספר") },
                    onClick = { numMenu = false; copyNumber() },
                )
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text("📥 הדבק מספר") },
                    onClick = { numMenu = false; paste() },
                )
            }
        }
        // "הוסף לאנשי קשר" בשורה בגובה קבוע: המקשים והמספר לא זזים כשהיא מופיעה
        Box(Modifier.height(30.dp), contentAlignment = Alignment.Center) { if (unknown) {
            Text(
                "＋ הוסף לאנשי קשר",
                color = G,
                fontSize = 14.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                        runCatching {
                            ctx.startActivity(
                                android.content.Intent(android.content.Intent.ACTION_INSERT_OR_EDIT)
                                    .setType(ContactsContract.Contacts.CONTENT_ITEM_TYPE)
                                    .putExtra(ContactsContract.Intents.Insert.PHONE, number),
                            )
                        }
                    }
                    .padding(horizontal = 12.dp, vertical = 4.dp),
            )
        } }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // הגובה של המקשים לפי frac: הם שוקעים למטה ומתעמעמים יחד עם הגלילה
                Box(
                    Modifier
                        .clipToBounds()
                        .layout { m, cons ->
                            val p = m.measure(cons)
                            fullH[0] = p.height.toFloat()
                            val h = (p.height * frac).roundToInt()
                            layout(p.width, h) { p.placeRelative(0, h - p.height) }
                        }
                        .graphicsLayer {
                            alpha = frac
                            val s = 0.94f + 0.06f * frac
                            scaleX = s
                            scaleY = s
                        },
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(12.dp))
                        listOf("123", "456", "789", "*0#").forEach { row ->
                            Row(Modifier.padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                                row.forEach { ch ->
                                    // המקש נלחץ פנימה, נצבע ירוק לרגע וקופץ בחזרה
                                    val src = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                                    val press = pressAmount(src)
                                    Box(
                                        Modifier
                                            .size(70.dp)
                                            .graphicsLayer {
                                                scaleX = 1f - 0.14f * press.value
                                                scaleY = scaleX
                                            }
                                            .clip(CircleShape)
                                            .background(DFg.copy(alpha = 0.07f))
                                            .drawBehind { drawRect(G.copy(alpha = 0.4f * press.value.coerceIn(0f, 1f))) }
                                            // הקשה: הספרה. לחיצה ארוכה על 0: "+" (מספר מחו"ל)
                                            .combinedClickable(
                                                interactionSource = src,
                                                indication = null,
                                                onClick = { type(ch.toString()); buzz() },
                                                onLongClick = if (ch == '0') ({ type("+"); buzz() }) else null,
                                            ),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(ch.toString(), color = DFg, fontSize = 28.sp, lineHeight = 30.sp)
                                            // האותיות של המקש, כמו בטלפון רגיל (בשביל החיפוש החכם)
                                            val letters = KeyLetters[ch]
                                            if (letters != null) Text(letters, color = Muted, fontSize = 9.5.sp, lineHeight = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                val callSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                val eraseSrc = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
                Row(
                    Modifier.padding(top = 12.dp, bottom = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // המקשים מוסתרים: כפתור להחזיר אותם
                    Box(
                        Modifier
                            .size(72.dp)
                            .clip(CircleShape)
                            .then(if (!pad) Modifier.clickable { openPad() } else Modifier),
                        contentAlignment = Alignment.Center,
                    ) { if (!pad) Text("⌨︎", color = Muted, fontSize = 26.sp) }
                    Box(
                        Modifier
                            .size(72.dp)
                            .pressScale(callSrc)
                            .clip(CircleShape)
                            .background(G)
                            .clickable(callSrc, androidx.compose.foundation.LocalIndication.current) { onCall(number) },
                        contentAlignment = Alignment.Center,
                    ) { Text("✆︎", color = Color.Black, fontSize = 30.sp) }
                    Box(
                        Modifier
                            .size(72.dp)
                            .pressScale(eraseSrc, 0.14f)
                            .clip(CircleShape)
                            // הקשה: מוחקת ספרה. לחיצה ארוכה: מוחקת הכול
                            .combinedClickable(
                                interactionSource = eraseSrc,
                                indication = androidx.compose.foundation.LocalIndication.current,
                                // הסמן באמצע המספר: מוחק את הספרה שלפניו
                                onClick = { erase(); buzz() },
                                onLongClick = { setNumber(""); buzz() },
                            ),
                        contentAlignment = Alignment.Center,
                    ) { Text("⌫", color = Muted, fontSize = 26.sp) }
                }
            }
        }
    }
}

/**
 * היסטוריית החיפוש (כשנוגעים בחיפוש ועוד לא כתבו): למעלה עיגולים של אנשים שפתחת מתוך חיפוש,
 * ומתחת החיפושים עצמם. נגיעה בעיגול פותחת את הכרטיס שלו, נגיעה בחיפוש מריצה אותו שוב.
 * לחיצה ארוכה או ✕ מוחקים אחד, "נקה הכל" מוחק הכל
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SearchHistory(
    people: List<Pair<String, String>>,
    searches: List<String>,
    onPerson: (Pair<String, String>) -> Unit,
    onSearch: (String) -> Unit,
    onRemovePerson: (String) -> Unit,
    onRemoveSearch: (String) -> Unit,
    onClear: () -> Unit,
) {
    val ctx = LocalContext.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("חיפשת לאחרונה", color = Muted, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(
                "נקה הכל",
                color = G,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clip(RoundedCornerShape(10.dp)).clickable { onClear() }.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        if (people.isNotEmpty()) Row(
            Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            people.forEach { p ->
                val (name, number) = p
                val (c1, c2) = dialColors(name)
                val label = if (name.any(Char::isLetter)) name.trim().substringBefore(' ') else fmtPhone(name)
                Column(
                    Modifier
                        .width(64.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .combinedClickable(
                            onClick = { onPerson(p) },
                            onLongClick = {
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                onRemovePerson(number)
                            },
                        )
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.size(48.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(c1, c2))),
                        contentAlignment = Alignment.Center,
                    ) {
                        val wa = remember(number) { WaPhotos.photo(ctx, number)?.asImageBitmap() }
                        if (wa != null) androidx.compose.foundation.Image(wa, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                        else Text(name.trim().take(1), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    }
                    Text(label, color = DFg, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                }
            }
        }
        searches.forEach { s ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .combinedClickable(
                        onClick = { onSearch(s) },
                        onLongClick = {
                            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            onRemoveSearch(s)
                        },
                    )
                    .padding(start = 12.dp, end = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("🕘", color = Muted, fontSize = 15.sp)
                Text(s, color = DFg, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 11.dp))
                Text("✕", color = Muted, fontSize = 13.sp, modifier = Modifier.clip(CircleShape).clickable { onRemoveSearch(s) }.padding(10.dp))
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun EntryList(list: List<PhoneEntry>, empty: String, showTime: Boolean, onCall: (String) -> Unit, onChanged: () -> Unit = {}, days: Boolean = false, hl: String = "",
    header: @Composable () -> Unit = {}, topPad: androidx.compose.ui.unit.Dp = 0.dp, sections: Map<Int, String> = emptyMap(),
    openFirst: Boolean = false, searchOn: Boolean = false, onOpen: (PhoneEntry) -> Unit = {}, saved: Set<String>? = null,
    listState: androidx.compose.foundation.lazy.LazyListState, slide: TabSlide, fresh: Set<String> = emptySet(), searching: Boolean = false, onSelecting: (Boolean) -> Unit = {}) {
    val ctx = LocalContext.current
    val newHits = remember(list, searching) {
        val now = if (searching) list.take(40).map { rowId(it) }.toSet() else emptySet()
        (now - slide.hits).also { slide.hits = now }
    }
    val hitsAt = remember(list, searching) { android.os.SystemClock.uptimeMillis() }
    if (list.isEmpty()) {
        // הלשוניות נשארות גם כשאין מה להראות
        Column(Modifier.fillMaxSize().padding(top = topPad, start = 8.dp, end = 8.dp)) {
            header()
            Box(Modifier.fillMaxWidth().weight(1f).sliding(slide), contentAlignment = Alignment.Center) {
                Text(empty, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(30.dp))
            }
        }
        return
    }
    val fmt = remember { SimpleDateFormat("d/M HH:mm", Locale.getDefault()) }
    // עם תגיות של ימים: ליד כל שיחה רק השעה (היום כבר כתוב בתגית)
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    // רק שורה אחת פתוחה בכל פעם
    var open by remember { mutableStateOf<String?>(null) }
    val panelH = remember { HashMap<String, Int>() }
    // הרשימה השתנתה (שיחה חדשה, מחיקה, לשונית אחרת): הכרטיס הפתוח עובר עם השיחה שלו למקום החדש,
    // ואם היא כבר לא ברשימה הוא נסגר. קודם שאר השורות נשארו מעומעמות כאילו משהו פתוח
    androidx.compose.runtime.LaunchedEffect(list) {
        val old = open ?: return@LaunchedEffect
        fun keyAt(i: Int) = list.getOrNull(i)?.let { "$i|${it.number}|${it.date}" }
        if (keyAt(old.substringBefore("|").toIntOrNull() ?: -1) == old) return@LaunchedEffect
        val tail = old.substringAfter("|")
        val now = list.indexOfFirst { it.date > 0 && "${it.number}|${it.date}" == tail }.takeIf { it >= 0 }?.let { keyAt(it) }
        if (now != null) panelH[old]?.let { panelH[now] = it }
        open = now
    }
    // נבחר איש מהיסטוריית החיפוש: הכרטיס שלו נפתח מיד
    val first = list.firstOrNull()
    androidx.compose.runtime.LaunchedEffect(openFirst, first) {
        if (openFirst && first != null) open = "0|${first.number}|${first.date}"
    }
    // מעבר משורה פתוחה לשורה אחרת: הישנה נסגרת מיד והרשימה מפצה, כך שהשורה שלחצת נשארת במקום (בלי קפיצות)
    var instantClose by remember { mutableStateOf<String?>(null) }
    val cardDensity = androidx.compose.ui.platform.LocalDensity.current
    val listScope = androidx.compose.runtime.rememberCoroutineScope()
    // הסמל של וואטסאפ נטען מראש ברקע, כדי שפתיחת הכרטיס הראשונה לא תיתקע
    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { WaLogo.load(ctx) } }
    // בחירה של כמה שיחות למחיקה: לחיצה ארוכה על שיחה מתחילה, ואז הקשה מסמנת עוד
    var selected by remember { mutableStateOf(setOf<String>()) }
    val selecting = selected.isNotEmpty()
    fun selKey(e: PhoneEntry) = rowId(e)
    androidx.compose.runtime.LaunchedEffect(selecting) { onSelecting(selecting) }
    // שיחות שנמחקו עכשיו: השורה מחליקה הצידה, הרשימה נסגרת, ורק אז היא נטענת מחדש
    var leaving by remember { mutableStateOf(setOf<String>()) }
    fun slideAway(keys: Set<String>) {
        leaving = leaving + keys
        listScope.launch {
            try {
                kotlinx.coroutines.delay(500)
            } finally {
                leaving = leaving - keys
                onChanged()
            }
        }
    }
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    androidx.activity.compose.BackHandler(enabled = selecting) { selected = emptySet() }
    val deletable = list.filter { showTime && it.date > 0 }
    // במצב בחירה: שורת הבחירה מתחת לחיפוש (לא נגללת)
    Column(Modifier.fillMaxSize().padding(top = if (selecting) topPad else 0.dp)) {
    if (selecting) {
        // למעלה: כמה נבחרו, בחר הכול, מחק, ביטול
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(DChip)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("${selected.size} נבחרו", color = DFg, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            val all = selected.size == deletable.size
            Text(
                if (all) "בטל הכול" else "בחר הכול",
                color = G,
                fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { selected = if (all) emptySet() else deletable.map { selKey(it) }.toSet() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Text(
                "🗑 מחק",
                color = Red,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        var n = 0
                        for (e in deletable) {
                            if (selKey(e) !in selected) continue
                            if (PhoneBook.delete(ctx, e)) n++ else if (n == 0) break
                        }
                        if (n > 0) {
                            Actions.toast(ctx, if (n == 1) "שיחה אחת נמחקה" else "$n שיחות נמחקו")
                            val gone = selected
                            selected = emptySet()
                            slideAway(gone)
                        }
                    }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
            Text(
                "ביטול",
                color = Muted,
                fontSize = 13.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { selected = emptySet() }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
    // מעמעמים את שאר השורות רק כשהכרטיס הפתוח באמת נראה במסך (גללו ממנו: הרשימה חוזרת לצבע רגיל)
    val dimOthers by remember {
        androidx.compose.runtime.derivedStateOf {
            val at = open?.substringBefore("|")?.toIntOrNull()
            val info = listState.layoutInfo
            at != null && info.visibleItemsInfo.any { it.index == at + 1 && it.offset + it.size > 0 && it.offset < info.viewportEndOffset }
        }
    }
    // נגעו בחיפוש: הכרטיס הפתוח נסגר והרשימה חוזרת לראש, שם נמצאות היסטוריית החיפוש והתוצאות
    // (קודם הן נפתחו מעל מה שרואים, והמסך נראה קפוא)
    androidx.compose.runtime.LaunchedEffect(searchOn) {
        if (searchOn) {
            instantClose = open
            open = null
            listState.scrollToItem(0)
        }
    }
    Box(Modifier.fillMaxSize()) {
    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 8.dp),
        state = listState,
        // מתחילה מתחת לחיפוש, ובגלילה עוברת מתחתיו
        contentPadding = androidx.compose.foundation.layout.PaddingValues(top = if (selecting) 0.dp else topPad, bottom = 92.dp),
    ) {
        // הלשוניות וכפתור הזיהוי: בראש הרשימה, ונגללים יחד איתה
        item { header() }
        items(list.size) { idx ->
            val e = list[idx]
            // תוצאת חיפוש חדשה: עולה למקום, אחת אחרי השנייה (לא בזמן גלילה)
            val rise = remember(rowId(e), searching) {
                androidx.compose.animation.core.Animatable(if (idx < 12 && rowId(e) in newHits && android.os.SystemClock.uptimeMillis() - hitsAt < 400) 0f else 1f)
            }
            androidx.compose.runtime.LaunchedEffect(rise) {
                rise.animateTo(1f, androidx.compose.animation.core.tween(260, delayMillis = idx * 55, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            }
            Column(
                Modifier.fillMaxWidth().sliding(slide).graphicsLayer {
                    alpha = rise.value
                    translationY = 14.dp.toPx() * (1f - rise.value)
                },
            ) {
            val key = "$idx|${e.number}|${e.date}"
            val id = selKey(e)
            // שיחה חדשה: השורה נפתחת (enter), ואחריה זוהר ירוק שנמוג (glow)
            val isNew = remember(id) { id in fresh && id !in slide.opened }
            val enter = remember(id) { androidx.compose.animation.core.Animatable(if (isNew) 0f else 1f) }
            val glow = remember(id) { androidx.compose.animation.core.Animatable(if (isNew) 1f else 0f) }
            if (isNew) androidx.compose.runtime.LaunchedEffect(id) {
                slide.opened += id
                // רגע אחרי שחוזרים למסך, כדי שיראו את זה
                kotlinx.coroutines.delay(280)
                launch { glow.animateTo(0f, androidx.compose.animation.core.tween(1500, delayMillis = 350)) }
                enter.animateTo(1f, androidx.compose.animation.core.tween(420, easing = androidx.compose.animation.core.FastOutSlowInEasing))
            }
            // שיחה שנמחקה: קודם מחליקה הצידה (out), ואז המקום שלה נסגר (shut)
            val out = androidx.compose.runtime.key(id) {
                androidx.compose.animation.core.animateFloatAsState(if (id in leaving) 1f else 0f, androidx.compose.animation.core.tween(260), label = "out")
            }
            val shut = androidx.compose.runtime.key(id) {
                androidx.compose.animation.core.animateFloatAsState(if (id in leaving) 1f else 0f, androidx.compose.animation.core.tween(300, delayMillis = 170), label = "shut")
            }
            val isOpen = open == key && !selecting
            val canSel = showTime && e.date > 0
            val isSel = selKey(e) in selected
            val (c1, c2) = dialColors(e.name)
            val inContacts = saved == null || e.number.isBlank() || CallerId.key(e.number) in saved
            // יש שם אבל הוא לא באנשי הקשר (Truecaller / וואטסאפ): עיגול מקווקו
            val onlyIdentified = !inContacts && e.name != e.number
            // בחיפוש: כותרת עם קו, כדי שיהיה ברור מה שיחות אחרונות ומה אנשי קשר
            sections[idx]?.let { title ->
                Row(
                    Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = if (idx == 0) 4.dp else 16.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(title, color = G, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                    Box(Modifier.padding(start = 10.dp).weight(1f).height(1.dp).background(DFg.copy(alpha = 0.14f)))
                }
            }
            // יום חדש ברשימה: תגית קטנה באמצע (היום / אתמול / יום שלישי / 9 בנובמבר)
            if (days && e.date > 0 && (idx == 0 || !sameDay(list[idx - 1].date, e.date))) {
                Box(Modifier.fillMaxWidth().padding(top = if (idx == 0) 2.dp else 10.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
                    Text(
                        dayLabel(e.date),
                        color = DSub,
                        fontSize = 11.5.sp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(DFg.copy(alpha = 0.08f))
                            .border(1.dp, DFg.copy(alpha = 0.10f), RoundedCornerShape(20.dp))
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                }
            }
            // קו ירוק עדין בין שורה לשורה, שנעלם בקצוות (לא אחרי כותרת או תגית של יום)
            val newDay = days && e.date > 0 && (idx == 0 || !sameDay(list[idx - 1].date, e.date))
            if (idx > 0 && sections[idx] == null && !newDay) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 36.dp)
                        .height(1.dp)
                        .background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Transparent, G.copy(alpha = 0.45f), Color.Transparent))),
                )
            }
            // כרטיס פתוח: לבן ומורם (צל כחלחל, קצת גדול יותר), ושאר השורות מתעמעמות קצת.
            // הערכים נקראים רק בזמן המדידה והציור (לא בהרכבה), כדי שכל פריים יהיה קל
            val dimA = androidx.compose.animation.core.animateFloatAsState(
                if (dimOthers && !selecting && !isOpen) 0.55f else 1f, androidx.compose.animation.core.tween(CARD_MS), label = "dim",
            )
            val lift = androidx.compose.animation.core.animateFloatAsState(
                if (isOpen) 1f else 0f,
                if (instantClose == key) androidx.compose.animation.core.snap() else androidx.compose.animation.core.tween(CARD_MS), label = "lift",
            )
            val pageBg = DBg
            val cardBg = if (dialLight) Color.White else Color(0xFF232937)
            Column(
                Modifier
                    .fillMaxWidth()
                    .layout { m, c ->
                        val gap = (2f + CARD_GAP * lift.value).dp.roundToPx()
                        val p = m.measure(c)
                        val full = p.height + 2 * gap
                        layout(p.width, (full * enter.value * (1f - shut.value)).roundToInt()) { p.place(0, gap) }
                    }
                    .graphicsLayer {
                        val l = lift.value
                        val n = enter.value
                        alpha = (if (l > 0f) 1f else dimA.value) * ((n - 0.3f) / 0.7f).coerceIn(0f, 1f) * (1f - out.value)
                        scaleX = (1f + 0.02f * l) * (0.9f + 0.1f * n)
                        scaleY = scaleX
                        translationX = -size.width * out.value
                        shape = RoundedCornerShape(20.dp)
                        clip = true
                        shadowElevation = 14.dp.toPx() * l
                        ambientShadowColor = Color(0xFF185FA5)
                        spotShadowColor = Color(0xFF185FA5)
                    }
                    // הרקע נשאר אטום עד שהכרטיס נסגר לגמרי, והצבע חוזר לצבע הדף.
                    // (ברקע שקוף רואים את הצל מבפנים: מלבן אפור ותכלת)
                    .drawBehind {
                        val l = lift.value
                        if (l > 0f) drawRect(androidx.compose.ui.graphics.lerp(pageBg, cardBg, l))
                        if (glow.value > 0f) drawRect(G.copy(alpha = 0.4f * glow.value))
                    },
            ) {
                // הקשה לא מחייגת: פותחת מתחת חלון קטן עם פעולות
                Row(
                    Modifier
                        .fillMaxWidth()
                        // לחיצה ארוכה על שיחה: מתחילים לבחור כמה למחיקה. במצב בחירה הקשה מסמנת
                        // בלי סימון הלחיצה האפור של אנדרואיד: הוא נשאר כמלבן אפור על הכרטיס בזמן הפתיחה והסגירה
                        .combinedClickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null,
                            onClick = {
                                if (selecting) {
                                    if (canSel) selected = if (isSel) selected - selKey(e) else selected + selKey(e)
                                } else {
                                    val old = open
                                    if (isOpen) { instantClose = null; open = null }
                                    else {
                                        onOpen(e)
                                        val oldIdx = old?.substringBefore("|")?.toIntOrNull()
                                        // גובה החלון הישן, ועוד הרווח שהיה סביב הכרטיס המורם
                                        val h = (old?.let { panelH[it] } ?: 0).let { if (it > 0) it + with(cardDensity) { 2 * CARD_GAP.dp.roundToPx() } else 0 }
                                        // החלון הישן מעל השורה הזאת ונראה במסך: סוגרים אותו מיד ומזיזים את הרשימה באותו גובה
                                        if (old != null && oldIdx != null && oldIdx < idx && oldIdx + 1 >= listState.firstVisibleItemIndex && h > 0) {
                                            instantClose = old
                                            open = key
                                            listScope.launch { listState.scrollBy(-h.toFloat()) }
                                        } else { instantClose = old; open = key }
                                        // החלון החדש נחתך בתחתית המסך: הרשימה זזה יחד עם הפתיחה, בתנועה אחת
                                        // (קודם חיכתה לסוף הפתיחה ואז גללה, וזה נראה כמו קפיצה)
                                        listScope.launch {
                                            // מעל כפתור המקלדת, כדי שלא יכסה את הכפתור הכחול של השיחות
                                            val room = with(cardDensity) { 92.dp.toPx() }
                                            val t0 = androidx.compose.runtime.withFrameNanos { it }
                                            var last = t0
                                            while (last - t0 < (CARD_MS + 200) * 1_000_000L) {
                                                val now = androidx.compose.runtime.withFrameNanos { it }
                                                val dt = (now - last) / 1_000_000f
                                                last = now
                                                if (open != key) break
                                                val info = listState.layoutInfo
                                                val vi = info.visibleItemsInfo.firstOrNull { v -> v.index == idx + 1 } ?: break
                                                val over = vi.offset + vi.size + room - info.viewportSize.height + info.beforeContentPadding
                                                if (over > 0f) listState.scrollBy(over * (1f - kotlin.math.exp(-dt / 45f)))
                                            }
                                        }
                                    }
                                }
                            },
                            onLongClick = if (canSel) ({
                                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                                selected = if (isSel) selected - selKey(e) else selected + selKey(e)
                            }) else null,
                        )
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (selecting && canSel) {
                        // מצב בחירה: עיגול סימון במקום התמונה
                        Box(
                            Modifier
                                .size(42.dp)
                                .clip(CircleShape)
                                .background(if (isSel) G else DFg.copy(alpha = 0.08f))
                                .border(1.5.dp, if (isSel) G else Muted, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) { if (isSel) Text("✓", color = Color(0xFF04261A), fontSize = 20.sp, fontWeight = FontWeight.Bold) }
                    } else Box(
                        Modifier
                            .size(42.dp)
                            .then(
                                if (onlyIdentified) Modifier.dashedRing(if (dialLight) Color(0xFFC9771D) else Color(0xFFF5B74F)).padding(4.dp).clip(CircleShape)
                                else Modifier.clip(CircleShape).background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(c1, c2))),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        // מי שכתב לך פעם בוואטסאפ: התמונה שלו משם (גם כשהוא לא שמור אצלך)
                        val wa = remember(e.number) { WaPhotos.photo(ctx, e.number)?.asImageBitmap() }
                        if (wa != null) androidx.compose.foundation.Image(wa, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                        else Text(
                            e.name.trim().take(1),
                            color = if (!onlyIdentified) Color.White else if (dialLight) Color(0xFFA65507) else Color(0xFFF5B74F),
                            fontSize = 17.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                    Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                        // שורה ראשונה: השם, ובשיחה גם סוג השיחה והשעה באותה שורה
                        val callInfo = if (showTime && e.date > 0) (if (days) timeFmt else fmt).format(Date(e.date)) else null
                        val kind = if (callInfo != null) callKind(e.type) else null
                        val shownName = if (e.name == e.number && hl.isBlank()) fmtPhone(e.name) else e.name
                        val nameColor = if (e.type == CallLog.Calls.MISSED_TYPE) Red else DFg
                        val infoColor = if (e.type == CallLog.Calls.MISSED_TYPE) Red.copy(alpha = 0.8f) else Muted
                        if (isOpen) HlName(shownName, hl, color = nameColor, fontSize = 15.5.sp, maxLines = 3)
                        else HlName(shownName, hl, color = nameColor, fontSize = 15.5.sp)
                        // שורה שנייה: המספר, גדול וברור (מספר בלי שם כבר כתוב למעלה)
                        if (e.number.isNotBlank() && e.name != e.number) CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(fmtPhone(e.number), color = DNum, fontSize = 14.sp, maxLines = 1, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.End)
                        }
                        // שורה שלישית: סוג השיחה בתווית צבעונית (נכנסת / יוצאת / לא נענתה / נחסמה), ואחריה השעה
                        if (callInfo != null) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                            if (kind != null) {
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(kind.third.copy(alpha = 0.15f))
                                        .padding(horizontal = 8.dp, vertical = 1.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    androidx.compose.material3.Icon(
                                        androidx.compose.ui.res.painterResource(kind.second), null,
                                        tint = kind.third, modifier = Modifier.size(13.dp),
                                    )
                                    Text(kind.first, color = kind.third, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
                                }
                            }
                            Text(callInfo, color = infoColor, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                    // כפתור התקשרות כחול (כמו הסמל של קיצורים) במקום החץ. לחיצה על השורה עדיין פותחת את החלון
                    // בכרטיס פתוח הוא נמוג (יש כפתור חיוג גדול), ונשאר במקום כדי ששום דבר בשורה לא יזוז
                    if (!selecting && e.number.isNotBlank()) Box(
                        Modifier
                            .size(40.dp)
                            .graphicsLayer { alpha = 1f - lift.value }
                            .clip(RoundedCornerShape(13.dp))
                            .background(Color(0xFF185FA5))
                            .clickable(enabled = !isOpen) { onCall(e.number) },
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_k_call), "להתקשר", tint = Color.White, modifier = Modifier.size(19.dp))
                    }
                }
                // החלון הקטן: נפתח ומתרחב מתוך השורה של איש הקשר
                androidx.compose.animation.AnimatedVisibility(
                    visible = isOpen,
                    enter = androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(CARD_MS), expandFrom = Alignment.Top) +
                        androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(CARD_MS)),
                    exit = if (instantClose == key) androidx.compose.animation.ExitTransition.None
                    else androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(CARD_MS), shrinkTowards = Alignment.Top) +
                        androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(CARD_MS / 2)),
                ) {
                    Column(Modifier.onSizeChanged { panelH[key] = it.height }.padding(start = 10.dp, end = 10.dp, bottom = 12.dp)) {
                        // חיוג: כפתור כחול לכל הרוחב
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                                .clip(RoundedCornerShape(13.dp))
                                .background(Color(0xFF185FA5))
                                .clickable { onCall(e.number) },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_k_call), null, tint = Color.White, modifier = Modifier.size(17.dp))
                            Text("חיוג", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 7.dp))
                        }
                        SmallActions(e.number, if (e.name == e.number) null else e.name, inContacts)
                        // כל השיחות איתו: נטענות ברקע, ומחכות בתוך הכפתור הכחול
                        val hist by androidx.compose.runtime.produceState(emptyList<Triple<Int, Long, Long>>(), e.number) {
                            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { PhoneBook.withNumber(ctx, e.number) }
                        }
                        var showAll by remember(e.number) { mutableStateOf(false) }
                        // גובה קבוע: כשהשיחות נטענות הכרטיס לא קופץ
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp, start = 2.dp, end = 2.dp).heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                            // כפתור כחול קטן: פותח את כל השיחות איתו (וסוגר חזרה)
                            if (hist.isNotEmpty()) {
                                val turn by androidx.compose.animation.core.animateFloatAsState(if (showAll) 180f else 0f, label = "chev")
                                val blue = if (dialLight) Color(0xFF185FA5) else Color(0xFF7CB6F0)
                                Row(
                                    Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(Color(0xFF185FA5).copy(alpha = if (dialLight) 0.10f else 0.22f))
                                        .clickable { showAll = !showAll }
                                        .padding(start = 10.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(if (showAll) "הסתר" else if (hist.size == 1) "שיחה אחת" else "עוד ${hist.size} שיחות", color = blue, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                                    androidx.compose.foundation.Image(
                                        androidx.compose.ui.graphics.vector.rememberVectorPainter(DialIcons.chevron), null,
                                        Modifier.padding(start = 4.dp).size(14.dp).graphicsLayer { rotationZ = turn },
                                        colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(blue),
                                    )
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            // שם שזוהה ולא נכון: מוחקים אותו (ולא יחזור לאותו מספר)
                            if (e.number.isNotBlank() && CallerId.nameFor(ctx, e.number) == e.name) {
                                IconLink(DialIcons.x, "שם לא נכון", if (dialLight) Color(0xFFC06A10) else Color(0xFFF5B74F)) {
                                    CallerId.forget(ctx, e.number)
                                    open = null
                                    Actions.toast(ctx, "השם נמחק")
                                    onChanged()
                                }
                            }
                            // שיחה מהרשימה (יש לה זמן): אפשר למחוק אותה
                            if (showTime && e.date > 0) {
                                IconLink(DialIcons.trash, "מחיקה", Red) {
                                    if (PhoneBook.delete(ctx, e)) {
                                        open = null
                                        Actions.toast(ctx, "השיחה נמחקה")
                                        slideAway(setOf(id))
                                    }
                                }
                            }
                        }
                        androidx.compose.animation.AnimatedVisibility(showAll) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(top = 8.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(DFg.copy(alpha = if (dialLight) 0.04f else 0.06f))
                                    .padding(horizontal = 10.dp, vertical = 2.dp),
                            ) {
                                hist.forEachIndexed { i, (type, date, dur) ->
                                    if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(DFg.copy(alpha = 0.06f)))
                                    val k = callKind(type)
                                    val len = if (dur <= 0) "" else if (dur < 60) " · $dur שנ׳" else " · ${dur / 60} דק׳"
                                    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        if (k != null) Row(
                                            Modifier
                                                .clip(RoundedCornerShape(50))
                                                .background(k.third.copy(alpha = 0.15f))
                                                .padding(horizontal = 8.dp, vertical = 1.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(k.second), null, tint = k.third, modifier = Modifier.size(12.dp))
                                            Text(k.first + len, color = k.third, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
                                        } else Text("שיחה" + len, color = Muted, fontSize = 12.sp)
                                        Spacer(Modifier.weight(1f))
                                        Text("${dayLabel(date)} ${timeFmt.format(Date(date))}", color = Muted, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } }
    }
    // התגית של היום נשארת צמודה למעלה בזמן גלילה (כמו בוואטסאפ): היום של השיחה הראשונה שרואים
    if (days) {
        val first by remember { androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex } }
        // פריט 0 הוא הלשוניות: השיחה הראשונה שרואים היא first - 1
        val scrolled by remember { androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex > 1 || (listState.firstVisibleItemIndex == 1 && listState.firstVisibleItemScrollOffset > 0) } }
        val e = list.getOrNull(first - 1)
        if (scrolled && e != null && e.date > 0) {
            Box(Modifier.fillMaxWidth().padding(top = topPad + 4.dp), contentAlignment = Alignment.Center) {
                Text(
                    dayLabel(e.date),
                    color = DSub,
                    fontSize = 11.5.sp,
                    modifier = Modifier
                        .shadow(6.dp, RoundedCornerShape(20.dp))
                        .clip(RoundedCornerShape(20.dp))
                        .background(DSurf)
                        .border(1.dp, DFg.copy(alpha = 0.10f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }
    }
    // גללת רחוק: חץ קטן שמחזיר לראש הרשימה, מעל כפתור המקלדת (באותו צד, נוח לאגודל)
    val far by remember { androidx.compose.runtime.derivedStateOf { listState.firstVisibleItemIndex > 6 } }
    androidx.compose.animation.AnimatedVisibility(
        visible = far && !selecting,
        // כפתור המקלדת: 66dp עם ריווח 18dp מהפינה. החץ (48dp) ממורכז מעליו
        modifier = Modifier.align(Alignment.BottomStart).padding(start = 27.dp, bottom = 96.dp),
        enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.scaleIn(initialScale = 0.6f),
        exit = androidx.compose.animation.fadeOut() + androidx.compose.animation.scaleOut(targetScale = 0.6f),
    ) {
        Box(
            Modifier
                .size(48.dp)
                .shadow(6.dp, CircleShape)
                .clip(CircleShape)
                .background(DSurf)
                .border(1.dp, DFg.copy(alpha = 0.12f), CircleShape)
                .clickable { listScope.launch { listState.animateScrollToItem(0) } },
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.material3.Icon(
                Icons.Rounded.KeyboardArrowUp,
                contentDescription = "לראש הרשימה",
                tint = G,
                modifier = Modifier.size(30.dp),
            )
        }
    }
    }
    }
}

/** כפתור עגול קטן בחלון שנפתח מתחת לאיש הקשר */
@Composable
private fun ActionDot(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, bg: Color, fg: Color, onClick: () -> Unit) {
    DotShell(label, bg, onClick) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.graphics.vector.rememberVectorPainter(icon),
            null,
            Modifier.size(21.dp),
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(fg),
        )
    }
}

/** העיגול עם הסמל והשם מתחתיו (זכוכית בצבע עדין, עם קו דק מסביב) */
@Composable
private fun DotShell(label: String, bg: Color, onClick: () -> Unit, content: @Composable () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(RoundedCornerShape(14.dp)).clickable { onClick() }.padding(4.dp),
    ) {
        Box(
            Modifier
                .size(46.dp)
                .clip(CircleShape)
                .background(bg)
                .border(1.dp, DFg.copy(alpha = 0.08f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { content() }
        Text(label, color = DSub, fontSize = 11.sp, modifier = Modifier.padding(top = 5.dp))
    }
}

/** וואטסאפ: הסמל האמיתי של האפליקציה שמותקנת בטלפון (ואם אין וואטסאפ, הכפתור לא מופיע) */
@Composable
private fun WhatsAppDot(onClick: () -> Unit) {
    val ctx = LocalContext.current
    val logo = remember {
        listOf("com.whatsapp", "com.whatsapp.w4b").firstNotNullOfOrNull { p ->
            runCatching { ctx.packageManager.getApplicationIcon(p) }.getOrNull()
        }?.let { d ->
            runCatching {
                val b = android.graphics.Bitmap.createBitmap(144, 144, android.graphics.Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, 144, 144)
                d.draw(android.graphics.Canvas(b))
                b.asImageBitmap()
            }.getOrNull()
        }
    } ?: return
    DotShell("וואטסאפ", Color(0xFF25D366).copy(alpha = 0.16f), onClick) {
        androidx.compose.foundation.Image(logo, null, Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)))
    }
}

/** סמלים בקו דק, באותו סגנון של מסך השיחה */
private object DialIcons {
    val call = CallIcons.phone
    val message = lineIcon("M4.5 5h15a1.5 1.5 0 0 1 1.5 1.5v9a1.5 1.5 0 0 1 -1.5 1.5H10l-4.5 3.5V17H4.5A1.5 1.5 0 0 1 3 15.5v-9A1.5 1.5 0 0 1 4.5 5z M7.5 10h9 M7.5 13h5.5")
    val copy = lineIcon("M9.5 8.5h9a1.5 1.5 0 0 1 1.5 1.5v9.5a1.5 1.5 0 0 1 -1.5 1.5h-9A1.5 1.5 0 0 1 8 19.5V10a1.5 1.5 0 0 1 1.5 -1.5z M5 15.5V4.5A1.5 1.5 0 0 1 6.5 3h9")
    val contact = lineIcon("M12 4a3.8 3.8 0 1 1 0 7.6a3.8 3.8 0 1 1 0 -7.6z M4.5 20.5a7.5 7.5 0 0 1 15 0")
    val addContact = lineIcon("M10 4a3.8 3.8 0 1 1 0 7.6a3.8 3.8 0 1 1 0 -7.6z M3 20.5a7 7 0 0 1 11.5 -5.4 M18 14v7 M14.5 17.5h7")
    val trash = lineIcon("M4 7h16 M9 7V4h6v3 M6 7l1 13h10l1 -13 M10 11v6 M14 11v6")
    val x = lineIcon("M6 6l12 12 M18 6L6 18")
    val chevron = lineIcon("M6 9l6 6 6 -6", stroke = 2.2f)
}

/** קו מקווקו סביב העיגול: השם מזוהה, אבל לא שמור באנשי הקשר */
private fun Modifier.dashedRing(color: Color) = drawBehind {
    val w = 1.8.dp.toPx()
    val radius = (size.minDimension - w) / 2
    // מספר שלם של קטעים, כדי שהקו ייסגר בלי תפר
    val step = (2 * Math.PI * radius / 18).toFloat()
    drawCircle(
        color, radius,
        style = androidx.compose.ui.graphics.drawscope.Stroke(
            w, pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(step * 0.6f, step * 0.4f)),
        ),
    )
}

/** קישור קטן עם סמל (שם לא נכון / מחיקה) בתחתית הכרטיס */
@Composable
private fun IconLink(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, color: Color, onClick: () -> Unit) {
    Row(
        Modifier.padding(start = 10.dp).clip(RoundedCornerShape(8.dp)).clickable { onClick() }.padding(horizontal = 4.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.foundation.Image(
            androidx.compose.ui.graphics.vector.rememberVectorPainter(icon), null, Modifier.size(14.dp),
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(color),
        )
        Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 4.dp))
    }
}

/** כמה זמן נפתח ונסגר הכרטיס (מילישניות), והרווח שנוסף מעליו ומתחתיו כשהוא מורם (dp) */
private const val CARD_MS = 220
private const val CARD_GAP = 6f

/** הסמל של וואטסאפ מהטלפון: נטען פעם אחת ונשמר */
private object WaLogo {
    private var done = false
    private var img: androidx.compose.ui.graphics.ImageBitmap? = null

    @Synchronized
    fun load(ctx: Context): androidx.compose.ui.graphics.ImageBitmap? {
        if (done) return img
        img = listOf("com.whatsapp", "com.whatsapp.w4b").firstNotNullOfOrNull { p ->
            runCatching { ctx.packageManager.getApplicationIcon(p) }.getOrNull()
        }?.let { d ->
            runCatching {
                val b = android.graphics.Bitmap.createBitmap(96, 96, android.graphics.Bitmap.Config.ARGB_8888)
                d.setBounds(0, 0, 96, 96)
                d.draw(android.graphics.Canvas(b))
                b.asImageBitmap()
            }.getOrNull()
        }
        done = true
        return img
    }
}

/** ארבעה כפתורים קטנים בכרטיס הפתוח: הודעה, וואטסאפ, העתקה, איש קשר */
@Composable
private fun SmallActions(number: String, name: String?, inContacts: Boolean) {
    val ctx = LocalContext.current
    val wa = remember { WaLogo.load(ctx) }
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceAround) {
        SmallAct("הודעה", if (dialLight) Color(0xFF2F6FE0) else Color(0xFF7CC6FF), DialIcons.message) {
            runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO, Uri.parse("smsto:" + number))) }
        }
        if (wa != null) SmallAct("וואטסאפ", Color(0xFF25D366), null, {
            androidx.compose.foundation.Image(wa, null, Modifier.size(22.dp).clip(RoundedCornerShape(6.dp)))
        }) {
            val n = Actions.normalizePhone(number)
            runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://wa.me/$n"))) }
        }
        SmallAct("העתקה", if (dialLight) Color(0xFFC06A10) else Color(0xFFFFC56B), DialIcons.copy) {
            runCatching {
                ctx.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("מספר", number))
            }
            Actions.toast(ctx, "📋 המספר הועתק")
        }
        // לא שמור: "הוספה" פותחת איש קשר חדש, עם המספר והשם שזוהה כבר בפנים
        if (!inContacts) SmallAct("הוספה", if (dialLight) Color(0xFF185FA5) else Color(0xFF7CB6F0), DialIcons.addContact) {
            runCatching {
                ctx.startActivity(
                    android.content.Intent(android.content.Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
                        .putExtra(ContactsContract.Intents.Insert.PHONE, number)
                        .apply { if (name != null) putExtra(ContactsContract.Intents.Insert.NAME, name) },
                )
            }.onFailure { Actions.toast(ctx, "לא נמצאה אפליקציה של אנשי קשר") }
        } else SmallAct("איש קשר", if (dialLight) Color(0xFF6A3FC4) else Color(0xFFC9A8FF), DialIcons.contact) {
            runCatching {
                ctx.startActivity(android.content.Intent(ContactsContract.Intents.SHOW_OR_CREATE_CONTACT, Uri.parse("tel:" + number)))
            }
        }
    }
}

@Composable
private fun SmallAct(
    label: String,
    fg: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector?,
    content: (@Composable () -> Unit)? = null,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { onClick() }.padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Box(
            Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(fg.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            if (content != null) content()
            else if (icon != null) androidx.compose.foundation.Image(
                androidx.compose.ui.graphics.vector.rememberVectorPainter(icon), null, Modifier.size(18.dp),
                colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(fg),
            )
        }
        Text(label, color = DSub, fontSize = 11.sp, modifier = Modifier.padding(top = 3.dp))
    }
}

/** שורת הפעולות של מספר: חיוג, הודעה, וואטסאפ, העתקה, איש קשר (ברשימה ובתוצאות של המקלדת) */
@Composable
private fun ContactActions(number: String, onCall: (String) -> Unit) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        ActionDot(DialIcons.call, "חיוג", G, Color(0xFF04261A)) { onCall(number) }
        ActionDot(DialIcons.message, "הודעה", Color(0xFF4FB3FF).copy(alpha = 0.16f), if (dialLight) Color(0xFF1C6FB8) else Color(0xFF7CC6FF)) {
            runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO, Uri.parse("smsto:" + number))) }
        }
        WhatsAppDot {
            val n = Actions.normalizePhone(number)
            runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://wa.me/$n"))) }
        }
        ActionDot(DialIcons.copy, "העתקה", Color(0xFFFFB340).copy(alpha = if (dialLight) 0.22f else 0.16f), if (dialLight) Color(0xFFB36B00) else Color(0xFFFFC56B)) {
            runCatching {
                ctx.getSystemService(android.content.ClipboardManager::class.java)
                    ?.setPrimaryClip(android.content.ClipData.newPlainText("מספר", number))
            }
            Actions.toast(ctx, "📋 המספר הועתק")
        }
        ActionDot(DialIcons.contact, "איש קשר", Color(0xFFB388FF).copy(alpha = if (dialLight) 0.22f else 0.16f), if (dialLight) Color(0xFF6A3FC4) else Color(0xFFC9A8FF)) {
            runCatching {
                ctx.startActivity(android.content.Intent(ContactsContract.Intents.SHOW_OR_CREATE_CONTACT, Uri.parse("tel:" + number)))
            }
        }
    }
}

/**
 * שם בתוצאה של חיפוש: האותיות שחיפשת מסומנות ברקע ירוק שקוף, בכתב עבה ולבן, וקו ירוק מתחתן
 * (גם כשנמצא באמצע מילה או עם טעות הקלדה)
 */
@Composable
private fun HlName(name: String, hl: String, color: Color, fontSize: androidx.compose.ui.unit.TextUnit, maxLines: Int = 1) {
    val range = remember(name, hl) { if (hl.isBlank()) null else SmartName.matchRange(name, hl) }
    var layout by remember { mutableStateOf<androidx.compose.ui.text.TextLayoutResult?>(null) }
    val text = remember(name, range) {
        androidx.compose.ui.text.buildAnnotatedString {
            append(name)
            if (range != null) addStyle(
                androidx.compose.ui.text.SpanStyle(
                    color = DFg,
                    fontWeight = FontWeight.ExtraBold,
                    background = G.copy(alpha = 0.25f),
                ),
                range.first,
                range.last + 1,
            )
        }
    }
    Text(
        text,
        color = color,
        fontSize = fontSize,
        fontWeight = FontWeight.SemiBold,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout = it },
        modifier = Modifier.drawBehind {
            val l = layout ?: return@drawBehind
            val r = range ?: return@drawBehind
            if (r.last >= l.layoutInput.text.length) return@drawBehind
            // הקו הירוק מתחת לאותיות שחיפשת
            val b = l.getPathForRange(r.first, r.last + 1).getBounds()
            val h = 2.dp.toPx()
            drawRoundRect(
                G,
                topLeft = androidx.compose.ui.geometry.Offset(b.left, b.bottom - h / 2),
                size = androidx.compose.ui.geometry.Size(b.width, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(h / 2, h / 2),
            )
        },
    )
}

/** סוג השיחה: מילה, סמל וצבע. ירוק = נכנסת, כחול = יוצאת, אדום = לא נענתה, כתום = נדחתה, אפור = נחסמה */
private fun callKind(type: Int): Triple<String, Int, Color>? = when (type) {
    CallLog.Calls.INCOMING_TYPE -> Triple("נכנסת", R.drawable.ic_k_in, Color(0xFF1E9E6A))
    CallLog.Calls.OUTGOING_TYPE -> Triple("יוצאת", R.drawable.ic_k_out, Color(0xFF2F6FE0))
    CallLog.Calls.MISSED_TYPE -> Triple("לא נענתה", R.drawable.ic_k_miss, Color(0xFFE5484D))
    CallLog.Calls.REJECTED_TYPE -> Triple("נדחתה", R.drawable.ic_k_miss, Color(0xFFF08A24))
    CallLog.Calls.BLOCKED_TYPE -> Triple("נחסמה", R.drawable.ic_k_block, Color(0xFF8A8F98))
    else -> null
}

/** הגופן של החייגן: Rubik (גופן אחד שמכיל את כל העוביים) */
@OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
private val RubikFont = androidx.compose.ui.text.font.FontFamily(
    listOf(400, 500, 600, 700).map { w ->
        androidx.compose.ui.text.font.Font(
            R.font.rubik, FontWeight(w),
            variationSettings = androidx.compose.ui.text.font.FontVariation.Settings(androidx.compose.ui.text.font.FontVariation.weight(w)),
        )
    },
)
