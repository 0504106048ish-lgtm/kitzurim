package com.kitzurim.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.concurrent.thread
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * הדף "ערכות נושא": ווידג'טים, התראות מעוצבות, מסך הנעילה, אנימציות, טפטים, הגדרות מהירות ומקלדת.
 * כל תכונה מתג נפרד, וכולן כבויות עד שמדליקים.
 */
@Composable
fun ThemesPage(onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val serviceOn = AutoSend.allowed(ctx)
    val listenerOn = Driving.listenerAllowed(ctx)
    var busy by remember { mutableStateOf<String?>(null) }

    fun flip(key: String, v: Boolean) {
        ThemePrefs.setBool(ctx, key, v)
        runCatching { ThemeFx.refresh() }
        runCatching { DepthClock.refresh() }
        onChanged()
    }

    val permsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        Weather.refresh(ctx, force = true) { WeatherWidget.refresh(ctx) }
        onChanged()
    }
    fun ask(vararg perms: String) {
        val missing = perms.filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permsLauncher.launch(missing.toTypedArray())
    }

    // תמונה לטפט / לשעון מאחורי הדמות
    var pickFor by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        val target = pickFor
        pickFor = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        val main = Handler(Looper.getMainLooper())
        if (target == "glasswall") {
            busy = "מכין את הזכוכית…"
            thread {
                val ok = runCatching { GlassBubble.setPicked(ctx, uri) }.getOrDefault(false)
                main.post {
                    busy = null
                    Actions.toast(ctx, if (ok) "✓ הזכוכית תראה את התמונה הזו" else "לא הצלחתי לפתוח את התמונה")
                    if (ok) GlassWidgets.refreshAll(ctx)
                    onChanged()
                }
            }
        } else if (target == "wp") {
            busy = "מכין את הטפט…"
            thread {
                val ok = runCatching { Wallpapers.setImage(ctx, uri) }.getOrDefault(false)
                main.post {
                    busy = null
                    if (ok) {
                        Actions.toast(ctx, "✓ התמונה נשמרה")
                        if (!Wallpapers.isActive(ctx)) Wallpapers.apply(ctx)
                    } else {
                        Actions.toast(ctx, "לא הצלחתי לפתוח את התמונה")
                    }
                    onChanged()
                }
            }
        } else {
            busy = "מוצא את הדמות בתמונה…"
            DepthClock.prepare(ctx, uri) { ok, msg ->
                busy = null
                Actions.toast(ctx, msg)
                if (ok) flip(ThemePrefs.DEPTH_CLOCK, true) else onChanged()
            }
        }
    }
    fun pickImage(target: String) {
        pickFor = target
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    // ---------- הסבר והרשאות ----------
    if (!serviceOn || !listenerOn) Section {
        Text("כדי שהעיצובים יופיעו על המסך צריך:", fontWeight = FontWeight.Bold)
        if (!serviceOn) Text("• את \"קיצורים\" בנגישות", color = scheme.onSurfaceVariant, fontSize = 13.sp)
        if (!listenerOn) Text("• גישה להתראות", color = scheme.onSurfaceVariant, fontSize = 13.sp)
        TextButton(onClick = { ctx.startActivity(Intent(ctx, PermissionsActivity::class.java)) }) { Text("להפעיל ←") }
    }
    busy?.let { b ->
        Section { Text("⏳ $b", color = Neon.GreenSoft) }
    }

    // ---------- צבע ----------
    Section {
        Title("🎨 צבע הנושא")
        Hint("הצבע של ההתראות, פס הנעילה, האנימציות וההגדרות המהירות.")
        val colors = listOf(
            0xFF2AD49A, 0xFF4C8DF6, 0xFFB18CFF, 0xFFFF6FAE, 0xFFFF7A59, 0xFFFFB84D, 0xFF38C6E8, 0xFFFFFFFF,
        ).map { it.toInt() }
        var cur by remember { mutableIntStateOf(ThemePrefs.accent(ctx)) }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            colors.forEach { c ->
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(Color(c))
                        .border(if (c == cur) 3.dp else 0.dp, Color.White, CircleShape)
                        .clickable { ThemePrefs.setInt(ctx, ThemePrefs.ACCENT, c); cur = c; runCatching { ThemeFx.refresh() } },
                )
            }
        }
    }

    // ---------- ווידג'טים ----------
    Section {
        Title("🧩 ווידג׳טים")
        Hint("מוסיפים למסך הבית. מזג האוויר משתנה ביום, בלילה ובגשם (לפי המיקום, מ-Open-Meteo).")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🌤️ מזג אוויר", Modifier.weight(1f))
            TextButton(onClick = {
                if (!Weather.hasLocation(ctx)) ask(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
                Weather.refresh(ctx, force = true)
                if (!WeatherWidget.pin(ctx)) Actions.toast(ctx, "מוסיפים מרשימת הווידג׳טים של מסך הבית")
            }) { Text("להוסיף") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🔔 כמה התראות בכל אפליקציה", Modifier.weight(1f))
            TextButton(onClick = {
                if (!BadgesWidget.pin(ctx)) Actions.toast(ctx, "מוסיפים מרשימת הווידג׳טים של מסך הבית")
            }) { Text("להוסיף") }
        }
        Text("💧 זכוכית נוזלית", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
        Line("🫧 בועה שמגדילה בצדדים (הטפט מאחורי הווידג׳ט)", GlassBubble.on(ctx)) {
            ThemePrefs.setBool(ctx, ThemePrefs.GLASS_BUBBLE, it)
            GlassWidgets.refreshAll(ctx)
            onChanged()
        }
        if (GlassBubble.on(ctx)) {
            Hint(
                (if (GlassBubble.hasPicked(ctx)) "הזכוכית מראה את התמונה שבחרת. "
                else if (GlassBubble.canSeeWallpaper(ctx)) "הזכוכית מראה את הטפט של הטלפון. "
                else "אנדרואיד לא נותן לקרוא את הטפט: צריך לבחור את אותה תמונה שבטפט. ") +
                    "אחרי שמוסיפים ווידג׳ט: נגיעה אחת בו, והזכוכית מסתדרת לפי המקום שלו (גם אחרי שמזיזים אותו)."
            )
            TextButton(onClick = { pickImage("glasswall") }) { Text("🖼️ לבחור את תמונת הטפט") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🕐 שעון חי עם שניות ותאריך", Modifier.weight(1f))
            TextButton(onClick = {
                if (!GlassWidgets.pin(ctx, GlassClockWidget::class.java)) Actions.toast(ctx, "מוסיפים מרשימת הווידג׳טים של מסך הבית")
            }) { Text("להוסיף") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🔋 סוללה", Modifier.weight(1f))
            TextButton(onClick = {
                if (!GlassWidgets.pin(ctx, GlassBatteryWidget::class.java)) Actions.toast(ctx, "מוסיפים מרשימת הווידג׳טים של מסך הבית")
            }) { Text("להוסיף") }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("🎵 נגן עם כפתורים", Modifier.weight(1f))
            TextButton(onClick = {
                if (!GlassWidgets.pin(ctx, GlassMusicWidget::class.java)) Actions.toast(ctx, "מוסיפים מרשימת הווידג׳טים של מסך הבית")
            }) { Text("להוסיף") }
        }
    }

    // ---------- התראות ----------
    Section {
        Title("💬 התראות מעוצבות")
        Hint("כרטיס זכוכית למעלה כשמגיעה הודעה, במקום הגלולה שסביב המצלמה. ההתראה הרגילה של הטלפון נשארת.")
        Line("כרטיס זכוכית", ThemePrefs.bool(ctx, ThemePrefs.GLASS_NOTIF), demo = "glass") { flip(ThemePrefs.GLASS_NOTIF, it) }
        if (ThemePrefs.bool(ctx, ThemePrefs.GLASS_NOTIF)) {
            Line("🙈 להסתיר את התוכן עד שנוגעים", ThemePrefs.bool(ctx, ThemePrefs.GLASS_PRIVATE)) { flip(ThemePrefs.GLASS_PRIVATE, it) }
            Line("✨ קצוות מסך זוהרים", ThemePrefs.bool(ctx, ThemePrefs.GLASS_EDGE), demo = "edge") { flip(ThemePrefs.GLASS_EDGE, it) }
        }
    }

    // ---------- מסך הנעילה ----------
    Section {
        Title("🔒 מסך הנעילה")
        Line("פס חי: מוזיקה, מזג אוויר, יומן, צעדים", ThemePrefs.bool(ctx, ThemePrefs.LOCK_BAR), demo = "lockbar") {
            flip(ThemePrefs.LOCK_BAR, it)
            if (it) {
                val perms = mutableListOf(Manifest.permission.READ_CALENDAR, Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= 29) perms += Manifest.permission.ACTIVITY_RECOGNITION
                ask(*perms.toTypedArray())
                Weather.refresh(ctx)
            }
        }
        val depthReady = remember(busy) { DepthClock.ready(ctx) }
        Line("🕐 שעון מאחורי הדמות", ThemePrefs.bool(ctx, ThemePrefs.DEPTH_CLOCK), demo = if (depthReady) "depth" else null) {
            if (it && !depthReady) pickImage("depth") else flip(ThemePrefs.DEPTH_CLOCK, it)
        }
        Hint("בוחרים תמונה עם אדם או חפץ. היא נהיית הרקע של מסך הנעילה, והשעון מצויר מאחורי הדמות. הפעם הראשונה מורידה כלי קטן של גוגל.")
        TextButton(onClick = { pickImage("depth") }) { Text(if (depthReady) "להחליף תמונה" else "לבחור תמונה") }
    }

    // ---------- אנימציות ----------
    Section {
        Title("✨ אנימציות")
        Line("כשפותחים את הטלפון", ThemePrefs.bool(ctx, ThemePrefs.ANIM_UNLOCK), demo = "unlock") { flip(ThemePrefs.ANIM_UNLOCK, it) }
        if (ThemePrefs.bool(ctx, ThemePrefs.ANIM_UNLOCK)) {
            Chips(listOf("🌊 גל", "⬆️ סמלים עולים", "⭕ טבעת"), ThemePrefs.int(ctx, ThemePrefs.ANIM_UNLOCK_STYLE, 0)) {
                ThemePrefs.setInt(ctx, ThemePrefs.ANIM_UNLOCK_STYLE, it)
            }
        }
        Line("👆 סביב חיישן טביעת האצבע", ThemePrefs.bool(ctx, ThemePrefs.ANIM_FINGER), demo = "finger") { flip(ThemePrefs.ANIM_FINGER, it) }
        if (ThemePrefs.bool(ctx, ThemePrefs.ANIM_FINGER)) {
            Hint("מזיזים עד שהעיגול יושב על החיישן (▶ מראה איפה).")
            var y by remember { mutableFloatStateOf(ThemePrefs.float(ctx, ThemePrefs.FINGER_Y, 0.84f)) }
            Slider(
                value = y,
                onValueChange = { y = it; ThemePrefs.setFloat(ctx, ThemePrefs.FINGER_Y, it) },
                onValueChangeFinished = { runCatching { ThemeFx.demo("finger") } },
                valueRange = 0.6f..0.97f,
            )
        }
        Line("📱 כשאפליקציה נפתחת", ThemePrefs.bool(ctx, ThemePrefs.ANIM_APP), demo = "app") { flip(ThemePrefs.ANIM_APP, it) }
    }

    // ---------- טפט ----------
    Section {
        Title("🖼️ טפט חי")
        Hint("תמונה משלך שזזה כשמטים את הטלפון, או שהצבע שלה משתנה לפי השעה ומזג האוויר.")
        Chips(listOf("📐 זז בהטיה", "🕐 לפי השעה"), Wallpapers.mode(ctx)) {
            Wallpapers.setMode(ctx, it)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                if (Wallpapers.isActive(ctx)) "✓ הטפט פעיל" else if (Wallpapers.hasImage(ctx)) "יש תמונה, הטפט עוד לא הופעל" else "עוד לא נבחרה תמונה",
                Modifier.weight(1f),
                color = scheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
            TextButton(onClick = { pickImage("wp") }) { Text("לבחור תמונה") }
        }
        if (!Wallpapers.isActive(ctx)) TextButton(onClick = { Wallpapers.apply(ctx) }) { Text("להפעיל את הטפט ←") }
    }

    // ---------- הגדרות מהירות ----------
    Section {
        Title("⚡ הגדרות מהירות")
        Hint("כשמורידים את מרכז הבקרה מלמעלה: אפקט חי סביב כל כפתור, מחוון ונגן, בצורה שלו. הכפתורים מזוהים לבד (בלי צילום מסך) וממשיכים לעבוד כרגיל.")
        Line("אפקט חי לכפתורים", ThemePrefs.bool(ctx, ThemePrefs.QS_THEME), demo = "qs") { flip(ThemePrefs.QS_THEME, it) }
        if (ThemePrefs.bool(ctx, ThemePrefs.QS_THEME)) {
            Chips(QsTheme.styles, ThemePrefs.int(ctx, ThemePrefs.QS_STYLE, 0)) {
                ThemePrefs.setInt(ctx, ThemePrefs.QS_STYLE, it); runCatching { ThemeFx.refresh() }
            }
            Line("🌈 צבעי קשת (במקום צבע הנושא)", ThemePrefs.bool(ctx, ThemePrefs.QS_RAINBOW)) { flip(ThemePrefs.QS_RAINBOW, it) }
            QsSlider("עוצמה", ThemePrefs.QS_INTENSITY, 0.7f, 0.15f..1f)
            QsSlider("מהירות", ThemePrefs.QS_SPEED, 1f, 0.3f..2.5f)
            Line("🌌 אור שזז ברקע", ThemePrefs.bool(ctx, ThemePrefs.QS_MOTION)) { flip(ThemePrefs.QS_MOTION, it) }
            Hint("אם כפתור לא קיבל אפקט: ב\"מה קרה היום\" כתוב מה נמצא בפאנל.")
        }
        // הפאנל האמיתי דרך QuickStar (Good Lock של סמסונג), בצבעים ובסגנון שבחרת
        Text("🎨 הפאנל האמיתי (QuickStar)", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.padding(top = 10.dp))
        Hint(if (QsStar.installed(ctx)) "קיצורים מכינה תמונות בסגנון ובצבע שבחרת, נכנסת לעריכת הפאנל ולוחצת בשבילך: לוח הכפתורים, הבהירות, הנגן ועוצמת הקול מקבלים את התמונות. בלי לגעת במסך עד שזה נגמר. מה שקרה נכתב ב\"מה קרה היום\"."
             else "צריך את QuickStar (אפליקציה חינמית של סמסונג בתוך Good Lock). לחיצה פותחת את החנות. אחרי ההתקנה: לפתוח את QuickStar ולהדליק אותו.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                val err = QsStar.start(ctx)
                if (err != null) Actions.toast(ctx, err)
            }) { Text(if (QsStar.installed(ctx)) "✨ להחיל על הפאנל" else "⬇️ להתקין QuickStar") }
            TextButton(onClick = {
                val n = QsStar.saveAll(ctx)
                Actions.toast(ctx, if (n > 0) "נשמרו $n תמונות בגלריה (תיקייה Kitzurim)" else "לא הצלחתי לשמור")
            }) { Text("🖼️ לשמור את התמונות בגלריה") }
        }
    }

    // ---------- מקלדת ----------
    KeyboardSection(onChanged)
}

@Composable
private fun KeyboardSection(onChanged: () -> Unit) {
    val ctx = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    Section {
        Title("⌨️ מקלדת")
        Hint("עברית ואנגלית, ${KitzKeyboard.themes.size} עיצובים, אנימציה בפתיחה, תרגום בטלפון עצמו, לוח הדבקה עם צילומי מסך, והצעות שלומדות את המילים שלך.")
        val on = KitzKeyboard.enabled(ctx)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (on) "✓ המקלדת מופעלת" else "המקלדת עוד לא מופעלת", Modifier.weight(1f), color = scheme.onSurfaceVariant, fontSize = 13.sp)
            if (!on) TextButton(onClick = { KitzKeyboard.openSettings(ctx) }) { Text("להפעיל") }
            else TextButton(onClick = { KitzKeyboard.pick(ctx) }) { Text("לבחור מקלדת") }
        }
        // דוגמה: המקלדת בעיצוב שבחרת, עם אנימציית הפתיחה (נגיעה = שוב)
        // הבחירה נשמרת כאן, בלי לבנות את כל הדף מחדש (אחרת הרשימות קופצות להתחלה)
        var cur by remember { mutableIntStateOf(KitzKeyboard.theme(ctx)) }
        var animIdx by remember { mutableIntStateOf(KitzKeyboard.anim(ctx)) }
        var replay by remember { mutableIntStateOf(0) }
        val shown = remember(cur) { KitzKeyboard.current(ctx) }
        KeyboardPreview(shown, animIdx, replay) { replay++ }
        var tryText by remember { mutableStateOf("") }
        OutlinedTextField(
            value = tryText,
            onValueChange = { tryText = it },
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            placeholder = { Text("✍️ לנסות את המקלדת כאן") },
            singleLine = true,
        )
        Text("עיצוב", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KitzKeyboard.themes.forEachIndexed { i, t ->
                Column(
                    Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .border(if (i == cur) 2.dp else 0.dp, Neon.GreenSoft, RoundedCornerShape(12.dp))
                        .clickable { KitzKeyboard.setTheme(ctx, i); cur = i }
                        .padding(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier
                            .size(width = 56.dp, height = 38.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(Brush.verticalGradient(listOf(Color(t.bgTop), Color(t.bgBottom)))),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(width = 34.dp, height = 14.dp).clip(RoundedCornerShape(4.dp)).background(Color(t.key)))
                    }
                    Text(t.name, fontSize = 10.sp, maxLines = 1, color = scheme.onSurfaceVariant)
                }
            }
        }
        Text("אנימציה בפתיחה", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
        Chips(KitzKeyboard.anims, animIdx) { KitzKeyboard.setAnim(ctx, it); animIdx = it }
    }
}

