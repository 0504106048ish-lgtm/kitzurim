package com.kitzurim.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.provider.Settings
import android.view.inputmethod.InputMethodManager

/** ערכת צבעים של המקלדת */
data class KbTheme(
    val name: String,
    val bgTop: Int,
    val bgBottom: Int,
    val key: Int,
    val keyText: Int,
    val accent: Int,
    /** מקשי פעולה (מחיקה, רווח, אנטר...) */
    val special: Int,
)

/** המקלדת של קיצורים: ערכות נושא, אנימציות פתיחה, והאם היא מופעלת בטלפון */
object KitzKeyboard {
    private const val KEY_THEME = "kb_theme"
    private const val KEY_ANIM = "kb_anim"

    private fun hsv(h: Float, s: Float, v: Float) = Color.HSVToColor(floatArrayOf(((h % 360f) + 360f) % 360f, s.coerceIn(0f, 1f), v.coerceIn(0f, 1f)))

    /** 30 גוונים; s = רוויה (0 = אפור) */
    private val hues = listOf(
        Triple("אדום", 0f, 0.8f), Triple("אלמוג", 12f, 0.65f), Triple("כתום", 25f, 0.85f), Triple("שקיעה", 18f, 0.75f),
        Triple("ענבר", 38f, 0.85f), Triple("זהב", 46f, 0.75f), Triple("לימון", 56f, 0.8f), Triple("ליים", 80f, 0.75f),
        Triple("ירוק", 120f, 0.7f), Triple("יער", 140f, 0.6f), Triple("אזמרגד", 150f, 0.75f), Triple("מנטה", 160f, 0.55f),
        Triple("טורקיז", 175f, 0.75f), Triple("אוקיינוס", 190f, 0.8f), Triple("תכלת", 198f, 0.6f), Triple("שמיים", 205f, 0.7f),
        Triple("כחול", 218f, 0.8f), Triple("ים עמוק", 228f, 0.75f), Triple("אינדיגו", 245f, 0.7f), Triple("סגול", 268f, 0.7f),
        Triple("לילך", 280f, 0.45f), Triple("שזיף", 295f, 0.6f), Triple("פוקסיה", 310f, 0.8f), Triple("ורוד", 330f, 0.55f),
        Triple("פטל", 345f, 0.75f), Triple("קפה", 28f, 0.45f), Triple("שוקולד", 20f, 0.55f), Triple("חול", 40f, 0.3f),
        Triple("גרפיט", 220f, 0.08f), Triple("פנינה", 260f, 0.05f),
    )

    /** 89 ערכות: "קיצורים" ועוד 88 (כל גוון בכהה, בהיר וניאון) */
    val themes: List<KbTheme> = buildList {
        add(
            KbTheme(
                "קיצורים", 0xFF10141C.toInt(), 0xFF0B0E14.toInt(), 0xFF1C2230.toInt(), 0xFFE8EDF5.toInt(),
                0xFF2AD49A.toInt(), 0xFF141A26.toInt(),
            ),
        )
        for ((name, h, s) in hues) {
            // כהה
            add(
                KbTheme(
                    "$name כהה", hsv(h, s * 0.55f, 0.20f), hsv(h, s * 0.6f, 0.10f), hsv(h, s * 0.45f, 0.28f),
                    0xFFF2F4F8.toInt(), hsv(h, s, 0.95f), hsv(h, s * 0.5f, 0.18f),
                ),
            )
            // בהיר
            add(
                KbTheme(
                    "$name בהיר", hsv(h, s * 0.18f, 0.97f), hsv(h, s * 0.28f, 0.90f), 0xFFFFFFFF.toInt(),
                    hsv(h, s * 0.5f, 0.18f), hsv(h, s, 0.75f), hsv(h, s * 0.22f, 0.86f),
                ),
            )
            // ניאון
            add(
                KbTheme(
                    "$name ניאון", 0xFF050608.toInt(), 0xFF000000.toInt(), hsv(h, s * 0.4f, 0.10f),
                    hsv(h, s * 0.7f, 1f), hsv(h, s, 1f), hsv(h, s * 0.3f, 0.07f),
                ),
            )
        }
    }.take(89)

    /** 10 אנימציות פתיחה */
    val anims: List<String> = listOf(
        "עולים שורה אחרי שורה",
        "הופעה רכה",
        "קפיצה",
        "גל מהמרכז",
        "החלקה מהצד",
        "נפילה מלמעלה",
        "ספירלה",
        "היפוך",
        "זוהר עובר",
        "מכונת כתיבה",
    )

    fun theme(c: Context): Int = ThemePrefs.int(c, KEY_THEME, 0).coerceIn(0, themes.size - 1)
    fun setTheme(c: Context, i: Int) = ThemePrefs.setInt(c, KEY_THEME, i.coerceIn(0, themes.size - 1))
    fun anim(c: Context): Int = ThemePrefs.int(c, KEY_ANIM, 0).coerceIn(0, anims.size - 1)
    fun setAnim(c: Context, i: Int) = ThemePrefs.setInt(c, KEY_ANIM, i.coerceIn(0, anims.size - 1))

    /** הערכה הנוכחית. בערכה "קיצורים" הצבע המודגש הוא צבע הנושא */
    fun current(c: Context): KbTheme {
        val i = theme(c)
        val t = themes[i]
        return if (i == 0) t.copy(accent = ThemePrefs.accent(c)) else t
    }

    private fun ids(c: Context): List<String> {
        val cn = ComponentName(c, KitzKeyboardService::class.java)
        return listOf(cn.flattenToShortString(), cn.flattenToString())
    }

    /** המקלדת מופעלת בהגדרות הטלפון (ברשימת המקלדות) */
    fun enabled(c: Context): Boolean = runCatching {
        // מאנדרואיד 14 אסור לקרוא את רשימת המקלדות מההגדרות; שואלים את מנהל המקלדות
        val imm = c.getSystemService(InputMethodManager::class.java) ?: return@runCatching false
        imm.enabledInputMethodList.any { it.packageName == c.packageName }
    }.getOrDefault(false)

    /** המקלדת היא זו שנבחרה עכשיו */
    fun active(c: Context): Boolean = runCatching {
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            c.getSystemService(InputMethodManager::class.java)?.currentInputMethodInfo?.packageName == c.packageName
        } else {
            val cur = Settings.Secure.getString(c.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            cur != null && ids(c).any { it.equals(cur, ignoreCase = true) }
        }
    }.getOrDefault(false)

    /** פותח את רשימת המקלדות בהגדרות, כדי להדליק את המקלדת של קיצורים */
    fun openSettings(c: Context) {
        runCatching {
            c.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /** החלון של בחירת מקלדת */
    fun pick(c: Context) {
        runCatching { c.getSystemService(InputMethodManager::class.java)?.showInputMethodPicker() }
    }
}
