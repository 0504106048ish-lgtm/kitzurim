package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextClock

/**
 * "תמיד מופעל" של קיצורים: הודעה מגיעה כשהמסך כבוי ← המסך נדלק לכמה שניות, שחור לגמרי ובבהירות נמוכה,
 * עם הגלולה של ההודעה סביב המצלמה והשעה בקטן, ונכבה לבד. נראה כמו מסך "תמיד מופעל" ולא כמו מסך שנדלק.
 * לא נדלק בכיס או בתיק (חיישן קרבה) וכשהטלפון הפוך על השולחן.
 */
object Aod {
    /** ההודעה שהמסך השחור מראה */
    internal var pending: (() -> Unit)? = null

    /** הדגמה מההגדרות: המסך השחור נפתח עכשיו (המסך דלוק), ובסוף רק נסגר בלי לנעול */
    internal var demoRun = false

    fun demo(c: Context) {
        demoRun = true
        pending = { LivePill.demo("msg") }
        runCatching {
            c.startActivity(Intent(c, AodActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
        }
    }

    private val main = Handler(Looper.getMainLooper())

    /** הגיעה הודעה: אם המסך כבוי ומותר, בודקים שהטלפון לא בכיס ולא הפוך, ומדליקים */
    fun message(c: Context, show: () -> Unit) {
        if (!NotchPrefs.aodMsg(c) || !NotchPrefs.onLockScreen(c)) return
        // הגלולה של הודעות כבויה: אין מה להראות, אז לא מדליקים
        if (!NotchPrefs.pill(c) || !NotchPrefs.pillMessages(c) || NotchOverlay.service == null) return
        val pm = c.getSystemService(PowerManager::class.java) ?: return
        // בזמן שיחה לא מדליקים
        if (LivePill.inCallPill()) return
        // המסך השחור כבר דולק: הגלולה כבר הוחלפה להודעה החדשה, רק נותנים לה זמן
        AodActivity.current?.let { a ->
            if (!sleeping) { pending = show; a.extend(); return }
            // בדיוק נכבה: מדליקים שוב אחרי שהמסך נכבה עד הסוף
            main.postDelayed({ message(c, show) }, 900)
            return
        }
        if (pm.isInteractive) return
        safeToWake(c) { ok ->
            if (!ok) return@safeToWake
            // הדלקת את המסך בעצמך בינתיים: ההודעה במסך הנעילה, לא מכסים אותו בשחור
            if (pm.isInteractive || AodActivity.current != null) return@safeToWake
            // הגלולה שנפתחה על המסך הכבוי (ואף אחד לא ראה): סוגרים, כדי שתצא מהמצלמה מחדש כשהמסך נדלק
            LivePill.hide()
            pending = show
            runCatching {
                val ctx = NotchOverlay.service ?: c
                ctx.startActivity(
                    Intent(ctx, AodActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
                )
            }
        }
    }

    /** קוראים לרגע את חיישן הקרבה ואת כיוון הטלפון: לא בכיס ולא הפוך על המסך */
    private fun safeToWake(c: Context, done: (Boolean) -> Unit) {
        val sm = c.getSystemService(SensorManager::class.java)
        if (sm == null) { done(true); return }
        val prox = sm.getDefaultSensor(Sensor.TYPE_PROXIMITY)
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        var near: Boolean? = if (prox == null) false else null
        var faceDown: Boolean? = if (acc == null) false else null
        var finished = false
        lateinit var l: SensorEventListener
        fun finish() {
            if (finished) return
            finished = true
            runCatching { sm.unregisterListener(l) }
            done(near != true && faceDown != true)
        }
        l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                when (e.sensor.type) {
                    Sensor.TYPE_PROXIMITY -> near = e.values[0] < (prox?.maximumRange ?: 5f).coerceAtMost(5f)
                    // המסך כלפי מטה: z שלילי חזק
                    Sensor.TYPE_ACCELEROMETER -> faceDown = e.values[2] < -7f
                }
                if (near != null && faceDown != null) finish()
            }
            override fun onAccuracyChanged(s: Sensor?, a: Int) {}
        }
        prox?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_FASTEST) }
        acc?.let { sm.registerListener(l, it, SensorManager.SENSOR_DELAY_FASTEST) }
        // חיישן שלא ענה מהר: מחליטים לפי מה שיש
        main.postDelayed({ finish() }, 450)
    }

    /** אנחנו מכבים עכשיו את המסך (ולא לחיצה שלך על כפתור ההדלקה) */
    internal var sleeping = false

    /** המסך השחור דולק (לא בהדגמה): הגלולה של ההודעה מופיעה תמיד, גם אם האפליקציה שהייתה פתוחה חוסמת גלולות */
    fun active() = AodActivity.current != null && !demoRun

    /**
     * לחצת על כפתור ההדלקה בזמן שהמסך השחור דלק. מבחינת הטלפון המסך היה דלוק, אז הלחיצה כיבתה אותו.
     * אבל אתה רצית לפתוח: מדליקים מיד את מסך הנעילה הרגיל
     */
    internal fun wakeForUser(c: Context) {
        val app = c.applicationContext
        val pm = app.getSystemService(PowerManager::class.java) ?: return
        android.util.Log.i("kitz-aod", "power pressed on the black screen: waking")
        main.postDelayed({
            runCatching {
                @Suppress("DEPRECATION")
                pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                    "kitzurim:wake",
                ).acquire(1500)
            }
        }, 200)
        // הטלפון לא הרשה להדליק ככה: דרך מסך שקוף שמדליק ונעלם
        main.postDelayed({
            if (!pm.isInteractive) runCatching {
                (NotchOverlay.service ?: app).startActivity(
                    Intent(app, WakeActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS),
                )
            }
        }, 500)
    }

    /** אחרי כמה שניות: המסך נכבה שוב (נעילה) */
    internal fun sleep() {
        NotchOverlay.service?.let { s ->
            if (Build.VERSION.SDK_INT >= 28) runCatching { s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN) }
        }
    }
}

