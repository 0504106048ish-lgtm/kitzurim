package com.kitzurim.app

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Point
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * "ערכות נושא": כל מה שמצויר על המסך דרך שירות הנגישות.
 * כרטיסי התראות מעוצבים, פס במסך הנעילה, אנימציות (פתיחה, טביעת אצבע, אפליקציה) והגדרות מהירות.
 * כל תכונה פועלת רק כשהמתג שלה דלוק (ThemePrefs).
 */
object ThemeFx {
    internal var service: AccessibilityService? = null
    internal var wm: WindowManager? = null
    internal val main = Handler(Looper.getMainLooper())
    private var receiver: BroadcastReceiver? = null

    fun attach(s: AccessibilityService) {
        detach()
        service = s
        wm = s.getSystemService(WindowManager::class.java)
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                runCatching { onScreen(i.action) }
            }
        }
        receiver = r
        runCatching {
            s.registerReceiver(
                r,
                IntentFilter().apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_SCREEN_OFF)
                    addAction(Intent.ACTION_USER_PRESENT)
                },
            )
        }
        main.post { runCatching { updateLock() } }
        // ווידג׳טי הזכוכית: סוללה ומוזיקה מתעדכנים מכאן
        runCatching { GlassWidgets.attach(s) }
    }

    fun detach() {
        val s = service
        runCatching { GlassWidgets.detach() }
        runCatching { QsStar.stop() }
        receiver?.let { r -> runCatching { s?.unregisterReceiver(r) } }
        receiver = null
        runCatching { GlassNotif.hide(true) }
        runCatching { GlassNotif.hideEdge() }
        runCatching { LockBar.hide() }
        runCatching { ThemeAnims.hideFinger() }
        runCatching { ThemeAnims.hideAll() }
        runCatching { QsTheme.hide() }
        main.removeCallbacksAndMessages(null)
        service = null
        wm = null
    }

    fun onEvent(s: AccessibilityService, e: AccessibilityEvent) {
        if (service == null) return
        val pkg = e.packageName?.toString()
        runCatching {
            when (e.eventType) {
                AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                    ThemeAnims.onWindow(s, pkg)
                    if (pkg == QsTheme.SYSUI) QsTheme.schedule(s)
                }
                AccessibilityEvent.TYPE_WINDOWS_CHANGED -> QsTheme.schedule(s)
                AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> if (pkg == QsTheme.SYSUI) QsTheme.schedule(s)
            }
        }
    }

    fun onNotificationPosted(ctx: Context, sbn: StatusBarNotification) {
        main.post {
            runCatching { LockBar.noteNotification(ctx, sbn) }
            runCatching { GlassNotif.posted(ctx, sbn) }
        }
    }

    fun onNotificationRemoved(key: String) {
        main.post {
            runCatching { GlassNotif.removed(key) }
            runCatching { LockBar.removed(key) }
        }
    }

    /** אחרי שינוי מתג: מתחילים מחדש את מה שצריך */
    fun refresh() {
        val s = service ?: return
        main.post {
            runCatching {
                if (!ThemePrefs.bool(s, ThemePrefs.GLASS_NOTIF)) GlassNotif.hide(true)
                // מיקום החיישן אולי השתנה: בונים מחדש
                ThemeAnims.hideFinger()
                LockBar.hide()
                updateLock()
                // האפקט, הצבע או העוצמה השתנו: בונים את השכבה מחדש
                QsTheme.hide()
                QsTheme.schedule(s)
            }
        }
    }

    /** כפתור ▶: מראה עכשיו איך זה נראה, גם כשהמתג כבוי */
    fun demo(kind: String): Boolean {
        val s = service ?: return false
        main.post {
            runCatching {
                when (kind) {
                    "glass" -> GlassNotif.demo(s)
                    "edge" -> GlassNotif.edgeGlow(s)
                    "lockbar" -> LockBar.demo(s)
                    "unlock" -> ThemeAnims.playUnlock(s)
                    "finger" -> ThemeAnims.demoFinger(s)
                    "app" -> ThemeAnims.playApp(s)
                    "qs" -> QsTheme.demo(s)
                }
            }
        }
        return true
    }

    // ---------------- עזרים ----------------

    internal fun locked(c: Context) = c.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    internal fun interactive(c: Context) = c.getSystemService(PowerManager::class.java)?.isInteractive == true

    /** גודל המסך האמיתי בפיקסלים */
    internal fun screen(c: Context): Point {
        val w = c.getSystemService(WindowManager::class.java)
        if (Build.VERSION.SDK_INT >= 30 && w != null) {
            val b = w.currentWindowMetrics.bounds
            return Point(b.width(), b.height())
        }
        val p = Point()
        @Suppress("DEPRECATION")
        w?.defaultDisplay?.getRealSize(p)
        if (p.x == 0) {
            p.x = c.resources.displayMetrics.widthPixels
            p.y = c.resources.displayMetrics.heightPixels
        }
        return p
    }

    internal fun alpha(color: Int, a: Int) = (color and 0x00FFFFFF) or (a.coerceIn(0, 255) shl 24)

    /** חלון על כל המסך שלא תופס נגיעות */
    internal fun fullParams(c: Context): WindowManager.LayoutParams {
        val p = screen(c)
        return NotchOverlay.params(p.x, p.y, 0, 0, false)
    }

    private fun onScreen(action: String?) {
        val s = service ?: return
        when (action) {
            Intent.ACTION_SCREEN_OFF -> {
                LockBar.hide()
                ThemeAnims.hideFinger()
                GlassNotif.hide(true)
                QsTheme.hide()
            }
            // מסך הנעילה צריך רגע להופיע
            Intent.ACTION_SCREEN_ON -> main.postDelayed({ runCatching { updateLock() } }, 250)
            Intent.ACTION_USER_PRESENT -> {
                val hadFinger = ThemeAnims.fingerShown()
                LockBar.hide()
                ThemeAnims.hideFinger()
                if (ThemePrefs.bool(s, ThemePrefs.ANIM_UNLOCK)) ThemeAnims.playUnlock(s)
                else if (hadFinger) ThemeAnims.playUnlock(s, 2)
            }
        }
    }

    /** מסך נעילה דולק: הפס והטבעת של טביעת האצבע. אחרת מסתירים */
    internal fun updateLock() {
        val s = service ?: return
        val lockedOn = locked(s) && interactive(s)
        if (lockedOn && ThemePrefs.bool(s, ThemePrefs.LOCK_BAR)) LockBar.show(s) else if (!LockBar.inDemo()) LockBar.hide()
        if (lockedOn && ThemePrefs.bool(s, ThemePrefs.ANIM_FINGER)) ThemeAnims.showFinger(s) else ThemeAnims.hideFinger()
    }
}

/**
 * תצוגה שמציירת אנימציה לפי הזמן: t מ-0 עד 1 (בלולאה: חוזר על עצמו).
 * בסוף (לא בלולאה) קוראת ל-onEnd.
 */
internal class FxView(
    ctx: Context,
    private val dur: Long,
    private val loop: Boolean,
    private val drawer: (Canvas, Float, Int, Int) -> Unit,
) : View(ctx) {
    var onEnd: (() -> Unit)? = null
    private val start = SystemClock.uptimeMillis()
    private var ended = false

    override fun onDraw(canvas: Canvas) {
        val el = SystemClock.uptimeMillis() - start
        val t = if (loop) (el % dur) / dur.toFloat() else (el / dur.toFloat()).coerceAtMost(1f)
        drawer(canvas, t, width, height)
        if (loop || el < dur) {
            postInvalidateOnAnimation()
        } else if (!ended) {
            ended = true
            post { onEnd?.invoke() }
        }
    }
}
