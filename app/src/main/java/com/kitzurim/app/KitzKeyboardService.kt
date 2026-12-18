package com.kitzurim.app

import android.Manifest
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.InputType
import android.text.TextUtils
import android.util.Size
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.TranslatorOptions
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * המקלדת של קיצורים: עברית ואנגלית, מספרים וסימנים, הצעות מילים שלומדות מה שאתה כותב,
 * לוח הדבקה עם צילומי מסך, ותרגום בטלפון עצמו.
 */
class KitzKeyboardService : InputMethodService() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var kb: KbView
    private lateinit var root: LinearLayout
    private lateinit var strip: LinearLayout
    private lateinit var body: FrameLayout
    private lateinit var clipPanel: LinearLayout
    private val sugViews = ArrayList<TextView>()
    private val stripBtns = ArrayList<TextView>()
    private var theme: KbTheme = KitzKeyboard.themes[0]
    private var password = false
    private var busy = false

    // ---- מילים שנלמדו ----
    private val words = HashMap<String, Int>()
    private var learnedSinceSave = 0
    private fun wordsSp() = getSharedPreferences("kitz_kb_words", Context.MODE_PRIVATE)

    // ---- לוח הדבקה ----
    private val clips = ArrayList<String>()
    private fun clipSp() = getSharedPreferences("kitz_kb_clip", Context.MODE_PRIVATE)
    private var clipListener: ClipboardManager.OnPrimaryClipChangedListener? = null

    override fun onCreate() {
        super.onCreate()
        loadWords()
        loadClips()
        val cm = getSystemService(ClipboardManager::class.java)
        val l = ClipboardManager.OnPrimaryClipChangedListener { runCatching { readClip() } }
        clipListener = l
        runCatching { cm?.addPrimaryClipChangedListener(l) }
    }

    override fun onDestroy() {
        clipListener?.let { l -> runCatching { getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(l) } }
        saveWords()
        super.onDestroy()
    }

    override fun onEvaluateFullscreenMode(): Boolean = false

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    override fun onCreateInputView(): View {
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // שורת ההצעות והכפתורים
        strip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4f).toInt(), 0, dp(4f).toInt(), 0)
        }
        stripBtns.clear()
        sugViews.clear()
        fun btn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
            text = label
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(dp(10f).toInt(), 0, dp(10f).toInt(), 0)
            setOnClickListener { haptic(this); onClick() }
        }
        stripBtns += btn("⚙") {
            runCatching {
                startActivity(Intent(this, HomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        stripBtns += btn("🌍") { translate() }
        stripBtns += btn("📋") { toggleClips() }
        stripBtns.forEach { strip.addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)) }
        repeat(3) {
            val t = TextView(this).apply {
                textSize = 16f
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setOnClickListener { v -> haptic(v); pickSuggestion((v as TextView).text?.toString() ?: "") }
            }
            sugViews += t
            strip.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        }
        root.addView(strip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f).toInt()))

        body = FrameLayout(this)
        kb = KbView(this)
        body.addView(kb, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        clipPanel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        body.addView(clipPanel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        applyTheme()
        return root
    }

    private fun applyTheme() {
        theme = KitzKeyboard.current(this)
        if (!::root.isInitialized) return
        root.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(theme.bgTop, theme.bgBottom))
        stripBtns.forEach { it.setTextColor(theme.keyText) }
        sugViews.forEach { it.setTextColor(theme.keyText) }
        if (::kb.isInitialized) { kb.theme = theme; kb.invalidate() }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        applyTheme()
        val type = info?.inputType ?: 0
        val cls = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        password = (cls == InputType.TYPE_CLASS_TEXT && (
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
            )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        if (::kb.isInitialized) {
            kb.mode = if (cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE || cls == InputType.TYPE_CLASS_DATETIME) {
                KbView.SYM
            } else kb.lang
            kb.shift = 0
            kb.enterLabel = enterLabel(info)
            kb.rebuild()
            if (!restarting) kb.playIntro(KitzKeyboard.anim(this))
        }
        if (::clipPanel.isInitialized) showClips(false)
        updateSuggestions()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        saveWords()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        updateSuggestions()
    }

    // =================== מקשים ===================

    private fun haptic(v: View) {
        runCatching { v.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
    }

    private fun enterLabel(info: EditorInfo?): String {
        val opts = info?.imeOptions ?: 0
        if (opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return "↵"
        return when (opts and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> "שלח"
            EditorInfo.IME_ACTION_SEARCH -> "חפש"
            EditorInfo.IME_ACTION_GO -> "עבור"
            EditorInfo.IME_ACTION_NEXT -> "הבא"
            EditorInfo.IME_ACTION_DONE -> "סיום"
            EditorInfo.IME_ACTION_PREVIOUS -> "הקודם"
            else -> "↵"
        }
    }

    internal fun onChar(s: String) {
        val ic = currentInputConnection ?: return
        // סימן פיסוק אחרי מילה: לומדים את המילה
        if (s.length == 1 && !s[0].isLetterOrDigit()) learnCurrentWord()
        ic.commitText(s, 1)
        updateSuggestions()
    }

    internal fun onSpace() {
        learnCurrentWord()
        currentInputConnection?.commitText(" ", 1)
        updateSuggestions()
    }

    internal fun onBackspace() {
        val ic = currentInputConnection ?: return
        val sel = ic.getSelectedText(0)
        if (!sel.isNullOrEmpty()) ic.commitText("", 1) else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        updateSuggestions()
    }

    internal fun onEnter() {
        learnCurrentWord()
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo
        val opts = info?.imeOptions ?: 0
        val action = opts and EditorInfo.IME_MASK_ACTION
        val hasAction = opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 &&
            action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        if (hasAction) ic.performEditorAction(action) else sendKeyChar('\n')
        updateSuggestions()
    }

    internal fun onLang() {
        // החלפת שפה: עברית ↔ אנגלית
        kb.lang = if (kb.lang == KbView.HE) KbView.EN else KbView.HE
        kb.mode = kb.lang
        kb.shift = 0
        kb.rebuild()
    }

    internal fun onLongLang() = KitzKeyboard.pick(this)

    // =================== הצעות מילים ===================

    private fun currentWord(): String {
        val before = currentInputConnection?.getTextBeforeCursor(48, 0)?.toString() ?: return ""
        return before.takeLastWhile { it.isLetterOrDigit() || it == '\'' || it == '״' || it == '"' }
    }

    private fun updateSuggestions() {
        if (busy || sugViews.isEmpty()) return
        val list = if (password) emptyList() else suggest(currentWord())
        sugViews.forEachIndexed { i, t ->
            t.text = list.getOrNull(i) ?: ""
            t.setTextColor(if (i == 0 && list.isNotEmpty()) theme.accent else theme.keyText)
        }
    }

    private fun suggest(prefix: String): List<String> {
        if (prefix.isEmpty()) return emptyList()
        val p = prefix.lowercase()
        return words.entries.asSequence()
            .filter { it.key.length > prefix.length && it.key.lowercase().startsWith(p) }
            .sortedByDescending { it.value }
            .take(3)
            .map { e ->
                // אם התחלת באות גדולה, ההצעה גם
                if (prefix.first().isUpperCase()) e.key.replaceFirstChar { it.uppercaseChar() } else e.key
            }
            .toList()
    }

    private fun pickSuggestion(word: String) {
        if (word.isBlank() || busy) return
        val ic = currentInputConnection ?: return
        val cur = currentWord()
        ic.beginBatchEdit()
        if (cur.isNotEmpty()) ic.deleteSurroundingText(cur.length, 0)
        ic.commitText("$word ", 1)
        ic.endBatchEdit()
        learn(word)
        updateSuggestions()
    }

    private fun learnCurrentWord() {
        if (password) return
        val w = currentWord()
        if (w.length >= 2 && w.any { it.isLetter() }) learn(w)
    }

    private fun learn(w: String) {
        if (password) return
        val key = if (w.all { it.isLetter() && it.code < 128 }) w.lowercase() else w
        words[key] = (words[key] ?: 0) + 1
        if (words.size > 3000) {
            // שומרים רק את המילים הנפוצות
            val keep = words.entries.sortedByDescending { it.value }.take(2500).associate { it.key to it.value }
            words.clear(); words.putAll(keep)
        }
        if (++learnedSinceSave >= 20) saveWords()
    }

    private fun loadWords() {
        val raw = wordsSp().getString("w", null) ?: return
        raw.split('\n').forEach { line ->
            val i = line.lastIndexOf('\t')
            if (i > 0) line.substring(i + 1).toIntOrNull()?.let { words[line.substring(0, i)] = it }
        }
    }

    private fun saveWords() {
        learnedSinceSave = 0
        val s = words.entries.joinToString("\n") { "${it.key}\t${it.value}" }
        wordsSp().edit().putString("w", s).apply()
    }

    // =================== לוח הדבקה ===================

    private fun loadClips() {
        clips.clear()
        clipSp().getString("c", null)?.split('\u0001')?.filter { it.isNotEmpty() }?.let { clips.addAll(it) }
    }

    private fun saveClips() = clipSp().edit().putString("c", clips.joinToString("\u0001")).apply()

    private fun readClip() {
        val cm = getSystemService(ClipboardManager::class.java) ?: return
        val t = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: return
        if (t.isBlank()) return
        clips.remove(t)
        clips.add(0, t.take(2000))
        while (clips.size > 20) clips.removeAt(clips.size - 1)
        saveClips()
    }

    private fun toggleClips() {
        showClips(clipPanel.visibility != View.VISIBLE)
    }

    private fun showClips(show: Boolean) {
        if (!::clipPanel.isInitialized) return
        if (!show) {
            clipPanel.visibility = View.GONE
            kb.visibility = View.VISIBLE
            return
        }
        runCatching { readClip() }
        clipPanel.removeAllViews()
        // אותו גובה כמו המקשים
        clipPanel.layoutParams = (clipPanel.layoutParams as FrameLayout.LayoutParams).apply { height = max(kb.height, dp(200f).toInt()) }
        kb.visibility = View.INVISIBLE
        clipPanel.visibility = View.VISIBLE

        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = "📋 לוח הדבקה"
            setTextColor(theme.keyText)
            textSize = 15f
            setPadding(dp(12f).toInt(), dp(6f).toInt(), dp(12f).toInt(), dp(6f).toInt())
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(this).apply {
            text = "⌨ חזרה"
            setTextColor(theme.accent)
            textSize = 15f
            setPadding(dp(12f).toInt(), dp(6f).toInt(), dp(12f).toInt(), dp(6f).toInt())
            setOnClickListener { haptic(it); showClips(false) }
        })
        clipPanel.addView(header)

        // צילומי מסך אחרונים
        val shotsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(6f).toInt(), 0, dp(6f).toInt(), 0) }
        val shotsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(shotsRow) }
        clipPanel.addView(shotsScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        loadShots(shotsRow)

        // טקסטים שהועתקו
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8f).toInt(), dp(4f).toInt(), dp(8f).toInt(), dp(8f).toInt()) }
        if (clips.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "עוד לא העתקת כלום"
                setTextColor(theme.keyText)
                alpha = 0.6f
                setPadding(dp(8f).toInt(), dp(10f).toInt(), dp(8f).toInt(), dp(10f).toInt())
            })
        }
        clips.forEach { c ->
            list.addView(TextView(this).apply {
                text = c
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(theme.keyText)
                textSize = 15f
                setPadding(dp(12f).toInt(), dp(10f).toInt(), dp(12f).toInt(), dp(10f).toInt())
                background = GradientDrawable().apply { cornerRadius = dp(10f); setColor(theme.key) }
                setOnClickListener { haptic(it); currentInputConnection?.commitText(c, 1); showClips(false) }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5f).toInt()
            })
        }
        val sv = ScrollView(this).apply { addView(list) }
        clipPanel.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun canReadImages(): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED
    }

    /** 6 צילומי המסך האחרונים, כתמונות קטנות */
    private fun loadShots(row: LinearLayout) {
        if (!canReadImages()) return
        Thread {
            val found = ArrayList<Pair<Uri, Bitmap?>>()
            runCatching {
                contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    arrayOf(MediaStore.Images.Media._ID),
                    "${MediaStore.Images.Media.BUCKET_DISPLAY_NAME} LIKE ?",
                    arrayOf("%Screenshot%"),
                    "${MediaStore.Images.Media.DATE_ADDED} DESC",
                )?.use { c ->
                    while (c.moveToNext() && found.size < 6) {
                        val id = c.getLong(0)
                        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
                        val bmp = runCatching {
                            if (Build.VERSION.SDK_INT >= 29) {
                                contentResolver.loadThumbnail(uri, Size(240, 240), null)
                            } else {
                                @Suppress("DEPRECATION")
                                MediaStore.Images.Thumbnails.getThumbnail(contentResolver, id, MediaStore.Images.Thumbnails.MINI_KIND, null)
                            }
                        }.getOrNull()
                        found += uri to bmp
                    }
                }
            }
            main.post {
                found.forEach { (uri, bmp) ->
                    val iv = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        if (bmp != null) setImageBitmap(bmp)
                        clipToOutline = true
                        background = GradientDrawable().apply { cornerRadius = dp(10f); setColor(theme.key) }
                        setOnClickListener { haptic(it); sendImage(uri) }
                    }
                    row.addView(iv, LinearLayout.LayoutParams(dp(64f).toInt(), dp(96f).toInt()).apply {
                        marginStart = dp(4f).toInt(); marginEnd = dp(4f).toInt(); bottomMargin = dp(4f).toInt()
                    })
                }
            }
        }.start()
    }

    /** שליחת צילום מסך כתמונה לאפליקציה (אם היא מקבלת תמונות מהמקלדת) */
    private fun sendImage(src: Uri) {
        val info = currentInputEditorInfo ?: return
        val mime = runCatching { contentResolver.getType(src) }.getOrNull() ?: "image/png"
        val accepted = EditorInfoCompat.getContentMimeTypes(info).any { ClipDescription.compareMimeTypes(mime, it) }
        if (!accepted) {
            Toast.makeText(this, "האפליקציה הזו לא מקבלת תמונות מהמקלדת", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            val uri = runCatching {
                // מעתיקים לתיקייה שמשותפת דרך ה-FileProvider של קיצורים
                val dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: return@runCatching null
                val ext = if (mime.contains("jpeg") || mime.contains("jpg")) "jpg" else "png"
                val f = File(dir, "kb_shot.$ext")
                contentResolver.openInputStream(src)?.use { input -> f.outputStream().use { input.copyTo(it) } } ?: return@runCatching null
                FileProvider.getUriForFile(this, "$packageName.files", f)
            }.getOrNull()
            main.post {
                val ic = currentInputConnection
                if (uri == null || ic == null) {
                    Toast.makeText(this, "לא הצלחתי לשלוח את התמונה", Toast.LENGTH_SHORT).show()
                    return@post
                }
                val content = InputContentInfoCompat(uri, ClipDescription("screenshot", arrayOf(mime)), null)
                val flags = if (Build.VERSION.SDK_INT >= 25) InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION else 0
                val ok = runCatching { InputConnectionCompat.commitContent(ic, info, content, flags, null) }.getOrDefault(false)
                if (!ok) Toast.makeText(this, "האפליקציה הזו לא קיבלה את התמונה", Toast.LENGTH_SHORT).show()
                else showClips(false)
            }
        }.start()
    }

    // =================== תרגום ===================

    private fun status(text: String?) {
        if (text == null) {
            busy = false
            updateSuggestions()
            return
        }
        busy = true
        sugViews.forEachIndexed { i, t ->
            t.text = if (i == 1) text else ""
            t.setTextColor(theme.accent)
        }
    }

    /** מתרגם עברית ↔ אנגלית את מה שמסומן, או את מה שכתוב לפני הסמן */
    private fun translate() {
        if (busy) return
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)?.toString()
        val useSel = !selected.isNullOrBlank()
        val text = if (useSel) selected!! else ic.getTextBeforeCursor(1000, 0)?.toString() ?: ""
        if (text.isBlank()) {
            Toast.makeText(this, "אין מה לתרגם", Toast.LENGTH_SHORT).show()
            return
        }
        val hebrew = text.any { it in '֐'..'׿' }
        val opts = TranslatorOptions.Builder()
            .setSourceLanguage(if (hebrew) TranslateLanguage.HEBREW else TranslateLanguage.ENGLISH)
            .setTargetLanguage(if (hebrew) TranslateLanguage.ENGLISH else TranslateLanguage.HEBREW)
            .build()
        val tr = Translation.getClient(opts)
        status("מוריד מילון…")
        fun fail(msg: String) {
            tr.close()
            status(null)
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
        tr.downloadModelIfNeeded(DownloadConditions.Builder().build())
            .addOnSuccessListener {
                status("מתרגם…")
                tr.translate(text)
                    .addOnSuccessListener { out ->
                        tr.close()
                        status(null)
                        val now = currentInputConnection ?: return@addOnSuccessListener
                        now.beginBatchEdit()
                        if (useSel) {
                            now.commitText(out, 1)
                        } else {
                            // מוודאים שהטקסט לא השתנה בינתיים
                            val again = now.getTextBeforeCursor(1000, 0)?.toString() ?: ""
                            if (again == text) {
                                now.deleteSurroundingText(text.length, 0)
                                now.commitText(out, 1)
                            } else {
                                Toast.makeText(this, "הטקסט השתנה, נסה שוב", Toast.LENGTH_SHORT).show()
                            }
                        }
                        now.endBatchEdit()
                    }
                    .addOnFailureListener { fail("התרגום לא הצליח") }
            }
            .addOnFailureListener { fail("לא הצלחתי להוריד את המילון (צריך אינטרנט)") }
    }
}

