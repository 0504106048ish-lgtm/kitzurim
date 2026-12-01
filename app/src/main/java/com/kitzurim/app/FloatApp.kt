package com.kitzurim.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.hypot

/**
 * בועה צפה של אפליקציה אחת שבחרת: תמיד מעל הכול, והקשה פותחת אותה מיד.
 * גוררים אותה לאן שרוצים, וגרירה אל ה-✕ למטה מכבה אותה.
 * כשהאפליקציה עצמה פתוחה, הבועה מתחבאת.
 */
@SuppressLint("StaticFieldLeak")
object FloatApp {
    private fun sp(c: Context) = c.getSharedPreferences("float_app", Context.MODE_PRIVATE)
    fun pkg(c: Context): String? = sp(c).getString("pkg", null)
    fun setPkg(c: Context, p: String?) {
        sp(c).edit().putString("pkg", p).apply()
        refresh()
    }

    private val main = Handler(Looper.getMainLooper())
    private var bubble: FrameLayout? = null
    private var lp: WindowManager.LayoutParams? = null
    private var trash: TextView? = null
    private var shownPkg: String? = null
    private val dim = Runnable { bubble?.animate()?.alpha(0.6f)?.setDuration(400)?.start() }

    /** להראות / להסתיר לפי ההגדרה והאפליקציה שפתוחה עכשיו */
    fun refresh() = main.post {
        val s = NotchOverlay.service
        val p = s?.let { pkg(it) }
        val hideNow = p == null || NotchOverlay.currentPackage == p
        if (s == null || p == null) { remove(); return@post }
        if (bubble == null || shownPkg != p) { remove(); add(s, p) }
        bubble?.visibility = if (hideNow) View.GONE else View.VISIBLE
    }

    fun remove() {
        val wm = NotchOverlay.wm
        bubble?.let { runCatching { wm?.removeView(it) } }
        trash?.let { runCatching { wm?.removeView(it) } }
        bubble = null; trash = null; lp = null; shownPkg = null
        main.removeCallbacks(dim)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun add(s: Context, p: String) {
        val wm = NotchOverlay.wm ?: return
        val icon = runCatching { s.packageManager.getApplicationIcon(p) }.getOrNull() ?: return
        val d = s.resources.displayMetrics.density
        val dm = s.resources.displayMetrics
        val size = (56 * d).toInt()
        val pad = (6 * d).toInt()
        val v = FrameLayout(s).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.rgb(28, 32, 42)); setStroke((1 * d).toInt(), Color.argb(40, 255, 255, 255)) }
            elevation = 8 * d
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, o: Outline) { o.setOval(0, 0, view.width, view.height) }
            }
            clipToOutline = true
            addView(ImageView(s).apply { setImageDrawable(icon) }, FrameLayout.LayoutParams(size - 2 * pad, size - 2 * pad, Gravity.CENTER))
        }
        val x = sp(s).getInt("x", dm.widthPixels - size - (8 * d).toInt())
        val y = sp(s).getInt("y", (dm.heightPixels * 0.55f).toInt())
        val params = NotchOverlay.params(size, size, x, y, touchable = true)
        runCatching { wm.addView(v, params) }.onFailure { return }
        bubble = v; lp = params; shownPkg = p
        main.postDelayed(dim, 2500)

        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        v.setOnTouchListener { _, e ->
            val l = lp ?: return@setOnTouchListener false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = l.x; startY = l.y; moved = false
                    main.removeCallbacks(dim)
                    v.animate().alpha(1f).scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!moved && hypot(dx, dy) > 10 * d) { moved = true; showTrash(s) }
                    if (moved) {
                        l.x = (startX + dx).toInt(); l.y = (startY + dy).toInt()
                        runCatching { wm.updateViewLayout(v, l) }
                        val near = overTrash(s, e.rawX, e.rawY)
                        trash?.animate()?.scaleX(if (near) 1.25f else 1f)?.scaleY(if (near) 1.25f else 1f)?.setDuration(100)?.start()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    if (!moved) {
                        if (e.actionMasked == MotionEvent.ACTION_UP) open(s, p)
                    } else if (overTrash(s, e.rawX, e.rawY)) {
                        hideTrash()
                        Actions.toast(s, "הבועה הוסתרה. אפשר להחזיר אותה בהגדרות של קיצורים")
                        setPkg(s, null)
                        return@setOnTouchListener true
                    } else {
                        hideTrash()
                        stay(s, v, l, size)
                    }
                    main.postDelayed(dim, 2500)
                }
            }
            true
        }
    }

    /** נשארת בדיוק איפה שעזבת (רק לא יוצאת מהמסך), וזוכרת את המקום */
    private fun stay(s: Context, v: View, l: WindowManager.LayoutParams, size: Int) {
        val dm = s.resources.displayMetrics
        l.x = l.x.coerceIn(0, dm.widthPixels - size)
        l.y = l.y.coerceIn(0, dm.heightPixels - size)
        runCatching { NotchOverlay.wm?.updateViewLayout(v, l) }
        sp(s).edit().putInt("x", l.x).putInt("y", l.y).apply()
    }

    private fun open(s: Context, p: String) {
        val i = s.packageManager.getLaunchIntentForPackage(p) ?: return
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        runCatching { s.startActivity(i) }
    }

    private fun showTrash(s: Context) {
        if (trash != null) return
        val wm = NotchOverlay.wm ?: return
        val d = s.resources.displayMetrics.density
        val dm = s.resources.displayMetrics
        val sz = (56 * d).toInt()
        val t = TextView(s).apply {
            text = "✕"; textSize = 22f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(220, 255, 77, 94)) }
            alpha = 0f
        }
        val l = NotchOverlay.params(sz, sz, (dm.widthPixels - sz) / 2, dm.heightPixels - sz - (90 * d).toInt(), touchable = false)
        runCatching { wm.addView(t, l) }.onFailure { return }
        t.animate().alpha(1f).setDuration(150).start()
        trash = t
    }

    private fun hideTrash() {
        trash?.let { runCatching { NotchOverlay.wm?.removeView(it) } }
        trash = null
    }

    private fun overTrash(s: Context, rx: Float, ry: Float): Boolean {
        val dm = s.resources.displayMetrics
        val d = dm.density
        val cx = dm.widthPixels / 2f
        val cy = dm.heightPixels - 90 * d - 28 * d
        return abs(rx - cx) < 60 * d && abs(ry - cy) < 60 * d
    }
}
