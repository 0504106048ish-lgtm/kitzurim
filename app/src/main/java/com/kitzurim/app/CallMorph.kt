package com.kitzurim.app

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.telecom.Call
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

/** איפה הגלולה (או הכרטיס) ומה שבתוכה נמצאים על המסך, בפיקסלים */
internal class MorphFrom(
    val box: RectF,
    val radius: Float,
    val name: RectF?,
    val namePx: Float,
    val time: RectF?,
    val timePx: Float,
    val pic: RectF?,
)

/** המצב של המעבר: p=0 גלולה, p=1 מסך מלא. נקרא רק בזמן הציור, כדי שכל פריים יהיה קל */
internal class Morph(val navPx: Int) {
    var p by mutableFloatStateOf(1f)
    var from by mutableStateOf<MorphFrom?>(null)
}

/** דברים שמשותפים למסך השיחה ולתמונה שלו שעפה מהגלולה, כדי ששניהם ייראו בדיוק אותו דבר */
internal object CallShared {
    val keypad = mutableStateOf(false)
    /** שורת הניווט כמו שמסך השיחה מדד אותה (‎-1: עוד לא נמדדה) */
    @Volatile var navPx = -1
    var photoOf: Call? = null
    var photo: android.graphics.Bitmap? = null

    fun clear() {
        keypad.value = false
        photoOf = null
        photo = null
    }
}

/**
 * המעבר בין הגלולה למסך השיחה: מעל הכול מצויר מסך השיחה האמיתי (אותו קוד), והשם והזמן עפים מהגלולה למקום.
 * כשהתנועה נגמרת, מסך השיחה עצמו כבר נמצא מתחת בדיוק באותו מראה, ורק מחליפים.
 */
internal object CallMorph {
    private val main = Handler(Looper.getMainLooper())
    private var root: FrameLayout? = null
    private var view: ComposeView? = null
    private var owner: Owner? = null
    private var morph: Morph? = null
    private var lp: WindowManager.LayoutParams? = null
    private var anim: ValueAnimator? = null
    private var gen = 0

    /** מוכן ומצויר, אבל כמעט שקוף לגמרי (לא רואים): ככה הוא מופיע תוך פריים אחד, לפני שהטלפון מתחיל להקטין את המסך בעצמו */
    private const val READY = 0.004f

    /** באמצע פתיחה, עד שמסך השיחה מצויר: הגלולה הקטנה לא חוזרת בינתיים */
    var opening = false
        private set
    var closing = false
        private set

    private class Owner : LifecycleOwner, SavedStateRegistryOwner {
        private val reg = LifecycleRegistry(this)
        private val saved = SavedStateRegistryController.create(this)
        override val lifecycle: Lifecycle get() = reg
        override val savedStateRegistry get() = saved.savedStateRegistry
        fun start() {
            saved.performRestore(null as Bundle?)
            reg.currentState = Lifecycle.State.RESUMED
        }
        fun stop() { reg.currentState = Lifecycle.State.DESTROYED }
    }

