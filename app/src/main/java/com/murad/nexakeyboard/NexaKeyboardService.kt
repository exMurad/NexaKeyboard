package com.murad.nexakeyboard

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import java.util.ArrayDeque
import java.util.Locale

sealed class UiKey {
    data class Char(val def: KeyDef) : UiKey()
    data class Special(val type: SpecialKey, val label: String, val weight: Float = 1f) : UiKey()
}

enum class SpecialKey {
    SHIFT, DELETE, LANG, SYMBOLS, ABC, EMOJI, SPACE, ENTER, DOT,
    MIC, GRAMMAR, TONE, REWRITE, ASKAI, PASTE, UNDO, REDO, CLIPBOARD, PHRASES, SETTINGS
}

enum class Mode {
    BANGLA, ENGLISH, SYMBOLS, EMOJI, CLIPBOARD, PHRASES
}

/**
 * NexaKeyboard — version 2.4 (mic permission fix, shorter keyboard,
 * clearer Gemini key UX).
 *
 * The keyboard is now FLAT like Gboard: letter keys have no grey
 * boxes at all — just the letter on the dark (#202124) or light
 * (#F1F3F4) background. Only the spacebar (dark grey pill) and the
 * Enter key (blue pill) have a background. Each key also shows a
 * small secondary symbol in its top corner, like Gboard's long-press
 * alternates (tap = main letter, long-press = secondary symbol).
 *
 * Bangla is Gboard's DIRECT Bengali layout: the alphabet in order
 * (অ আ ই ঈ উ ঊ এ ঐ ও ঔ / ক খ গ ঘ ঙ চ ছ জ ঝ ঞ / ট ঠ ড ঢ ণ ত থ দ ধ ন /
 * প ফ ব ভ ম য র ল শ ষ / স হ ড় ঢ় য় ৎ ং ঃ). Shift shows vowel signs,
 * hasanta / conjuncts, numerals and punctuation. There is no Bijoy
 * QWERTY layout any more (removed in v2.5.15 — Murad asked for it
 * to be deleted; only the direct layout remains).
 *
 * Keeps v2.2: icon-only slim toolbar (reorderable/hideable),
 * clipboard preview chip, voice typing + Gemini, Grammar Fix,
 * Tone Change, Quick Phrases, per-language autocorrect, theme
 * editor. No glide typing.
 *
 * Pre-base signs: ি / ে / ৈ are stored BEFORE their consonant in
 * Unicode order, so if one is tapped before its consonant the
 * service holds it as composing text and commits it right after the
 * next consonant (কি = ি then ক, কে = ে then ক). In the direct
 * Gboard layout the signs are usually tapped AFTER the consonant
 * (ক then ি = কি), because Unicode order consonant + sign renders
 * the same way. ো forms naturally: ে + consonant + া = ো.
 * Conjuncts: হসন্ত (্) then consonant (ক্ত = ক + ্ + ত).
 *
 * Undo/Redo limit: a stack of the last 20 edits, each a snapshot of
 * the text before the cursor (up to 500 characters). Text after the
 * cursor is not touched by Undo/Redo.
 */
class NexaKeyboardService : InputMethodService() {

    private var mode = Mode.BANGLA
    private var lastLangMode = Mode.BANGLA
    private var shift = false
    private var pendingPreBase: String? = null

    private var darkTheme = true
    private var keyColour = "grey"
    private var keyShape = "rounded"
    private var keyHeightDp = 54
    private var keyFontSizeSp = 22f
    private var autocorrectBangla = false
    private var autocorrectEnglish = true
    private var toolbarOrder = SettingsStore.DEFAULT_TOOLBAR_ORDER
    private var showNumberRow = true

    private val suggestionViews = mutableListOf<TextView>()
    private var clipboardChipView: TextView? = null
    private var clipboardFullText: String? = null
    // v2.5.14 — সাজেশন স্ট্রিপের রেফারেন্স (visibility ঠিক করতে)
    // আর চিপ থেকে শেষ পেস্ট করা লেখা (সেটা আর চিপে দেখাবে না)।
    private var suggestionStripView: View? = null
    private var lastPastedClipboardText: String? = null
    // v2.5.15 — নতুন কপি সাথে সাথে সাজেশন বারে: ক্লিপবোর্ডের বদল
    // নিজে থেকে শুনে চিপ refresh করা হয়। নতুন করে কপি মানেই নতুন
    // জিনিস — তাই আগের পেস্টের দাগ (lastPastedClipboardText) মুছে
    // দেওয়া হয়, হুবহু একই লেখা আবার কপি করলেও এবার চিপে দেখাবে।
    private val clipboardListener =
        ClipboardManager.OnPrimaryClipChangedListener {
            lastPastedClipboardText = null
            // ইনপুট ভিউ না থাকলে updateSuggestions চুপচাপ কিছু
            // করে না (chip/strip null হলে early return)।
            updateSuggestions()
        }
    /** While voice typing is active, the middle suggestion shows the
     *  live status ("শুনছি…" or "AI ঠিক করছে…") instead of word
     *  suggestions. v2.5.11 — বলা কথা আর কোথাও দেখানো হয় না;
     *  মাইক শুধু শোনে, থামলে ঠিক করা লেখা একবারে বসে। */
    private var voiceStatus: String? = null
    private val undoStack = ArrayDeque<String>()
    private val redoStack = ArrayDeque<String>()
    private var speechRecognizer: SpeechRecognizer? = null
    // v2.5.7 — একটানা ভয়েস টাইপিং: মাইক টগল, সেগমেন্ট শেষে আবার শোনা।
    private var isVoiceListening = false
    private var voiceIntent: Intent? = null
    private var voiceErrorStreak = 0
    // v2.5.9 — restart-এ হার মানবে না: সেগমেন্ট শুরু ব্যর্থ হলে
    // সর্বোচ্চ ৫ বার চেষ্টা (দেরি বাড়িয়ে), অজানা error কোড
    // পরপর ৫ বার এলে তবেই থামা। সফল ফলাফল/partial এলে রিসেট।
    private var voiceRestartAttempts = 0
    private var voiceUnknownErrorStreak = 0
    // v2.5.11 — শুনে জমাও, থামলে ঠিক করে বসাও: কথা বলার সময়
    // ফিল্ডে/সাজেশন বারে কিছু ওঠে না; প্রতিটি সেগমেন্ট
    // voiceSegments-এ জমা হয়, আর চলমান সেগমেন্টের শেষ partial
    // voicePendingPartial-এ থাকে। মাইক বন্ধ করলে পুরো জমানো
    // লেখা একসাথে Gemini-তে ঠিক হয়ে (ভাষা, দাঁড়ি-কমা, "?")
    // তারপর মেসেজ ঘরে বসে।
    private val voiceSegments = mutableListOf<String>()
    private var voicePendingPartial: String? = null
    // v2.5.13 — চলমান সেগমেন্টের যে অংশটুকু ইতিমধ্যে
    // voiceSegments-এ জমা হয়েছে (harvestVoicePartial দেখো)।
    // লম্বা একটানা কথায় সেগমেন্ট একটাই থাকে, onResults আসে
    // না, আর প্রতিটা partial আগেরটাকে মুছে দেয় — তাই partial
    // আসার সাথে সাথেই জমাতে হয়, নইলে শুধু শেষ লাইন বাঁচে।
    private var voiceSegmentSaved: String = ""
    private var micButtonView: ImageButton? = null
    private val voiceRestartHandler = Handler(Looper.getMainLooper())
    private var voiceRestartRunnable: Runnable? = null

    override fun onCreate() {
        // v2.5.4-diag — সার্ভিসের ক্র্যাশও যাতে CrashActivity
        // দেখাতে পারে, সেজন্য সার্ভিস চালুর শুরুতেই হ্যান্ডলার।
        CrashHandler.install(this)
        super.onCreate()
        // v2.5.15 — ক্লিপবোর্ডের বদল শোনা: নতুন কিছু কপি করলেই
        // সাজেশন বারের চিপ সাথে সাথে নতুনটা দেখাবে (আগেরটা পেস্ট
        // করুক বা না করুক)।
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.addPrimaryClipChangedListener(clipboardListener)
    }

    override fun onCreateInputView(): View {
        loadSettings()
        return buildView()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        loadSettings()
        shift = false
        pendingPreBase = null
        updateSuggestions()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // v2.5.7 — কীবোর্ড বন্ধ হলে মাইকও থামবে, চালু থাকবে না।
        stopVoiceTyping()
        super.onFinishInputView(finishingInput)
    }

