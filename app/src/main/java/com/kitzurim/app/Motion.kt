package com.kitzurim.app

import android.app.Activity
import android.app.ActivityOptions
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.MotionEvent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** איפה נגעו לאחרונה במסך: משם דף או מסך חדש נפתח */
object TapSpot {
    private var x = 0f
    private var y = 0f

    fun note(e: MotionEvent) {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) { x = e.x; y = e.y }
    }

    /** המקום כחלק מגודל המסך (0 עד 1) */
    fun origin(ctx: Context): TransformOrigin {
        val v = (ctx as? Activity)?.window?.decorView
        if (v == null || v.width == 0 || v.height == 0) return TransformOrigin.Center
        return TransformOrigin((x / v.width).coerceIn(0f, 1f), (y / v.height).coerceIn(0f, 1f))
    }

    /** פותח מסך אחר של קיצורים בעיגול שגדל מהמקום שלחצו */
    fun open(ctx: Context, intent: Intent) {
        val v = (ctx as? Activity)?.window?.decorView
        val opts = v?.let { runCatching { ActivityOptions.makeClipRevealAnimation(it, x.toInt(), y.toInt(), 1, 1).toBundle() }.getOrNull() }
        ctx.startActivity(intent, opts)
    }
}

/** מעבר בין דפים: הדף נפתח מהמקום שלחצו (at), ובחזרה נסגר לתוכו */
fun pageMotion(forward: Boolean, at: TransformOrigin): ContentTransform {
    val ease = FastOutSlowInEasing
    return if (forward) ContentTransform(
        targetContentEnter = scaleIn(tween(340, easing = ease), initialScale = 0.3f, transformOrigin = at) + fadeIn(tween(170)),
        initialContentExit = scaleOut(tween(340, easing = ease), targetScale = 0.96f) + fadeOut(tween(260, delayMillis = 60)),
        targetContentZIndex = 1f,
    ) else ContentTransform(
        targetContentEnter = scaleIn(tween(300, easing = ease), initialScale = 0.96f) + fadeIn(tween(200)),
        initialContentExit = scaleOut(tween(300, easing = ease), targetScale = 0.3f, transformOrigin = at) + fadeOut(tween(220, delayMillis = 60)),
        targetContentZIndex = 0f,
    )
}

/** כמה הכפתור לחוץ (0 עד 1). גם בהקשה מהירה הוא נלחץ עד הסוף, ואז חוזר בקפיצה קטנה */
@Composable
fun pressAmount(src: MutableInteractionSource): State<Float> {
    val p = remember(src) { Animatable(0f) }
    LaunchedEffect(src) {
        var job: Job? = null
        src.interactions.collect { i ->
            when (i) {
                is PressInteraction.Press -> {
                    job?.cancel()
                    job = launch { p.animateTo(1f, tween(70)) }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> {
                    val down = job
                    job = launch {
                        down?.join()
                        p.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 500f))
                    }
                }
            }
        }
    }
    return p.asState()
}

/** האריח או הכפתור מתכווץ קצת כשלוחצים וקופץ בחזרה */
@Composable
fun Modifier.pressScale(src: MutableInteractionSource, by: Float = 0.08f): Modifier {
    val p = pressAmount(src)
    return graphicsLayer {
        val s = 1f - by * p.value
        scaleX = s
        scaleY = s
    }
}

/**
 * התנועה של המתגים. במסכי ההגדרות כל שינוי בונה את הדף מחדש, והמתג היה קופץ למצב החדש.
 * לכן המצב של ההחלקה נשמר כאן, והמתג החדש ממשיך מאיפה שהקודם היה
 */
private object SwitchMotion {
    class Slot(val a: Animatable<Float, AnimationVector1D>) { var at = 0L }

    private val slots = HashMap<String, Slot>()

    fun slot(id: String, checked: Boolean): Slot {
        val old = slots[id]
        if (old != null && SystemClock.uptimeMillis() - old.at < 1000) return old
        return Slot(Animatable(if (checked) 1f else 0f)).also { slots[id] = it }
    }
}

/** מתג שמחליק ונצבע בהדרגה, בהדלקה ובכיבוי. id: שם קבוע של המתג */
@Composable
fun SlideSwitch(id: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val slot = remember(id) { SwitchMotion.slot(id, checked) }
    LaunchedEffect(slot, checked) {
        slot.a.animateTo(if (checked) 1f else 0f, tween(280, easing = FastOutSlowInEasing))
    }
    val c = MaterialTheme.colorScheme
    Canvas(
        Modifier
            .minimumInteractiveComponentSize()
            .toggleable(
                value = checked,
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Switch,
                onValueChange = {
                    slot.at = SystemClock.uptimeMillis()
                    onCheckedChange(it)
                },
            )
            .size(52.dp, 32.dp),
    ) {
        val v = slot.a.value
        val r = CornerRadius(size.height / 2)
        drawRoundRect(lerp(c.surfaceContainerHighest, c.primary, v), cornerRadius = r)
        val line = 2.dp.toPx()
        drawRoundRect(
            lerp(c.outline, c.primary, v),
            topLeft = Offset(line / 2, line / 2),
            size = Size(size.width - line, size.height - line),
            cornerRadius = CornerRadius((size.height - line) / 2),
            style = Stroke(line),
        )
        // העיגול גדל כשדלוק, ונמתח קצת באמצע הדרך
        val h = (16 + 8 * v).dp.toPx()
        val w = h + 7.dp.toPx() * 4 * v * (1 - v)
        val from = size.height / 2
        val to = size.width - size.height / 2
        val along = from + (to - from) * v
        val x = if (layoutDirection == LayoutDirection.Rtl) size.width - along else along
        drawRoundRect(
            lerp(c.outline, c.onPrimary, v),
            topLeft = Offset(x - w / 2, (size.height - h) / 2),
            size = Size(w, h),
            cornerRadius = CornerRadius(h / 2),
        )
    }
}

// הכפתורים הרגילים של המסכים, עם לחיצה פנימה וקפיצה קטנה בחזרה
@Composable
fun PressButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val src = remember { MutableInteractionSource() }
    androidx.compose.material3.Button(onClick, modifier.pressScale(src, 0.06f), enabled, interactionSource = src, content = content)
}

@Composable
fun PressOutlinedButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val src = remember { MutableInteractionSource() }
    androidx.compose.material3.OutlinedButton(onClick, modifier.pressScale(src, 0.06f), enabled, interactionSource = src, content = content)
}

@Composable
fun PressTextButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable RowScope.() -> Unit) {
    val src = remember { MutableInteractionSource() }
    androidx.compose.material3.TextButton(onClick, modifier.pressScale(src, 0.06f), enabled, interactionSource = src, content = content)
}