/** המקשים עצמם: מצוירים על קנבס, עם גל בנגיעה ואנימציית פתיחה */
@SuppressLint("ViewConstructor")
internal class KbView(private val svc: KitzKeyboardService) : View(svc) {
    companion object {
        const val HE = 0
        const val EN = 1
        const val SYM = 2

        const val T_CHAR = 0
        const val T_BACK = 1
        const val T_SHIFT = 2
        const val T_ENTER = 3
        const val T_SPACE = 4
        const val T_LANG = 5
        const val T_SYM = 6
        const val T_ABC = 7

        private val heRows = listOf("קראטוןםפ", "שדגכעיחלךף", "זסבהנמצתץ")
        private val enRows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
        private val symRows = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("@", "#", "₪", "_", "&", "-", "+", "(", ")", "/"),
            listOf("*", "\"", "'", ":", ";", "!", "?", "=", "%"),
        )
    }

    private class Key(val label: String, val type: Int, val w: Float, var row: Int = 0, var idx: Int = 0) {
        val rect = RectF()
    }

    var theme: KbTheme = KitzKeyboard.themes[0]
    var lang = HE
    var mode = HE
    /** 0 כבוי, 1 לאות אחת, 2 נעול */
    var shift = 0
    var enterLabel = "↵"

    private val keys = ArrayList<Key>()
    private val d = resources.displayMetrics.density
    private val keyH = 52f * d
    private val gap = 5f * d
    private val rowsCount = 4

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT }
    private val ripple = Paint(Paint.ANTI_ALIAS_FLAG)

    private var pressed: Key? = null
    private var pressedAt = 0L
    private var rippleX = 0f
    private var rippleY = 0f
    private var rippleP = 1f
    private var rippleAnim: ValueAnimator? = null

    private var intro = 1f
    private var introStyle = 0
    private var introAnim: ValueAnimator? = null

    private val repeatHandler = Handler(Looper.getMainLooper())
    private val repeatBack = object : Runnable {
        override fun run() {
            svc.onBackspace()
            repeatHandler.postDelayed(this, 55)
        }
    }
    private val longLang = Runnable { svc.onLongLang() }

    init {
        // המקשים תמיד משמאל לימין, כמו במקלדת רגילה
        layoutDirection = LAYOUT_DIRECTION_LTR
        rebuild()
    }

    fun rebuild() {
        keys.clear()
        val rows = ArrayList<List<Key>>()
        when (mode) {
            HE -> {
                rows += heRows[0].map { Key(it.toString(), T_CHAR, 1f) } + Key("⌫", T_BACK, 1.5f)
                rows += heRows[1].map { Key(it.toString(), T_CHAR, 1f) }
                rows += heRows[2].map { Key(it.toString(), T_CHAR, 1f) }
            }
            EN -> {
                val up = shift > 0
                rows += enRows[0].map { Key(if (up) it.uppercase() else it.toString(), T_CHAR, 1f) }
                rows += enRows[1].map { Key(if (up) it.uppercase() else it.toString(), T_CHAR, 1f) }
                rows += listOf(Key(if (shift == 2) "⇪" else "⇧", T_SHIFT, 1.5f)) +
                    enRows[2].map { Key(if (up) it.uppercase() else it.toString(), T_CHAR, 1f) } +
                    Key("⌫", T_BACK, 1.5f)
            }
            else -> {
                rows += symRows[0].map { Key(it, T_CHAR, 1f) }
                rows += symRows[1].map { Key(it, T_CHAR, 1f) }
                rows += symRows[2].map { Key(it, T_CHAR, 1f) } + Key("⌫", T_BACK, 1.5f)
            }
        }
        rows += listOf(
            if (mode == SYM) Key(if (lang == HE) "אבג" else "ABC", T_ABC, 1.5f) else Key("?123", T_SYM, 1.5f),
            Key("🌐", T_LANG, 1f),
            Key(",", T_CHAR, 1f),
            Key(if (lang == HE) "עברית" else "English", T_SPACE, 4f),
            Key(".", T_CHAR, 1f),
            Key(enterLabel, T_ENTER, 1.5f),
        )
        var i = 0
        rows.forEachIndexed { r, list -> list.forEach { k -> k.row = r; k.idx = i++; keys += k } }
        layoutKeys()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = (rowsCount * keyH + gap * 2).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layoutKeys()
    }

    private fun layoutKeys() {
        val w = width.toFloat()
        if (w <= 0f) return
        // כל שורה ממורכזת; יחידת רוחב לפי השורה הארוכה (10 מקשים)
        val unit = (w - gap) / 10f
        for (r in 0 until rowsCount) {
            val row = keys.filter { it.row == r }
            val total = row.sumOf { it.w.toDouble() }.toFloat()
            val scale = if (total > 10f) 10f / total else 1f
            val rowW = total * unit * scale
            var x = (w - rowW) / 2f + gap / 2f
            val top = gap + r * keyH
            row.forEach { k ->
                val kw = k.w * unit * scale
                k.rect.set(x + gap / 2f, top + gap / 2f, x + kw - gap / 2f, top + keyH - gap / 2f)
                x += kw
            }
        }
    }

    // ---------- אנימציית פתיחה ----------

    fun playIntro(style: Int) {
        introStyle = style
        introAnim?.cancel()
        intro = 0f
        introAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (style == 9) 700 else 480
            interpolator = DecelerateInterpolator()
            addUpdateListener { intro = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    private fun clamp(v: Float) = v.coerceIn(0f, 1f)

    /** כמה המקש כבר "הגיע" (0..1), לפי הסגנון והמיקום שלו */
    private fun localProgress(k: Key): Float {
        if (intro >= 1f) return 1f
        val n = max(1, keys.size)
        val cx = width / 2f
        val cy = height / 2f
        return when (introStyle) {
            0 -> clamp((intro * 1.6f) - k.row * 0.15f)
            3 -> {
                val dist = hypot(k.rect.centerX() - cx, k.rect.centerY() - cy) / max(1f, hypot(cx, cy))
                clamp(intro * 1.7f - dist * 0.7f)
            }
            4 -> clamp(intro * 1.5f - (k.rect.centerX() / max(1f, width.toFloat())) * 0.5f)
            5 -> clamp(intro * 1.6f - (rowsCount - 1 - k.row) * 0.15f)
            6 -> {
                val a = ((atan2(k.rect.centerY() - cy, k.rect.centerX() - cx) + PI) / (2 * PI)).toFloat()
                clamp(intro * 1.6f - a * 0.6f)
            }
            9 -> clamp(intro * n - k.idx)
            else -> intro
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val r = 9f * d
        keys.forEach { k ->
            val p = localProgress(k)
            if (p <= 0f && introStyle != 8) return@forEach
            canvas.save()
            var alpha = 1f
            val cxk = k.rect.centerX()
            val cyk = k.rect.centerY()
            when (introStyle) {
                0 -> { canvas.translate(0f, (1f - p) * keyH * 1.2f); alpha = p }
                1 -> alpha = p
                2 -> {
                    // קפיצה: גדל מעט מעבר וחוזר
                    val s = if (p < 1f) (p * 1.15f - 0.15f * p * p).coerceAtLeast(0.01f) else 1f
                    canvas.scale(s, s, cxk, cyk); alpha = clamp(p * 2f)
                }
                3 -> { val s = 0.6f + 0.4f * p; canvas.scale(s, s, cxk, cyk); alpha = p }
                4 -> { canvas.translate((1f - p) * -width * 0.6f, 0f); alpha = p }
                5 -> {
                    val bounce = if (p < 1f) (1f - p) * -height * 0.8f + sin(p * PI.toFloat()) * 6f * d else 0f
                    canvas.translate(0f, bounce); alpha = clamp(p * 1.5f)
                }
                6 -> { canvas.rotate((1f - p) * 180f, cxk, cyk); val s = max(0.01f, p); canvas.scale(s, s, cxk, cyk); alpha = p }
                7 -> { val s = abs(cos((1f - p) * PI.toFloat() / 2f)).coerceAtLeast(0.02f); canvas.scale(s, 1f, cxk, cyk); alpha = clamp(p * 2f) }
                9 -> alpha = p
            }
            val isPressed = pressed === k
            val base = if (k.type == T_CHAR) theme.key else theme.special
            fill.color = when {
                isPressed -> theme.accent
                k.type == T_ENTER -> theme.accent
                k.type == T_SHIFT && shift > 0 -> theme.accent
                else -> base
            }
            fill.alpha = (alpha * 255).toInt()
            val inflate = if (isPressed) 2f * d else 0f
            canvas.drawRoundRect(
                k.rect.left - inflate, k.rect.top - inflate, k.rect.right + inflate, k.rect.bottom + inflate, r, r, fill,
            )
            // זוהר עובר: פס בהיר שזז משמאל לימין
            if (introStyle == 8 && intro < 1f) {
                val bandX = intro * (width + 200f * d) - 100f * d
                val dist = abs(cxk - bandX)
                if (dist < 80f * d) {
                    fill.color = theme.accent
                    fill.alpha = ((1f - dist / (80f * d)) * 160).toInt()
                    canvas.drawRoundRect(k.rect, r, r, fill)
                }
            }
            text.color = if (isPressed || k.type == T_ENTER || (k.type == T_SHIFT && shift > 0)) theme.bgBottom else theme.keyText
            text.alpha = (alpha * 255).toInt()
            text.textSize = when {
                k.type == T_SPACE -> 13f * d
                k.label.length > 2 -> 14f * d
                else -> 21f * d
            }
            if (k.type == T_SPACE) text.alpha = (alpha * 150).toInt()
            val ty = cyk - (text.descent() + text.ascent()) / 2f
            canvas.drawText(k.label, cxk, ty, text)
            canvas.restore()
        }
        // גל בנגיעה
        if (rippleP < 1f) {
            ripple.color = theme.accent
            ripple.alpha = ((1f - rippleP) * 90).toInt()
            canvas.drawCircle(rippleX, rippleY, (10f + rippleP * 60f) * d, ripple)
        }
    }

    // ---------- נגיעות ----------

    private fun keyAt(x: Float, y: Float): Key? {
        keys.firstOrNull { it.rect.contains(x, y) }?.let { return it }
        // בין מקשים: הקרוב ביותר באותה שורה
        val row = ((y - gap) / keyH).toInt().coerceIn(0, rowsCount - 1)
        return keys.filter { it.row == row }.minByOrNull { abs(it.rect.centerX() - x) }
    }

    private fun startRipple(x: Float, y: Float) {
        rippleX = x; rippleY = y
        rippleAnim?.cancel()
        rippleAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            addUpdateListener { rippleP = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                val k = keyAt(e.getX(i), e.getY(i)) ?: return true
                stopRepeat()
                pressed = k
                pressedAt = System.currentTimeMillis()
                runCatching { performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }
                startRipple(e.getX(i), e.getY(i))
                press(k)
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                stopRepeat()
                pressed = null
                invalidate()
            }
            MotionEvent.ACTION_POINTER_UP -> invalidate()
        }
        return true
    }

    private fun stopRepeat() {
        repeatHandler.removeCallbacks(repeatBack)
        repeatHandler.removeCallbacks(longLang)
    }

    /** מקש נלחץ: אותיות נכתבות מיד בנגיעה (הקלדה מהירה עם שתי אצבעות) */
    private fun press(k: Key) {
        when (k.type) {
            T_CHAR -> {
                svc.onChar(k.label)
                if (mode == EN && shift == 1) { shift = 0; rebuild() }
            }
            T_BACK -> {
                svc.onBackspace()
                repeatHandler.postDelayed(repeatBack, 420)
            }
            T_SHIFT -> { shift = (shift + 1) % 3; rebuild() }
            T_ENTER -> svc.onEnter()
            T_SPACE -> svc.onSpace()
            T_LANG -> {
                svc.onLang()
                // לחיצה ארוכה: בחירת מקלדת אחרת. הקיצור עובד גם כשהמקש החליף שפה
                repeatHandler.postDelayed(longLang, 600)
            }
            T_SYM -> { mode = SYM; rebuild() }
            T_ABC -> { mode = lang; shift = 0; rebuild() }
        }
    }

    override fun onDetachedFromWindow() {
        stopRepeat()
        introAnim?.cancel()
        rippleAnim?.cancel()
        super.onDetachedFromWindow()
    }
}