    override fun onDestroy() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.removePrimaryClipChangedListener(clipboardListener)
        stopHoldRepeat()
        stopVoiceTyping()
        super.onDestroy()
    }

    private fun loadSettings() {
        darkTheme = SettingsStore.isDarkTheme(this)
        keyColour = SettingsStore.keyColour(this)
        keyShape = SettingsStore.keyShape(this)
        keyHeightDp = when (SettingsStore.keyboardHeight(this)) {
            "medium" -> 46
            "tall" -> 52
            // v2.4 — default is now "short" (40dp): at the old default
            // (54dp, 7 rows) the keyboard covered the whole display.
            else -> 40
        }
        autocorrectBangla = SettingsStore.autocorrectBangla(this)
        autocorrectEnglish = SettingsStore.autocorrectEnglish(this)
        toolbarOrder = SettingsStore.toolbarOrder(this)
        showNumberRow = SettingsStore.showNumberRow(this)
        // v2.5 — key font size from Settings (Small/Medium/Large).
        keyFontSizeSp = when (SettingsStore.keyFontSize(this)) {
            "small" -> 20f
            "large" -> 24f
            else -> 22f
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    // ---------- colours / theme (Gboard-like, v2.1) ----------

    private fun bgColor() =
        if (darkTheme) Color.parseColor("#202124") else Color.parseColor("#F1F3F4")

    // v2.5.16 — শুধু ২টা রং: "white" (সাদা কি, দুই থিমেই)
    // আর "dark" (ডার্ক ধূসর কি)। আগের রং থাকলে dark ধরা হয়।
    private fun keyBg(): Int {
        return when (keyColour) {
            "white" -> Color.parseColor("#FFFFFF")
            else -> if (darkTheme) Color.parseColor("#3C4043") else Color.parseColor("#D0D0D0")
        }
    }

    private fun specialBg() =
        if (darkTheme) Color.parseColor("#5F6368") else Color.parseColor("#DADCE0")

    private fun textColor() =
        if (darkTheme) Color.parseColor("#E8EAED") else Color.parseColor("#202124")

    /** কি-র লেখার রং: সাদা কি-তে গাঢ় লেখা, নাহলে নরমাল
     *  textColor()। (কীবোর্ডের কি-গুলো flat/transparent, তাই
     *  textColor() নিজে বদলালে ডার্ক ব্যাকগ্রাউন্ডে লেখা
     *  অদৃশ্য হয়ে যেত — শুধু কি-র লেখায় এই নিয়ম।) */
    private fun keyTextColor() =
        if (keyColour == "white") Color.parseColor("#202124") else textColor()

    /** সাদা কি-তে ছোট চিহ্ন গাঢ় ধূসর, নাহলে আগের মতো। */
    private fun altTextColor() =
        if (keyColour == "white") Color.parseColor("#5F6368")
        else if (darkTheme) Color.parseColor("#9AA0A6") else Color.parseColor("#5F6368")

    /** v2.5.16 — সাজেশন লেখা নীল নয়, নরমাল ধূসর। */
    private fun suggestionColor() =
        if (darkTheme) Color.parseColor("#9AA0A6") else Color.parseColor("#5F6368")

    /** v2.5.16 — Enter বাটন নীল নয়, নরমাল ধূসর (specialBg)। */
    private fun enterBg() = specialBg()

    private fun enterTextColor() = textColor()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---------- hold-to-delete (v2.3) ----------

    private val repeatHandler = Handler(Looper.getMainLooper())
    private var repeatRunnable: Runnable? = null
    // v2.5.14 — true থাকলে চলমান action-টা hold-repeat-এর tick
    // (প্রথম প্রেস নয়)। DELETE শাখা এটা দেখে tick-গুলোতে undo
    // snapshot নেয় না — একবার চেপে ধরে মোছা পুরোটা একটাই undo
    // ধাপ হয়, প্রতিটা tick-এ IPC-ভারী snapshot নয়।

    private var holdRepeatTick = false

    /**
     * Hold-to-delete: run the action once now, then repeat it with
     * an ACCELERATING interval until stopHoldRepeat() is called
     * (finger lifted). First 800ms of holding: every 120ms;
     * 800–1600ms: every 60ms; after 1600ms: every 30ms. A quick
     * tap therefore deletes exactly one character, a short hold
     * deletes slowly, and a long hold speeds up.
     */
    private fun startHoldRepeat(action: () -> Unit) {
        stopHoldRepeat()
        holdRepeatTick = false
        action()
        val startTime = SystemClock.uptimeMillis()
        val r = object : Runnable {
            override fun run() {
                holdRepeatTick = true
                action()
                holdRepeatTick = false
                val elapsed = SystemClock.uptimeMillis() - startTime
                val delay = when {
                    elapsed < 800 -> 120L
                    elapsed < 1600 -> 60L
                    else -> 30L
                }
                repeatHandler.postDelayed(this, delay)
            }
        }
        repeatRunnable = r
        repeatHandler.postDelayed(r, 400)
    }

    private fun stopHoldRepeat() {
        repeatRunnable?.let { repeatHandler.removeCallbacks(it) }
        repeatRunnable = null
        holdRepeatTick = false
    }

    // ---------- view building ----------

    private fun buildView(): View {
        suggestionViews.clear()
        clipboardChipView = null
        clipboardFullText = null
        suggestionStripView = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor())
            setPadding(dp(4), dp(6), dp(4), dp(6))
        }

        // One slim Gboard-like toolbar row (32dp, flat, no grey key boxes),
        // icon-only so 5-6 items fit in one row. Only the visible items,
        // in the saved order from Settings, are rendered here.
        // v2.5.14 — ক্রম বদল: সাজেশন বার (স্ট্রিপ) উপরে, টুলবার তার
        // নিচে। তাই টুলবার আগে বানানো হলেও root-এ যোগ করা হয়
        // স্ট্রিপের পরে।
        if (mode == Mode.BANGLA || mode == Mode.ENGLISH) {
            val toolbar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setBackgroundColor(bgColor())
            }
            // v2.5.16 — রঙিন emoji নয়, সব ধূসর monochrome
            // আইকন: গ্লিফগুলো (✎ ✦ ↻ ↩ ↪) আগেই monochrome
            // টেক্সট, আর 🎭 📋 💬 📥 ⚙️-এর জায়গায় vector
            // drawable — tint textColor() (ধূসর)।
            for (item in toolbarOrder) {
                val type = when (item) {
                    "grammar" -> SpecialKey.GRAMMAR
                    "tone" -> SpecialKey.TONE
                    // v2.5 — Ask AI (Gemini, short Q&A) and Rewrite.
                    "askai" -> SpecialKey.ASKAI
                    "rewrite" -> SpecialKey.REWRITE
                    "clipboard" -> SpecialKey.CLIPBOARD
                    "phrases" -> SpecialKey.PHRASES
                    "paste" -> SpecialKey.PASTE
                    "undo" -> SpecialKey.UNDO
                    "redo" -> SpecialKey.REDO
                    "settings" -> SpecialKey.SETTINGS
                    else -> continue
                }
                val iconRes = when (item) {
                    "tone" -> R.drawable.ic_tone
                    "clipboard" -> R.drawable.ic_clipboard
                    "phrases" -> R.drawable.ic_chat
                    "paste" -> R.drawable.ic_paste
                    "settings" -> R.drawable.ic_settings
                    else -> null
                }
                val label = when (item) {
                    "grammar" -> "✎"
                    "askai" -> "✦"
                    "rewrite" -> "↻"
                    "undo" -> "↩"
                    "redo" -> "↪"
                    else -> null
                }
                val view = if (iconRes != null) {
                    makeToolbarIconButton(iconRes) { onSpecialKey(type) }
                } else {
                    makeToolbarButton(label ?: "") { onSpecialKey(type) }
                }
                toolbar.addView(
                    view,
                    LinearLayout.LayoutParams(0, dp(32), 1f)
                )
            }
            // v2.3 — mic at the TOP-RIGHT of the toolbar, like Gboard
            // (it used to sit in the bottom letter row).
            // v2.5.16 — WhatsApp-ধাঁচের মাইক vector আইকন (🎤/🔴
            // emoji নয়); শুনতে থাকলে আইকন লাল tint হয়।
            val micButton = makeToolbarIconButton(R.drawable.ic_mic) { toggleVoiceTyping() }
            micButtonView = micButton
            updateMicIcon()
            toolbar.addView(
                micButton,
                LinearLayout.LayoutParams(0, dp(32), 1f)
            )

            val strip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
            }
            suggestionStripView = strip
            // Clipboard preview chip (v2.2): first item of the strip.
            // Shows a short preview of whatever text is on the system
            // clipboard; tapping it pastes the full text. Hidden when
            // the clipboard is empty — the word suggestions stay.
            val chip = TextView(this).apply {
                gravity = Gravity.CENTER
                textSize = 14f
                setTextColor(suggestionColor())
                setPadding(dp(8), dp(6), dp(8), dp(6))
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(12).toFloat()
                    setColor(specialBg())
                }
                visibility = View.GONE
                setOnClickListener { onClipboardChipClicked() }
            }
            clipboardChipView = chip
            strip.addView(
                chip,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.2f)
            )
            repeat(3) {
                val tv = TextView(this).apply {
                    gravity = Gravity.CENTER
                    textSize = 16f
                    setTextColor(suggestionColor())
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                    setOnClickListener { onSuggestionClicked(text.toString()) }
                }
                suggestionViews.add(tv)
                strip.addView(
                    tv,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
            }
            root.addView(strip)
            // v2.5.14 — সাজেশন বার উপরে, টুলবার তার নিচে।
            root.addView(toolbar)
        }

        when (mode) {
            Mode.BANGLA, Mode.ENGLISH -> addLetterRows(root)
            Mode.SYMBOLS -> addSymbolRows(root)
            Mode.EMOJI -> addEmojiRows(root)
            Mode.CLIPBOARD -> addClipboardRows(root)
            Mode.PHRASES -> addPhraseRows(root)
        }
        // v2.5.14 — rebuild-এর পরেও স্ট্রিপের visibility ঠিক থাকুক
        // (refreshKeyboard-এ onStartInputView চলে না)।
        updateSuggestions()
        return root
    }

    private fun keyBackground(isSpecial: Boolean, isEnter: Boolean = false): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = if (keyShape == "square") 0f else dp(10).toFloat()
            setColor(
                when {
                    isEnter -> enterBg()
                    isSpecial -> specialBg()
                    else -> keyBg()
                }
            )
        }

    /** Flat toolbar button: same background as the keyboard, no key box. */
    private fun makeToolbarButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 15f
            isAllCaps = false
            minimumHeight = 0
            setTextColor(textColor())
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(0, 0, 0, 0)
            setOnClickListener { onClick() }
        }

    /** Flat toolbar icon button (v2.5.16): grey monochrome vector
     *  icon, tinted textColor() — no coloured emoji. */
    private fun makeToolbarIconButton(iconRes: Int, onClick: () -> Unit): ImageButton =
        ImageButton(this).apply {
            setImageResource(iconRes)
            setColorFilter(textColor())
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(0, 0, 0, 0)
            setOnClickListener { onClick() }
        }

    /**
     * One FLAT Gboard-style key: a vertical mini-layout with a tiny
     * secondary symbol (9sp, muted grey) at the top-right corner and
     * the big main letter (22sp) centred below — exactly the look
     * Murad showed in the Gboard screenshots. The key itself has a
     * TRANSPARENT background (no box at all); only the spacebar and
     * Enter key get a pill background via [bg].
     *
     * Tap types the main letter. Long-press types the secondary
     * symbol ([onLongClick]). If [holdRepeat] is set (Delete key),
     * the key uses touch handling instead of a click: press deletes
     * once, holding repeats it (see startHoldRepeat), lifting the
     * finger stops it — so a quick tap still deletes exactly one
     * character.
     */
    private fun makeKeyView(
        label: String,
        alt: String?,
        weight: Float,
        textSizeSp: Float,
        onClick: () -> Unit,
        onLongClick: (() -> Unit)? = null,
        bg: GradientDrawable? = null,
        textColorOverride: Int? = null,
        holdRepeat: (() -> Unit)? = null,
        // v2.5.16 — iconRes থাকলে লেখার বদলে ধূসর vector
        // আইকন দেখায় (🌐/😀-এর জায়গায়); rowHeightDp দিয়ে
        // সারির উচ্চতা বদলানো যায় (বাংলা কি ছোট করতে)।
        iconRes: Int? = null,
        rowHeightDp: Int = keyHeightDp
    ): View {
        // v2.5.16 — ছোট সারিতে (বাংলা) ভেতরের ব্যবধান আর
        // ছোট চিহ্নও একই অনুপাতে ছোট হয়, নাহলে লেখা আঁটে না।
        val hScale = rowHeightDp.toFloat() / keyHeightDp
        val key = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            if (bg != null) background = bg else setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(0, dp(rowHeightDp), weight).apply {
                setMargins(dp(2), (dp(3) * hScale).toInt().coerceAtLeast(1), dp(2), (dp(3) * hScale).toInt().coerceAtLeast(1))
            }
            isClickable = true
            isFocusable = false
        }
        val altView = TextView(this).apply {
            text = alt ?: ""
            textSize = 9f * hScale
            setTextColor(altTextColor())
            gravity = Gravity.END
            setPadding(0, 0, dp(4), 0)
        }
        val mainView: View = if (iconRes != null) {
            ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(textColorOverride ?: textColor())
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                layoutParams = LinearLayout.LayoutParams(
                    (dp(24) * hScale).toInt(), (dp(24) * hScale).toInt()
                ).apply {
                    gravity = Gravity.CENTER
                }
            }
        } else {
            TextView(this).apply {
                text = label
                textSize = textSizeSp
                setTextColor(textColorOverride ?: textColor())
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
            }
        }
        key.addView(
            altView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (dp(11) * hScale).toInt().coerceAtLeast(7)
            )
        )
        key.addView(
            mainView,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        if (holdRepeat != null) {
            key.setOnTouchListener { _, event ->
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startHoldRepeat(holdRepeat)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        stopHoldRepeat()
                        true
                    }
                    else -> true
                }
            }
        } else {
            key.setOnClickListener { onClick() }
            if (onLongClick != null) {
                key.setOnLongClickListener {
                    onLongClick()
                    true
                }
            }
        }
        return key
    }

    /** Current-language label for the spacebar, Gboard-style. */
    private fun spaceLabel(): String {
        val langMode = if (mode == Mode.BANGLA || mode == Mode.ENGLISH) mode else lastLangMode
        return if (langMode == Mode.BANGLA) "বাংলা" else "English"
    }

    private fun makeButton(
        label: String,
        weight: Float,
        isSpecial: Boolean,
        textSizeSp: Float,
        onClick: () -> Unit,
        isEnter: Boolean = false
    ): Button = Button(this).apply {
        text = label
        textSize = textSizeSp
        isAllCaps = false
        minimumHeight = 0
        setTextColor(if (isEnter) enterTextColor() else keyTextColor())
        background = keyBackground(isSpecial, isEnter)
        setPadding(0, 0, 0, 0)
        layoutParams = LinearLayout.LayoutParams(0, dp(keyHeightDp), weight).apply {
            setMargins(dp(3), dp(5), dp(3), dp(5))
        }
        setOnClickListener { onClick() }
    }

    // v2.5.16 — heightScale: বাংলায় অক্ষরের সারি বেশি বলে
    // কি ছোট করে মোট উচ্চতা ইংরেজির সমান করা হয় (1f = নরমাল)।
    private fun addRow(root: LinearLayout, keys: List<UiKey>, textSizeSp: Float = 22f, heightScale: Float = 1f) {
        // v2.5 — letter rows use the default size (22f), which now
        // follows the Settings font-size choice (Small 20 / Medium 22
        // / Large 24). Number/symbol rows pass their own size.
        // v2.5.16 — ছোট কি-তে লেখাও একই অনুপাতে ছোট হয়।
        val rowTextSize = (if (textSizeSp == 22f) keyFontSizeSp else textSizeSp) * heightScale
        val rowKeyHeight = (keyHeightDp * heightScale).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        for (k in keys) {
            when (k) {
                is UiKey.Char -> {
                    val def = k.def
                    // v2.2 — Bangla mode shows BENGALI letters on the
                    // keys, like Gboard: the label is the Bengali
                    // character the key types (output / shiftOutput).
                    // English mode keeps the English letters.
                    val label = if (mode == Mode.BANGLA) {
                        if (shift) def.shiftOutput ?: def.output else def.output
                    } else if (shift && def.shiftLabel != null) {
                        def.shiftLabel
                    } else {
                        def.label
                    }
                    // v2.3 — small secondary symbol in the key corner.
                    // The layout's own alt (long-press types it).
                    val alt = def.alt
                    val longPress: (() -> Unit)? =
                        if (alt != null) {
                            { commitAlt(alt) }
                        } else {
                            null
                        }
                    // v2.5.16 — সাদা কি: সাদা ব্যাকগ্রাউন্ড + গাঢ়
                    // লেখা; ডার্ক কি আগের মতোই flat/transparent।
                    val letterBg = if (keyColour == "white") letterKeyBg() else null
                    row.addView(
                        makeKeyView(
                            label, alt, 1f, rowTextSize, { onCharKey(def) }, longPress,
                            bg = letterBg, textColorOverride = keyTextColor(),
                            rowHeightDp = rowKeyHeight
                        )
                    )
                }
                is UiKey.Special -> {
                    // v2.5.16 — ছোট সারিতে (বাংলা) ফাংশন কি-র
                    // লেখাও একই অনুপাতে ছোট হয়।
                    val size = (when (k.type) {
                        SpecialKey.SPACE -> 13f
                        else -> 17f
                    }) * heightScale
                    // Spacebar and Enter are pills (Gboard); the other
                    // function keys are flat, like the letter keys.
                    val pillBg: GradientDrawable? = when (k.type) {
                        SpecialKey.SPACE -> GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dp(24).toFloat()
                            setColor(specialBg())
                        }
                        SpecialKey.ENTER -> GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            cornerRadius = dp(24).toFloat()
                            setColor(enterBg())
                        }
                        else -> null
                    }
                    val textOverride =
                        if (k.type == SpecialKey.ENTER) enterTextColor() else null
                    val holdRepeat: (() -> Unit)? =
                        if (k.type == SpecialKey.DELETE) {
                            { onSpecialKey(SpecialKey.DELETE) }
                        } else {
                            null
                        }
                    // v2.5.16 — 🌐/😀 emoji নয়, ধূসর vector আইকন।
                    val iconRes = when (k.type) {
                        SpecialKey.LANG -> R.drawable.ic_globe
                        SpecialKey.EMOJI -> R.drawable.ic_smiley
                        else -> null
                    }
                    // v2.5.16 — LANG কি হোল্ড করলে ইনপুট মেথড
                    // পিকার খোলে (অন্য কীবোর্ড বেছে নেওয়া যায়)।
                    val longPress: (() -> Unit)? =
                        if (k.type == SpecialKey.LANG) {
                            { showInputMethodPicker() }
                        } else {
                            null
                        }
                    row.addView(
                        makeKeyView(
                            k.label, null, k.weight, size,
                            { onSpecialKey(k.type) }, longPress,
                            pillBg, textOverride, holdRepeat,
                            iconRes, rowKeyHeight
                        )
                    )
                }
            }
        }
        root.addView(row)
    }

    /** সাদা কি-র ব্যাকগ্রাউন্ড (v2.5.16): সাদা, কি-র আকার
     *  অনুযায়ী গোল/চৌকো। */
    private fun letterKeyBg(): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = if (keyShape == "square") 0f else dp(10).toFloat()
            setColor(Color.parseColor("#FFFFFF"))
        }

    /** ভাষা কি হোল্ড করলে Android-এর ইনপুট মেথড পিকার খোলে,
     *  যাতে অন্যান্য অ্যাক্টিভ কীবোর্ড দেখে বেছে নেওয়া যায়। */
    private fun showInputMethodPicker() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showInputMethodPicker()
    }

    private fun addLetterRows(root: LinearLayout) {
        val isBangla = mode == Mode.BANGLA
        if (isBangla) {
            // v2.3 — Gboard direct Bengali layout: the alphabet in
            // order, exactly like Murad's Gboard screenshot. (v2.5.15 —
            // Bijoy layout deleted; this is the only Bangla layout.)
            // v2.5.16 — বাংলায় অক্ষরের সারি বেশি (নম্বর সারিসহ
            // ৬ সারি; ইংরেজিতে ৪ সারি) বলে একই কি-উচ্চতায়
            // বাংলা কীবোর্ড অনেক লম্বা হয়ে যেত। তাই বাংলায়
            // কি-র উচ্চতা আনুপাতিকভাবে ছোট করা হয়, যাতে মোট
            // উচ্চতা ইংরেজির সমান হয়। নিচের shared bottom row
            // আর উপরের টুলবার/সাজেশন স্ট্রিপ দুই ভাষায় একই,
            // তাই শুধু অক্ষর-সারির ব্লকটা মেলালেই হয়।
            val englishRows = if (showNumberRow) 4 else 3
            val banglaRows = if (showNumberRow) 6 else 5
            val banglaScale = englishRows.toFloat() / banglaRows
            if (showNumberRow) {
                addRow(root, GboardBanglaLayout.numberRow.map { UiKey.Char(it) }, 18f, banglaScale)
            }
            if (shift) {
                // Shift layer: vowel signs, hasanta/conjuncts, numerals.
                addRow(root, GboardBanglaLayout.shiftRow1.map { UiKey.Char(it) }, 22f, banglaScale)
                addRow(root, GboardBanglaLayout.shiftRow2.map { UiKey.Char(it) }, 22f, banglaScale)
                addRow(root, GboardBanglaLayout.shiftRow3.map { UiKey.Char(it) }, 22f, banglaScale)
                addRow(root, GboardBanglaLayout.shiftRow4.map { UiKey.Char(it) }, 22f, banglaScale)
                addRow(
                    root,
                    listOf(UiKey.Special(SpecialKey.SHIFT, "⇪", 1.5f)) +
                        GboardBanglaLayout.shiftRow5.map { UiKey.Char(it) } +
                        listOf(UiKey.Special(SpecialKey.DELETE, "⌫", 1.5f)),
                    22f, banglaScale
                )
            } else {
                addRow(root, GboardBanglaLayout.row1.map { UiKey.Char(it) }, 22f, banglaScale)
                addRow(root, GboardBanglaLayout.row2.map { UiKey.Char(it) }, 22f, banglaScale)
                addRow(root, GboardBanglaLayout.row3.map { UiKey.Char(it) }, 22f, banglaScale)
                addRow(root, GboardBanglaLayout.row4.map { UiKey.Char(it) }, 22f, banglaScale)
                addRow(
                    root,
                    listOf(UiKey.Special(SpecialKey.SHIFT, "⇧", 1.5f)) +
                        GboardBanglaLayout.row5.map { UiKey.Char(it) } +
                        listOf(UiKey.Special(SpecialKey.DELETE, "⌫", 1.5f)),
                    22f, banglaScale
                )
            }
            addBottomRow(root, isBangla = true)
            return
        }
        // English — unchanged row structure.
        val numbers = EnglishLayout.numberRow
        val r1 = EnglishLayout.row1
        val r2 = EnglishLayout.row2
        val r3 = EnglishLayout.row3

        if (showNumberRow) addRow(root, numbers.map { UiKey.Char(it) }, 18f)
        addRow(root, r1.map { UiKey.Char(it) })
        addRow(root, r2.map { UiKey.Char(it) })
        addRow(
            root,
            listOf(UiKey.Special(SpecialKey.SHIFT, if (shift) "⇪" else "⇧", 1.5f)) +
                r3.map { UiKey.Char(it) } +
                listOf(UiKey.Special(SpecialKey.DELETE, "⌫", 1.5f))
        )
        addBottomRow(root, isBangla)
    }

    /**
     * Bottom row, Gboard-style: ?123, globe (language switch), emoji,
     * Space pill (language name), '.', blue Enter pill. The mic is NOT
     * here any more — in v2.3 it sits at the top-right of the toolbar.
     */
    private fun addBottomRow(root: LinearLayout, isBangla: Boolean) {
        addRow(
            root,
            listOf(
                UiKey.Special(SpecialKey.SYMBOLS, if (isBangla) "?১২৩" else "?123", 1.5f),
                UiKey.Special(SpecialKey.LANG, "", 1.2f),
                UiKey.Special(SpecialKey.EMOJI, "", 1.1f),
                UiKey.Special(SpecialKey.SPACE, spaceLabel(), 3f),
                UiKey.Special(SpecialKey.DOT, if (isBangla) "।" else ".", 1f),
                UiKey.Special(SpecialKey.ENTER, "⏎", 1.2f)
            )
        )
    }

    private fun addSymbolRows(root: LinearLayout) {
        addRow(root, SymbolsLayout.row1.map { UiKey.Char(it) })
        addRow(root, SymbolsLayout.row2.map { UiKey.Char(it) })
        addRow(root, SymbolsLayout.row3.map { UiKey.Char(it) })
        addRow(root, SymbolsLayout.row4.map { UiKey.Char(it) })
        addRow(
            root,
            listOf(
                UiKey.Special(SpecialKey.ABC, "ABC", 1.5f),
                UiKey.Special(SpecialKey.LANG, if (lastLangMode == Mode.BANGLA) "EN" else "বাং", 1.2f),
                UiKey.Special(SpecialKey.SPACE, spaceLabel(), 4f),
                UiKey.Special(SpecialKey.ENTER, "⏎", 1.2f)
            )
        )
    }

    private fun addEmojiRows(root: LinearLayout) {
        for (chunk in EmojiList.emojis.chunked(8)) {
            addRow(root, chunk.map { UiKey.Char(KeyDef(it, it)) })
        }
        addRow(
            root,
            listOf(
                UiKey.Special(SpecialKey.ABC, "ABC", 1.5f),
                UiKey.Special(SpecialKey.LANG, if (lastLangMode == Mode.BANGLA) "EN" else "বাং", 1.2f),
                UiKey.Special(SpecialKey.SPACE, spaceLabel(), 4f),
                UiKey.Special(SpecialKey.ENTER, "⏎", 1.2f)
            )
        )
    }

    private fun addClipboardRows(root: LinearLayout) {
        // Pick up whatever is on the system clipboard right now.
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val current = cm?.primaryClip?.getItemAt(0)?.text?.toString()
        if (!current.isNullOrBlank()) SettingsStore.addClipboardItem(this, current)

        val items = SettingsStore.clipboardHistory(this)
        if (items.isEmpty()) {
            root.addView(TextView(this).apply {
                text = "ক্লিপবোর্ড খালি — আগে কিছু কপি করুন"
                textSize = 16f
                setTextColor(textColor())
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(16), dp(8), dp(16))
            })
        }
        for (item in items) {
            val label = if (item.length > 32) item.take(30) + "…" else item
            root.addView(makeButton(label, 1f, false, 15f, {
                pushUndoSnapshot()
                currentInputConnection?.commitText(item, 1)
                SettingsStore.addClipboardItem(this, item)
                mode = lastLangMode
                refreshKeyboard()
            }))
        }
        addRow(
            root,
            listOf(
                UiKey.Special(SpecialKey.ABC, "ABC", 1.5f),
                UiKey.Special(SpecialKey.SPACE, spaceLabel(), 4f),
                UiKey.Special(SpecialKey.ENTER, "⏎", 1.2f)
            )
        )
    }

    private fun addPhraseRows(root: LinearLayout) {
        val phrases = SettingsStore.quickPhrases(this)
        for (phrase in phrases) {
            root.addView(makeButton(phrase, 1f, false, 16f, {
                pushUndoSnapshot()
                currentInputConnection?.commitText("$phrase ", 1)
                mode = lastLangMode
                refreshKeyboard()
            }))
        }
        addRow(
            root,
            listOf(
                UiKey.Special(SpecialKey.ABC, "ABC", 1.5f),
                UiKey.Special(SpecialKey.SPACE, spaceLabel(), 4f),
                UiKey.Special(SpecialKey.ENTER, "⏎", 1.2f)
            )
        )
    }

    // ---------- Undo / Redo ----------

    private fun textBeforeCursor(): String =
        currentInputConnection?.getTextBeforeCursor(500, 0)?.toString() ?: ""

    private fun pushUndoSnapshot() {
        val text = textBeforeCursor()
        if (undoStack.lastOrNull() == text) return
        undoStack.addLast(text)
        while (undoStack.size > 20) undoStack.removeFirst()
        redoStack.clear()
    }

    private fun replaceBeforeCursor(text: String) {
        val ic = currentInputConnection ?: return
        val current = textBeforeCursor()
        if (current.isNotEmpty()) ic.deleteSurroundingText(current.length, 0)
        if (text.isNotEmpty()) ic.commitText(text, 1)
    }

    private fun doUndo() {
        if (undoStack.isEmpty()) {
            toast("আর Undo করা যাবে না")
            return
        }
        val current = textBeforeCursor()
        redoStack.addLast(current)
        val target = undoStack.removeLast()
        replaceBeforeCursor(target)
        updateSuggestions()
    }

    private fun doRedo() {
        if (redoStack.isEmpty()) {
            toast("আর Redo করা যাবে না")
            return
        }
        val current = textBeforeCursor()
        undoStack.addLast(current)
        val target = redoStack.removeLast()
        replaceBeforeCursor(target)
        updateSuggestions()
    }

    // ---------- key handling ----------

    /**
     * Commit one Bengali character, honouring the pre-base rules:
     * ি / ে / ৈ tapped AFTER a Bengali consonant commit straight away
     * (ক then ি = কি); tapped with no consonant before the cursor they
     * are held as pending composing text and committed after the next
     * consonant (ি then ক = কি). Used both by normal key taps and by
     * long-press alternates.
     */
    private fun commitBangla(out: String, isConsonant: Boolean, isPreBase: Boolean) {
        val ic = currentInputConnection ?: return
        if (isPreBase) {
            if (pendingPreBase != null) ic.commitText(pendingPreBase!!, 1)
            pendingPreBase = null
            val before = currentInputConnection
                ?.getTextBeforeCursor(1, 0)?.toString()?.lastOrNull()
            if (before != null && isBengaliConsonant(before)) {
                ic.commitText(out, 1)
            } else {
                pendingPreBase = out
                ic.setComposingText(out, 1)
            }
        } else if (pendingPreBase != null) {
            val pending = pendingPreBase!!
            pendingPreBase = null
            if (isConsonant) {
                ic.commitText(out + pending, 1)
            } else {
                ic.commitText(pending, 1)
                ic.commitText(out, 1)
            }
        } else {
            ic.commitText(out, 1)
        }
    }

    /** Long-press a key: type its small secondary symbol. A Latin
     *  letter is never typed in Bangla mode (safety guard — the
     *  direct layout has no Latin alternates). */
    private fun commitAlt(alt: String) {
        if (mode == Mode.BANGLA && alt.length == 1 && alt[0] in 'a'..'z') return
        pushUndoSnapshot()
        if (mode == Mode.BANGLA) {
            val ch = alt.firstOrNull()
            commitBangla(
                alt,
                isConsonant = ch != null && isBengaliConsonant(ch),
                isPreBase = alt == "ি" || alt == "ে" || alt == "ৈ"
            )
        } else {
            currentInputConnection?.commitText(alt, 1)
        }
        updateSuggestions()
    }

    private fun onCharKey(def: KeyDef) {
        val ic = currentInputConnection ?: return
        pushUndoSnapshot()
        val out = if (shift) def.shiftOutput ?: def.output else def.output
        val outIsConsonant = if (shift) def.shiftIsConsonant else def.isConsonant
        val outIsPreBase = if (shift) def.shiftIsPreBase else def.isPreBase

        if (mode == Mode.BANGLA) {
            commitBangla(out, outIsConsonant, outIsPreBase)
        } else {
            ic.commitText(out, 1)
        }

        if (shift) {
            shift = false
            refreshKeyboard()
        } else {
            updateSuggestions()
        }
    }

    private fun onSpecialKey(type: SpecialKey) {
        val ic = currentInputConnection
        when (type) {
            SpecialKey.SHIFT -> {
                shift = !shift
                refreshKeyboard()
            }
            SpecialKey.DELETE -> {
                // v2.5.14 — undo snapshot শুধু প্রতি প্রেসে একবার
                // (hold-repeat-এর tick-গুলোতে নয়)।
                if (!holdRepeatTick) pushUndoSnapshot()
                if (pendingPreBase != null) {
                    pendingPreBase = null
                    ic?.finishComposingText()
                } else {
                    // v2.5.14 — সিলেকশন থাকলে পুরো সিলেক্ট করা
                    // লেখাটা একসাথে মুছে দাও: deleteSurroundingText
                    // সিলেকশন মোছে না, তাই commitText("", 1) দিয়ে
                    // মুছতে হয় (composing থাকলে আগে শেষ করে নাও)।
                    val selected = ic?.getSelectedText(0)?.toString()
                    if (!selected.isNullOrEmpty()) {
                        ic?.finishComposingText()
                        ic?.commitText("", 1)
                    } else {
                        ic?.deleteSurroundingText(1, 0)
                    }
                }
                updateSuggestions()
            }
            SpecialKey.LANG -> {
                flushPending()
                mode = if (mode == Mode.BANGLA) Mode.ENGLISH else Mode.BANGLA
                lastLangMode = mode
                shift = false
                refreshKeyboard()
            }
            SpecialKey.SYMBOLS -> {
                flushPending()
                mode = Mode.SYMBOLS
                shift = false
                refreshKeyboard()
            }
            SpecialKey.ABC -> {
                flushPending()
                mode = lastLangMode
                shift = false
                refreshKeyboard()
            }
            SpecialKey.EMOJI -> {
                flushPending()
                mode = Mode.EMOJI
                refreshKeyboard()
            }
            SpecialKey.CLIPBOARD -> {
                flushPending()
                mode = Mode.CLIPBOARD
                refreshKeyboard()
            }
            SpecialKey.PHRASES -> {
                flushPending()
                mode = Mode.PHRASES
                refreshKeyboard()
            }
            SpecialKey.SPACE -> {
                flushPending()
                pushUndoSnapshot()
                ic?.commitText(" ", 1)
                updateSuggestions()
            }
            SpecialKey.DOT -> {
                flushPending()
                pushUndoSnapshot()
                ic?.commitText(if (mode == Mode.BANGLA) "।" else ".", 1)
                updateSuggestions()
            }
            SpecialKey.ENTER -> {
                flushPending()
                ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
            }
            SpecialKey.MIC -> toggleVoiceTyping()
            SpecialKey.GRAMMAR -> runGrammarFix()
            SpecialKey.TONE -> runToneChange()
            SpecialKey.REWRITE -> runRewrite()
            SpecialKey.ASKAI -> runAskAi()
            SpecialKey.SETTINGS -> openSettings()
            SpecialKey.PASTE -> doPaste()
            SpecialKey.UNDO -> doUndo()
            SpecialKey.REDO -> doRedo()
        }
    }

    private fun flushPending() {
        val p = pendingPreBase
        if (p != null) {
            pendingPreBase = null
            currentInputConnection?.commitText(p, 1)
        }
    }

    /** Bengali consonants: ক–হ (U+0995–U+09B9) and ড়, ঢ়, য় (U+09DC–U+09DF). */
    private fun isBengaliConsonant(ch: Char): Boolean =
        (ch in '\u0995'..'\u09B9') || (ch in '\u09DC'..'\u09DF')

    private fun refreshKeyboard() {
        stopHoldRepeat()
        setInputView(buildView())
        updateSuggestions()
    }

    /**
     * v2.2 — ⚙️ settings icon in the toolbar. Opens the NexaKeyboard
     * Settings screen (MainActivity) straight from the keyboard, so
     * Murad never has to leave the app he is typing in and open
     * NexaKeyboard from the launcher. A service is not an activity,
     * so the Intent needs FLAG_ACTIVITY_NEW_TASK. Any pending
     * pre-base sign is committed first, so nothing typed is lost.
     */
    private fun openSettings() {
        flushPending()
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    // ---------- Paste / clipboard ----------

    private fun doPaste() {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.getItemAt(0)?.text?.toString()
        if (text.isNullOrEmpty()) {
            toast("ক্লিপবোর্ড খালি")
            return
        }
        pushUndoSnapshot()
        currentInputConnection?.commitText(text, 1)
        SettingsStore.addClipboardItem(this, text)
        // v2.5.14 — টুলবারের 📥 দিয়ে পেস্ট করলেও চিপে আর দেখাবে না।
        lastPastedClipboardText = text
        updateSuggestions()
    }

    // ---------- Voice typing ----------

    /**
     * v2.4 — no-beep voice typing: the recognizer service plays a
     * short beep when listening starts (and some builds beep again
     * while listening). Mute the streams it uses before
     * startListening() and unmute as soon as the session ends, so
     * voice typing is silent. Muting is restored in onResults,
     * onError, the startListening catch, and onDestroy — the phone's
     * normal sound is never left muted.
     */
    private fun setVoiceBeepsMuted(muted: Boolean) {
        try {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.setStreamMute(AudioManager.STREAM_MUSIC, muted)
            am.setStreamMute(AudioManager.STREAM_NOTIFICATION, muted)
            am.setStreamMute(AudioManager.STREAM_SYSTEM, muted)
        } catch (e: Exception) {
            // Muting is best-effort only; never break voice typing.
        }
    }

    /**
     * v2.5.7 — একটানা ভয়েস টাইপিং (টগল মাইক): মাইক বাটনে একবার
     * চাপলে শোনা শুরু, আবার চাপলে তবেই থামে। SpeechRecognizer এক
     * সেগমেন্টেই থামে (onResults / নীরবতা-timeout), তাই প্রতিটি
     * সেগমেন্ট শেষে নতুন recognizer দিয়ে আবার শোনা শুরু করা হয় —
     * ব্যবহারকারী থামানো পর্যন্ত চলতেই থাকে। শোনার পুরো সেশন
     * জুড়ে বিপ মিউট থাকে; শুধু চূড়ান্তভাবে থামলেই মিউট খোলে।
     */
    private fun toggleVoiceTyping() {
        if (isVoiceListening) stopVoiceTyping() else startVoiceTyping()
    }

    /** চূড়ান্তভাবে ভয়েস টাইপিং থামানো: restart রদ, recognizer
     *  destroy, মিউট খোলা, স্ট্যাটাস ও মাইক আইকন স্বাভাবিক। */
    private fun stopVoiceTyping() {
        isVoiceListening = false
        voiceRestartAttempts = 0
        voiceUnknownErrorStreak = 0
        voiceErrorStreak = 0
        voiceRestartRunnable?.let { voiceRestartHandler.removeCallbacks(it) }
        voiceRestartRunnable = null
        speechRecognizer?.destroy()
        speechRecognizer = null
        setVoiceBeepsMuted(false)
        updateMicIcon()
        // v2.5.11 — থামার সময় জমানো লেখা ঠিক করে বসাও (থাকলে)।
        // commitVoiceBuffer নিজেই স্ট্যাটাস দেখায় ("AI ঠিক করছে…")
        // বা মোছে, তাই এখানে setVoiceStatus(null) ডাকা হয় না।
        commitVoiceBuffer()
    }

    /** টুলবারের মাইক আইকন: শুনতে থাকলে লাল tint, না শুনলে
     *  নরমাল ধূসর tint (v2.5.16 — WhatsApp-ধাঁচের vector
     *  আইকন, 🎤/🔴 emoji নয়)। */
    private fun updateMicIcon() {
        micButtonView?.setColorFilter(
            if (isVoiceListening) Color.parseColor("#FF3B30") else textColor()
        )
    }

    private fun startVoiceTyping() {
        // v2.4 — BUG FIX: RECORD_AUDIO was declared in the manifest
        // but NEVER requested at runtime, so SpeechRecognizer failed
        // instantly with ERROR_INSUFFICIENT_PERMISSIONS and the mic
        // "failed on click". A service cannot request a permission
        // itself, so check first — and if it is missing, tell the
        // user plainly and open Settings where he can grant it.
        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.RECORD_AUDIO
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            toast("মাইকের অনুমতি দেওয়া হয়নি — NexaKeyboard অ্যাপ খুলে অনুমতি দিন")
            openSettings()
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("এই ফোনে ভয়েস টাইপিং পাওয়া যাচ্ছে না")
            return
        }
        val locale = if (mode == Mode.BANGLA || lastLangMode == Mode.BANGLA) {
            Locale.forLanguageTag("bn-BD")
        } else {
            Locale.US
        }
        voiceIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // v2.4 — partial results were handled in onPartialResults
            // but never actually requested, so the live "শুনছি…"
            // feedback often never appeared.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // v2.5.12 — silence-সহনশীলতা কমানো (10000/5000ms
            // থেকে 4000/2000ms): স্বাভাবিক বিরতিতেই (২-৪ সেকেন্ড)
            // সেগমেন্ট শেষ হয়ে onResults দিয়ে জমা হবে — লম্বা
            // কথায় নিয়মিত জমা হয়, একটানা শোনা restart লুপে
            // চলতেই থাকে। এগুলো recognizer-কে দেওয়া hint; না
            // মানলে ক্ষতি নেই।
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000)
        }
        isVoiceListening = true
        voiceErrorStreak = 0
        voiceRestartAttempts = 0
        voiceUnknownErrorStreak = 0
        setVoiceBeepsMuted(true)
        setVoiceStatus("শুনছি…")
        updateMicIcon()
        toast("বলুন…")
        if (!beginVoiceSegment()) {
            // v2.5.9 — প্রথম চেষ্টা ব্যর্থ হলেই থামবে না: সর্বোচ্চ
            // ৫ বার চেষ্টা হবে (দেরি বাড়িয়ে); ৫ বারেও না হলে
            // তবেই থামবে আর টোস্ট দেখাবে।
            scheduleVoiceRestart()
        }
    }

    /**
     * এক সেগমেন্ট শোনা শুরু: পুরনো recognizer destroy করে নতুন
     * তৈরি করা হয় (একই recognizer-এ আবার startListening করলে
     * ERROR_RECOGNIZER_BUSY / ERROR_CLIENT আসতে পারে)। ব্যর্থ হলে
     * false ফেরত দেয়।
     */
    private fun beginVoiceSegment(): Boolean {
        val intent = voiceIntent ?: return false
        // v2.5.12 — নতুন সেগমেন্ট শুরুর আগে পুরনো partial
        // (থাকলে) জমিয়ে নাও — দ্বিতীয় সুরক্ষা, যাতে কোনো পথেই
        // শোনা কথা হারিয়ে না যায়।
        flushVoicePartial()
        // v2.5.13 — নতুন সেগমেন্ট নতুন এন্ট্রি দিয়ে শুরু করবে,
        // তাই পুরনো সেগমেন্টের জমানো-অবস্থা রিসেট করো।
        voiceSegmentSaved = ""
        speechRecognizer?.destroy()
        speechRecognizer = null
        return try {
            val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
            speechRecognizer = recognizer
            recognizer.setRecognitionListener(makeVoiceListener(recognizer))
            recognizer.startListening(intent)
            true
        } catch (e: Exception) {
            speechRecognizer?.destroy()
            speechRecognizer = null
            false
        }
    }

    /** পরের সেগমেন্ট শোনা শুরু — শুধু যদি ব্যবহারকারী এখনো শুনতে
     *  চান (isVoiceListening সত্যি থাকে)। v2.5.9 — হার মানবে না:
     *  `beginVoiceSegment()` ব্যর্থ হলে দেরি বাড়িয়ে (৪০০ms, ৮০০ms,
     *  ১২০০ms...) সর্বোচ্চ ৫ বার চেষ্টা; ৫ বারেও শুরু না হলে তবেই
     *  থামবে আর টোস্ট দেখাবে। সফল শুরুতে কাউন্টার রিসেট হয়। */
    private fun scheduleVoiceRestart(delayMs: Long = 400) {
        voiceRestartRunnable?.let { voiceRestartHandler.removeCallbacks(it) }
        val r = Runnable {
            voiceRestartRunnable = null
            if (!isVoiceListening) return@Runnable
            if (!beginVoiceSegment()) {
                voiceRestartAttempts++
                if (voiceRestartAttempts >= 5) {
                    stopVoiceTyping()
                    toast("ভয়েস টাইপিং শুরু করা যায়নি")
                } else {
                    scheduleVoiceRestart(400L * (voiceRestartAttempts + 1))
                }
            } else {
                voiceRestartAttempts = 0
            }
        }
        voiceRestartRunnable = r
        voiceRestartHandler.postDelayed(r, delayMs)
    }

    /**
     * v2.5.8 — stale-listener guard: প্রতিটি listener তার নিজের
     * recognizer ইনস্ট্যান্সের সাথে বাঁধা। recognizer destroy করলে
     * Android তার পুরনো listener-কে onError(ERROR_CLIENT) পাঠায়;
     * সেই callback নতুন সেশনের হতে পারে না — owner আর বর্তমান
     * speechRecognizer এক না হলে callback পুরোপুরি উপেক্ষা করা হয়।
     * v2.5.7-এ এই গার্ড ছিল না বলে পুরনো listener-এর ERROR_CLIENT
     * নতুন সেশনটাকেও মেরে ফেলছিল (মাইক ৫ সেকেন্ড পর বন্ধ হয়ে যেত)।
     */
    private fun makeVoiceListener(owner: SpeechRecognizer): RecognitionListener =
        object : RecognitionListener {
            /** এই listener কি এখনো বর্তমান সেশনের? না হলে উপেক্ষা। */
            private fun isCurrent(): Boolean =
                isVoiceListening && speechRecognizer === owner

            override fun onReadyForSpeech(params: Bundle?) {
                if (!isCurrent()) return
                setVoiceStatus("শুনছি…")
            }
            override fun onBeginningOfSpeech() {
                if (!isCurrent()) return
                setVoiceStatus("শুনছি…")
            }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partialResults: Bundle?) {
                if (!isCurrent()) return
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                if (!partial.isNullOrEmpty()) {
                    // আংশিক ফলাফল মানেই শোনা চলছে — সব স্ট্রিক রিসেট।
                    voiceErrorStreak = 0
                    voiceRestartAttempts = 0
                    voiceUnknownErrorStreak = 0
                    // v2.5.13 — partial শুধু রাখলে চলবে না, আসার
                    // সাথে সাথেই জমাতে হবে (harvestVoicePartial):
                    // মুরাদের ফোনে partial cumulative নয়, প্রতিটা
                    // partial আগেরটাকে মুছে দেয় — লম্বা কথায়
                    // সেগমেন্ট একটাই থাকে, onResults আসে না, তাই
                    // জমানো না হলে শুধু শেষ লাইন বাঁচে। ফিল্ডে বা
                    // সাজেশন বারে কিছু বসবে না — শুধু "শুনছি…"
                    // স্ট্যাটাস দেখায়।
                    harvestVoicePartial(partial)
                    setVoiceStatus("শুনছি…")
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onError(error: Int) {
                // পুরনো recognizer-এর callback — নতুন সেশনকে ছোঁবে না।
                if (!isCurrent()) return
                // v2.5.12 — সেগমেন্ট error-এ শেষ হলেও (নীরবতা/
                // নেটওয়ার্ক/NO_MATCH) এর শেষ partial হারাবে না:
                // restart বা থামা — যেটাই হোক, তার আগে flush করো।
                // ERROR_CLIENT বাদ — ওটা আমাদের নিজের destroy-এর
                // সিগন্যাল, সেগমেন্ট শেষ হয়নি।
                if (error != SpeechRecognizer.ERROR_CLIENT) flushVoicePartial()
                when (error) {
                    // v2.5.8 — ERROR_CLIENT আর কখনো থামাবে না: এটা
                    // আমাদের নিজের destroy-এর কারণে আসে (পুরনো
                    // recognizer destroy করে নতুন বানানোর সময়)।
                    // ব্যবহারকারী মাইক চেপে থামালে stopVoiceTyping()
                    // আগেই isVoiceListening=false করে, তাই তখনকার
                    // ERROR_CLIENT উপরের isCurrent() গার্ডেই আটকে যায়।
                    SpeechRecognizer.ERROR_CLIENT -> {
                        // উপেক্ষা — শোনা চলতেই থাকবে।
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        stopVoiceTyping()
                        toast("মাইক্রোফোনের অনুমতি দিন — সেটিংসে গিয়ে অনুমতি দিন")
                    }
                    SpeechRecognizer.ERROR_AUDIO -> {
                        stopVoiceTyping()
                        toast("মাইক পাওয়া যাচ্ছে না — মাইক চেক করুন")
                    }
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    SpeechRecognizer.ERROR_SERVER -> {
                        // নীরবতা / ব্যস্ত / নেটওয়ার্ক — চুপচাপ আবার শোনা।
                        // নেটওয়ার্ক/সার্ভার error পরপর ৩ বার হলে তবেই থামা।
                        voiceErrorStreak++
                        val isNetworkError = error == SpeechRecognizer.ERROR_NETWORK ||
                            error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT ||
                            error == SpeechRecognizer.ERROR_SERVER
                        if (isNetworkError && voiceErrorStreak >= 3) {
                            stopVoiceTyping()
                            toast("ইন্টারনেট লাগবে — ভয়েস টাইপিং ব্যর্থ হয়েছে")
                        } else {
                            scheduleVoiceRestart()
                        }
                    }
                    else -> {
                        // v2.5.9 — অজানা error কোড: কিছু ফোনের
                        // recognizer ডকুমেন্টের বাইরের কোড পাঠাতে
                        // পারে — সাথে সাথে থামবে না, আবার শোনা শুরু
                        // করবে। পরপর ৫ বার অজানা error হলে তবেই থামা।
                        voiceUnknownErrorStreak++
                        if (voiceUnknownErrorStreak >= 5) {
                            stopVoiceTyping()
                            toast("ভয়েস টাইপিং ব্যর্থ হয়েছে — আবার চেষ্টা করুন")
                        } else {
                            scheduleVoiceRestart()
                        }
                    }
                }
            }

            override fun onResults(results: Bundle?) {
                // পুরনো recognizer-এর ফলাফল — নতুন সেশনের নয়।
                if (!isCurrent()) return
                val raw = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                if (raw.isNullOrEmpty()) {
                    // খালি সেগমেন্ট — টোস্ট নয়, শুনতে থাকলে আবার শোনা।
                    // v2.5.12 — শেষ partial (থাকলে) restart-এর
                    // আগেই flush করে জমিয়ে নাও, নয়তো পরের
                    // সেগমেন্টের partial এসে এটা মুছে দিত।
                    flushVoicePartial()
                    if (isVoiceListening) scheduleVoiceRestart()
                    return
                }
                // সফল ফলাফল — সব স্ট্রিক রিসেট।
                voiceErrorStreak = 0
                voiceRestartAttempts = 0
                voiceUnknownErrorStreak = 0
                // v2.5.13 — এই সেগমেন্টের partial ইতিমধ্যে harvest
                // হয়ে জমা থাকলে (voiceSegmentSaved খালি নয়) শেষ
                // এন্ট্রিটা চূড়ান্ত ফলাফল দিয়ে বদলে দাও — নতুন
                // এন্ট্রি যোগ করলে একই কথা দুবার জমা হতো। harvest
                // না হয়ে থাকলে আগের মতোই নতুন এন্ট্রি যোগ করো।
                if (voiceSegmentSaved.isNotEmpty() && voiceSegments.isNotEmpty()) {
                    voiceSegments[voiceSegments.lastIndex] = raw
                } else {
                    voiceSegments.add(raw)
                }
                voiceSegmentSaved = ""
                voicePendingPartial = null
                // v2.5.8 — পরের সেগমেন্ট সাথে সাথে নয়, ৪০০ms দেরিতে:
                // destroy আর create-এর মাঝে একটু ফাঁক থাকলে কিছু
                // ফোনে ERROR_RECOGNIZER_BUSY কমে।
                if (isVoiceListening) scheduleVoiceRestart()
            }
        }

    /** v2.5.13 — partial আসার সাথে সাথে জমাও (incremental
     *  harvesting): দুটো partial-এর longest-common-prefix
     *  (LCP) দেখে বোঝা যায় নতুন partial-টা আগেরটারই বাড়তি
     *  অংশ (cumulative), নাকি আগের কথার সংশোধন (revision),
     *  নাকি একেবারে নতুন টুকরো — সেই অনুযায়ী শেষ এন্ট্রি
     *  বদলে দাও বা নতুন এন্ট্রি যোগ করো। `voiceSegmentSaved`
     *  = চলমান সেগমেন্টের যে অংশটুকু ইতিমধ্যে জমা হয়েছে।
     *  `voicePendingPartial`-ও আপডেট করা হয়, যাতে পুরনো
     *  flush/commit পথগুলো আগের মতোই কাজ করে। */
    private fun harvestVoicePartial(p: String) {
        voicePendingPartial = p
        if (voiceSegmentSaved.isEmpty()) {
            // এই সেগমেন্টের প্রথম partial — নতুন এন্ট্রি।
            voiceSegments.add(p)
            voiceSegmentSaved = p
            return
        }
        if (p == voiceSegmentSaved) return // একই partial আবার এসেছে
        if (p.startsWith(voiceSegmentSaved)) {
            // cumulative বেড়েছে — শেষ এন্ট্রি নতুন লেখা দিয়ে বদলাও।
            voiceSegments[voiceSegments.lastIndex] = p
            voiceSegmentSaved = p
            return
        }
        val lcp = commonPrefixLength(p, voiceSegmentSaved)
        if (lcp >= 10 || lcp >= voiceSegmentSaved.length / 2) {
            // একই কথার সংশোধন (revision) — শেষ এন্ট্রি বদলাও।
            voiceSegments[voiceSegments.lastIndex] = p
            voiceSegmentSaved = p
            return
        }
        // নতুন টুকরো, আগেরটার সাথে মিল নেই — আগের এন্ট্রি
        // রেখে নতুন এন্ট্রি যোগ করো।
        voiceSegments.add(p)
        voiceSegmentSaved = p
    }

    /** দুটো লেখার শুরুতে কতগুলো অক্ষর এক (longest-common-prefix)। */
    private fun commonPrefixLength(a: String, b: String): Int {
        val n = minOf(a.length, b.length)
        var i = 0
        while (i < n && a[i] == b[i]) i++
        return i
    }

    /** v2.5.12 — চলমান সেগমেন্টের শেষ partial-টা জমিয়ে নাও:
     *  `voicePendingPartial` খালি না থাকলে `voiceSegments`-এ
     *  যোগ করে `null` করে দেয়। v2.5.13 — harvest ইতিমধ্যে
     *  এই partial জমিয়ে থাকলে (`pending == voiceSegmentSaved`)
     *  আর যোগ হবে না, নইলে একই কথা দুবার জমা হতো। */
    private fun flushVoicePartial() {
        val pending = voicePendingPartial
        voicePendingPartial = null
        if (!pending.isNullOrBlank() && pending != voiceSegmentSaved) {
            voiceSegments.add(pending)
        }
    }

    /** v2.5.11 — থামার সময় জমানো লেখা একসাথে ঠিক করে বসানো:
     *  মাইক বন্ধ করলে (ম্যানুয়াল, কীবোর্ড বন্ধ, বা error-এ থেমে
     *  গেলে) জমানো সব সেগমেন্ট + চলমান সেগমেন্টের শেষ partial
     *  একসাথে refine করে মেসেজ ঘরে বসানো হয়। কথা বলার সময়
     *  ফিল্ডে কিছু বসে না — শুধু মাইক শোনে। জমানো লেখা খালি
     *  থাকলে (ভুলে মাইক চাপলে) কিছু বসে না, চুপচাপ থামে। */
    private fun commitVoiceBuffer() {
        flushVoicePartial()
        // v2.5.13 — জমানো লেখা বসানোর পর এই সেশনের জমানো-
        // অবস্থা রিসেট, যাতে পরের সেশন নতুন এন্ট্রি দিয়ে শুরু করে।
        voiceSegmentSaved = ""
        if (voiceSegments.isEmpty()) {
            setVoiceStatus(null)
            return
        }
        val isBangla = mode == Mode.BANGLA || lastLangMode == Mode.BANGLA
        // লিস্টের কপি রাখো — refine async, এর মধ্যে নতুন সেশনের
        // সেগমেন্ট জমতে পারে; সেগুলোর সাথে গুলিয়ে যাবে না।
        val segments = voiceSegments.toList()
        voiceSegments.clear()
        val ic = currentInputConnection
        if (ic == null) {
            // কীবোর্ড বন্ধ হয়ে গেছে — লেখা বসানোর জায়গা নেই।
            setVoiceStatus(null)
            return
        }
        val key = SettingsStore.geminiKey(this)
        if (key.isBlank()) {
            // কী নেই — প্রতি সেগমেন্টে লোকাল যতিচিহ্ন বসিয়ে বসাও।
            pushUndoSnapshot()
            ic.commitText("${punctuateVoiceBuffer(segments, isBangla)} ", 1)
            setVoiceStatus(null)
            updateSuggestions()
            return
        }
        // Show that Gemini is working on the transcript, so the
        // user knows it is not stuck.
        setVoiceStatus("AI ঠিক করছে…")
        // v2.5.12 — লম্বা লেখা (৩০০০ অক্ষরের বেশি) একবারে refine
        // করলে ছাঁটা পড়তে বা timeout খেতে পারে — তাই সেগমেন্টের
        // সীমানায় ভাগ করে প্রতিটা ভাগ (~৩০০০ অক্ষর) আলাদা করে
        // refine করা হয়, তারপর refined ভাগগুলো জোড়া দিয়ে বসানো
        // হয়। ছোট লেখায় আগের মতোই একবারে refine হয়।
        val chunks = splitVoiceSegments(segments)
        if (chunks.size <= 1) {
            refineAndCommitVoice(chunks.first(), key, isBangla)
            return
        }
        val refinedParts = mutableListOf<String>()
        var anyRefineFailed = false
        fun refineNext(index: Int) {
            if (index >= chunks.size) {
                // সব ভাগ শেষ — জোড়া দিয়ে একবারে বসাও।
                if (!isVoiceListening) setVoiceStatus(null)
                val target = currentInputConnection ?: return
                pushUndoSnapshot()
                target.commitText("${refinedParts.joinToString(" ")} ", 1)
                if (anyRefineFailed) {
                    toast("AI রিফাইনের কিছু অংশ ব্যর্থ হয়েছে — সেই অংশে আসল লেখাটাই বসানো হলো")
                }
                updateSuggestions()
                return
            }
            GeminiClient.refineVoiceTextDetailed(
                chunks[index].joinToString(" ").trim(), key
            ) { result ->
                when (result) {
                    is GeminiClient.GeminiResult.Ok -> refinedParts.add(result.text)
                    is GeminiClient.GeminiResult.Fail -> {
                        anyRefineFailed = true
                        refinedParts.add(punctuateVoiceBuffer(chunks[index], isBangla))
                    }
                }
                refineNext(index + 1)
            }
        }
        refineNext(0)
    }

    /** v2.5.12 — একটাই ভাগের refine শেষে বসানো (ছোট লেখার পথ):
     *  Ok হলে refined লেখা, Fail হলে লোকাল যতিচিহ্নসহ আসল লেখা। */
    private fun refineAndCommitVoice(
        chunkSegments: List<String>,
        key: String,
        isBangla: Boolean
    ) {
        GeminiClient.refineVoiceTextDetailed(chunkSegments.joinToString(" ").trim(), key) { result ->
            // রিফাইন শেষ হতে হতে নতুন সেশন শুরু হয়ে গিয়ে থাকলে
            // স্ট্যাটাস মোছা যাবে না — সেটা নতুন সেগমেন্টের "শুনছি…"।
            if (!isVoiceListening) setVoiceStatus(null)
            val target = currentInputConnection ?: return@refineVoiceTextDetailed
            when (result) {
                is GeminiClient.GeminiResult.Ok -> {
                    pushUndoSnapshot()
                    target.commitText("${result.text} ", 1)
                }
                is GeminiClient.GeminiResult.Fail -> {
                    pushUndoSnapshot()
                    target.commitText("${punctuateVoiceBuffer(chunkSegments, isBangla)} ", 1)
                    toast("AI রিফাইন ব্যর্থ হয়েছে — আসল লেখাটাই বসানো হলো (${result.reason})")
                }
            }
            updateSuggestions()
        }
    }

    /** v2.5.12 — জমানো সেগমেন্টগুলোকে সেগমেন্টের সীমানায়
     *  ~৩০০০ অক্ষরের ভাগে ভাগ করো (একটা সেগমেন্ট নিজেই ৩০০০
     *  ছাড়িয়ে গেলে সেটা একাই একটা ভাগ হয়)। */
    private fun splitVoiceSegments(segments: List<String>): List<List<String>> {
        val chunks = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        var currentLen = 0
        for (segment in segments) {
            val segLen = segment.length + 1
            if (current.isNotEmpty() && currentLen + segLen > 3000) {
                chunks.add(current)
                current = mutableListOf()
                currentLen = 0
            }
            current.add(segment)
            currentLen += segLen
        }
        if (current.isNotEmpty()) chunks.add(current)
        return chunks
    }

    /** লোকাল ফলব্যাক (Gemini কী না থাকলে, বা refine ব্যর্থ হলে):
     *  প্রতিটি জমানো সেগমেন্টে আলাদা করে যতিচিহ্ন বসিয়ে জোড়া
     *  দাও — বাংলায় "।" (প্রশ্ন হলে "?"), ইংরেজিতে "."/"?"। */
    private fun punctuateVoiceBuffer(segments: List<String>, isBangla: Boolean): String {
        return segments.map { applyLocalPunctuation(it, isBangla) }.joinToString(" ")
    }

    /**
     * v2.5.7 — লোকাল যতিচিহ্ন ফলব্যাক (Gemini কী না থাকলে):
     * সেগমেন্টের শেষে যতিচিহ্ন না থাকলে বসিয়ে দাও — বাংলায় "।",
     * ইংরেজিতে "."। ইংরেজিতে প্রথম অক্ষর বড় হাতের করো।
     * v2.5.9 — প্রশ্ন চিনলে শেষে "?" বসে, দাঁড়ি নয়: বাংলায়
     * কেমন/কি/কী/কবে/কোথায়/কেন/কিভাবে/কখন/কত/কোন থাকলে, আর
     * ইংরেজিতে what/where/when/why/how/who/which/is/are/do/does/
     * did/can/could/will/would দিয়ে শুরু হলে।
     */
    private fun isVoiceQuestion(text: String, isBangla: Boolean): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return if (isBangla) {
            // শব্দ ধরে ধরে মেলানো — শুধু contains দিলে "কিছু"-র
            // ভেতরের "কি"-ও মিলে যেত, সেটা প্রশ্ন নয়।
            val questionWords = setOf(
                "কেমন", "কি", "কী", "কবে", "কোথায়", "কেন", "কিভাবে",
                "কখন", "কত", "কোন", "কোনটা", "কোনটি", "কয়টা", "কয়টি"
            )
            t.split("\\s+".toRegex()).any { word ->
                word.trim('।', '.', '?', '!', ',', '…') in questionWords
            }
        } else {
            val first = t.split("\\s+".toRegex()).firstOrNull()
                ?.trim('.', '?', '!', ',')?.lowercase() ?: ""
            first in setOf(
                "what", "where", "when", "why", "how", "who", "which",
                "whose", "whom", "is", "are", "do", "does", "did",
                "can", "could", "will", "would", "shall", "should", "am"
            )
        }
    }

    private fun applyLocalPunctuation(text: String, isBangla: Boolean): String {
        val t = text.trim()
        if (t.isEmpty()) return t
        val last = t.last()
        val hasPunctuation = last == '.' || last == '।' || last == '!' ||
            last == '?' || last == '…' || last == ','
        if (hasPunctuation) {
            return if (isBangla) t else t.replaceFirstChar { it.uppercaseChar() }
        }
        if (isVoiceQuestion(t, isBangla)) {
            return if (isBangla) "$t?" else "${t.replaceFirstChar { it.uppercaseChar() }}?"
        }
        return if (isBangla) {
            "$t।"
        } else {
            "${t.replaceFirstChar { it.uppercaseChar() }}."
        }
    }

    // ---------- AI: Grammar Fix / Tone Change ----------

    private fun currentSentence(): Pair<String, Int>? {
        val text = textBeforeCursor()
        if (text.isBlank()) return null
        val trimmed = text.trimEnd()
        val idx = trimmed.indexOfLast { it == '.' || it == '।' || it == '!' || it == '?' || it == '\n' }
        val sentence = if (idx >= 0) trimmed.substring(idx + 1).trim() else trimmed
        if (sentence.isEmpty()) return null
        return sentence to sentence.length
    }

    private fun requireGeminiKey(): String? {
        val key = SettingsStore.geminiKey(this)
        if (key.isBlank()) {
            toast("Gemini API key needed — set it in NexaKeyboard settings")
            return null
        }
        return key
    }

    private fun runGrammarFix() {
        val key = requireGeminiKey() ?: return
        val (sentence, length) = currentSentence() ?: run {
            toast("আগে কিছু লিখুন")
            return
        }
        GeminiClient.fixGrammar(sentence, key) { corrected ->
            if (corrected == null) {
                toast("AI ব্যর্থ হয়েছে — আবার চেষ্টা করুন")
                return@fixGrammar
            }
            pushUndoSnapshot()
            currentInputConnection?.deleteSurroundingText(length, 0)
            currentInputConnection?.commitText(corrected, 1)
            updateSuggestions()
        }
    }

    // v2.5.16 — Tone শুধু ২টা: Original = কোনো বদল নয়
    // (API কল নয়), Refine = Gemini দিয়ে লেখা পরিষ্কার করা।
    private fun runToneChange() {
        if (SettingsStore.tone(this) == "Original") {
            toast("Original — লেখা যেমন আছে তেমনই থাকবে")
            return
        }
        val key = requireGeminiKey() ?: return
        val (sentence, length) = currentSentence() ?: run {
            toast("আগে কিছু লিখুন")
            return
        }
        GeminiClient.refineText(sentence, key) { rewritten ->
            if (rewritten == null) {
                toast("AI ব্যর্থ হয়েছে — আবার চেষ্টা করুন")
                return@refineText
            }
            pushUndoSnapshot()
            currentInputConnection?.deleteSurroundingText(length, 0)
            currentInputConnection?.commitText(rewritten, 1)
            updateSuggestions()
        }
    }

    /** v2.5 — Rewrite: restate the current sentence in different
     *  words (same meaning), via Gemini. Same replace-the-sentence
     *  pattern as Grammar Fix / Tone Change. */
    private fun runRewrite() {
        val key = requireGeminiKey() ?: return
        val (sentence, length) = currentSentence() ?: run {
            toast("আগে কিছু লিখুন")
            return
        }
        GeminiClient.rewriteText(sentence, key) { rewritten ->
            if (rewritten == null) {
                toast("AI ব্যর্থ হয়েছে — আবার চেষ্টা করুন")
                return@rewriteText
            }
            pushUndoSnapshot()
            currentInputConnection?.deleteSurroundingText(length, 0)
            currentInputConnection?.commitText(rewritten, 1)
            updateSuggestions()
        }
    }

    /** v2.5 — Ask AI (Gemini), short Q&A only in this step: the
     *  typed sentence is the question, the short answer replaces
     *  it. No full Ask AI panel, no ChatGPT. */
    private fun runAskAi() {
        val key = requireGeminiKey() ?: return
        val (sentence, length) = currentSentence() ?: run {
            toast("আগে প্রশ্নটা লিখুন")
            return
        }
        GeminiClient.askAi(sentence, key) { answer ->
            if (answer == null) {
                toast("AI ব্যর্থ হয়েছে — আবার চেষ্টা করুন")
                return@askAi
            }
            pushUndoSnapshot()
            currentInputConnection?.deleteSurroundingText(length, 0)
            currentInputConnection?.commitText(answer, 1)
            updateSuggestions()
        }
    }

    // ---------- suggestions ----------

    private fun currentWord(): String {
        val text = currentInputConnection?.getTextBeforeCursor(40, 0)?.toString()
            ?: return ""
        val idx = text.indexOfLast {
            it == ' ' || it == '\n' || it == '\t' || it == ',' ||
                it == '.' || it == '।' || it == '!' || it == '?'
        }
        return if (idx >= 0) text.substring(idx + 1) else text
    }

    private fun updateSuggestions() {
        // Voice typing in progress: show its live status in the middle
        // of the suggestion strip instead of word suggestions.
        if (voiceStatus != null) {
            suggestionViews.getOrNull(0)?.text = ""
            suggestionViews.getOrNull(1)?.text = voiceStatus
            suggestionViews.getOrNull(2)?.text = ""
        } else {
            val isBangla = mode == Mode.BANGLA
            val enabled = if (isBangla) autocorrectBangla else autocorrectEnglish
            val word = currentWord()
            val list = if (enabled && word.length >= 1) {
                SuggestionEngine.suggest(word, isBangla)
            } else {
                emptyList()
            }
            for (i in suggestionViews.indices) {
                suggestionViews[i].text = list.getOrNull(i) ?: ""
            }
        }
        updateClipboardChip()
        updateStripVisibility()
    }

    /**
     * v2.5.14 — সাজেশন বার শুধু তখনই দেখাবে যখন দেখানোর মতো কিছু
     * আছে: ভয়েস স্ট্যাটাস, কোনো সাজেশন, বা ক্লিপবোর্ড চিপ।
     * কিছুই না থাকলে বারটা পুরোপুরি হাইড (GONE) থাকে।
     */
    private fun updateStripVisibility() {
        val strip = suggestionStripView ?: return
        val hasVoice = voiceStatus != null
        val hasSuggestion = suggestionViews.any { it.text.isNotEmpty() }
        val chipVisible = clipboardChipView?.visibility == View.VISIBLE
        strip.visibility =
            if (hasVoice || hasSuggestion || chipVisible) View.VISIBLE else View.GONE
    }

    /** Show (or clear) the voice-typing status in the suggestion strip. */
    private fun setVoiceStatus(text: String?) {
        voiceStatus = text
        if (text != null) {
            suggestionViews.getOrNull(0)?.text = ""
            suggestionViews.getOrNull(1)?.text = text
            suggestionViews.getOrNull(2)?.text = ""
            updateStripVisibility()
        } else {
            updateSuggestions()
        }
    }

    /**
     * v2.2 — clipboard preview chip. Reads the system clipboard every
     * time the suggestions refresh (keyboard shown, key pressed, mode
     * changed), so text copied in any app appears at once. Shows a
     * short preview (first ~20 characters, "…" if longer); the full
     * text is kept for the tap. Empty clipboard -> chip hidden, the
     * normal 3 word suggestions stay as they are.
     * v2.5.14 — একবার পেস্ট হয়ে গেলে সেই লেখাটা আর চিপে দেখায়
     * না (নতুন করে কপি না করা পর্যন্ত)।
     */
    private fun updateClipboardChip() {
        val chip = clipboardChipView ?: return
        val text = try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        } catch (e: Exception) {
            null
        }
        if (text.isNullOrEmpty()) {
            clipboardFullText = null
            chip.visibility = View.GONE
            return
        }
        if (text == lastPastedClipboardText) {
            // ইতিমধ্যে পেস্ট করা হয়েছে — চিপে আর দেখাবে না।
            clipboardFullText = null
            chip.visibility = View.GONE
            return
        }
        clipboardFullText = text
        val flat = text.replace(Regex("\\s+"), " ")
        val preview = if (flat.length > 20) flat.take(20) + "…" else flat
        chip.text = preview
        chip.visibility = View.VISIBLE
    }

    /** Tapping the clipboard chip pastes the FULL copied text. */
    private fun onClipboardChipClicked() {
        val text = clipboardFullText ?: return
        pushUndoSnapshot()
        currentInputConnection?.commitText(text, 1)
        SettingsStore.addClipboardItem(this, text)
        // v2.5.14 — পেস্ট হয়ে গেল: চিপে আর দেখাবে না।
        lastPastedClipboardText = text
        updateSuggestions()
    }

    private fun onSuggestionClicked(suggestion: String) {
        if (suggestion.isEmpty()) return
        val ic = currentInputConnection ?: return
        pushUndoSnapshot()
        val word = currentWord()
        if (word.isNotEmpty()) ic.deleteSurroundingText(word.length, 0)
        pendingPreBase = null
        ic.commitText("$suggestion ", 1)
        updateSuggestions()
    }
}
