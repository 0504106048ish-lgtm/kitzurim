package com.kitzurim.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

/** מצב הסוללה ברגע הזה */
data class BatteryInfo(
    val percent: Int,
    val charging: Boolean,
    val full: Boolean,
    val plug: String,
    val currentMa: Int?,
    val tempC: Double?,
    val minutesToFull: Long?,
    /** אחוז עם שתי ספרות אחרי הנקודה (55.02), או null אם הטלפון לא מדווח כמה מטען יש */
    val precise: Double?,
)

object Battery {
    fun read(ctx: Context, sticky: Intent?): BatteryInfo {
        val i = sticky ?: ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val bm = ctx.getSystemService(BatteryManager::class.java)
        val level = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        // האחוז המדויק שהטלפון מדווח (כמו בשורת המצב)
        val percent = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
            ?: if (level >= 0 && scale > 0) (level * 100f / scale).roundToInt() else 0
        val status = i?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING
        val full = status == BatteryManager.BATTERY_STATUS_FULL
        val plug = when (i?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) {
            BatteryManager.BATTERY_PLUGGED_AC -> "מטען קיר"
            BatteryManager.BATTERY_PLUGGED_USB -> "USB"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "אלחוטי"
            else -> ""
        }
        // זרם: סמסונג מדווחת במיקרו־אמפר או במילי־אמפר, לפי הדגם
        val current = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
            ?.takeIf { it != Int.MIN_VALUE && it != 0 }
            ?.let { if (abs(it) > 20_000) it / 1000 else it }
        val temp = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.let { it / 10.0 }
        val toFull = if (Build.VERSION.SDK_INT >= 28 && charging) {
            bm?.computeChargeTimeRemaining()?.takeIf { it > 0 }?.let { it / 60_000 }
        } else {
            null
        }
        return BatteryInfo(percent, charging, full, plug, current, temp, toFull, precise(ctx, bm, percent))
    }

    /**
     * אחוז עם שתי ספרות: אנדרואיד נותן רק מספר שלם (55), אבל הסוללה מדווחת גם כמה מטען יש בה עכשיו.
     * לומדים מזה כמה מטען יש בסוללה מלאה (ממוצע שמתעדכן לאט), ומחלקים.
     * התוצאה נשארת תמיד בתוך האחוז השלם שהטלפון מראה (55.00 עד 55.99).
     */
    private fun precise(ctx: Context, bm: BatteryManager?, percent: Int): Double? {
        val counter = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
            ?.takeIf { it > 0 && it != Int.MIN_VALUE }?.toDouble() ?: return null
        if (percent <= 0) return null
        val sp = ctx.getSharedPreferences("kitzurim_battery", Context.MODE_PRIVATE)
        var full = sp.getFloat("full", 0f).toDouble()
        // לומדים רק באחוזים האמצעיים, שם המדידה הכי יציבה
        if (percent in 15..95) {
            // האחוז השלם הוא בממוצע חצי אחוז מתחת לאמת, אז מוסיפים 0.5
            val sample = counter * 100.0 / (percent + 0.5)
            full = if (full <= 0) sample else full * 0.97 + sample * 0.03
            sp.edit().putFloat("full", full.toFloat()).apply()
        }
        if (full <= 0) return null
        val value = counter * 100.0 / full
        return value.coerceIn(percent.toDouble(), percent + 0.99).coerceAtMost(100.0)
    }

    fun minutesText(m: Long): String = when {
        m < 60 -> "$m דק'"
        m % 60 == 0L -> "${m / 60} שע'"
        else -> "${m / 60} שע' ו-${m % 60} דק'"
    }
}
