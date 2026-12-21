package com.kitzurim.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import java.util.Calendar
import kotlin.random.Random

/**
 * הטפט החי: התמונה שבחרת.
 * הטיה = התמונה קצת יותר גדולה מהמסך וזזה כשמטים את הטלפון (עומק).
 * לפי השעה = גוון שמשתנה במשך היום (זריחה, יום, שקיעה, לילה), ולפי מזג האוויר (גשם = טיפות).
 * מצייר רק כשהטפט נראה, כדי לא לבזבז סוללה.
 */
class KitzWallpaper : WallpaperService() {
    override fun onCreateEngine(): Engine = KitzEngine()

    private inner class KitzEngine : Engine(), SensorEventListener {
        private val handler = Handler(Looper.getMainLooper())
        private var visible = false
        private var w = 0
        private var h = 0
        private var bmp: Bitmap? = null
        private var loadedStamp = -1L
        private var mode = Wallpapers.MODE_TILT

        // הטיה: יעד וערך מוחלק (-1..1)
        private var tx = 0f
        private var ty = 0f
        private var cx = 0f
        private var cy = 0f
        private var base: FloatArray? = null
        private var sensorOn = false

        // מזג אוויר: נקרא פעם בדקה, לא בכל תמונה
        private var weather: Weather.Now? = null
        private var weatherAt = 0L

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val tint = Paint()
        private val dropPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(80, 255, 255, 255)
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
        }
        private val drops = Array(70) { FloatArray(4) }

