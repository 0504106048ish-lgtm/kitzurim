package com.kitzurim.app

import android.content.Context

/**
 * ההגדרות של "ערכות נושא": כל תכונה מתג משלה, וכולן כבויות עד שמדליקים.
 * צבע הנושא משותף לכולן (הודעות מעוצבות, פס הנעילה, הגדרות מהירות, מקלדת).
 */
object ThemePrefs {
    private fun sp(c: Context) = c.getSharedPreferences("kitzurim_themes", Context.MODE_PRIVATE)

    fun bool(c: Context, key: String, def: Boolean = false) = sp(c).getBoolean(key, def)
    fun setBool(c: Context, key: String, v: Boolean) = sp(c).edit().putBoolean(key, v).apply()
    fun int(c: Context, key: String, def: Int) = sp(c).getInt(key, def)
    fun setInt(c: Context, key: String, v: Int) = sp(c).edit().putInt(key, v).apply()
    fun float(c: Context, key: String, def: Float) = sp(c).getFloat(key, def)
    fun setFloat(c: Context, key: String, v: Float) = sp(c).edit().putFloat(key, v).apply()
    fun str(c: Context, key: String): String? = sp(c).getString(key, null)
    fun setStr(c: Context, key: String, v: String?) = sp(c).edit().putString(key, v).apply()

    // ---- המפתחות ----
    /** צבע הנושא (ARGB) */
    const val ACCENT = "accent"
    /** כרטיסי התראות מעוצבים (זכוכית) */
    const val GLASS_NOTIF = "glass_notif"
    /** בכרטיס: להסתיר את תוכן ההודעה עד שנוגעים */
    const val GLASS_PRIVATE = "glass_private"
    /** בכרטיס: קצוות מסך זוהרים כשמגיעה הודעה */
    const val GLASS_EDGE = "glass_edge"
    /** ווידג׳טי הזכוכית: הטפט שמאחוריהם עם בועה שמגדילה בצדדים */
    const val GLASS_BUBBLE = "glass_bubble"
    /** פס חי במסך הנעילה */
    const val LOCK_BAR = "lock_bar"
    /** אנימציה כשפותחים את הטלפון */
    const val ANIM_UNLOCK = "anim_unlock"
    /** סגנון אנימציית הפתיחה: 0 גל, 1 סמלים עולים, 2 טבעת */
    const val ANIM_UNLOCK_STYLE = "anim_unlock_style"
    /** אנימציה סביב חיישן טביעת האצבע במסך הנעילה */
    const val ANIM_FINGER = "anim_finger"
    /** מיקום החיישן: אחוז מגובה המסך (0..1) */
    const val FINGER_Y = "finger_y"
    /** אנימציה כשאפליקציה נפתחת */
    const val ANIM_APP = "anim_app"
    /** עיצוב ההגדרות המהירות */
    const val QS_THEME = "qs_theme"
    /** תנועה חיה ברקע ההגדרות המהירות */
    const val QS_MOTION = "qs_motion"
    /** האפקט בהגדרות המהירות (QsTheme.styles) */
    const val QS_STYLE = "qs_style"
    /** עוצמת האפקט 0.15..1 */
    const val QS_INTENSITY = "qs_intensity"
    /** מהירות האפקט 0.3..2.5 */
    const val QS_SPEED = "qs_speed"
    /** צבעי קשת במקום צבע הנושא */
    const val QS_RAINBOW = "qs_rainbow"
    /** שעון מאחורי הדמות במסך הנעילה */
    const val DEPTH_CLOCK = "depth_clock"

    const val DEFAULT_ACCENT = 0xFF2AD49A.toInt()
    fun accent(c: Context) = int(c, ACCENT, DEFAULT_ACCENT)
}
