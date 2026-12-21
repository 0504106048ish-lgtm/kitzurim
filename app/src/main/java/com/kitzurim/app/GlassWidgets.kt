package com.kitzurim.app

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.provider.AlarmClock
import android.widget.RemoteViews

/**
 * ווידג'טים בסגנון זכוכית נוזלית: שעון חי, סוללה ונגן.
 * מתעדכנים מהשירות של קיצורים (סוללה ומוזיקה), רק כשיש ווידג'ט כזה על המסך.
 */
object GlassWidgets {
    private var battery: BroadcastReceiver? = null
    private var sessions: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private var controller: MediaController? = null
    private val cb = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = music()
        override fun onPlaybackStateChanged(state: PlaybackState?) = music()
        override fun onSessionDestroyed() = music()
    }
    private var ctx: Context? = null
    private var lastBattery = ""

    fun has(c: Context, cls: Class<*>): Boolean = runCatching {
        AppWidgetManager.getInstance(c).getAppWidgetIds(ComponentName(c, cls)).isNotEmpty()
    }.getOrDefault(false)

    fun update(c: Context, cls: Class<*>, views: (Context, Int) -> RemoteViews) {
        val mgr = AppWidgetManager.getInstance(c) ?: return
        val ids = runCatching { mgr.getAppWidgetIds(ComponentName(c, cls)) }.getOrNull() ?: return
        ids.forEach { id -> runCatching { mgr.updateAppWidget(id, views(c, id)) } }
    }

    /** הזכוכית של ווידג׳ט אחד: הטפט עם הבועה (אם דלוק וידוע איפה הווידג׳ט), אחרת זכוכית רגילה */
    fun glass(c: Context, v: RemoteViews, id: Int, glassId: Int, hintId: Int, radiusDp: Float = 28f) {
        val b = runCatching { GlassBubble.render(c, id, radiusDp) }.getOrNull()
        val live = GlassBubble.on(c) && GlassBubble.liveWall(c)
        when {
            live -> v.setImageViewResource(glassId, android.R.color.transparent)
            b != null -> v.setImageViewBitmap(glassId, b)
            else -> v.setImageViewResource(glassId, R.drawable.widget_glass)
        }
        // הבועה דלוקה אבל עוד לא ידוע איפה הווידג׳ט: מבקשים נגיעה אחת
        val need = GlassBubble.on(c) && GlassBubble.pos(c, id) == null
        v.setViewVisibility(hintId, if (need) android.view.View.VISIBLE else android.view.View.GONE)
    }

    /** מציירים מחדש את כל ווידג׳טי הזכוכית (הבועה הודלקה, נבחר טפט, או ווידג׳ט נמצא) */
    fun refreshAll(c: Context) {
        Thread {
            update(c, GlassClockWidget::class.java) { x, id -> GlassClockWidget.views(x, id) }
            update(c, GlassBatteryWidget::class.java) { x, id -> GlassBatteryWidget.views(x, id, Battery.read(x, null)) }
            update(c, GlassMusicWidget::class.java) { x, id -> GlassMusicWidget.views(x, id, current(x)) }
        }.start()
    }

    /** השירות עלה: מאזינים לסוללה ולמוזיקה */
    fun attach(c: Context) {
        detach()
        ctx = c
        val b = object : BroadcastReceiver() {
            override fun onReceive(x: Context, i: Intent) {
                if (!has(x, GlassBatteryWidget::class.java)) return
                val info = Battery.read(x, i)
                val key = "${info.percent}/${info.charging}/${info.full}"
                if (key == lastBattery) return
                lastBattery = key
                update(x, GlassBatteryWidget::class.java) { y, id -> GlassBatteryWidget.views(y, id, info) }
            }
        }
        battery = b
        runCatching { c.registerReceiver(b, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
        runCatching {
            val msm = c.getSystemService(MediaSessionManager::class.java) ?: return@runCatching
            val l = MediaSessionManager.OnActiveSessionsChangedListener { list -> watch(list?.firstOrNull()) }
            sessions = l
            val comp = ComponentName(c, ReplyListener::class.java)
            msm.addOnActiveSessionsChangedListener(l, comp)
            watch(msm.getActiveSessions(comp).firstOrNull())
        }
    }

    fun detach() {
        ThemeFx.main.removeCallbacks(tick)
        val c = ctx
        battery?.let { r -> runCatching { c?.unregisterReceiver(r) } }
        battery = null
        sessions?.let { l -> runCatching { c?.getSystemService(MediaSessionManager::class.java)?.removeOnActiveSessionsChangedListener(l) } }
        sessions = null
        runCatching { controller?.unregisterCallback(cb) }
        controller = null
        ctx = null
    }

    private fun watch(c: MediaController?) {
        if (controller?.sessionToken == c?.sessionToken && c != null) return
        runCatching { controller?.unregisterCallback(cb) }
        controller = c
        runCatching { c?.registerCallback(cb, ThemeFx.main) }
        music()
    }

    private fun music() {
        val c = ctx ?: return
        ThemeFx.main.removeCallbacks(tick)
        if (!has(c, GlassMusicWidget::class.java)) return
        update(c, GlassMusicWidget::class.java) { y, id -> GlassMusicWidget.views(y, id, controller) }
        // פס השיר בתחתית: זז כל 5 שניות בזמן שמתנגן
        bar()
    }

    /**
     * פס השיר מתקדם בצורה חלקה: כל שנייה מעדכנים רק את הפס (בלי התמונות), כך שכל צעד הוא פיקסל או שניים.
     * רק בזמן שמתנגן ושהמסך דולק
     */
    private fun bar() {
        ThemeFx.main.removeCallbacks(tick)
        val c = ctx ?: return
        val pr = GlassMusicWidget.progress(controller)
        if (controller?.playbackState?.state != PlaybackState.STATE_PLAYING || pr < 0) return
        val mgr = AppWidgetManager.getInstance(c) ?: return
        val ids = runCatching { mgr.getAppWidgetIds(ComponentName(c, GlassMusicWidget::class.java)) }.getOrNull() ?: return
        if (ids.isEmpty()) return
        val on = c.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
        if (on) {
            ids.forEach { id -> runCatching { mgr.partiallyUpdateAppWidget(id, GlassMusicWidget.barOnly(c, id, pr)) } }
        }
        ThemeFx.main.postDelayed(tick, if (on) 1000L else 5000L)
    }

    private val tick = Runnable { bar() }

    /** הנגן הפעיל עכשיו (גם כשהשירות לא מחובר כרגע) */
    fun current(c: Context): MediaController? = controller ?: runCatching {
        c.getSystemService(MediaSessionManager::class.java)
            ?.getActiveSessions(ComponentName(c, ReplyListener::class.java))?.firstOrNull()
    }.getOrNull()

    fun pin(c: Context, cls: Class<*>) = ThemeWidgets.pin(c, cls)
}

/** שעון זכוכית: השעה והשניות זזות לבד (שעון חי של אנדרואיד), נגיעה פותחת את השעון */
class GlassClockWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        ids.forEach { mgr.updateAppWidget(it, views(ctx, it)) }
    }

    companion object {
        fun views(ctx: Context, id: Int): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_glass_clock)
            GlassWidgets.glass(ctx, v, id, R.id.gc_glass, R.id.gc_hint)
            val open = Intent(AlarmClock.ACTION_SHOW_ALARMS)
            v.setOnClickPendingIntent(R.id.gc_root, GlassBubble.tapIntent(ctx, id, GlassClockWidget::class.java, open))
            return v
        }
    }
}