/** מקלדת לדוגמה בצבעים של העיצוב, ואנימציית הפתיחה שנבחרה (שורה אחרי שורה) */
@Composable
private fun KeyboardPreview(t: KbTheme, anim: Int, replay: Int, onTap: () -> Unit) {
    val rows = listOf("קראטוןםפ", "שדגכעיחלךף", "זסבהנמצתץ")
    val prog = remember { List(4) { androidx.compose.animation.core.Animatable(0f) } }
    LaunchedEffect(anim, replay, t) {
        prog.forEach { it.snapTo(0f) }
        prog.forEachIndexed { i, a ->
            launch {
                val wait = if (anim == 3) kotlin.math.abs(i - 1.5f) * 70 else i * 70f
                delay(wait.toLong())
                a.animateTo(
                    1f,
                    if (anim == 2) androidx.compose.animation.core.spring(dampingRatio = 0.45f, stiffness = 300f)
                    else androidx.compose.animation.core.tween(if (anim == 9) 120 else 380),
                )
            }
        }
    }
    val dp = LocalContext.current.resources.displayMetrics.density
    fun Modifier.rowAnim(i: Int) = graphicsLayer {
        val p = prog[i].value
        alpha = if (anim == 9) (if (p > 0.5f) 1f else 0f) else p.coerceIn(0f, 1f)
        when (anim) {
            0 -> translationY = (1f - p) * 26 * dp
            2, 3 -> { scaleX = 0.6f + 0.4f * p; scaleY = 0.6f + 0.4f * p }
            4 -> translationX = (1f - p) * 120 * dp
            5 -> translationY = -(1f - p) * 60 * dp
            6 -> { rotationZ = (1f - p) * 25f; scaleX = p; scaleY = p }
            7 -> rotationX = (1f - p) * 90f
            8 -> { scaleX = 1f + (1f - p) * 0.08f; scaleY = 1f + (1f - p) * 0.08f }
            else -> {}
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(Brush.verticalGradient(listOf(Color(t.bgTop), Color(t.bgBottom))))
            .clickable { onTap() }
            .padding(6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        rows.forEachIndexed { i, r ->
            Row(Modifier.fillMaxWidth().rowAnim(i), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (i == 2) Key("⇧", 1.4f, t.special, t.keyText)
                r.forEach { ch -> Key(ch.toString(), 1f, t.key, t.keyText) }
                if (i == 2) Key("⌫", 1.4f, t.special, t.keyText)
            }
        }
        Row(Modifier.fillMaxWidth().rowAnim(3), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Key("123", 1.5f, t.special, t.keyText)
            Key("🌐", 1f, t.special, t.keyText)
            Key("רווח", 5f, t.key, t.keyText)
            Key("↵", 1.5f, t.accent, 0xFF0B0E14.toInt())
        }
    }
    Text("נגיעה בדוגמה מראה שוב את האנימציה", fontSize = 11.sp, color = Neon.Muted)
}

/** מקש במקלדת לדוגמה */
@Composable
private fun RowScope.Key(label: String, w: Float, bg: Int, fg: Int) {
    Box(
        Modifier.weight(w).height(30.dp).clip(RoundedCornerShape(6.dp)).background(Color(bg)),
        contentAlignment = Alignment.Center,
    ) { Text(label, color = Color(fg), fontSize = 13.sp, maxLines = 1) }
}

// =====================================================================
//  רכיבים קטנים של הדף
// =====================================================================

@Composable
private fun Section(content: @Composable () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFF181C25))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) { content() }
}

