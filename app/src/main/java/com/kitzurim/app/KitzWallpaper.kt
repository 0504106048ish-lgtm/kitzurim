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
/** הבועה: האמצע בגודל אמיתי, ורק פס בקצה מגדיל ומתעקם פנימה (כמו זכוכית עבה), עם קצת אור בקצה */
private const val BUBBLE = """
    uniform shader img;
    uniform float2 size;
    uniform float2 origin;
    uniform float radius;
    uniform float bevel;
    uniform float strength;
    float sdBox(float2 p, float2 b, float r) {
        float2 q = abs(p) - b + r;
        return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
    }
    half4 main(float2 p) {
        float2 c = size * 0.5;
        float2 rel = p - c;
        float inside = -sdBox(rel, c, radius);
        float t = 1.0 - clamp(inside / max(bevel, 1.0), 0.0, 1.0);
        float k = t * t * (3.0 - 2.0 * t);
        float e = 1.0;
        float2 g = float2(sdBox(rel + float2(e, 0.0), c, radius) - sdBox(rel - float2(e, 0.0), c, radius),
                          sdBox(rel + float2(0.0, e), c, radius) - sdBox(rel - float2(0.0, e), c, radius));
        float gl = length(g);
        float2 n = gl > 0.0001 ? g / gl : float2(0.0);
        float2 src = origin + p - n * k * strength;
        half4 col = img.eval(src);
        // קצת יותר בהיר בקצה, כמו אור שנשבר בזכוכית
        col.rgb = min(col.rgb * (1.0 + 0.18 * k) + 0.10 * k * k, half3(1.0));
        return col;
    }
"""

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
            // הבועה רק מסביב לווידג'ט המוזיקה
            val alive = listOf(GlassMusicWidget::class.java).flatMap { cls ->
                runCatching { mgr.getAppWidgetIds(android.content.ComponentName(c, cls)).toList() }.getOrDefault(emptyList())
            }.toSet()
            bubbles = GlassBubble.all(c).filter { it.key in alive }.map { (id, r) -> Triple(r, GlassBubble.page(c, id), id) }
        }

        /** הבועות על הטפט: כל אחת מגדילה את מה שמתחתיה בשוליים, וזזה עם הדף כמו הווידג'ט */
        // הבועה על המעבד הגרפי (אנדרואיד 13 ומעלה): חלקה גם כשהתמונה זזה בהטיה
        private var bShader: android.graphics.BitmapShader? = null
        private var bShaderFor: Bitmap? = null
        private var rt: Any? = null
        private val bm = android.graphics.Matrix()
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        // המקום של הנגן על המסך עכשיו (משירות הנגישות, גם בזמן החלפת דף), והמקום שמצויר כרגע (מחליק אליו)
        private val cur = RectF()
        private var curOn = false
        private var bubbleMoving = false
        // נעילה ופתיחה: מציירים שוב (על מסך הנעילה בלי בועה, אחרי הפתיחה איתה)
        private val lockR = object : android.content.BroadcastReceiver() {
            override fun onReceive(x: Context, i: android.content.Intent) { handler.postDelayed({ draw() }, 60) }
        }
        private var lockOn = false

        private val liveL: () -> Unit = { handler.post { if (!vsyncOn) lastNs = 0L; bubbleMoving = true; vsync() } }

        /** איפה לצייר את הבועות */
        private fun shown(): List<RectF> {
            if (!GlassBubble.on(this@KitzWallpaper)) return emptyList()
            // מסך נעילה: הטפט נראה, אבל הנגן לא
            if (runCatching { getSystemService(android.app.KeyguardManager::class.java)?.isKeyguardLocked }.getOrNull() == true) return emptyList()
            // רק איפה שהנגן באמת נמצא עכשיו (משירות הנגישות). בלי זה אין בועה: עדיף מבועה תקועה במקום הלא נכון
            return if (GlassBubble.liveKnown && curOn) listOf(RectF(cur)) else emptyList()
        }

        /** מחליקים את הבועה אל המקום החדש של הנגן. true = עוד זזה */
        private fun stepBubble(a: Float): Boolean {
            val t = GlassBubble.live
            if (t == null) { curOn = false; return false }
            if (!curOn) { cur.set(t); curOn = true; return true }
            val l = cur.left + (t.left - cur.left) * a
            val tp = cur.top + (t.top - cur.top) * a
            val rr = cur.right + (t.right - cur.right) * a
            val bt = cur.bottom + (t.bottom - cur.bottom) * a
            val moving = kotlin.math.abs(t.left - l) > 0.5f || kotlin.math.abs(t.top - tp) > 0.5f || kotlin.math.abs(t.right - rr) > 0.5f || kotlin.math.abs(t.bottom - bt) > 0.5f
            if (moving) cur.set(l, tp, rr, bt) else cur.set(t)
            return moving
        }

        private fun gpuBubbles(c: Canvas, b: Bitmap, left: Float, top: Float, scale: Float): Boolean {
            if (android.os.Build.VERSION.SDK_INT < 33 || !c.isHardwareAccelerated) return false
            if (bShaderFor !== b) {
                bShaderFor = b
                bShader = android.graphics.BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR }
                rt = runCatching { android.graphics.RuntimeShader(BUBBLE).apply { setInputShader("img", bShader!!) } }.getOrNull()
            }
            val shader = rt as? android.graphics.RuntimeShader ?: return false
            // הטפט כמו שהוא מצויר עכשיו (כולל ההטיה)
            bm.setScale(scale, scale); bm.postTranslate(left, top)
            bShader!!.setLocalMatrix(bm)
            shader.setInputShader("img", bShader!!)
            val d = resources.displayMetrics.density
            for (rf in shown()) {
                val x = rf.left
                val bw = rf.width(); val bh = rf.height()
                if (x > w || x + bw < 0 || bw < 10f) continue
                val rad = minOf(28f * d, minOf(bw, bh) / 2f)
                val bevel = minOf(minOf(bw, bh) / 2f, 26f * d)
                shader.setFloatUniform("size", bw, bh)
                shader.setFloatUniform("origin", x, rf.top)
                shader.setFloatUniform("radius", rad)
                shader.setFloatUniform("bevel", bevel)
                shader.setFloatUniform("strength", bevel * 0.42f)
                bubblePaint.shader = shader
                val rect = RectF(x, rf.top, x + bw, rf.top + bh)
                c.save()
                c.translate(x, rf.top)
                c.drawRoundRect(RectF(0f, 0f, bw, bh), rad, rad, bubblePaint)
                c.restore()
                bubblePaint.shader = null
                // מסגרת דקה בהירה, חזקה יותר למעלה
                rimPaint.strokeWidth = 1.2f * d
                rimPaint.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, intArrayOf(0xB3FFFFFF.toInt(), 0x40FFFFFF, 0x80FFFFFF.toInt()), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                val i = rimPaint.strokeWidth / 2f
                c.drawRoundRect(RectF(rect.left + i, rect.top + i, rect.right - i, rect.bottom - i), rad - i, rad - i, rimPaint)
            }
            return true
        }

        // הטפט מדווח על החלפת דף? (בחלק מהמשגרים לא). אם לא, הבועה נשארת במקום
        private var firstOff = Float.NaN
        private var offMoves = false
        private fun pageShift(page: Float): Float {
            val off = GlassBubble.curOff; val step = GlassBubble.curStep
            if (!offMoves || off < 0f || page < 0f || step <= 0f) return 0f
            return -(off - page) / step * w
        }

        private fun drawBubbles(c: Canvas, b: Bitmap, left: Float, top: Float, scale: Float) {
            if (shown().isEmpty()) return
            if (runCatching { gpuBubbles(c, b, left, top, scale) }.getOrDefault(false)) return
            val src = px?.takeIf { pxFor === b } ?: IntArray(b.width * b.height).also {
                b.getPixels(it, 0, b.width, 0, 0, b.width, b.height); px = it; pxFor = b
            }
            val d = resources.displayMetrics.density
            val off = GlassBubble.curOff; val step = GlassBubble.curStep
            for (rf in shown()) {
                val x = rf.left
                if (x > w || x + rf.width() < 0 || rf.width() < 10f) continue
                val rad = minOf(28f * d, minOf(rf.width(), rf.height()) / 2f)
                val q = minOf(0.5f, 420f / maxOf(rf.width(), rf.height()))
                val lens = runCatching {
                    GlassBubble.lens(src, b.width, b.height, scale, -left, -top, x, rf.top, rf.width().toFloat(), rf.height().toFloat(), q, rad, d)
                }.getOrNull() ?: continue
                c.drawBitmap(lens, null, RectF(x, rf.top, x + rf.width(), rf.bottom), bubblePaint)
                lens.recycle()
            }
        }

        override fun onOffsetsChanged(xOffset: Float, yOffset: Float, xStep: Float, yStep: Float, xPixels: Int, yPixels: Int) {
            super.onOffsetsChanged(xOffset, yOffset, xStep, yStep, xPixels, yPixels)
            GlassBubble.curOff = xOffset
            GlassBubble.curStep = xStep
            if (firstOff.isNaN()) firstOff = xOffset else if (xOffset != firstOff) offMoves = true
            if (bubbles.isNotEmpty() && visible) draw()
        }
        private var dropsReady = false

        private val frame = object : Runnable {
            override fun run() {
                draw()
                if (!visible) return
                handler.removeCallbacks(this)
                if (animating()) { lastNs = 0L; vsync() } else handler.postDelayed(this, 60_000L)
            }
        }

        // תנועה בהטיה: ציור בקצב של המסך (לא כל 33 מ"ש), כך שהתמונה זזה ברצף בלי קפיצות
        private var lastNs = 0L
        private var vsyncOn = false
        private val onVsync = android.view.Choreographer.FrameCallback { ns ->
            vsyncOn = false
            if (!visible || !(animating() || bubbleMoving)) return@FrameCallback
            val dt = if (lastNs == 0L) 0.016f else ((ns - lastNs) / 1e9f).coerceIn(0.001f, 0.05f)
            lastNs = ns
            // החלקה לפי הזמן שעבר (אותה מהירות בכל קצב מסך)
            val a = 1f - kotlin.math.exp(-dt / 0.14f)
            val moved = kotlin.math.abs(tx - cx) > 0.0004f || kotlin.math.abs(ty - cy) > 0.0004f
            cx += (tx - cx) * a
            cy += (ty - cy) * a
            // הבועה: נצמדת מהר (כמעט מיד) למקום של הנגן
            val wasMoving = bubbleMoving
            if (bubbleMoving) bubbleMoving = stepBubble(1f - kotlin.math.exp(-dt / 0.025f))
            if (moved || wasMoving || isRain(weather?.code)) draw()
            if (animating() || bubbleMoving) vsync()
        }

        private fun vsync() {
            if (vsyncOn) return
            vsyncOn = true
            android.view.Choreographer.getInstance().postFrameCallback(onVsync)
        }

        private fun stopVsync() {
            vsyncOn = false
            android.view.Choreographer.getInstance().removeFrameCallback(onVsync)
        }

        override fun onCreate(surfaceHolder: SurfaceHolder) {
            super.onCreate(surfaceHolder)
            // נגיעה במסך הבית: אולי מחליפים דף, אז עוקבים אחרי הנגן כדי שהבועה תזוז איתו
            setTouchEventsEnabled(!isPreview)
            if (!isPreview) {
                GlassBubble.listen(this@KitzWallpaper, prefsL)
                GlassBubble.liveListeners.add(liveL)
                runCatching {
                    registerReceiver(lockR, android.content.IntentFilter().apply {
                        addAction(android.content.Intent.ACTION_SCREEN_ON); addAction(android.content.Intent.ACTION_SCREEN_OFF); addAction(android.content.Intent.ACTION_USER_PRESENT)
                    })
                    lockOn = true
                }
                // הווידג'טים נהיים שקופים: מעכשיו הטפט מצייר את הבועות
                GlassWidgets.refreshAll(applicationContext)
            }
        }

        override fun onTouchEvent(event: android.view.MotionEvent) {
            super.onTouchEvent(event)
            GlassBubble.poke()
        }

        override fun onVisibilityChanged(v: Boolean) {
            visible = v
            if (v && !isPreview) GlassBubble.shownWalls.add(this) else GlassBubble.shownWalls.remove(this)
            if (v) {
                reload()
                loadBubbles()
                if (mode == Wallpapers.MODE_TILT) startSensor() else stopSensor()
                handler.removeCallbacks(frame); stopVsync()
                handler.post(frame)
                // חוזרים למסך הבית: לוקחים את המקום הידוע של הנגן, ובודקים אם הוא זז
                handler.post(liveL)
                GlassBubble.poke()
            } else {
                stopSensor()
                handler.removeCallbacks(frame); stopVsync()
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
            handler.removeCallbacks(frame); stopVsync()
            super.onSurfaceDestroyed(holder)
        }

        override fun onDestroy() {
            if (!isPreview) {
                GlassBubble.unlisten(this@KitzWallpaper, prefsL)
                GlassBubble.liveListeners.remove(liveL)
                GlassBubble.shownWalls.remove(this)
                if (lockOn) { runCatching { unregisterReceiver(lockR) }; lockOn = false }
                handler.postDelayed({ GlassWidgets.refreshAll(applicationContext) }, 1500)
            }
            px = null; pxFor = null
            stopSensor()
            handler.removeCallbacks(frame); stopVsync()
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
                // כיוון "למעלה" כפי שהטלפון רואה אותו (לא זוויות: אלה משתגעות כשהטלפון עומד זקוף, וזזות לכיוון אקראי)
                val roll = -rot[6]
                val pitch = rot[7]
                val b = base ?: floatArrayOf(pitch, roll).also { base = it }
                // כמה מעלות הטית מאז שהמסך נדלק; עד ~20 מעלות לכל צד
                // הרעד הקטן של היד מסונן, כדי שהיעד עצמו לא יקפוץ
                tx += (((roll - b[1]) / 0.5f).coerceIn(-1f, 1f) - tx) * 0.3f
                ty += (((pitch - b[0]) / 0.5f).coerceIn(-1f, 1f) - ty) * 0.3f
                // הטיה איטית לאורך זמן: הבסיס זוחל אחרי הטלפון, כך שהתמונה חוזרת לאמצע
                b[0] += (pitch - b[0]) * 0.01f
                b[1] += (roll - b[1]) * 0.01f
            } else {
                tx += ((-e.values[0] / 5f).coerceIn(-1f, 1f) - tx) * 0.2f
                ty += (((e.values[1] - 6f) / 5f).coerceIn(-1f, 1f) - ty) * 0.2f
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

        // ---------- ציור ----------
        private fun draw() {
            if (w == 0 || h == 0) return
            val holder = surfaceHolder
            val canvas = try { holder.lockHardwareCanvas() } catch (_: Exception) { null }
                ?: try { holder.lockCanvas() } catch (_: Exception) { null } ?: return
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

            val b = bmp
            if (b == null) {
                drawGradient(c)
            } else {
                val zoom = if (mode == Wallpapers.MODE_TILT) 1.04f else 1f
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