/** סוללה זכוכית: אחוזים, פס והאם בטעינה */
class GlassBatteryWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val b = Battery.read(ctx, null)
        ids.forEach { mgr.updateAppWidget(it, views(ctx, it, b)) }
    }

    companion object {
        fun views(ctx: Context, id: Int, b: BatteryInfo): RemoteViews {
            val v = RemoteViews(ctx.packageName, R.layout.widget_glass_battery)
            GlassWidgets.glass(ctx, v, id, R.id.gb_glass, R.id.gb_hint)
            v.setTextViewText(R.id.gb_pct, "${b.percent}%")
            v.setProgressBar(R.id.gb_bar, 100, b.percent, false)
            v.setTextViewText(R.id.gb_icon, if (b.charging) "⚡" else if (b.percent <= 15) "🪫" else "🔋")
            val state = when {
                b.full -> "מלאה"
                b.charging -> listOfNotNull("בטעינה", b.plug.takeIf { it.isNotBlank() }, b.minutesToFull?.let { "עוד ${it / 60}:${"%02d".format(it % 60)} עד מלאה" }).joinToString(" · ")
                b.percent <= 15 -> "סוללה חלשה"
                else -> "לא בטעינה"
            }
            v.setTextViewText(R.id.gb_state, state)
            val open = Intent(Intent.ACTION_POWER_USAGE_SUMMARY)
            v.setOnClickPendingIntent(R.id.gb_root, GlassBubble.tapIntent(ctx, id, GlassBatteryWidget::class.java, open))
            return v
        }
    }
}