    private fun screen(s: Context, wm: WindowManager): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) wm.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        else android.util.DisplayMetrics().let { m ->
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(m)
            m.widthPixels to m.heightPixels
        }

    private fun nav(s: Context, wm: WindowManager): Int = when {
        CallShared.navPx >= 0 -> CallShared.navPx
        Build.VERSION.SDK_INT >= 30 -> wm.maximumWindowMetrics.windowInsets.getInsetsIgnoringVisibility(WindowInsets.Type.navigationBars()).bottom
        else -> s.resources.getIdentifier("navigation_bar_height", "dimen", "android").let { if (it > 0) s.resources.getDimensionPixelSize(it) else 0 }
    }

    /** מכין את המסך מראש (מוסתר), כדי שהתנועה תתחיל מיד ובלי תקיעה */
    fun prepare(): Boolean {
        val s = NotchOverlay.service ?: return false
        val wm = NotchOverlay.wm ?: return false
        if (Calls.main() == null || !NotchPrefs.pill(s) || !NotchPrefs.pillCalls(s)) return false
        val (w, h) = screen(s, wm)
        if (root != null && lp?.width == w && lp?.height == h) return true
        drop()
        return runCatching {
            val m = Morph(nav(s, wm))
            val o = Owner().apply { start() }
            val r = FrameLayout(s).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LOCALE
                setViewTreeLifecycleOwner(o)
                setViewTreeSavedStateRegistryOwner(o)
            }
            val v = ComposeView(s).apply {
                alpha = READY
                setContent { KitzurimTheme { CallMorphScreen(m) } }
            }
            r.addView(v, FrameLayout.LayoutParams(-1, -1))
            val p = NotchOverlay.params(w, h, 0, 0, touchable = false)
            owner = o
            morph = m
            lp = p
            view = v
            root = r
            wm.addView(r, p)
        }.onFailure {
            android.util.Log.w("kitz-call", "morph", it)
            drop()
        }.isSuccess
    }

    fun drop() {
        gen++
        opening = false
        closing = false
        anim?.cancel()
        anim = null
        val r = root
        root = null
        view = null
        morph = null
        lp = null
        runCatching { owner?.stop() }
        owner = null
        if (r != null) runCatching { NotchOverlay.wm?.removeViewImmediate(r) }
    }

    /** לא השתמשו במה שהוכן מראש: מפנים אותו */
    fun dropIfIdle() {
        if (!opening && !closing && !CallActivity.visible) drop()
    }

    /** אחרי שהמסך באמת צויר (ולכל היותר רבע שנייה) */
    private fun whenDrawn(v: View, g: Int, run: () -> Unit) {
        var done = false
        val once = Runnable {
            if (!done && g == gen) {
                done = true
                run()
            }
        }
        if (Build.VERSION.SDK_INT >= 29) runCatching { v.viewTreeObserver.registerFrameCommitCallback { main.post(once) } }
        v.invalidate()
        main.postDelayed(once, if (Build.VERSION.SDK_INT >= 29) 250L else 50L)
    }

    private fun touchable(on: Boolean) {
        val r = root ?: return
        val p = lp ?: return
        val f = WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        val flags = if (on) p.flags and f.inv() else p.flags or f
        if (flags == p.flags) return
        p.flags = flags
        runCatching { NotchOverlay.wm?.updateViewLayout(r, p) }
    }

    private fun run(g: Int, a: Float, b: Float, ms: Long, ease: PathInterpolator, step: (Float) -> Unit, end: () -> Unit) {
        val m = morph ?: return
        anim = ValueAnimator.ofFloat(a, b).apply {
            duration = ms
            interpolator = ease
            addUpdateListener {
                if (g != gen) return@addUpdateListener
                m.p = it.animatedValue as Float
                step(m.p)
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (g == gen) end()
                }
            })
            start()
        }
    }

    /** מהגלולה למסך מלא. shown: התמונה כבר מצוירת מעל הגלולה. done: אפשר לפתוח את מסך השיחה */
    fun open(from: MorphFrom, shown: () -> Unit, done: () -> Unit): Boolean {
        if (opening || closing || !prepare()) return false
        val v = view ?: return false
        val m = morph ?: return false
        val g = ++gen
        opening = true
        m.from = from
        m.p = 0f
        v.alpha = 1f
        // הקשות לא עוברות למה שמתחת בזמן המעבר
        touchable(true)
        whenDrawn(v, g) {
            shown()
            run(g, 0f, 1f, 420, PathInterpolator(0.3f, 0.05f, 0.2f, 1f), {}) {
                done()
                // מסך השיחה לא נפתח משום מה: לא נשארים תקועים מעל המסך
                main.postDelayed({ if (g == gen && opening) release() }, 2000)
            }
        }
        return true
    }

    /** מסך השיחה מצויר מתחת, באותו מראה בדיוק: מסתירים (ונשאר מוכן ליציאה) */
    fun release() {
        if (!opening) return
        val g = gen
        val v = view ?: return
        touchable(false)
        v.animate().alpha(READY).setDuration(120).withEndAction {
            if (g != gen) return@withEndAction
            opening = false
            v.alpha = READY
            if (!CallActivity.visible) drop()
        }.start()
    }

    /** מהמסך המלא לגלולה. prep: מסדר את הגלולה (מוסתרת) מיד אחרי שהתמונה צוירה. shown: התמונה מכסה את המסך, אפשר להסתיר אותו */
    fun close(prep: () -> Unit, shown: () -> Unit, target: () -> MorphFrom?, pillAlpha: (Float) -> Unit, done: () -> Unit): Boolean {
        if (closing) return true
        // לא הוכן מראש: בלי זה היציאה הייתה מתעכבת
        if (opening || root == null || !prepare()) return false
        val v = view ?: return false
        val m = morph ?: return false
        val g = ++gen
        closing = true
        m.from = null
        m.p = 1f
        v.alpha = 1f
        // קודם התמונה מכסה את המסך, ורק בפריים הבא מסדרים את הגלולה: אחרת רואים לרגע את האנימציה של הטלפון
        v.postOnAnimation { v.postOnAnimation { if (g == gen) prep() } }
        whenDrawn(v, g) {
            shown()
            val go = {
                run(g, 1f, 0f, 380, PathInterpolator(0.4f, 0f, 0.3f, 1f), { p ->
                    target()?.let { m.from = it }
                    // בסוף הגלולה האמיתית מתבהרת במקום התמונה
                    val k = (p / 0.1f).coerceIn(0f, 1f)
                    v.alpha = k
                    pillAlpha(1f - k)
                }) {
                    pillAlpha(1f)
                    done()
                    drop()
                }
            }
            // מתחילים להתכווץ רק כשיודעים לאן: הגלולה הקטנה כבר מסודרת במקום שלה (פריים או שניים)
            var tries = 0
            fun await() {
                if (g != gen) return
                val t = target()
                if (t != null) m.from = t
                if (t != null || ++tries > 20) go() else v.postOnAnimation { await() }
            }
            await()
        }
        return true
    }
}