        // בועות הזכוכית של הווידג'טים: מקום, דף, והפיקסלים של הטפט
        private var bubbles: List<Triple<android.graphics.Rect, Float, Int>> = emptyList()
        private var px: IntArray? = null
        private var pxFor: Bitmap? = null
        private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val prefsL = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> handler.post { loadBubbles(); draw() } }

        /** אילו ווידג'טי זכוכית יש במסך הבית, ואיפה */
        private fun loadBubbles() {
            val c: Context = this@KitzWallpaper
            if (!GlassBubble.on(c)) { bubbles = emptyList(); return }
            val mgr = android.appwidget.AppWidgetManager.getInstance(c)
            val alive = listOf(GlassClockWidget::class.java, GlassBatteryWidget::class.java, GlassMusicWidget::class.java).flatMap { cls ->
                runCatching { mgr.getAppWidgetIds(android.content.ComponentName(c, cls)).toList() }.getOrDefault(emptyList())
            }.toSet()
            bubbles = GlassBubble.all(c).filter { it.key in alive }.map { (id, r) -> Triple(r, GlassBubble.page(c, id), id) }
        }

        /** הבועות על הטפט: כל אחת מגדילה את מה שמתחתיה בשוליים, וזזה עם הדף כמו הווידג'ט */
        private fun drawBubbles(c: Canvas, b: Bitmap, left: Float, top: Float, scale: Float) {
            if (bubbles.isEmpty()) return
            val src = px?.takeIf { pxFor === b } ?: IntArray(b.width * b.height).also {
                b.getPixels(it, 0, b.width, 0, 0, b.width, b.height); px = it; pxFor = b
            }
            val d = resources.displayMetrics.density
            val off = GlassBubble.curOff; val step = GlassBubble.curStep
            for ((r, page, _) in bubbles) {
                // הווידג'ט נמצא בדף אחר: זז הצידה ביחד עם הדפים
                val dx = if (off >= 0f && page >= 0f && step > 0f) -(off - page) / step * w else 0f
                val x = r.left + dx
                if (x > w || x + r.width() < 0) continue
                val rad = minOf(28f * d, minOf(r.width(), r.height()) / 2f)
                val q = minOf(0.5f, 420f / maxOf(r.width(), r.height()))
                val lens = runCatching {
                    GlassBubble.lens(src, b.width, b.height, scale, -left, -top, x, r.top.toFloat(), r.width().toFloat(), r.height().toFloat(), q, rad, d)
                }.getOrNull() ?: continue
                c.drawBitmap(lens, null, RectF(x, r.top.toFloat(), x + r.width(), r.bottom.toFloat()), bubblePaint)
                lens.recycle()
            }
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            super.onOffsetsChanged(xOffset, yOffset, xStep, yStep, xPixels, yPixels)
            GlassBubble.curOff = xOffset
            GlassBubble.curStep = xStep
            if (bubbles.isNotEmpty() && visible) draw()
        }
        private var dropsReady = false

        private val frame = object : Runnable {
            override fun run() {
                draw()
                if (!visible) return
                handler.removeCallbacks(this)
                handler.postDelayed(this, if (animating()) 33L else 60_000L)
            }
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            setTouchEventsEnabled(false)
            if (!isPreview) {
                GlassBubble.listen(this@KitzWallpaper, prefsL)
                // הווידג'טים נהיים שקופים: מעכשיו הטפט מצייר את הבועות
                GlassWidgets.refreshAll(applicationContext)
            }
        }

        override fun onVisibilityChanged(v: Boolean) {
            visible = v
            if (v) {
                reload()
                loadBubbles()
                if (mode == Wallpapers.MODE_TILT) startSensor() else stopSensor()
                handler.removeCallbacks(frame)
                handler.post(frame)
            } else {
                stopSensor()
                handler.removeCallbacks(frame)
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            w = width
            h = height
            dropsReady = false
            draw()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder) {
            visible = false
            stopSensor()
            handler.removeCallbacks(frame)
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            if (!isPreview) {
                GlassBubble.unlisten(this@KitzWallpaper, prefsL)
                handler.postDelayed({ GlassWidgets.refreshAll(applicationContext) }, 1500)
            }
            px = null; pxFor = null
            stopSensor()
            handler.removeCallbacks(frame)
            bmp?.recycle()
            bmp = null
            super.onDestroy()
        }

        /** תמונה או מצב שהשתנו בהגדרות: טוענים מחדש */
        private fun reload() {
            val c: Context = this@KitzWallpaper
            mode = Wallpapers.mode(c)
            val f = Wallpapers.file(c)
            val stamp = if (f.exists()) f.lastModified() else 0L
            if (stamp == loadedStamp) return
            loadedStamp = stamp
            bmp?.recycle()
            bmp = if (stamp == 0L) null else runCatching { BitmapFactory.decodeFile(f.absolutePath) }.getOrNull()
        }

        private fun animating() = mode == Wallpapers.MODE_TILT || isRain(weather?.code)

        // ---------- חיישן ההטיה ----------
        private fun startSensor() {
            if (sensorOn) return
            val sm = getSystemService(SensorManager::class.java) ?: return
            val s = sm.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            base = null
            sensorOn = sm.registerListener(this, s, SensorManager.SENSOR_DELAY_GAME)
        }

        private fun stopSensor() {
            if (!sensorOn) return
            getSystemService(SensorManager::class.java)?.unregisterListener(this)
            sensorOn = false
        }

        private val rot = FloatArray(9)
        private val ori = FloatArray(3)

        override fun onSensorChanged(e: SensorEvent) {
            if (e.sensor.type == Sensor.TYPE_GAME_ROTATION_VECTOR) {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                SensorManager.getOrientation(rot, ori)
                val pitch = ori[1]
                val roll = ori[2]
                val b = base ?: floatArrayOf(pitch, roll).also { base = it }
                // כמה מעלות הטית מאז שהמסך נדלק; עד ~20 מעלות לכל צד
                tx = ((roll - b[1]) / 0.35f).coerceIn(-1f, 1f)
                ty = ((pitch - b[0]) / 0.35f).coerceIn(-1f, 1f)
                // הטיה איטית לאורך זמן: הבסיס זוחל אחרי הטלפון, כך שהתמונה חוזרת לאמצע
                b[0] += (pitch - b[0]) * 0.01f
                b[1] += (roll - b[1]) * 0.01f
            } else {
                tx = (-e.values[0] / 4f).coerceIn(-1f, 1f)
                ty = ((e.values[1] - 6f) / 4f).coerceIn(-1f, 1f)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        // ---------- ציור ----------
        private fun draw() {
            if (w == 0 || h == 0) return
            val holder = surfaceHolder
            val canvas = try { holder.lockCanvas() } catch (_: Exception) { null } ?: return
            try {
                render(canvas)
            } finally {
                runCatching { holder.unlockCanvasAndPost(canvas) }
            }
        }

        private fun render(c: Canvas) {
            val now = System.currentTimeMillis()
            if (now - weatherAt > 60_000L) {
                weatherAt = now
                weather = runCatching { Weather.cached(this@KitzWallpaper) }.getOrNull()
            }
            cx += (tx - cx) * 0.12f
            cy += (ty - cy) * 0.12f

            val b = bmp
            if (b == null) {
                drawGradient(c)
            } else {
                val zoom = if (mode == Wallpapers.MODE_TILT) 1.12f else 1f
                val scale = maxOf(w / b.width.toFloat(), h / b.height.toFloat()) * zoom
                val dw = b.width * scale
                val dh = b.height * scale
                var left = (w - dw) / 2f
                var top = (h - dh) / 2f
                if (mode == Wallpapers.MODE_TILT) {
                    left -= cx * (dw - w) / 2f
                    top -= cy * (dh - h) / 2f
                }
                c.drawColor(Color.BLACK)
                c.drawBitmap(b, null, RectF(left, top, left + dw, top + dh), paint)
                drawBubbles(c, b, left, top, scale)
            }

            if (mode == Wallpapers.MODE_TIME) {
                if (b != null) {
                    tint.color = timeTint()
                    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), tint)
                }
                val wt = weatherTint(weather?.code)
                if (wt != 0) {
                    tint.color = wt
                    c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), tint)
                }
                if (isRain(weather?.code)) drawRain(c)
            }
        }

        /** בלי תמונה: מעבר צבעים לפי השעה */
        private fun drawGradient(c: Canvas) {
            val (top, bottom) = when (phase()) {
                0 -> 0xFF0B1026.toInt() to 0xFF1B2450.toInt()
                1 -> 0xFFFF9A6B.toInt() to 0xFF6B5BD6.toInt()
                2 -> 0xFF4FB3FF.toInt() to 0xFFBFE6FF.toInt()
                else -> 0xFFFF6A3A.toInt() to 0xFF3A1F5C.toInt()
            }
            // בהטיה גם המעבר זז קצת
            val shift = cy * h * 0.08f
            tint.shader = LinearGradient(0f, shift, 0f, h + shift, top, bottom, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), tint)
            tint.shader = null
        }

        /** 0 לילה, 1 זריחה, 2 יום, 3 שקיעה */
        private fun phase(): Int {
            val cal = Calendar.getInstance()
            val hr = cal.get(Calendar.HOUR_OF_DAY) + cal.get(Calendar.MINUTE) / 60f
            return when {
                hr < 5f || hr >= 21f -> 0
                hr < 8f -> 1
                hr < 17f -> 2
                else -> 3
            }
        }

        private fun timeTint(): Int = when (phase()) {
            0 -> Color.argb(120, 10, 16, 48)
            1 -> Color.argb(60, 255, 154, 90)
            2 -> Color.TRANSPARENT
            else -> Color.argb(80, 255, 106, 58)
        }

        /** קודי מזג האוויר הבינלאומיים (WMO) */
        private fun weatherTint(code: Int?): Int = when (code) {
            null -> 0
            2, 3 -> Color.argb(45, 128, 136, 144)
            45, 48 -> Color.argb(80, 176, 184, 192)
            in 51..67, in 80..82 -> Color.argb(70, 32, 48, 64)
            in 71..77, 85, 86 -> Color.argb(50, 255, 255, 255)
            in 95..99 -> Color.argb(100, 16, 24, 40)
            else -> 0
        }

        private fun isRain(code: Int?) = code != null && (code in 51..67 || code in 80..82 || code in 95..99)

        /** טיפות גשם עדינות שיורדות באלכסון */
        private fun drawRain(c: Canvas) {
            if (!dropsReady) {
                drops.forEach { d ->
                    d[0] = Random.nextFloat() * w
                    d[1] = Random.nextFloat() * h
                    d[2] = 14f + Random.nextFloat() * 14f
                    d[3] = 18f + Random.nextFloat() * 22f
                }
                dropsReady = true
            }
            drops.forEach { d ->
                c.drawLine(d[0], d[1], d[0] - d[3] * 0.2f, d[1] + d[3], dropPaint)
                d[1] += d[2]
                d[0] -= d[2] * 0.2f
                if (d[1] > h || d[0] < 0f) {
                    d[1] = -d[3]
                    d[0] = Random.nextFloat() * (w + 60f)
                }
            }
        }
    }
}