/** המסך השחור עצמו: שעה קטנה, והגלולה (שמצוירת מעליו) סביב המצלמה */
class AodActivity : Activity() {
    companion object {
        var current: AodActivity? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var touched = false
    /** המסך השחור מוצג עכשיו (לא מכוסה בשיחה או במשהו אחר) */
    private var front = false

    /** המסך באמת נדלק */
    private var lit = false
    private var retried = false
    private var startedLocked = false
    private val pm by lazy { getSystemService(PowerManager::class.java) }
    private val km by lazy { getSystemService(android.app.KeyguardManager::class.java) }

    private fun leave() {
        touched = true
        main.removeCallbacksAndMessages(null)
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private val off = Runnable {
        if (touched) return@Runnable
        if (Aod.demoRun) { Aod.demoRun = false; leave(); return@Runnable }
        // נפתח משהו מעל (שיחה), או שיש שיחה עכשיו: לא מכבים את המסך
        if (!front || LivePill.inCallPill() || Calls.list.isNotEmpty()) { leave(); return@Runnable }
        // קודם המסך נכבה ורק אז השחור נסגר, אחרת מסך הנעילה מבזיק לרגע
        touched = true
        Aod.sleeping = true
        Aod.sleep()
        main.postDelayed({ leave() }, 700)
    }

    /** פתחו את הטלפון בזמן שהמסך השחור דלוק: נעלמים בלי לכבות את המסך */
    private val unlocked = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = leave()
    }

    /** המסך כבה בזמן שהשחור דלק, ולא אנחנו כיבינו: לחצת על כפתור ההדלקה */
    private fun checkPower() {
        if (touched || !lit || Aod.sleeping || Aod.demoRun || pm?.isInteractive != false) return
        leave()
        Aod.wakeForUser(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // הדלקת את המסך בעצמך רגע לפני שהשחור נפתח: לא מכסים את מסך הנעילה
        if (!Aod.demoRun && pm?.isInteractive == true) { touched = true; finish(); return }
        current = this
        Aod.sleeping = false
        startedLocked = km?.isDeviceLocked == true
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val d = resources.displayMetrics.density
        // בהירות גבוהה: הרקע שחור לגמרי (פיקסלים שחורים כבויים ולא צורכים סוללה), אז רק הגלולה נדלקת, בוהקת וברורה
        window.attributes = window.attributes.apply { screenBrightness = 0.85f }
        // שחור לגמרי, בלי שעה: רק ההתראה בגלולה
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        // נגיעה במסך השחור (גם הקשה כפולה, בכל קצב): רוצים להשתמש בטלפון, אז המסך נשאר דלוק וממשיכים למסך הנעילה.
        // (קודם רק הקשה כפולה מהירה מאוד נחשבה, וכל השאר כיבו את המסך: נראה כאילו המסך רק נדלק ונכבה)
        // בכיס או הפוך המסך השחור לא נדלק בכלל, אז אין כאן נגיעות בטעות. הקשה על הגלולה פותחת את ההודעה
        root.setOnTouchListener { _: View, e: MotionEvent ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN && !touched) {
                Aod.demoRun = false
                leave()
            }
            true
        }
        setContentView(root)
        // שחור לגמרי: בלי שורת המצב ושורת הניווט
        @Suppress("DEPRECATION")
        root.systemUiVisibility = View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        runCatching { registerReceiver(unlocked, IntentFilter(Intent.ACTION_USER_PRESENT)) }
    }

    override fun onResume() {
        super.onResume()
        front = true
        if (!lit && !touched) waitForLight(0)
    }

    override fun onPause() {
        front = false
        checkPower()
        super.onPause()
    }

    override fun onStop() {
        checkPower()
        super.onStop()
    }

    /** מחכים שהמסך באמת יידלק (לפעמים לוקח לו רגע), ורק אז מראים. אחרת הגלולה יוצאת ונגמרת על מסך כבוי */
    private fun waitForLight(tries: Int) {
        if (touched) return
        if (pm?.isInteractive == false && tries < 40) { main.postDelayed({ waitForLight(tries + 1) }, 50); return }
        lit = pm?.isInteractive != false
        if (!lit) { leave(); return }
        // רגע אחרי שהמסך נדלק, כדי שהגלולה תצויר עליו
        main.postDelayed({ Aod.pending?.invoke() }, 250)
        extend()
    }

    /** המסך נכבה כשהגלולה נסגרת (או אחרי 8 שניות לכל היותר). הודעה נוספת: סופרים מחדש */
    fun extend() {
        if (touched) return
        main.removeCallbacks(off)
        main.removeCallbacks(watch)
        main.postDelayed(watch, 1500)
        main.postDelayed(off, 8000)
    }

    /** הגלולה נסגרה: אין מה להראות, אז המסך נכבה מיד (לא נשאר מסך שחור) */
    private val watch = object : Runnable {
        override fun run() {
            // נפתח בטביעת אצבע (ומסך הנעילה עוד לא הוחלק): רוצים להשתמש בטלפון, לא מכבים
            if (startedLocked && km?.isDeviceLocked == false) { leave(); return }
            if (LivePill.showing()) retried = true
            else if (!retried) {
                // הגלולה לא הופיעה בכלל: מנסים שוב, ולא מכבים מיד (אחרת המסך רק נדלק ונכבה)
                retried = true
                android.util.Log.i("kitz-aod", "pill missing, trying again")
                Aod.pending?.invoke()
                main.postDelayed(this, 1200)
                return
            }
            if (!LivePill.showing()) {
                main.removeCallbacks(off)
                main.postDelayed(off, 250)
            } else main.postDelayed(this, 400)
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        runCatching { unregisterReceiver(unlocked) }
        if (current === this) { current = null; Aod.sleeping = false }
        super.onDestroy()
    }
}

/** מסך שקוף שרק מדליק את המסך (מסך הנעילה הרגיל) ונעלם */
class WakeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
    }

    override fun onResume() {
        super.onResume()
        window.decorView.postDelayed({ finish() }, 350)
    }
}