/** נגן זכוכית: תמונת השיר, השם והזמר, וכפתורים קודם / נגן / הבא */
class GlassMusicWidget : AppWidgetProvider() {
    override fun onUpdate(ctx: Context, mgr: AppWidgetManager, ids: IntArray) {
        val c = GlassWidgets.current(ctx)
        ids.forEach { mgr.updateAppWidget(it, views(ctx, it, c)) }
    }

    // שינו את הגודל: גבוה או נמוך (בגרסאות ישנות של אנדרואיד הסידור נבחר כאן)
    override fun onAppWidgetOptionsChanged(ctx: Context, mgr: AppWidgetManager, id: Int, opts: android.os.Bundle) {
        runCatching { mgr.updateAppWidget(id, views(ctx, id, GlassWidgets.current(ctx))) }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        super.onReceive(ctx, intent)
        val c = GlassWidgets.current(ctx) ?: return
        val t = c.transportControls
        when (intent.action) {
            ACT_PREV -> t.skipToPrevious()
            ACT_NEXT -> t.skipToNext()
            ACT_PLAY -> if (c.playbackState?.state == PlaybackState.STATE_PLAYING) t.pause() else t.play()
            else -> return
        }
        ThemeFx.main.postDelayed({ GlassWidgets.update(ctx, GlassMusicWidget::class.java) { x, id -> views(x, id, GlassWidgets.current(x)) } }, 400)
    }

    companion object {
        private const val ACT_PREV = "com.kitzurim.app.GM_PREV"
        private const val ACT_PLAY = "com.kitzurim.app.GM_PLAY"
        private const val ACT_NEXT = "com.kitzurim.app.GM_NEXT"

        private fun btn(ctx: Context, action: String, code: Int) = PendingIntent.getBroadcast(
            ctx, code, Intent(ctx, GlassMusicWidget::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        /** תמונה בפינות מעוגלות (בווידג'ט אי אפשר לעגל תמונה אחרת) */
        private fun rounded(src: Bitmap, px: Int, k: Float = 0.22f): Bitmap? = runCatching {
            val s = if (src.config == Bitmap.Config.HARDWARE) src.copy(Bitmap.Config.ARGB_8888, false) else src
            val sc = Bitmap.createScaledBitmap(s, px, px, true)
            val out = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(sc, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
            Canvas(out).drawRoundRect(RectF(0f, 0f, px.toFloat(), px.toFloat()), px * k, px * k, p)
            out
        }.getOrNull()

        /** שני סידורים: גבוה (תמונה עגולה ושם למעלה, כפתורים גדולים) ונמוך (שורה אחת). אנדרואיד בוחר לפי הגודל */
        fun views(ctx: Context, id: Int, c: MediaController?): RemoteViews {
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                return RemoteViews(mapOf(
                    android.util.SizeF(100f, 40f) to one(ctx, id, c, true),
                    android.util.SizeF(100f, 100f) to one(ctx, id, c, false),
                ))
            }
            val h = runCatching { AppWidgetManager.getInstance(ctx).getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) }.getOrDefault(0)
            return one(ctx, id, c, h in 1..99)
        }

        /** רק הפס, באותו מבנה כמו הווידג'ט (גבוה ונמוך), כדי שהעדכון החלקי יתאים למה שמוצג */
        fun barOnly(ctx: Context, id: Int, pr: Int): RemoteViews {
            fun one(low: Boolean) = RemoteViews(ctx.packageName, if (low) R.layout.widget_glass_music_low else R.layout.widget_glass_music)
                .apply { setProgressBar(R.id.gm_bar, 1000, pr, false) }
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                return RemoteViews(mapOf(android.util.SizeF(100f, 40f) to one(true), android.util.SizeF(100f, 100f) to one(false)))
            }
            val h = runCatching { AppWidgetManager.getInstance(ctx).getAppWidgetOptions(id).getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT) }.getOrDefault(0)
            return one(h in 1..99)
        }