@Composable
private fun Title(text: String) {
    Text(text, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Neon.GreenSoft)
}

@Composable
private fun Hint(text: String) {
    Text(text, fontSize = 13.sp, color = Neon.Muted)
}

/** מתג, ולידו ▶ שמראה עכשיו על המסך איך זה נראה */
@Composable
private fun Line(text: String, checked: Boolean, demo: String? = null, onChange: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, Modifier.weight(1f))
        if (demo != null) {
            Text(
                "▶",
                Modifier
                    .padding(end = 6.dp)
                    .clip(CircleShape)
                    .background(Neon.Green.copy(alpha = 0.14f))
                    .clickable {
                        val ok = runCatching {
                            if (demo == "depth") DepthClock.demo() else ThemeFx.demo(demo)
                        }.getOrDefault(false)
                        if (!ok) Actions.toast(ctx, "קודם צריך להדליק את קיצורים בנגישות")
                    }
                    .padding(horizontal = 11.dp, vertical = 6.dp),
                color = Neon.GreenSoft,
                fontSize = 13.sp,
            )
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** מחוון של הגדרות מהירות: נשמר תוך כדי הזזה, והאפקט מתעדכן כשעוזבים */
@Composable
private fun QsSlider(label: String, key: String, def: Float, range: ClosedFloatingPointRange<Float>) {
    val ctx = LocalContext.current
    var v by remember { mutableFloatStateOf(ThemePrefs.float(ctx, key, def)) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(0.6f), fontSize = 14.sp)
        Slider(
            value = v,
            onValueChange = { v = it; ThemePrefs.setFloat(ctx, key, it) },
            onValueChangeFinished = { runCatching { ThemeFx.refresh() } },
            valueRange = range,
            modifier = Modifier.weight(1.6f),
        )
    }
}

/** בחירה אחת מכמה (כפתורים קטנים בשורה שגוללת) */
@Composable
private fun Chips(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    // הבחירה מסומנת מיד, והרשימה נשארת איפה שגללת
    var sel by remember { mutableIntStateOf(selected) }
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEachIndexed { i, l ->
            val on = i == sel
            Text(
                l,
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (on) Neon.Green.copy(alpha = 0.22f) else Neon.Tile)
                    .border(1.dp, if (on) Neon.Green else Neon.Line, RoundedCornerShape(50))
                    .clickable { sel = i; onPick(i) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                color = if (on) Neon.GreenSoft else Neon.Text,
                fontSize = 13.sp,
            )
        }
    }
}
