package com.kitzurim.app

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import java.io.File
import java.io.FileOutputStream

/**
 * הטפט החי של קיצורים: תמונה שלך שזזה כשמטים את הטלפון, או שמשתנה לפי השעה ומזג האוויר.
 * התמונה נשמרת ב-filesDir/wp.jpg, והטפט (KitzWallpaper) טוען אותה מחדש כשהיא משתנה.
 */
object Wallpapers {
    const val MODE_TILT = 0
    const val MODE_TIME = 1
    private const val KEY_MODE = "wp_mode"

    fun mode(c: Context): Int = ThemePrefs.int(c, KEY_MODE, MODE_TILT)
    fun setMode(c: Context, m: Int) = ThemePrefs.setInt(c, KEY_MODE, m)

    internal fun file(c: Context) = File(c.filesDir, "wp.jpg")
    fun hasImage(c: Context) = file(c).exists()

    /** שומרת את התמונה שבחרת (מוקטנת עד פי 2 מהמסך). לא לקרוא מה-thread הראשי */
    fun setImage(c: Context, uri: Uri): Boolean {
        val dm = c.resources.displayMetrics
        val bmp = decode(c, uri, dm.widthPixels * 2, dm.heightPixels * 2) ?: return false
        return try {
            val tmp = File(c.filesDir, "wp.tmp")
            FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            val ok = tmp.renameTo(file(c)) || run { tmp.copyTo(file(c), overwrite = true); tmp.delete(); true }
            ok
        } catch (_: Exception) {
            false
        } finally {
            bmp.recycle()
        }
    }

    fun component(c: Context) = ComponentName(c, KitzWallpaper::class.java)

    /** פותח את המסך של אנדרואיד שבו מאשרים את הטפט (בית / נעילה) */
    fun apply(c: Context) {
        val direct = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
            .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component(c))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            c.startActivity(direct)
        } catch (_: Exception) {
            // טלפון שלא פותח ישר: רשימת הטפטים החיים
            runCatching {
                c.startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    /** האם הטפט של קיצורים הוא הטפט עכשיו */
    fun isActive(c: Context): Boolean = runCatching {
        WallpaperManager.getInstance(c).wallpaperInfo?.component == component(c)
    }.getOrDefault(false)

    /**
     * פותחת תמונה מוקטנת (לא יותר מ-maxW×maxH בערך), ומסובבת לפי הכיוון שהמצלמה שמרה.
     * משותפת לטפט ולשעון שמאחורי הדמות
     */
    internal fun decode(c: Context, uri: Uri, maxW: Int, maxH: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            null
        } else {
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val raw = c.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            if (raw == null) null else rotate(raw, orientation(c, uri))
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    private fun orientation(c: Context, uri: Uri): Int = try {
        c.contentResolver.openInputStream(uri)?.use {
            android.media.ExifInterface(it).getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL,
            )
        } ?: android.media.ExifInterface.ORIENTATION_NORMAL
    } catch (_: Exception) {
        android.media.ExifInterface.ORIENTATION_NORMAL
    }

    private fun rotate(b: Bitmap, o: Int): Bitmap {
        val deg = when (o) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> return b
        }
        val m = Matrix().apply { postRotate(deg) }
        val r = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
        if (r != b) b.recycle()
        return r
    }
}