        /** כמה מהשיר עבר (0..1000), או -1 = לא ידוע (שידור חי וכו') */
        fun progress(c: MediaController?): Int {
            val st = c?.playbackState ?: return -1
            val dur = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
            if (dur <= 0 || st.position < 0) return -1
            var pos = st.position
            if (st.state == PlaybackState.STATE_PLAYING && st.lastPositionUpdateTime > 0) {
                pos += ((android.os.SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed).toLong()
            }
            if (pos > dur + 3000) return -1
            return (pos.coerceIn(0, dur) * 1000 / dur).toInt()
        }

        private fun one(ctx: Context, id: Int, c: MediaController?, low: Boolean): RemoteViews {
            val v = RemoteViews(ctx.packageName, if (low) R.layout.widget_glass_music_low else R.layout.widget_glass_music)
            // לפי התיאור הזה שירות הנגישות מוצא את הנגן במסך הבית, והבועה בטפט הולכת אחריו
            v.setContentDescription(R.id.gm_root, GlassBubble.TAG)
            val pr = progress(c)
            if (pr >= 0) { v.setViewVisibility(R.id.gm_bar, android.view.View.VISIBLE); v.setProgressBar(R.id.gm_bar, 1000, pr, false) }
            else v.setViewVisibility(R.id.gm_bar, android.view.View.GONE)
            GlassWidgets.glass(ctx, v, id, R.id.gm_glass, R.id.gm_hint)
            val md = c?.metadata
            val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)?.takeIf { it.isNotBlank() }
            v.setTextViewText(R.id.gm_title, title ?: "שום דבר לא מתנגן")
            v.setTextViewText(R.id.gm_artist, md?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "")
            val playing = c?.playbackState?.state == PlaybackState.STATE_PLAYING
            v.setImageViewResource(R.id.gm_play, if (playing) R.drawable.ic_p_pause else R.drawable.ic_p_play)
            val px = ((if (low) 44 else 52) * ctx.resources.displayMetrics.density).toInt().coerceAtMost(200)
            // בגבוה: תמונה עגולה. בנמוך: פינות מעוגלות
            val art = (md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART))?.let { rounded(it, px, if (low) 0.22f else 0.5f) }
            if (art != null) v.setImageViewBitmap(R.id.gm_art, art) else v.setImageViewResource(R.id.gm_art, R.drawable.widget_glass_btn)
            v.setOnClickPendingIntent(R.id.gm_prev, btn(ctx, ACT_PREV, 431))
            v.setOnClickPendingIntent(R.id.gm_play, btn(ctx, ACT_PLAY, 432))
            v.setOnClickPendingIntent(R.id.gm_next, btn(ctx, ACT_NEXT, 433))
            // נגיעה בתמונה: פותחת את אפליקציית המוזיקה
            val launch = c?.packageName?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
            v.setOnClickPendingIntent(R.id.gm_root, GlassBubble.tapIntent(ctx, id, GlassMusicWidget::class.java, launch))
            return v
        }
    }
}
