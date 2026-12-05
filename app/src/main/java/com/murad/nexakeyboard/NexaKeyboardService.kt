package com.murad.nexakeyboard

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import android.text.Editable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.TextWatcher
import android.text.style.RelativeSizeSpan
import android.text.style.SuperscriptSpan
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
// v2.7.35 (2) — android.widget.Switch import তোলা (কাস্টম লাইন+বল ভিউ)।
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.util.ArrayDeque
import java.util.Locale

sealed class UiKey {
    data class Char(val def: KeyDef, val weight: Float = 1f) : UiKey()
    // v2.7.14 (৪) — textSizeSp: শুধু চিহ্নের পেজের ABC/123-এর
    // জন্য — null হলে আগের নিয়ম (SPACE ১৩f, DELETE অক্ষরের
    // সমান, বাকি ১৭f)।
    data class Special(val type: SpecialKey, val label: String, val weight: Float = 1f, val textSizeSp: Float? = null) : UiKey()
}

enum class SpecialKey {
    SHIFT, DELETE, LANG, SYMBOLS, SYMBOLS_PAGE, ABC, EMOJI, SPACE, ENTER, DOT,
    MIC, GRAMMAR, TONE, REWRITE, ASKAI, PASTE, COPY, CUT, UNDO, REDO, SELECT_ALL, CLIPBOARD, PHRASES, SETTINGS, DICTIONARY, TRANSLATE,
    // v2.7.41 (1) — Mode: AI লেখার মোড (Original / Refine /
    // Professional) কীবোর্ড থেকেই বদলানো — একটা মোড বাটন,
    // চাপলে নিচে মেনু খুলবে (buildModePanel দেখো)।
    MODE,
    // v2.7.18 (৫) — কার-রো বাতিল (বাংলা বটম রো-র "✕" বাটন
    // আর কার-রো-র প্রথম সেল — খালি ব্যঞ্জন — একই কাজ)।
    KAR_CANCEL
}

enum class Mode {
    BANGLA, ENGLISH, SYMBOLS, EMOJI, CLIPBOARD, PHRASES, DICTIONARY
}

/**
 * NexaKeyboard — version 2.4 (mic permission fix, shorter keyboard,
 * clearer Gemini key UX).
 *
 * The keyboard is now FLAT like Gboard: letter keys have no grey
 * boxes at all — just the letter on the dark (#000000, v2.7.28 —
 * real black) or light (#FFFFFF) background. Only the spacebar (dark grey pill) and the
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
    // v2.7.0 — অ্যাপ সুইচ ধরার জন্য শেষ প্যাকেজের নাম (null =
    // এখনো কোনো অ্যাপে কীবোর্ড খোলা হয়নি)।
    private var lastPackageName: String? = null
    private var shift = false
    // v2.7.4 — অটো-ক্যাপিটাল (শুধু ইংরেজি): বাক্যের শুরুতে Shift
    // যেন চালু দেখায়; autoShiftSuppressed = মুরাদ নিজে Shift
    // চেপে অটো-শিফট অফ করেছেন (পরের অক্ষর বসলে রিসেট হয়)।
    private var autoShiftSuppressed = false
    private var shiftKeyView: View? = null
    // v2.7.8 (৫) — অক্ষরের কি-গুলোর লেবেল-ভিউ + KeyDef-এর
    // রেজিস্ট্রি: কেস বদলাতে সারি না বানিয়ে এই ভিউগুলোর
    // text জায়গাতেই বদলানো হয় (refreshLetterLabelsInPlace)।
    private val letterKeyViews = mutableListOf<Pair<TextView, KeyDef>>()
    // v2.7.31-SHIFT-REWRITE — Shift-এর চেহারার একটাই দাগ
    // (তীর + লেবেল একই মুহূর্তের একই হিসাবে দেখানো হয়েছে
    // কিনা)। আলাদা ক্যাশে (তীরেরটা, লেবেলেরটা) ছিল বলেই দুটো
    // আলাদা মুহূর্তের হিসাব দেখাত — v2.7.29/v2.7.30-এর
    // প্যাচেও দুই দিকের গরমিল গেল না, তাই পুরো মেকানিজম
    // নতুন করে লেখা হলো। null = এখনো দেখানো হয়নি / ভিউ বদলেছে।
    private var lastShiftVisual: ShiftVisual? = null

    private data class ShiftVisual(val active: Boolean, val locked: Boolean, val labelShift: Boolean)
    // v2.7.5 — ক্যাপস লক (Gboard-ধাঁচে): Shift ডাবল-ক্লিকে চালু;
    // lastShiftTapTime = শেষ Shift ট্যাপের সময় (ডাবল-ক্লিক ধরতে,
    // ৩৫০ms-এর ভেতরে দ্বিতীয় ট্যাপ)। shiftIconView = Shift কি-র
    // ভেতরের তীর আইকন (ক্যাপস লকে আলাদা আইকন দেখাতে)।
    private var capsLock = false
    private var lastShiftTapTime = 0L
    private var shiftIconView: ImageView? = null
    // v2.7.5 — ভয়েস ক্যান্সেল (v2.7.6-এ সাজেশন বারের বাটন
    // তুলে দেওয়া হয়েছে — মাইক চেপে ধরলে (লং-প্রেস) ক্যান্সেল
    // হয়); voiceCommitSession = ভয়েস কমিটের সেশন নম্বর —
    // ক্যান্সেল করলে বাড়ে, যাতে ইতিমধ্যে চলা Gemini উত্তরের
    // লেখা আর বসে না।
    private var voiceCommitSession = 0
    private var pendingPreBase: String? = null

    private var darkTheme = true
    private var keyColour = "grey"
    private var keyShape = "rounded"
    private var keyHeightDp = 58
    // v2.7.43 (4) — সারির উপর-নিচের ফাঁকা (Gboard-এর সমান
    // করতে ৩dp থেকে ১dp): সব কি-র LayoutParams আর সব
    // উচ্চতার হিসাব এই একটা মানই ব্যবহার করে।
    private val keyVerticalMarginDp = 1
    private var keyFontSizeSp = 26f
    private var autocorrectBangla = false
    private var autocorrectEnglish = true
    private var toolbarOrder = SettingsStore.DEFAULT_TOOLBAR_ORDER
    // v2.5.17 — টুলবার মেনু প্যানেল (Gboard-এর মতো): বাম কোণের
    // গ্রিড বাটনে ক্লিক করলে খোলে; ড্র্যাগ-ড্রপে ফিচার সাজানো যায়।
    private var toolbarPanelView: View? = null
    // v2.7.1 — ফিচার প্যানেল খোলা আছে কিনা (rebuild-এও থাকে,
    // যাতে প্যানেল খোলা থাকলে অক্ষরের সারি লুকানো থাকে)।
    private var toolbarPanelOpen = false
    // v2.7.41 (1) — Mode মেনু প্যানেল (Original / Refine /
    // Professional — টুলবার প্যানেলের মতোই অক্ষরের সারির
    // জায়গায় খোলে; দুটো প্যানেল একসাথে কখনো খোলে না)।
    private var modePanelView: View? = null
    private var modePanelOpen = false
    // v2.7.1 — অক্ষর/প্যাডের সারিগুলোর কন্টেইনার (প্যানেল খোলা
    // থাকলে লুকিয়ে যায়)।
    private var rowsContainerView: View? = null
    // v2.5.18 — long-press পপআপ (Gboard-এর মতো): কি চেপে ধরলে
    // alt চিহ্ন বড় করে দেখায়; সিলেক্ট করলে টাইপ হয়।
    private var altPopup: PopupWindow? = null
    // v2.7.0 — glide-select state for the alt popup: the item views
    // and their alt strings, plus the currently highlighted index
    // (-1 = the finger is on no item).
    private var altPopupItemViews: List<TextView> = emptyList()
    private var altPopupAlts: List<String> = emptyList()
    private var altPopupHighlighted: Int = -1
    // v2.7.28 (৪) — slide-off-to-cancel: পপআপ খুলে আঙুল
    // কোনো আইটেমের উপরে উঠেছিল কি না — উঠে বাইরে গেলে
    // হাইলাইট মুছে যাবে (ক্যানসেল); না উঠলে শুরুর
    // সিলেকশন (ডটে ",") টিকে থাকে (হোল্ড-ছাড়া = ",")।
    private var altPopupGlideWasInside: Boolean = false
    private var toolbarView: LinearLayout? = null
    // v2.7.30 (১) — কীবোর্ডের উপরের নোটিশ: সাধারণ Toast
    // স্ক্রিনের নিচে আসে আর IME উইন্ডোর নিচে চাপা পড়ে বলে
    // কখনো দেখা যেত না (সেভের নোটিশ, আপডেটের নোটিশ — সব)।
    // তাই toast() এখন IME উইন্ডোর ভেতরে ছোট ভাসমান ব্যানার
    // দেখায় — কীবোর্ডের ঠিক উপরে, ২ সেকেন্ড পর নিজে মিলিয়ে
    // যায়। টাচ/ফোকাস নেয় না, টাইপিং আটকায় না।
    private var noticePopup: PopupWindow? = null
    private var noticeDismissRunnable: Runnable? = null
    private var pendingNoticeMsg: String? = null
    private var noticeRetryCount: Int = 0
    // v2.5.17 — নম্বর মোডের পেজ: 0 = নম্বর প্যাড, 1 = চিহ্নের পেজ।
    private var symbolsPage = 0
    // v2.7.11 (৪) — আগের ফিল্ডটা শুধু-নম্বরের ছিল বলে প্যাড
    // অটো-খুলেছিল কিনা (টেক্সট ফিল্ডে ফিরলে অক্ষরে ফেরাতে)।
    private var numericPadAutoOpened = false
    private var showNumberRow = true
    // v2.7.17 — কি-র উপরে ছোট বিকল্প চিহ্ন দেখাবে কি না (ডিফল্ট: বন্ধ)।
    private var showKeyAlts = false
    // v2.5.20 — লেআউট-বদলানো সেটিংসের fingerprint: onStartInputView-এ
    // সেটিং বদলেছে কি না মিলিয়ে দেখা হয়; বদলে থাকলে ভিউ আবার বানানো হয়।
    private var lastBuiltLayoutFingerprint: String? = null
    // v2.7.20 (4) — chooser subtype changed while the view was
    // hidden (onCurrentInputMethodSubtypeChanged cannot refresh
    // then): force a rebuild on the next onStartInputView.
    private var subtypeChangedWhileHidden = false
    // v2.7.20 (5) — screen-off receiver: stop the mic when the
    // screen turns off / locks (ACTION_SCREEN_OFF never arrives
    // via a manifest receiver — must be registered at runtime).
    private var screenOffReceiver: BroadcastReceiver? = null

    private val suggestionViews = mutableListOf<TextView>()
    /** v2.7.13 (২) — সাজেশন কলামগুলোর মাঝের ডিভাইডার লাইন। */
    private val suggestionDividers = mutableListOf<View>()
    private var clipboardChipView: View? = null
    // v2.7.8 (৬/৭) — চিপ এখন হরাইজন্টাল LinearLayout
    // (ImageView + TextView): আইকন আর লেখা লাগোয়া, একসাথে
    // মাঝখানে; লেখাটা বোল্ড। TextView-টা আলাদা ফিল্ডে।
    private var clipboardChipTextView: TextView? = null
    // v2.7.32 (1) - ক্লিপবোর্ড শুধু বদলালেই আবার পড়ো: updateClipboardChip()
    // প্রতিটা updateSuggestions()-এ primaryClip পড়ত (IPC) — এখন
    // clipboardChipDirty না হলে পড়া হয় না।
    private var clipboardChipDirty = true
    private var clipboardFullText: String? = null
    // v2.7.7 — ইউনিফায়েড স্ট্রিপের ভিউ (৩/৪/৫/৬): টুলবারের
    // মাঝের কন্টেইনার — অবস্থা অনুযায়ী এতে ওয়ার্ড সাজেশন,
    // ভয়েস স্ট্যাটাস ("এখনই বলুন"/"লেখা হচ্ছে"), বা কপি-চিপ
    // দেখায়; মেনু অবস্থায় লুকানো থাকে। সাজেশন স্ট্রিপের
    // আলাদা ভিউ আর নেই (৬ নম্বর) — suggestionStripView তোলা।
    private var toolbarCenterView: LinearLayout? = null
    private var suggestionsContainerView: LinearLayout? = null
    // v2.7.35 (6) — ভয়েস স্ট্যাটাস লেখার ভিউ (center-এ,
    // "এখনই বলুন"/"লেখা হচ্ছে") — পুরনো Cancel ইউনিট
    // (voiceStatusView, মাইকের বামের বাটন) তোলা হলো।
    private var voiceStatusTextView: TextView? = null
    private var menuButtonView: ImageButton? = null
    // v2.7.21 (4) — ডট অ্যানিমেশন তোলা: handler শুধু
    // voiceNoInputRunnable আর runPendingRefreshes-এর জন্য থাকে।
    private var voiceDotsHandler = Handler(Looper.getMainLooper())
    // v2.7.8 (৮) — নীরব সেশনে টুলবারের স্ট্রিপে সংক্ষিপ্ত
    // সময় "কোন ভয়েস ইনপুট পাওয়া যায়নি" দেখানো (টোস্ট নয় —
    // মুরাদ ০৯:২৪-এ পরিষ্কার করেছেন)।
    private var voiceNoInputActive = false
    private var voiceNoInputRunnable: Runnable? = null
    // v2.7.9 (৬) — "কোন ভয়েস ইনপুট পাওয়া যায়নি" শুধু
    // মাইক চেপে নীরব থাকলেই আসবে — গেট ফ্ল্যাগ: মাইক চাপলেই
    // সেট হয়, দেখানোর পর/ক্যান্সেলে/ফিল্ড বদলে মুছে যায়।
    // (v2.7.8-এ গেট ছিল না বলে onFinishInputView থেকে থামার
    // ফ্লো (commitVoiceBuffer, খালি বাফার) প্রতিবার ফিল্ড
    // বদলে লেখাটা দেখাত — মাইক না চাপলেও।)
    private var voiceNoInputAllowed = false
    // v2.7.22 (2) — ভয়েস সেশনের শুরু (uptimeMillis) আর চূড়ান্ত
    // ফলাফল-ফ্ল্যাগ: খুব ছোট সেশন (<800ms) চেনা — মাইকে
    // ডাবল-ক্লিক/ট্যাপ-ক্যানসেলে partial-থেকে জমা ভুল লেখা
    // যাতে না বসে।
    private var voiceSessionStartMs = 0L
    private var voiceGotFinalResult = false
    // v2.7.9 (৫) — ডিকশনারি: সেভ করা শর্টকাট → শব্দ।
    // v2.7.42 (1c-ii) — isInAnyDictionary-এর O(1) সেট:
    // শব্দ+শর্টকাট ছোট হাতে — অ্যাসাইন হলেই নতুন করে বানানো হয়।
    private var dictWordsSet: Set<String> = emptySet()
    private var dictionaryEntries: List<SettingsStore.DictionaryEntry> = emptyList()
        set(value) {
            field = value
            dictWordsSet = value.flatMap { listOf(it.word.lowercase(), it.shortcut.lowercase()) }.toSet()
        }

    // v2.7.10 (১) — প্রেডিক্টিভ কি-টার্গেট: কি-ভিউ → KeyDef
    // (nearestKeyInRow-এ বুস্ট লাগাতে); চলতি ওয়ার্ডের জন্য
    // হিসাব করা ফ্যাক্টর (অক্ষর → দূরত্ব-গুণক)।
    private val keyViewDefs = mutableMapOf<View, KeyDef>()
    private var predictiveFactors: Map<String, Float> = emptyMap()

    // v2.7.10 (২) — ডিকশনারি প্যানেল (টুলবারে): Add মোড,
    // Add-এর ভাষা, খসড়া লেখা, ফোকাস করা ফিল্ডের id
    // (0 = shortcut, 1 = word), ধরে রাখা pre-base চিহ্ন
    // (ি/ে/ৈ — ব্যঞ্জনবর্ণের আগে টাইপ করলে, commitBangla-ধাঁচে)
    // আর তার ঘরে বসানো জায়গা (pos)।
    private var dictAddMode = false
    // v2.7.12 (2) - Add mode-e ?123 chaple chinner keyboard khola
    // thakle true (ABC chaple abar akkhore fera jay).
    private var dictAddSymbols = false
    private var dictAddLang: Mode = Mode.ENGLISH
    private var dictDraftShortcut = ""
    private var dictDraftWord = ""
    private var dictActiveFieldId = -1
    private var dictShortcutField: EditText? = null
    private var dictWordField: EditText? = null
    private var dictPendingPreBase: String? = null
    private var dictPendingPreBaseFieldId = -1
    private var dictPendingPreBasePos = -1
    private var dictionaryExpansion: String? = null
    // v2.7.20 (3) — Learned Dictionary (CleverType-style):
    // tapping a "-marked save candidate saves the whole token
    // (email/phone/address); typing a prefix later suggests
    // the whole saved entry. suggestionSlots = the 3 strip
    // slots' real values + kinds (what a tap does).
    // v2.7.42 (1c-ii) — Learned Dictionary-এর O(1) সেট (ছোট হাতে)।
    private var learnedDictWordsSet: Set<String> = emptySet()
    private var learnedDictionaryEntries: List<String> = emptyList()
        set(value) {
            field = value
            learnedDictWordsSet = value.map { it.lowercase() }.toSet()
        }
    private var dictTab = 0 // 0 = Dictionary (manual), 1 = Learned Dictionary
    private enum class SuggestionSlotKind { NORMAL, LEARNED, DICT }
    private data class SuggestionSlot(val display: String, val value: String, val kind: SuggestionSlotKind)
    private var suggestionSlots: List<SuggestionSlot> = emptyList()
    // v2.7.42 (1c-i) — সাজেশন গণনা ব্যাকগ্রাউন্ড থ্রেডে
    // (টাইপিং কখনো অপেক্ষা করে না): generation counter —
    // পুরনো গণনার ফল এলে ফেলে দেওয়া হয়।
    private var suggestionGen = 0
    private var suggestionBgThread: HandlerThread? = null
    private var suggestionBgHandler: Handler? = null
    // v2.7.35 (6) — voiceStatusWordView/voiceCrossView তোলা
    // (Cancel ইউনিটের সাথে — স্ট্যাটাস লেখা এখন
    // voiceStatusTextView, center-এ)।
    // v2.7.24 (১) — no-input মেসেজের সেন্টার-ভিউ (center-এ):
    // এক লাইনে, মাঝখানে, 16sp — ভয়েস ইউনিটে নয়।
    private var voiceNoInputView: TextView? = null
    // v2.7.24 (২) — ডিকশনারি এন্ট্রির সেন্টার-ভিউ (center-এ)
    // + এখন যে ডিকশনারি স্লটটা দেখাচ্ছে (না থাকলে null)।
    private var dictCenterView: TextView? = null
    private var dictCenterSlot: SuggestionSlot? = null
    // v2.7.9 (১) — টাচ চলছে কিনা: ডাউন থাকা pointer-দের id
    // (খালি না থাকলে rebuild স্থগিত থাকে); ফাঁকায় পড়া
    // টাচের pointerId → টার্গেট কি।
    private val activeTouchPointers = mutableSetOf<Int>()
    private val gapTouchTargets = mutableMapOf<Int, View>()
    private var pendingRowRefresh = false
    private var pendingKeyboardRefresh = false
    // v2.7.42 (1a) — DOWN-কমিটের স্লাইড-গার্ড: যে pointer-এ
    // DOWN-কমিট হয়ে গেছে, তার id এখানে থাকে — স্লাইডে
    // নতুন কি-তে DOWN এলে আর কমিট হবে না (প্রথম কি-ই বসবে,
    // Gboard-ধাঁচে); UP/CANCEL-এ id সরে যায়।
    private val downCommitBlockedPointers = mutableSetOf<Int>()
    // v2.7.42 (1b) — কার-রো শুধু ১ম সারির রিফ্রেশ স্থগিত
    // থাকলে (আঙুল ডাউন) পরে চালাতে এই ফ্ল্যাগ।
    private var pendingKarRowRefresh = false
    // v2.7.42 (1c-iii) — Undo-র ফিল্ড-মিরর: কার্সরের আগের
    // লেখা (সর্বোচ্চ ৫০০ অক্ষর) স্থানীয়ভাবে ধরা থাকে —
    // pushUndoSnapshot আর প্রতি কি-স্ট্রোকে IPC পড়বে না।
    // null = অজানা (পরের pushUndoSnapshot IPC পড়ে বসাবে)।
    private var fieldTextMirror: String? = null
    // v2.7.14 (২) — পেস্টের দাগ persisted-ও রাখো: শুধু মেমরিতে
    // থাকলে অ্যাপ বন্ধ করে খুললে চিপ আবার আসত। সেটার
    // (setter) দিয়ে প্রতিটা অ্যাসাইনমেন্টই সেভ হয়।
    private var lastPastedClipboardText: String? = null
        set(value) {
            field = value
            SettingsStore.setLastPastedClipboard(this, value)
        }
    // v2.7.0 — Gboard-style clipboard panel state: edit mode (shows
    // Pin/Delete on each card) and the last deleted item, so its
    // "1 item deleted / Undo" bar can put it back.
    private var clipboardEditMode = false
    private var deletedClipboardItem: SettingsStore.ClipboardItem? = null
    private var deletedClipboardIndex = -1
    // v2.7.7 (১১) — প্যানেল থেকে হিস্ট্রি ক্লিয়ার করলে মুছে
    // ফেলা (আনপিন করা) আইটেমগুলো index-সহ থাকে, যাতে Undo
    // বারে ফেরানো যায়। (১৪) — কীবোর্ড সত্যিই লুকিয়ে আবার
    // দেখা দিলে হোম ভিউতে ফেরার ফ্ল্যাগ।
    private var clearedClipboardItems: List<Pair<Int, SettingsStore.ClipboardItem>>? = null
    // v2.7.10 (7) — Clear/ম্যানুয়াল ডিলিটের পর সিস্টেম ক্লিপবোর্ডে
    // থাকা লেখাটা প্যানেল বানানোর সময় আবার হিস্ট্রিতে ফিরে আসত
    // (addClipboardRows-এর pick-up) — তাই মুছে ফেলা লেখাগুলো
    // এখানে রেখে pick-up থেকে বাদ দেওয়া হয়; নতুন করে একই
    // লেখা কপি করলে লিসনার সেটা এখান থেকে সরিয়ে দেয়।
    private val clipboardReAddSuppressed = mutableSetOf<String>()
    private var inputViewWasFinished = false
    // v2.7.18 (৫) — কার-রো: ব্যঞ্জন টাইপের পর উপরের সারি
    // সেই ব্যঞ্জনের কার-রূপ হয় (karRowConsonant-এ সেই
    // ব্যঞ্জন); কার চাপলে/বাতিল করলে সারি আবার স্বরবর্ণে
    // ফেরে। karDismissedOnce = বাতিলের পরের একটা স্বরবর্ণ
    // পূর্ণ বসবে (ক + ই = কই) — one-shot ফ্ল্যাগ।
    private var karRowConsonant: String? = null
    private var karDismissedOnce = false
    // v2.7.18 — স্ট্রিপ নিয়ম: টাইপ শুরু হলে স্ট্রিপ
    // সাজেশন অবস্থায় থাকে; টুলবার ফেরে শুধু স্পেসবার
    // চাপলে ("."-র পরও মেনু নিজে থেকে ফেরে না)।
    private var stripTypingActive = false
    // v2.7.26 (L1) — latch: একবার জোর করে মেনুতে ফিরলে
    // (ট্যাপ/অপঠনযোগ্য ফিল্ড) নতুন অক্ষর না টাইপ করা
    // পর্যন্ত updateSuggestions আর সাজেশন ফিরিয়ে আনতে
    // পারবে না — MENUS↔SUGGESTIONS দোলা (ব্লিংক) অসম্ভব হবে।
    private var stripLatchedToMenus = false
    // v2.5.15 — নতুন কপি সাথে সাথে সাজেশন বারে: ক্লিপবোর্ডের বদল
    // নিজে থেকে শুনে চিপ refresh করা হয়। নতুন করে কপি মানেই নতুন
    // জিনিস — তাই আগের পেস্টের দাগ (lastPastedClipboardText) মুছে
    // দেওয়া হয়, হুবহু একই লেখা আবার কপি করলেও এবার চিপে দেখাবে।
    private val clipboardListener =
        ClipboardManager.OnPrimaryClipChangedListener {
            lastPastedClipboardText = null
            clipboardChipDirty = true
            // v2.7.0 — THE FIX for "copies don't stay": the old
            // listener never SAVED the new clip — history was only
            // written when the clipboard panel opened or a paste
            // happened, so a copy made while the panel was closed
            // (or a panel-open read that failed) was lost for good.
            // Save it here, the moment it is copied, into the
            // persistent history (SharedPreferences).
            if (SettingsStore.isClipboardEnabled(this)) {
                val text = try {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
                } catch (e: Exception) {
                    null
                }
                if (!text.isNullOrBlank()) {
                    // v2.7.10 (7) — নতুন করে কপি করা লেখা আবার
                    // হিস্ট্রিতে আসবে (Clear/ডিলিটের suppression তুলে নাও)।
                    clipboardReAddSuppressed.remove(text)
                    SettingsStore.addClipboardItem(this, text)
                }
            }
            // If the clipboard panel is open right now, rebuild it so
            // the new copy shows at once; otherwise just refresh the
            // suggestion-bar chip (updateSuggestions does nothing
            // when there is no input view / chip is null).
            if (mode == Mode.CLIPBOARD) refreshKeyboard() else updateSuggestions()
        }
    /** v2.5.11 — বলা কথা আর কোথাও দেখানো হয় না; মাইক শুধু
     *  শোনে, থামলে ঠিক করা লেখা একবারে বসে। v2.7.3 — শোনা/
     *  লেখার অবস্থা আর সাজেশন বারে লেখা ("Listening…",
     *  "Writing…", "AI is fixing…") দিয়ে দেখানো হয় না —
     *  center-এ "এখনই বলুন"/"লেখা হচ্ছে" লেখা দেখায়
     *  (micAnimState দেখো, v2.7.35 (6))। */
    private val undoStack = ArrayDeque<String>()
    private val redoStack = ArrayDeque<String>()
    private var speechRecognizer: SpeechRecognizer? = null
    // v2.5.7 — একটানা ভয়েস টাইপিং: মাইক টগল, সেগমেন্ট শেষে আবার শোনা।
    private var isVoiceListening = false
    private var voiceIntent: Intent? = null
    // v2.5.19 — চেনা ভাষা (onLanguageDetection থেকে): লেআউটের
    // ভাষা থেকে আলাদা হলে শোনার ভাষা বদলে নেওয়া হয় —
    // recognizer-এর switch extra-র উপর ভরসা না করে, callback দিয়েই।
    private var voiceDetectedLanguage: String? = null
    private var voiceListeningLanguage: String = "bn-BD"
    private var voiceErrorStreak = 0
    // v2.5.9 — restart-এ হার মানবে না: সেগমেন্ট শুরু ব্যর্থ হলে
    // সর্বোচ্চ ৫ বার চেষ্টা (দেরি বাড়িয়ে), অজানা error কোড
    // পরপর ৫ বার এলে তবেই থামা। সফল ফলাফল/partial এলে রিসেট।
    private var voiceRestartAttempts = 0
    private var voiceUnknownErrorStreak = 0
    // v2.6.0 — Gemini-অডিও ভয়েস টাইপিং (Smart Voice Writer-এর
    // পদ্ধতি, নিজে বানানো): মাইক থেকে অডিও রেকর্ড করে Gemini-কে
    // পাঠিয়ে লেখা হয় — recognizer আর language-switch লাগে না।
    // কী না থাকলে / Gemini ব্যর্থ হলে আগের SpeechRecognizer
    // ফ্লো-ই চলে (ফলব্যাক)। geminiAudioSession: থামার পর
    // আসা পুরনো transcribe-উত্তর যাতে নতুন সেশনে লেখা না বসায়।
    private var geminiAudioRecorder: GeminiAudioRecorder? = null
    private var voiceUseGeminiAudio = false
    private var geminiAudioSession = 0
    // v2.7.41 (5) — ভয়েস লেটেন্সি: বলার সময়ই অডিও Gemini-কে
    // পাঠানো (স্ট্রিমিং/চাংক) — থামার পর শুধু শেষ টুকরোটা
    // (টেইল) পাঠাতে হয়, তাই রিফাইন করা লেখা প্রায় সাথে
    // সাথেই আসে। voiceChunkTexts = সফল চাংকের লেখা (ক্রমে);
    // voiceChunkSentBytes = সফল চাংকে পাঠানো PCM বাইট
    // (টেইলের শুরু); voiceChunkFailed = কোনো চাংক ব্যর্থ
    // হলে থামার সময় পুরো অডিও পাঠানো হবে (ফলব্যাক)।
    // টেইল ০.৩ সেকেন্ডের ছোট হলে আর কোনো কল লাগে না।
    private val voiceChunkTexts = mutableListOf<String>()
    private var voiceChunkSentBytes = 0
    private var voiceChunkInFlight = false
    private var voiceChunkFailed = false
    private val minVoiceTailBytes = 16000 * 2 * 3 / 10 // ০.৩s PCM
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
    // v2.7.3 — মাইক বাটনের অ্যানিমেশন (স্ট্যাটাস লেখার বদলে):
    // micAnimState 0 = বন্ধ, 1 = শুনছে (ধীর পালস), 2 = লিখছে
    // (v2.7.37 (9) — লেখার সময়ও পালস, দোলা নয়)। থামলে বন্ধ
    // হয়ে বাটন আগের মতো স্থির থাকে।
    // v2.7.23 (৩) — v2.7.21-এ তোলা পালস/দোলা ফিরছে (মুরাদের
    // কথায়); ডট অ্যানিমেশন ফিরছে না (তোলাই থাকবে)।
    private var micAnimator: ObjectAnimator? = null
    private var micAnimState = 0
    // v2.7.37 (7) — প্যানেল ড্র্যাগের ইনসারশন গাইড (দাঁড়ির মতো
    // খাড়া দাগ) আর ভাসমান টুল: ইন্ডিকেটর ভিউ + শেষ দেখানো
    // টার্গেট (একই জায়গায় বারবার লেআউট না করতে)।
    private var panelDragIndicatorView: View? = null
    private var panelDragLastTarget: Int? = null
    // v2.7.37 (7) — প্যানেল গ্রিডের কলাম সংখ্যা (featureGrid-এও
    // এই মানই — ৫ কলাম, v2.7.36 (3))।
    private val PANEL_GRID_COLUMNS = 5
    // v2.7.4 — AI বাটনের busy ইন্ডিকেটর (Rewrite/Ask AI/Grammar/
    // Tone): চাপার পর Gemini উত্তর দেওয়া পর্যন্ত বাটনটাই পালস
    // করে; aiBusyKey rebuild-এও অ্যানিমেশন চালু রাখে।
    private var aiBusyAnimator: ObjectAnimator? = null
    private var aiBusyKey: SpecialKey? = null
    private val toolbarButtonViews = mutableMapOf<String, View>()
    private val voiceRestartHandler = Handler(Looper.getMainLooper())
    private var voiceRestartRunnable: Runnable? = null
    // v2.7.44 (2) — graceful stop: মাইক চাপলে সাথে সাথে destroy
    // নয় — stopListening() ডেকে চলতি সেগমেন্টের onResults-এর
    // জন্য অপেক্ষা করা হয়; voiceStopping সত্যি থাকলে
    // onResults/onError থামা শেষ করে (finishRecognizerStop),
    // নতুন সেগমেন্ট শুরু হয় না। ২ সেকেন্ডে কিছু না এলে
    // timeout-ই থামা শেষ করে।
    private var voiceStopping = false
    private var voiceStopTimeoutRunnable: Runnable? = null
    // v2.7.10 (7) — "History cleared / Undo" বার ৫ সেকেন্ডে নিজে
    // নিজে যাওয়ার টাইমার (আগে dismiss ছিল না বলে বার থেকে যেত)।
    private val clipboardUndoHandler = Handler(Looper.getMainLooper())
    private var clipboardUndoDismissRunnable: Runnable? = null

    override fun onCreate() {
        // v2.5.4-diag — সার্ভিসের ক্র্যাশও যাতে CrashActivity
        // দেখাতে পারে, সেজন্য সার্ভিস চালুর শুরুতেই হ্যান্ডলার।
        CrashHandler.install(this)
        super.onCreate()
        // v2.7.42 (1c-i) — সাজেশন গণনার ব্যাকগ্রাউন্ড থ্রেড।
        suggestionBgThread = HandlerThread("suggestion-bg").also { it.start() }
        suggestionBgHandler = Handler(suggestionBgThread!!.looper)
        // v2.5.15 — ক্লিপবোর্ডের বদল শোনা: নতুন কিছু কপি করলেই
        // সাজেশন বারের চিপ সাথে সাথে নতুনটা দেখাবে (আগেরটা পেস্ট
        // করুক বা না করুক)।
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.addPrimaryClipChangedListener(clipboardListener)
        // v2.7.20 (5) — screen off / lock cancels voice: the mic
        // only listens while the keyboard floats on screen.
        // ACTION_SCREEN_OFF never arrives via a manifest receiver,
        // so register at runtime; unregister in onDestroy.
        screenOffReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) cancelVoiceTyping()
            }
        }
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))
        // v2.7.23 (৪) — ফোনের রিসিভার তোলা হলো: READ_PHONE_STATE
        // পারমিশন আর নেই (মুরাদের সিদ্ধান্ত) — পপআপ কলে নিজে
        // ম্যানুয়ালি বন্ধ করবেন, ফুল-স্ক্রিন কলে কীবোর্ড লুকালে
        // v2.7.20-এর onFinishInputView গার্ডেই অটো ক্যানসেল হয়।
    }

    override fun onCreateInputView(): View {
        loadSettings()
        lastBuiltLayoutFingerprint = currentLayoutFingerprint()
        return buildView()
    }

    /** v2.7.11 (৪) — ফিল্ডটা কি শুধু-নম্বরের? TYPE_CLASS_NUMBER
     *  (দশমিক/সইন ফ্ল্যাগসহ) বা TYPE_CLASS_PHONE। */
    private fun isNumericInputType(info: EditorInfo?): Boolean {
        if (info == null) return false
        return when (info.inputType and EditorInfo.TYPE_MASK_CLASS) {
            EditorInfo.TYPE_CLASS_NUMBER, EditorInfo.TYPE_CLASS_PHONE -> true
            else -> false
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        loadSettings()
        // v2.7.26 (N2) — ভার্সন বদলে থাকলে একবার নোটিশ দেখাও।
        maybeShowUpdateNotice()
        // v2.7.18 (৫) — নতুন ফিল্ডে কার-রো/বাতিল-ফ্ল্যাগ আর
        // স্ট্রিপ-টাইপিং অবস্থা সাফ।
        karRowConsonant = null
        karDismissedOnce = false
        stripTypingActive = false
        // v2.7.20 (4) — subtype sync moved below the resets
        // (see the sync block after numeric handling): no reset
        // may overturn the language picked in the chooser.
        // v2.7.0 — অ্যাপ সুইচে মূল ইংরেজি (ABCD) লেআউটে ফেরা:
        // IME একটাই ইনস্ট্যান্সে সব অ্যাপে চলে, আর mode /
        // lastLangMode এখানে রিসেট হতো না — তাই WhatsApp-এ বাংলা
        // বা নম্বর প্যাড ব্যবহার করে অন্য অ্যাপে গেলেও সেই মোডই
        // থেকে যেত। প্যাকেজ বদলালে (আর restarting না হলে) mode
        // আর lastLangMode — দুটোই ENGLISH-এ ফেরাও, symbolsPage 0
        // করো, আর ভিউ আবার বানাও। একই অ্যাপের ভেতরে ফিল্ড বদলে
        // (packageName একই) মোড আগের মতোই থাকে; restarting-এও
        // রিসেট হয় না। inputType-ভিত্তিক কোনো আচরণ কোডে নেই —
        // এটা শুধু মোড/ভাষার স্টেট রিসেট করে। আগে থেকেই
        // ইংরেজিতে থাকলে অযথা rebuild হয় না।
        val pkg = info?.packageName?.toString()
        var appSwitched = false
        if (!restarting && pkg != null && pkg != lastPackageName) {
            if (mode != Mode.ENGLISH || lastLangMode != Mode.ENGLISH || symbolsPage != 0) {
                mode = Mode.ENGLISH
                lastLangMode = Mode.ENGLISH
                symbolsPage = 0
                clipboardEditMode = false
                toolbarPanelOpen = false
                modePanelOpen = false
                // v2.7.10 (২) — অ্যাপ সুইচে ডিকশনারি Add-এর
                // খসড়া/অবস্থাও পরিষ্কার।
                dictAddMode = false
                dictActiveFieldId = -1
                dictPendingPreBase = null
                dictPendingPreBaseFieldId = -1
                dictPendingPreBasePos = -1
                appSwitched = true
            }
        }
        lastPackageName = pkg ?: lastPackageName
        // v2.7.7 (১৪) — হাইড→শো: প্যানেল বন্ধ + মোড হোমে
        // (অক্ষর) — ক্লিপবোর্ড/ইমোজি/সিম্বল/ফ্রেজ ভিউ খোলা
        // থাকবে না। একই অ্যাপের ভেতরে ফিল্ড বদলে
        // onFinishInputView চলে না, তাই সেখানে রিসেট হয় না —
        // শুধু কীবোর্ড সত্যিই লুকিয়ে আবার দেখা দিলেই হয়।
        // v2.7.0-এর অ্যাপ-সুইচ রিসেট (প্যাকেজ বদলে ENGLISH)
        // অক্ষত — এটা তার বাড়তি।
        var homeReset = false
        if (inputViewWasFinished) {
            inputViewWasFinished = false
            if (toolbarPanelOpen || modePanelOpen || mode == Mode.CLIPBOARD || mode == Mode.EMOJI ||
                mode == Mode.SYMBOLS || mode == Mode.PHRASES || mode == Mode.DICTIONARY || symbolsPage != 0
            ) {
                toolbarPanelOpen = false
                modePanelOpen = false
                clipboardEditMode = false
                symbolsPage = 0
                // v2.7.10 (২) — হোমে ফেরার সাথে ডিকশনারি Add-এর
                // খসড়া/অবস্থাও পরিষ্কার।
                dictAddMode = false
                dictActiveFieldId = -1
                dictPendingPreBase = null
                dictPendingPreBaseFieldId = -1
                dictPendingPreBasePos = -1
                if (mode == Mode.CLIPBOARD || mode == Mode.EMOJI ||
                    mode == Mode.SYMBOLS || mode == Mode.PHRASES || mode == Mode.DICTIONARY
                ) {
                    mode = lastLangMode
                }
                homeReset = true
            }
        }
        // v2.7.11 (৪) — শুধু-নম্বরের ফিল্ডে সরাসরি নম্বর প্যাড:
        // inputType NUMBER/PHONE হলে মোড SYMBOLS + প্যাড
        // (symbolsPage 0)। টেক্সট ফিল্ডে ফিরলে (আগে অটো-প্যাড
        // খুলে থাকলে) অক্ষরে ফেরাও; হাতে খোলা সিম্বল/প্যাডে
        // হাত দিই না — একই অ্যাপের ভেতরে ফিল্ড বদলে মোড
        // আগের মতোই থাকে।
        var numericModeChanged = false
        val numericField = isNumericInputType(info)
        if (numericField) {
            if (mode != Mode.SYMBOLS || symbolsPage != 0) {
                mode = Mode.SYMBOLS
                symbolsPage = 0
                numericModeChanged = true
            }
            numericPadAutoOpened = true
        } else if (numericPadAutoOpened) {
            numericPadAutoOpened = false
            if (mode == Mode.SYMBOLS) {
                mode = lastLangMode
                symbolsPage = 0
                numericModeChanged = true
            }
        }
        // v2.7.20 (4) — subtype sync AFTER all resets: the language
        // picked in the chooser / long-press (bn -> Bangla,
        // en -> English) must not be overturned by any reset
        // (app-switch, home, numeric). In clipboard/emoji/
        // dictionary/symbols mode only lastLangMode is updated
        // (old rule). (getCurrentInputMethodSubtype() is not on
        // the service — it lives on InputMethodManager.)
        // NOTE: the v2.7.0 app-switch-to-ENGLISH rule now loses
        // to the subtype — with subtype bn, switching apps still
        // shows Bangla (the chooser's language wins, per Murad's
        // 2 Dec report).
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        // v2.7.21 (1) — the CURRENT subtype decides the mode at
        // show time (tag, else locale) — after every reset.
        val subMode = subtypeMode(imm?.currentInputMethodSubtype)
        if (subMode != null) {
            lastLangMode = subMode
            if (mode == Mode.BANGLA || mode == Mode.ENGLISH) mode = subMode
        }
        // v2.5.20 — নম্বর-সারির সুইচের বাগ: সেটিং পড়া হতো ঠিকই,
        // কিন্তু ভিউ বানানো হতো শুধু onCreateInputView-এ একবারই;
        // সেটিং বদলালেও বানানো ভিউতে পুরনো সারিই থেকে যেত, কীবোর্ড
        // বন্ধ করে আবার খুললেও না (ভিউ ক্যাশে থাকে)। fingerprint
        // বদলে থাকলে ভিউ আবার বানাও; না বদলালে rebuild নয় — ভয়েস
        // বা টুলবার প্যানেলের অবস্থা যাতে না নড়ে।
        // v2.7.20 (4) — subtype changed while hidden
        // (onCurrentInputMethodSubtypeChanged flag): force a
        // rebuild, or the old language's view would stay.
        val subtypeRebuild = subtypeChangedWhileHidden
        subtypeChangedWhileHidden = false
        if (appSwitched || homeReset || numericModeChanged || subtypeRebuild || currentLayoutFingerprint() != lastBuiltLayoutFingerprint) {
            setInputView(buildView())
            lastBuiltLayoutFingerprint = currentLayoutFingerprint()
        }
        shift = false
        capsLock = false
        autoShiftSuppressed = false
        pendingPreBase = null
        // v2.7.9 (১) — ফিল্ড বদলে পুরনো টাচ-দাগ মুছে স্থগিত
        // রিফ্রেশ চালাও (কীবোর্ড লুকানোর সময় টাচ শেষ হয়)।
        activeTouchPointers.clear()
        gapTouchTargets.clear()
        downCommitBlockedPointers.clear()
        fieldTextMirror = null
        runPendingRefreshes()
        // v2.7.27 (S1) — সেশন-সীমানায় স্ট্রিপ রিসেট: নতুন
        // কীবোর্ড-সেশন সবসময় টুলবার (MENUS) দিয়ে শুরু হবে —
        // আগের সেশনের stale "m"/"w" যেন Gboard থেকে ফিরলে আর
        // না আসে। latch আর্ম করো, স্লট/ভিউ পরিষ্কার করো;
        // তারপর updateSuggestions()-এর L4 early-return MENUS
        // রাখবে। সাজেশন শুধু এই সেশনে নতুন টাইপ করা অক্ষরে
        // আসবে (onCharKey latch খুলে দেয়)।
        stripLatchedToMenus = true
        stripTypingActive = false
        suggestionSlots = emptyList()
        for (v in suggestionViews) v.text = ""
        dictCenterSlot = null
        dictCenterView?.text = ""
        updateSuggestions()
        // v2.7.30 (১) — view বানানোর পর আটকে থাকা নোটিশ
        // (যেমন আপডেট-নোটিশ) কীবোর্ডের উপরে দেখাও।
        pendingNoticeMsg?.let { showNoticeBanner(it) }
    }

    /** v2.7.31 — ফিল্ড/কার্সর বদলালেই শিফটের চেহারা
     *  (তীর + কি-র লেবেল) একটাই ফাংশন থেকে আবার হিসাব করো
     *  (refreshShiftVisual)। সিলেকশন বদল (কার্সর নাড়ানো,
     *  লেখা বদল) এতদিন তীর আবার হিসাব করতই না — v2.7.30-এ
     *  onUpdateSelection যোগ হয়েছে। শুধু শিফটের চেহারা +
     *  লেবেল — স্ট্রিপ/latch/সাজেশনে হাত নেই,
     *  updateSuggestions() ডাকা হয় না। */
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int,
        newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        // v2.7.42 (1c-iii) — মিরর যাচাই: মিরর = কার্সরের
        // আগের লেখা (সর্বোচ্চ ৫০০ অক্ষর), তাই তার দৈর্ঘ্য
        // নতুন কার্সর অবস্থানের (newSelStart, ৫০০-এ ক্যাপড)
        // সমান হতেই হবে; না মিললে (বাইরের এডিট/পেস্ট/AI/
        // Undo) মিরর বাতিল — পরের pushUndoSnapshot আবার IPC পড়বে।
        val m = fieldTextMirror
        if (m != null && m.length != minOf(newSelStart, 500)) fieldTextMirror = null
        refreshShiftVisual()
    }

    /** v2.7.31-SHIFT-REWRITE — Shift-এর তীর + কি-র লেবেল —
     *  একটাই ফাংশন, একটাই হিসাব, একটাই দাগ (lastShiftVisual)।
     *  মুরাদ ৩ ডিসেম্বর ১৮:৩৭-এ পুরো নতুন করে লিখতে বললেন:
     *  v2.7.29 (খোলার সময় শুধু তীর) আর v2.7.30 (আলাদা
     *  ক্যাশে) — প্যাচের পর প্যাচেও দুই দিকের গরমিল গেল না
     *  (একবার তীর ভরাট + লেবেল ছোট, আরেকবার লেবেল বড় +
     *  তীর খালি) — কারণ তীর আর লেবেল আলাদা ফাংশনে, আলাদা
     *  ক্যাশে, আলাদা মুহূর্তে হিসাব হতো। এখন effectiveShift()
     *  আর labelShiftActive() একবার পড়ে একই মান থেকে তীর
     *  আর লেবেল দুটোই বদলায় — একই সিঙ্ক্রোনাস কলে, ফিল্ডের
     *  উত্তর মাঝখানে বদলানোর সুযোগ নেই। সস্তা আর idempotent:
     *  তিনটে মান (active/locked/labelShift) না বদলালে কিছুই
     *  করে না। স্ট্রিপ/latch/সাজেশনে হাত নেই,
     *  updateSuggestions() ডাকে না। fromRowRebuild = সারি
     *  এইমাত্র নতুন করে বানানো হয়েছে — লেবেল বিল্ডেই ঠিক
     *  আছে, শুধু নতুন ভিউয়ে তীর বসাও (নইলে বাংলায়
     *  rebuild-এর লুপ হতো)। */
    private fun refreshShiftVisual(fromRowRebuild: Boolean = false) {
        val active = effectiveShift()
        val locked = capsLock
        val labelShift = labelShiftActive()
        val shown = lastShiftVisual
        if (!fromRowRebuild && shown != null &&
            shown.active == active && shown.locked == locked && shown.labelShift == labelShift) return
        lastShiftVisual = ShiftVisual(active, locked, labelShift)
        // তীর — v2.7.19-এর ডিজাইন অপরিবর্তিত: একটাই তীর,
        // চিকন আউটলাইন, ফাঁকা মাঝখান; চালু থাকলে শুধু ফাঁকাটা
        // ধূসর ভরে (ic_shift_filled — একই পাথের ফিল + আউটলাইন
        // একসাথে; লাইটে ic_shift_filled_light), বন্ধ থাকলে শুধু
        // আউটলাইন; ক্যাপস লকে লক-আইকন। ফিলের রঙ বেক করা বলে
        // চালু অবস্থায় আইকনের tint সরাতে হয় (নইলে ধূসর ফিলও
        // textColor হয়ে যেত); বন্ধ/লক অবস্থায় textColor tint।
        // v2.7.28 (৭) — Shift চেপে ধরে থাকলে ব্যাকগ্রাউন্ড
        // রিসেট করো না — চাপের shade মুছে যেত।
        if (!shiftKeyPressedVisual) shiftKeyView?.background = shiftKeyBackground(active)
        shiftIconView?.setImageResource(
            if (locked) R.drawable.ic_shift_lock
            else if (active) (if (darkTheme) R.drawable.ic_shift_filled else R.drawable.ic_shift_filled_light)
            else R.drawable.ic_shift_outline
        )
        if (active && !locked) shiftIconView?.clearColorFilter()
        else shiftIconView?.setColorFilter(textColor())
        // লেবেল — একই labelShift মান থেকে। fromRowRebuild-এ
        // লেবেল বিল্ডেই ঠিক মান দিয়ে বানানো হয়েছে — এখানে
        // আবার বদলাতে গেলে বাংলায় rebuild-এর লুপ হতো।
        if (fromRowRebuild) return
        if (mode == Mode.BANGLA) requestRowsRefresh() else refreshLetterLabelsInPlace(labelShift)
    }

    // v2.7.0 — alt পপআপ এখন non-focusable, তাই ব্যাক চাপলে
    // সেটা আর নিজে বন্ধ হয় না — সার্ভিসেই ধরতে হয়: পপআপ খোলা
    // থাকলে ব্যাক চাপলে পপআপ বন্ধ হবে, কীবোর্ড লুকাবে না; পপআপ
    // না থাকলে আগের মতোই ব্যাক কীবোর্ড লুকাবে।
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && altPopup != null) {
            dismissAltPopup()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** v2.7.21 (1) — subtype language, the REAL fix: method.xml
     *  had no android:languageTag on either subtype, so
     *  getLanguageTag() returned "" for BOTH — the v2.7.18 /
     *  v2.7.20 code read languageTag and always fell through
     *  (else -> return / subMode null), so picking Bangla in the
     *  chooser never changed the layout. The locale string
     *  (getLocale, deprecated but functional: "bn" / "en_US")
     *  carries the language — use it when the tag is empty.
     *  With languageTag added in method.xml the tag wins. */
    @Suppress("DEPRECATION")
    private fun subtypeMode(subtype: InputMethodSubtype?): Mode? {
        if (subtype == null) return null
        val tag = subtype.languageTag.ifEmpty { subtype.locale }
        return when {
            tag.startsWith("bn") -> Mode.BANGLA
            tag.startsWith("en") -> Mode.ENGLISH
            else -> null
        }
    }

    // v2.7.18 (৪) — সিস্টেমের "Choose input method" থেকে
    // ভাষা বাছলে সাথে সাথে সেই লেআউট: bn → বাংলা, en →
    // ইংরেজি। কীবোর্ড দেখা অবস্থায় থাকলে ভিউ রিবিল্ড হয়;
    // লুকানো থাকলে পরের onStartInputView-এ sync হয়।
    // ক্লিপবোর্ড/ইমোজি/ডিকশনারি/সিম্বল মোডে থাকলে mode
    // বদলায় না — শুধু lastLangMode আপডেট হয় (সেখান থেকে
    // ফিরলে নতুন ভাষাই আসে)।
    override fun onCurrentInputMethodSubtypeChanged(subtype: InputMethodSubtype) {
        super.onCurrentInputMethodSubtypeChanged(subtype)
        // v2.7.21 (1) — subtypeMode reads the CURRENT subtype
        // (tag, else locale) — "" never again.
        val subMode = subtypeMode(subtype) ?: return
        val prevLang = lastLangMode
        lastLangMode = subMode
        karRowConsonant = null
        karDismissedOnce = false
        if (subMode == prevLang) return
        when (mode) {
            Mode.BANGLA, Mode.ENGLISH -> {
                mode = subMode
                // v2.7.20 (4) — view hidden: no refresh possible,
                // so flag it — the next onStartInputView forces a
                // rebuild (without this the old language's view
                // stayed — one reason the v2.7.18 fix did not work
                // on the phone).
                if (isInputViewShown) refreshKeyboard() else subtypeChangedWhileHidden = true
            }
            Mode.SYMBOLS -> if (isInputViewShown) refreshKeyboard() else subtypeChangedWhileHidden = true
            else -> { /* ক্লিপবোর্ড/ইমোজি/ডিকশনারি: শুধু lastLangMode বদলেছে */ }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        // v2.7.7 (১৪) — কীবোর্ড সত্যিই লুকালো: পরেরবার দেখা
        // দিলে হোম ভিউতে ফিরবে (onStartInputView দেখো)।
        inputViewWasFinished = true
        // v2.7.30 (১) — কীবোর্ড লুকালে/ফিল্ড বদলালে নোটিশ-ব্যানারও সরাও।
        dismissNoticeBanner()
        // v2.7.27 (S2) — কীবোর্ড লুকানোর সময় স্ট্রিপ পরিষ্কার
        // করো — stale "m"/"w" নিয়ে যেন না লুকায়; Gboard
        // থেকে ফিরলে onStartInputView-এও latch আর্ম হয়।
        stripTypingActive = false
        suggestionSlots = emptyList()
        for (v in suggestionViews) v.text = ""
        dictCenterSlot = null
        dictCenterView?.text = ""
        // v2.7.9 (৬) — কীবোর্ড লুকানো/ফিল্ড বদল: "কোন ভয়েস
        // ইনপুট পাওয়া যায়নি" কখনো আসবে না — গেট বন্ধ +
        // চলমান মেসেজ সরাও, তারপর মাইক থামাও।
        voiceNoInputAllowed = false
        clearVoiceNoInput()
        activeTouchPointers.clear()
        gapTouchTargets.clear()
        downCommitBlockedPointers.clear()
        fieldTextMirror = null
        // v2.7.42 (1d) — কীবোর্ড বন্ধে শেখা ডেটা সেভ করো।
        flushLearnedSave()
        // v2.7.20 (1/5) — keyboard closed / field changed /
        // app switched: voice is CANCELLED, nothing is committed
        // (stopVoiceTyping used to commit — on Back-hide
        // onFinishInputView ran before onWindowHidden, so the
        // commit happened before cancelVoiceTyping ever ran;
        // that was the v2.7.19 half-done leak). The mic-tap
        // stop+commit path (toggleVoiceTyping) is untouched —
        // onFinishInputView does not run there.
        cancelVoiceTyping()
        super.onFinishInputView(finishingInput)
    }

    /** v2.7.19 (৮) — Back দিয়ে কীবোর্ড লুকালে ভয়েস রেকর্ডিং
     *  Cancel-এর মতো শেষ হবে (থামা + সব মুছে ফেলা, কিছুই
     *  বসবে না)। কেন আগে চলতেই থাকত: Back-এ লুকালে
     *  onFinishInputView চলে না (ইনপুট সেশন শেষ হয় না —
     *  একই ফিল্ডেই থাকে), শুধু onWindowHidden চলে; তাই
     *  onFinishInputView-এর stopVoiceTyping-হুক Back-লুকানো
     *  ধরত না। এখানে cancelVoiceTyping(): Gemini-অডিও +
     *  recognizer — দুই পথেই থামে; "লেখা হচ্ছে" পর্যায়ে থাকলে
     *  সেশন নম্বর বাড়িয়ে দেওয়ায় দেরিতে আসা উত্তরের লেখাও
     *  আর বসে না; অ্যানিমেশন থামে, ফ্ল্যাগ সাফ হয়; আবার
     *  দেখা দিলে রেকর্ডিং আবার শুরু হয় না। ফিল্ড বদল/
     *  অ্যাপ সুইচে onFinishInputView আগেই চলে
     *  (inputViewWasFinished) — সেখানে মাইক-ট্যাপের
     *  কমিট-পথ (transcribe → বসানো) অক্ষত রাখতে এখানে
     *  ক্যান্সেল নয়: শুধু ইনপুট সেশন চলমান থাকলেই
     *  (Back-লুকানো) ক্যান্সেল। v2.7.9 (৬)-এর গেট
     *  (voiceNoInputAllowed) অক্ষত — cancelVoiceTyping
     *  নিজেই গেট বন্ধ করে। */
    override fun onWindowHidden() {
        // v2.7.20 (1) — cancel unconditionally: if
        // onFinishInputView already cancelled, this is a no-op
        // (cancelVoiceTyping returns early when idle); if
        // onFinishInputView did not run on Back-hide, the cancel
        // happens here — either way nothing is committed.
        cancelVoiceTyping()
        super.onWindowHidden()
    }

    override fun onDestroy() {
        (getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.removePrimaryClipChangedListener(clipboardListener)
        // v2.7.20 (5) — unregister the screen-off receiver.
        screenOffReceiver?.let { unregisterReceiver(it) }
        screenOffReceiver = null
        stopHoldRepeat()
        dismissAltPopup()
        dismissNoticeBanner()
        // v2.7.20 (1/5) — service destroyed: cancel, not commit.
        cancelVoiceTyping()
        // v2.7.42 (1c-i) — সাজেশন ব্যাকগ্রাউন্ড থ্রেড বন্ধ করো।
        suggestionBgHandler?.removeCallbacksAndMessages(null)
        suggestionBgThread?.quitSafely()
        suggestionBgHandler = null
        suggestionBgThread = null
        // v2.7.42 (1d) — শেখা ডেটা বাকি থাকলে এখনই সেভ করো।
        flushLearnedSave()
        super.onDestroy()
    }

    private fun loadSettings() {
        darkTheme = SettingsStore.isDarkTheme(this)
        keyColour = SettingsStore.keyColour(this)
        keyShape = SettingsStore.keyShape(this)
        // v2.5.18 — কি একটু বড়: সব উচ্চতা 4dp বাড়ানো (44/50/56)।
        keyHeightDp = when (SettingsStore.keyboardHeight(this)) {
            "medium" -> 50
            "tall" -> 56
            // v2.4 — default is now "short" (44dp): at the old default
            // (54dp, 7 rows) the keyboard covered the whole display.
            else -> 44
        }
        autocorrectBangla = SettingsStore.autocorrectBangla(this)
        autocorrectEnglish = SettingsStore.autocorrectEnglish(this)
        toolbarOrder = SettingsStore.toolbarOrder(this)
        // v2.7.9 (5) — ডিকশনারি: সেভ করা শর্টকাট → শব্দ।
        dictionaryEntries = SettingsStore.dictionaryEntries(this)
        // v2.7.20 (3) — Learned Dictionary-র সেভ করা এন্ট্রি।
        learnedDictionaryEntries = SettingsStore.learnedDictionaryEntries(this)
        // v2.7.13 (১) — শেখা ডেটা সেটিংস থেকে মুছলে/টগল
        // বদলালে ক্যাশ বাতিল — পরেরবার পড়ার সময় নতুন করে লোড হবে।
        learnedWordsCache = null
        learnedBigramsCache = null
        showNumberRow = SettingsStore.showNumberRow(this)
        showKeyAlts = SettingsStore.showKeyAlts(this)
        // v2.5 — key font size from Settings (Small/Medium/Large).
        // v2.5.18 — অক্ষর বড় বড়, চোখে বাজবে এমন (Gboard-এর মতো
        // নিট অ্যান্ড ক্লিন): Small 24 / Medium 26 / Large 28।
        keyFontSizeSp = when (SettingsStore.keyFontSize(this)) {
            "small" -> 24f
            "large" -> 28f
            else -> 26f
        }
    }

    // v2.5.20 — ভিউ বানানোর সময়ের লেআউট-সেটিংসের fingerprint
    // (নম্বর সারি, থিম, কি-র রং/আকার/উচ্চতা/ফন্ট)।
    // v2.7.20 (4) — ভাষা/mode-ও ফিঙ্গারপ্রিন্টে: চুজার থেকে
    // সাবটাইপ বদলে mode বদলালে onStartInputView rebuild করবে —
    // আগে mode ফিঙ্গারপ্রিন্টে ছিল না বলে mode=BANGLA হলেও
    // পুরনো ইংরেজি ভিউই থেকে যেত (v2.7.18-এর ফিক্স ফোনে
    // কাজ না করার মূল কারণ)।
    private fun currentLayoutFingerprint(): String =
        "$mode|$showNumberRow|$darkTheme|$keyColour|$keyHeightDp|$keyFontSizeSp|$keyShape|$showKeyAlts"

    private fun toast(msg: String) {
        // v2.7.30 (১) — Toast নয়, কীবোর্ডের উপরের ব্যানার:
        // plain Toast স্ক্রিনের নিচে আসে আর IME উইন্ডোর নিচে
        // চাপা পড়ে (TYPE_TOAST < TYPE_INPUT_METHOD), তাই
        // কীবোর্ড খোলা থাকলে কোনো নোটিশই দেখা যেত না।
        showNoticeBanner(msg)
    }

    /** v2.7.30 (১) — কীবোর্ডের ঠিক উপরে ছোট ভাসমান
     *  নোটিশ-ব্যানার (IME উইন্ডোর ভেতরে, alt পপআপের মতো
     *  showAsDropDown-এ): টাচ/ফোকাস নেয় না, টাইপিং
     *  আটকায় না, ২ সেকেন্ড (লম্বা লেখায় ৩.৫ সেকেন্ড) পর
     *  নিজে মিলিয়ে যায়। নতুন মেসেজ এলে পুরনোটা বদলে
     *  টাইমার আবার শুরু হয় — পপআপ জমে না। */
    private fun showNoticeBanner(msg: String) {
        val anchor = toolbarView
        if (anchor == null) {
            // ভিউ এখনো বানানো হয়নি (যেমন onStartInputView-এর
            // শুরুতে আপডেট-নোটিশ) — হারিয়ে যাবে না, পরে
            // চেষ্টা করো (নিচে retry + onStartInputView-এর শেষে)।
            pendingNoticeMsg = msg
            scheduleNoticeRetry()
            return
        }
        try {
            val content = (noticePopup?.contentView as? TextView) ?: TextView(this).apply {
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxWidth = resources.displayMetrics.widthPixels - dp(32)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(16).toFloat()
                    setColor(Color.parseColor("#202124"))
                }
                setTextColor(Color.parseColor("#FFFFFF"))
            }
            content.text = msg
            val popup = noticePopup ?: run {
                val p = PopupWindow(
                    content,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    false
                )
                p.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                p.elevation = dp(8).toFloat()
                p.isTouchable = false
                p.setOnDismissListener { if (noticePopup === p) noticePopup = null }
                noticePopup = p
                p
            }
            content.measure(
                View.MeasureSpec.makeMeasureSpec(resources.displayMetrics.widthPixels - dp(32), View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val w = content.measuredWidth
            val h = content.measuredHeight
            val anchorLoc = IntArray(2)
            anchor.getLocationOnScreen(anchorLoc)
            val screenW = resources.displayMetrics.widthPixels
            val desiredLeft = (screenW / 2 - w / 2).coerceIn(dp(4), (screenW - w - dp(4)).coerceAtLeast(dp(4)))
            val xOff = desiredLeft - anchorLoc[0]
            val yOff = -(anchor.height + h + dp(8))
            if (popup.isShowing) popup.update(anchor, xOff, yOff, w, h)
            else popup.showAsDropDown(anchor, xOff, yOff)
            pendingNoticeMsg = null
            noticeRetryCount = 0
            noticeDismissRunnable?.let { voiceDotsHandler.removeCallbacks(it) }
            val r = Runnable { dismissNoticeBanner() }
            noticeDismissRunnable = r
            voiceDotsHandler.postDelayed(r, if (msg.length > 60) 3500 else 2000)
        } catch (e: Exception) {
            // anchor এখনো window-এ attach হয়নি (BadToken) —
            // নোটিশ হারাবে না, একটু পরে আবার চেষ্টা করো।
            pendingNoticeMsg = msg
            scheduleNoticeRetry()
        }
    }

    private fun scheduleNoticeRetry() {
        if (noticeRetryCount >= 3) {
            pendingNoticeMsg = null
            noticeRetryCount = 0
            return
        }
        noticeRetryCount++
        voiceDotsHandler.postDelayed(Runnable {
            val msg = pendingNoticeMsg ?: return@Runnable
            showNoticeBanner(msg)
        }, 300)
    }

    private fun dismissNoticeBanner() {
        noticeDismissRunnable?.let { voiceDotsHandler.removeCallbacks(it) }
        noticeDismissRunnable = null
        try { noticePopup?.dismiss() } catch (e: Exception) { }
        noticePopup = null
        pendingNoticeMsg = null
    }

    // ---------- colours / theme (Gboard-like, v2.1) ----------

    // v2.7.28 (৩) — রিয়েল ব্ল্যাক: ডার্কে পিওর ব্ল্যাক
    // #000000 (আগে #202124 ধূসর — পিক্সেল জ্বলত); লাইটে
    // ব্রাইট সাদা #FFFFFF (আগে #F1F3F4)। কি-গুলো
    // (#3C4043/#5F6368) কালো ব্যাকগ্রাউন্ড থেকে আলাদা
    // বোঝা যায় — কি-র রং বদলানো হয়নি।
    private fun bgColor() =
        if (darkTheme) Color.parseColor("#000000") else Color.parseColor("#FFFFFF")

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

    /** v2.7.13 (২) — সাজেশন লেখা এখন ব্রাইট (Gboard-ধাঁচে):
     *  কি-র লেখার মতোই উজ্জ্বল — আগের ধূসর (#9AA0A6/#5F6368)
     *  ফ্যাকাশে দেখাত বলে মুরাদ বলেছেন। */
    private fun suggestionColor() = textColor()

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

    // v2.7.39 (2) — ব্যাকস্পেস সোয়াইপে ওয়ার্ড ডিলিট: DELETE কি-তে
    // আঙুল বামে টানলে ওয়ার্ড মোড চালু হয় — তখন hold-repeat-এর
    // টিক আর MOVE-এর ধাপগুলো অক্ষরের বদলে পুরো শব্দ মোছে।
    // কি-র উপরে হোল্ড = অক্ষর অটো-ডিলিট; বামে টেনে হোল্ড =
    // ওয়ার্ড অটো-ডিলিট। DOWN/UP-এ মোড রিসেট হয়।
    private var deleteWordSwipeMode = false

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
        toolbarButtonViews.clear()
        clipboardChipView = null
        clipboardChipTextView = null
        clipboardFullText = null
        clipboardChipDirty = true
        letterKeyViews.clear()
        keyViewDefs.clear()
        dictShortcutField = null
        dictWordField = null
        toolbarCenterView = null
        suggestionsContainerView = null
        voiceStatusTextView = null
        voiceNoInputView = null
        dictCenterView = null
        menuButtonView = null
        toolbarPanelView = null
        rowsContainerView = null
        toolbarView = null
        shiftKeyView = null
        lastShiftVisual = null
        shiftIconView = null
        // v2.7.9 (৬) — রিবিল্ডে পুরনো "কোন ভয়েস ইনপুট পাওয়া
        // যায়নি" লেখার দাগ থাকবে না (শুধু দেখানোর অবস্থা —
        // গেট নয়); পুরো রিবিল্ড হলে স্থগিত রিফ্রেশও বাতিল।
        voiceNoInputActive = false
        voiceNoInputRunnable?.let { voiceDotsHandler.removeCallbacks(it) }
        voiceNoInputRunnable = null
        // v2.7.30 (১) — রিবিল্ডে পুরনো anchor-এর ব্যানার
        // সরাও (পপআপ উইন্ডোটা শুধু); মেসেজটা হারাবে না —
        // নতুন anchor-এ আবার দেখাবে (নিচে retry)।
        if (noticePopup?.isShowing == true) {
            pendingNoticeMsg = (noticePopup?.contentView as? TextView)?.text?.toString()
            scheduleNoticeRetry()
        }
        try { noticePopup?.dismiss() } catch (e: Exception) { }
        noticePopup = null
        noticeDismissRunnable?.let { voiceDotsHandler.removeCallbacks(it) }
        noticeDismissRunnable = null
        pendingRowRefresh = false
        pendingKeyboardRefresh = false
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
        // v2.5.19 — SYMBOLS মোডেও (নম্বর প্যাড + চিহ্নের দ্বিতীয়
        // পেজ) একই টুলবার/স্ট্রিপ থাকে — আগে শুধু অক্ষরের মোডে হতো।
        if (mode == Mode.BANGLA || mode == Mode.ENGLISH || mode == Mode.SYMBOLS) {
            val toolbar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                // v2.7.23 (৯) — স্ট্রিপ দুই লাইনে বাড়লে মেনু/
                // মাইক/ইউনিট মাঝখানে থাকে (সবাই ৩২dp হলে
                // gravity-র কোনো প্রভাব নেই)।
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundColor(bgColor())
            }
            // v2.5.16 — রঙিন emoji নয়, সব ধূসর monochrome
            // আইকন: গ্লিফগুলো (✎ ✦ ↻ ↩ ↪) আগেই monochrome
            // টেক্সট, আর 🎭 📋 💬 📥 ⚙️-এর জায়গায় vector
            // drawable — tint textColor() (ধূসর)।
            // v2.5.17 — বাম কোণে মেনু বাটন (Gboard-এর মতো গ্রিড
            // আইকন): ক্লিক করলে ফিচার প্যানেল খোলে। এটা সবসময়
            // থাকে, ড্র্যাগ করা যায় না, টুলবার অর্ডারে ঢোকে না।
            // v2.7.7 (১৩) — প্যানেল খোলা থাকলে গ্রিডের
            // জায়গায় ক্রস (✕) দেখায়; ক্রসে ক্লিক করলে
            // প্যানেল বন্ধ হয়ে মেইন স্ক্রিনে ফেরে
            // (toggleToolbarPanel আগের মতোই টগল করে)।
            // v2.7.12 (৩) — গ্রিড আইকনের জায়গায় তিন
            // লাইনের (☰) আইকন (মুরাদ বেছে নিয়েছেন)।
            // v2.7.12 (৩) — মেনু বাটন: তিন লাইনের (☰) আইকন
            // + স্পেশাল লুক — একটু বড় (মাইকের মতো), যাতে বোঝা
            // যায় এটা বাকি সব টুলবার মেনুর "মা"। (v2.7.40 (3) —
            // "একটু বড়" এখন ফিক্সড ৪৮dp চওড়া (v2.7.43 (6)), ওজন নয়।)
            // v2.7.13 (৩) — গোল ব্যাকগ্রাউন্ড তোলা (মুরাদ
            // ১৭:৪০): আইকন এমনিতেই বড় বলে স্পষ্ট দেখা যায় —
            // পেছনের হালকা স্লেট-ধূসর গোল রঙ আর নেই, বাটন
            // অন্য টুলবার আইকনের মতো ট্রান্সপারেন্ট। প্যানেল
            // খোলা থাকলে আগের মতোই ✕ দেখায়।
            // v2.7.35 (6) — মেনু বাটনের ক্লিক ভয়েস-সচেতন:
            // ভয়েস চালু থাকলে বাটনটা ✕ হয়ে যায় (refreshMenuButton)
            // আর চাপলে ভয়েস ক্যানসেল হয়; নইলে প্যানেল খোলে/বন্ধ হয়।
            // v2.7.40 (3) — মেনু/মাইক স্ট্যাটিক: দুটোই সবসময়
            // ফিক্সড চওড়া (px, ওজন নয়) — টুল কমালে/বাড়ালে
            // ওদের মাপ/অবস্থান একটুও নড়ে না। আগে ওজন ১.২৫
            // ছিল বলে টুল কমলে মোট ওজন কমে মেনু/মাইক চওড়া
            // হয়ে ভেতরের দিকে আসত। v2.7.43 (6) — চওড়া
            // ১/৬ থেকে ৪৮dp (stripSideWidthPx): আইকন
            // কিনারার কাছে, মাঝের জায়গা (টুল + সেন্টার)
            // বাকিটা — টুলগুলো ওজন ১f করে সমান ভাগে ভাগ করে
            // নেয়, তাই যেকোনো সংখ্যায় (২/৪/৬) সমান দূরত্বে
            // থাকে; সেন্টারও সবসময় মাঝের পুরোটা (সাজেশনের
            // ফিট-হিসেব অপরিবর্তিত)।
            val stripSideW = stripSideWidthPx()
            val menuButton = makeToolbarIconButton(
                if (toolbarPanelOpen || modePanelOpen) R.drawable.ic_close else R.drawable.ic_menu_hamburger, 4
            ) {
                if (isVoiceListening || micAnimState != 0) cancelVoiceTyping()
                else if (modePanelOpen) closeModePanel()
                else toggleToolbarPanel()
            }
            // v2.7.46 (6) — মেনু আইকন বাম কিনারায়: বাটন ৪৮dp, আইকন
            // ২৪dp; বাম প্যাডিং ২dp হলে আইকনের বাম কিনারা ৪+২=৬dp —
            // "১"/"Q"-এর বাম কিনারার সমান (আয়তক্ষেত্রের বাম বর্ডার)।
            menuButton.setPadding(dp(2), dp(4), dp(22), dp(4))
            menuButtonView = menuButton
            toolbar.addView(
                menuButton,
                LinearLayout.LayoutParams(stripSideW, dp(32))
            )
            for (item in toolbarOrder) {
                val type = toolbarItemType(item) ?: continue
                val iconRes = toolbarItemIconRes(item)
                val label = toolbarItemGlyph(item)
                val view = if (iconRes != null) {
                    makeToolbarIconButton(iconRes) { onSpecialKey(type) }
                } else {
                    makeToolbarButton(label ?: "") { onSpecialKey(type) }
                }
                // v2.5.17 — টুলবার আইকন long-press করে ধরে প্যানেলের
                // দিকে টানলে সেটা টুলবার থেকে সরে (লুকানো) যাবে।
                view.setOnLongClickListener {
                    startToolbarDrag(view, item)
                    true
                }
                toolbar.addView(
                    view,
                    LinearLayout.LayoutParams(0, dp(32), 1f)
                )
                toolbarButtonViews[item] = view
            }
            // v2.7.7 — ইউনিফায়েড স্ট্রিপের মাঝের কন্টেইনার
            // (৩/৪/৫/৬): টুলবারের আইটেমগুলোর জায়গায়, অবস্থা
            // অনুযায়ী এতে ওয়ার্ড সাজেশন, ভয়েস স্ট্যাটাস
            // ("এখনই বলুন"/"লেখা হচ্ছে"), বা কপি-চিপ দেখায়;
            // মেনু অবস্থায় লুকানো থাকে আর টুলবারের আইটেমগুলোই
            // দেখায়। প্রস্থ = মাঝের পুরোটা (মেনু/মাইক
            // ফিক্সড ৪৮dp করে, v2.7.43 (6)), তাই স্ট্রিপের মোট
            // প্রস্থ/উচ্চতা (৩২dp) সব অবস্থায় একই থাকে।
            val center = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                visibility = View.GONE
            }
            toolbarCenterView = center
            val suggestionsBox = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                visibility = View.GONE
            }
            suggestionsContainerView = suggestionsBox
            // v2.7.13 (২) — Gboard-ধাঁচে ৩ কলাম: কলামগুলোর
            // মাঝে ভার্টিকাল ডিভাইডার লাইন (দাগ)।
            repeat(3) { i ->
                if (i > 0) {
                    val div = View(this).apply {
                        setBackgroundColor(Color.parseColor("#5F6368"))
                    }
                    suggestionDividers.add(div)
                    suggestionsBox.addView(
                        div,
                        LinearLayout.LayoutParams(dp(1), dp(20)).apply {
                            setMargins(dp(6), 0, dp(6), 0)
                        }
                    )
                }
                val tv = TextView(this).apply {
                    gravity = Gravity.CENTER
                    // v2.7.37 (5) — সাজেশন স্লট 16sp ফিক্সড।
                    textSize = 16f
                    setTextColor(suggestionColor())
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                    // v2.7.20 (3) — index-based click: a
                    // Learned entry is NOT a normal commit (see
                    // onSuggestionSlotClicked) — and the view text
                    // may hold a newline (two-line display), so
                    // the real value comes from suggestionSlots,
                    // not from the text.
                    setOnClickListener { onSuggestionSlotClicked(i, it) }
                    // v2.7.29 (১) — long-press: ডিকশনারিতে নেই
                    // এমন শব্দ সেভ + কমিট (পপআপসহ); থাকলে শুধু
                    // কমিট। true ফেরে — ট্যাপ চলে না।
                    setOnLongClickListener { onSuggestionSlotLongClicked(i, it) }
                }
                suggestionViews.add(tv)
                suggestionsBox.addView(
                    tv,
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
            }
            center.addView(
                suggestionsBox,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            // v2.7.24 (১) — no-input মেসেজের সেন্টার-ভিউ: এক
            // লাইনে, মাঝখানে, 16sp ("এখনই বলুন"/"লেখা হচ্ছে"-র
            // সমান, v2.7.37 (5))। নরমাল (v2.7.36 (7) — বোল্ড
            // শুধু ডিকশনারিতে থাকা সাজেশন শব্দে)। শুধু no-input
            // অবস্থায় দৃশ্যমান (updateStripState)।
            val noInputTextView = TextView(this).apply {
                gravity = Gravity.CENTER
                textSize = 16f
                setTypeface(null, Typeface.NORMAL)
                setTextColor(textColor())
                // v2.7.36 (6) — এক লাইনেই থাকবে (সাইজ এখন
                // 14sp ফিক্সড — ছোট হয় না)।
                isSingleLine = true
                visibility = View.GONE
            }
            voiceNoInputView = noInputTextView
            center.addView(
                noInputTextView,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            // v2.7.35 (6) — ভয়েস স্ট্যাটাস লেখা ("এখনই বলুন"/
            // "লেখা হচ্ছে"): center-এর মাঝখানে — ✕ (মেনু বাটন)
            // আর মাইকের ঠিক মাঝে। শুধু নির্দেশক — ক্লিক করা
            // যায় না, ✕ নেই। পুরনো Cancel ইউনিটের জায়গায়।
            // v2.7.37 (5) — 16sp ফিক্সড, নরমাল।
            val voiceStatusText = TextView(this).apply {
                gravity = Gravity.CENTER
                textSize = 16f
                setTypeface(null, Typeface.NORMAL)
                setTextColor(textColor())
                isSingleLine = true
                visibility = View.GONE
            }
            voiceStatusTextView = voiceStatusText
            center.addView(
                voiceStatusText,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            // v2.7.24 (২) — ডিকশনারি এন্ট্রির সেন্টার-ভিউ:
            // সেন্টারের পুরো চওড়া জুড়ে একা দেখায় (৩-স্লট
            // বক্স তখন লুকানো)। ট্যাপে ওই স্লটের কমিট চলে।
            val dictTextView = TextView(this).apply {
                gravity = Gravity.CENTER
                // v2.7.37 (5) — ডিকশনারি সেন্টার 16sp ফিক্সড।
                textSize = 16f
                setTextColor(suggestionColor())
                setPadding(dp(4), dp(6), dp(4), dp(6))
                visibility = View.GONE
                setOnClickListener {
                    val idx = suggestionSlots.indexOfFirst {
                        it.kind == SuggestionSlotKind.DICT || it.kind == SuggestionSlotKind.LEARNED
                    }
                    // v2.7.25 (F5) — ডিকশনারি স্লট না থাকলে
                    // নীরবে ফিরো না — জোর করে মেনুতে ফেরাও।
                    if (idx >= 0) onSuggestionSlotClicked(idx, it) else forceStripToMenus()
                }
                // v2.7.29 (১) — সেন্টার-ভিউ long-press: এন্ট্রি
                // ডিকশনারিতে আছেই, তাই শুধু কমিট (সেভ নয়)।
                setOnLongClickListener {
                    val idx = suggestionSlots.indexOfFirst {
                        it.kind == SuggestionSlotKind.DICT || it.kind == SuggestionSlotKind.LEARNED
                    }
                    if (idx >= 0) onSuggestionSlotLongClicked(idx, it) else { forceStripToMenus(); true }
                }
            }
            dictCenterView = dictTextView
            center.addView(
                dictTextView,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            // v2.7.35 (6) — (এই জায়গার পুরনো Cancel-ইউনিটের নোট তোলা হলো।)
            // Clipboard preview chip (v2.2): কপি করা লেখার ছোট
            // প্রিভিউ; চাপলে পুরো লেখা পেস্ট হয়। v2.7.7 — আর
            // সাজেশন বারের ডানদিকে নয়, স্ট্রিপের মাঝখানে (৫)।
            // চেপে ধরলে (লং-প্রেস) পেস্ট না করে চিপটা সরিয়ে
            // ফেলা যায় — টুলবারের মেনু ফিরে আসবে।
            // v2.7.8 (৬/৭) — চিপ এখন হরাইজন্টাল LinearLayout:
            // আইকন (ImageView) আর লেখা (TextView) লাগোয়া, আর
            // পুরো চিপের gravity CENTER — আইকন+লেখা একসাথে
            // স্ট্রিপের মাঝখানে থাকে (আগে TextView-এর compound
            // drawable ছিল — আইকন বামে আটকে থাকত, লেখা মাঝখানে,
            // মাঝে ফাঁকা জায়গা — মুরাদের ০৯:১৯-এর ছবি)।
            // লেখা বোল্ড (৭) — setTypeface(null, BOLD)।
            val chipText = TextView(this).apply {
                textSize = 16f
                // v2.7.36 (7) — চিপ নরমাল (বোল্ড শুধু
                // ডিকশনারিতে থাকা সাজেশন শব্দে)।
                setTypeface(null, Typeface.NORMAL)
                setTextColor(suggestionColor())
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                maxWidth = dp(280)
            }
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(6), dp(8), dp(6))
                // v2.7.5 — চিপ ট্রান্সপারেন্ট (ধূসর ব্যাকগ্রাউন্ড
                // তুলে দেওয়া)।
                background = null
                visibility = View.GONE
                addView(
                    ImageView(this@NexaKeyboardService).apply {
                        setImageResource(R.drawable.ic_paste)
                        imageTintList =
                            android.content.res.ColorStateList.valueOf(suggestionColor())
                        scaleType = ImageView.ScaleType.CENTER_INSIDE
                    },
                    LinearLayout.LayoutParams(dp(20), dp(20))
                )
                addView(
                    chipText,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                )
                setOnClickListener { onClipboardChipClicked() }
                setOnLongClickListener {
                    lastPastedClipboardText = clipboardFullText
                    clipboardChipDirty = true
                    clipboardFullText = null
                    updateSuggestions()
                    true
                }
            }
            clipboardChipTextView = chipText
            clipboardChipView = chip
            center.addView(
                chip,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            toolbar.addView(
                center,
                // v2.7.40 (3) — সেন্টার ওজন ১f: টুল দেখা গেলে
                // সেন্টার GONE, আর সেন্টার দেখা গেলে টুলগুলো
                // GONE — তাই দেখা অবস্থায় সেন্টারই একমাত্র
                // ওজন-ভিউ, মাঝের পুরো চওড়া পায় (ওজনের
                // মানের উপর নির্ভর করে না)।
                LinearLayout.LayoutParams(0, dp(32), 1f)
            )
            center.setOnDragListener { v, event -> onToolbarDrag(event, v.x) }
            // v2.7.35 (6) — পুরনো ভয়েস Cancel ইউনিট ("শুনছি/
            // লিখছি + ✕", মাইকের বামের বাটন) তোলা হলো — এখন
            // স্ট্যাটাস লেখা center-এ ("এখনই বলুন"/"লেখা হচ্ছে"),
            // আর ক্যানসেল ☰ মেনু বাটনে (✕ হয়ে যায়)।
            // v2.3 — mic at the TOP-RIGHT of the toolbar, like Gboard
            // (it used to sit in the bottom letter row).
            // v2.5.16 — WhatsApp-ধাঁচের মাইক vector আইকন (🎤/🔴
            // emoji নয়); শুনতে থাকলে আইকন লাল tint হয়।
            // v2.7.6 — মাইক স্পেশাল: অন্য টুলবার আইকনের চেয়ে
            // বড় (৩০dp) — ভয়েস টাইপিং এই কীবোর্ডের বিশেষ
            // ফিচার বলে। (v2.7.13 (৩) — গোল ব্যাকগ্রাউন্ড তোলা।)
            // চেপে ধরলে (লং-প্রেস) ভয়েস ক্যান্সেল হয় (সাজেশন
            // বারের Cancel বাটন তুলে দেওয়া হয়েছে)।
            // v2.7.10 (৩) — মাইক ছোট করা হয়নি (padding 0):
            // v2.7.6-এ মুরাদের কথায় ইচ্ছা করে বড় + স্পেশাল করা।
            // v2.7.13 (৩) — গোল ব্যাকগ্রাউন্ড তোলা (মুরাদ
            // ১৭:৪০): মাইক আইকন (৩০dp) এমনিতেই বড় বলে স্পষ্ট
            // দেখা যায় — পেছনের নীল গোল রঙ আর নেই, বাটন
            // ট্রান্সপারেন্ট (makeToolbarIconButton-এর মতোই)।
            // v2.7.35 (5) — মাইকেও ধূসর ট্যাপ-ব্যাকগ্রাউন্ড
            // (মুরাদের নিয়ম: যেকোনো ক্লিকযোগ্য জায়গায় ধূসর
            // আসবে) — পালস অ্যানিমেশন + ভাইব্রেশন আগের মতোই
            // থাকবে, ধূসর তার সাথে যোগ হলো। v2.7.28-এর
            // ripple=false বাদ গেল।
            val micButton = makeToolbarIconButton(R.drawable.ic_mic_big, 0) { toggleVoiceTyping() }
            // v2.7.46 (6) — মাইক আইকন ডান কিনারায়: ৩০dp আইকন, ডান
            // প্যাডিং ২dp হলে আইকনের ডান কিনারা W-৬dp — "০"/"P"-এর
            // ডান কিনারার সমান (আয়তক্ষেত্রের ডান বর্ডার)।
            micButton.setPadding(dp(16), dp(0), dp(2), dp(0))
            micButton.setOnLongClickListener {
                cancelVoiceTyping()
                true
            }
            micButtonView = micButton
            updateMicIcon()
            // v2.7.3 — rebuild-এ মাইক বাটন নতুন ভিউ হয়; ভয়েস
            // চলতে থাকলে অ্যানিমেশন আবার চালাও (পুরনো animator
            // পুরনো ভিউকে ধরে থাকে, তাই আগে ছেড়ে দিতে হয়)।
            // v2.7.23 (৩) — v2.7.21-এ তোলা পালস ফিরছে
            // (দোলা v2.7.37 (9)-এ তোলা)।
            val animState = micAnimState
            micAnimator?.cancel()
            micAnimator = null
            micButtonView?.apply { scaleX = 1f; scaleY = 1f; rotation = 0f }
            when (animState) {
                1 -> startMicAnimationListening()
                2 -> startMicAnimationWriting()
            }
            // v2.7.4 — AI বাটনের busy অ্যানিমেশন rebuild-এও চলতে
            // থাকে (মাইক অ্যানিমেশনের ধাঁচে)।
            aiBusyKey?.let { startAiBusy(it) }
            toolbar.addView(
                micButton,
                LinearLayout.LayoutParams(stripSideW, dp(32))
            )
            toolbarView = toolbar
            toolbar.setOnDragListener { _, event -> onToolbarDrag(event) }

            // v2.7.5 — ফিচার প্যানেল: টুলবারের নিচে খোলে
            // (অক্ষরের সারির জায়গায়) — মেনু চাপলে টুলবার
            // নড়ে না; শুরুতে লুকানো (GONE)।
            val panel = buildToolbarPanel()
            toolbarPanelView = panel
            // v2.7.41 (1) — Mode মেনু প্যানেল (টুলবার প্যানেলের
            // মতোই অক্ষরের সারির জায়গায় খোলে)।
            val modePanel = buildModePanel()
            modePanelView = modePanel
            // v2.5.14 — সাজেশন বার উপরে, টুলবার তার নিচে।
            root.addView(toolbar)
            root.addView(panel)
            root.addView(modePanel)
        }

        // v2.7.1 — অক্ষর/প্যাডের সারিগুলো আলাদা কন্টেইনারে:
        // ফিচার প্যানেল খোলা থাকলে এটা লুকিয়ে যায় (প্যানেল তার
        // জায়গা নেয়), নইলে দেখায় — মোট উচ্চতা একই থাকে।
        val rowsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (toolbarPanelOpen || modePanelOpen) View.GONE else View.VISIBLE
        }
        rowsContainerView = rowsContainer
        when (mode) {
            Mode.BANGLA, Mode.ENGLISH -> addLetterRows(rowsContainer)
            Mode.SYMBOLS -> addSymbolRows(rowsContainer)
            Mode.EMOJI -> addEmojiRows(rowsContainer)
            Mode.CLIPBOARD -> addClipboardRows(rowsContainer)
            Mode.DICTIONARY -> addDictionaryRows(rowsContainer)
            Mode.PHRASES -> addPhraseRows(rowsContainer)
        }
        root.addView(rowsContainer)
        // v2.5.14 — rebuild-এর পরেও স্ট্রিপের visibility ঠিক থাকুক
        // (refreshKeyboard-এ onStartInputView চলে না)।
        updateSuggestions()
        // v2.5.17 — নিচের ন্যাভিগেশন বার কীবোর্ডের রঙে (Gboard-এর মতো)।
        applyWindowColors()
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

    /** Flat toolbar button: same background as the keyboard, no key box.
     *  v2.7.3 — গ্লিফ বাটন (Grammar/Ask AI/Rewrite/Undo/Redo) আগে
     *  15f ছিল — 24dp ভেক্টর আইকনের (যেমন ক্লিপবোর্ড) চেয়ে অনেক
     *  ছোটো দেখাত; এখন 24f — আইকন বাটনগুলোর সমান বড়ো। */
    // v2.7.34 (4) — টুলবার ট্যাপ-ফিডব্যাকের শেপ সেটিংসের keyShape
    // মানে (Rounded → 10dp গোল কোণা, Square → 0 — কিবোর্ডের
    // কি-প্রেসের ব্যাকগ্রাউন্ডের মতোই)। আগের oval মাস্ক চওড়া
    // বাটন সেলে টেনে ডিম্বাকার হতো (মুরাদ, 4 Dec 03:52) — oval
    // পুরো তোলা হলো। মাইক বাদ — মাইক স্পেশাল, ripple=false দিয়ে
    // বানানো হয়।
    private fun toolbarRippleBg(): android.graphics.drawable.RippleDrawable {
        val color = if (darkTheme) Color.argb(0x66, 0x9A, 0xA0, 0xA6)
            else Color.argb(0x55, 0x5F, 0x63, 0x68)
        val mask = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = if (keyShape == "square") 0f else dp(10).toFloat()
            setColor(Color.WHITE)
        }
        return android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(color), null, mask
        )
    }

    private fun makeToolbarButton(label: String, ripple: Boolean = true, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 24f
            isAllCaps = false
            minimumHeight = 0
            setTextColor(textColor())
            background = if (ripple) toolbarRippleBg() else null
            setPadding(0, 0, 0, 0)
            setOnClickListener { onClick() }
        }

    /** Flat toolbar icon button (v2.5.16): grey monochrome vector
     *  icon, tinted textColor() — no coloured emoji. */
    /** v2.7.10 (৩) — টুলবার আইকন Ask AI-এর সমান সাইজে:
     *  Ask AI-এর "✦" গ্লিফ 24sp-তে ~১৮dp উঁচু দেখায়; vector
     *  আইকনগুলো 32dp সেলে intrinsic 24dp-তে বড় দেখাত।
     *  padding (৭dp চারদিকে) দিয়ে কনটেন্ট ১৮dp করা হলো —
     *  আকৃতি একই, টাচ-এরিয়া একই (32dp সেল অক্ষত; scaleX/
     *  scaleY দিলে হিট-এরিয়া ছোট হয়ে মিসড-ট্যাপ হতো)।
     *  মাইক বাদে — সেটা v2.7.6-এ ইচ্ছা করে বড় + স্পেশাল
     *  করা, তার কলে iconPaddingDp = 0 পাস করা হয়। */
    private fun makeToolbarIconButton(
        iconRes: Int,
        iconPaddingDp: Int = 7,
        ripple: Boolean = true,
        onClick: () -> Unit
    ): ImageButton =
        ImageButton(this).apply {
            setImageResource(iconRes)
            setColorFilter(textColor())
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = if (ripple) toolbarRippleBg() else null
            setPadding(dp(iconPaddingDp), dp(iconPaddingDp), dp(iconPaddingDp), dp(iconPaddingDp))
            setOnClickListener { onClick() }
        }

    /**
     * One FLAT Gboard-style key: the big main letter (26sp) centred
     * in the key — v2.5.18-এ কি-তে অক্ষর ছাড়া আর কিছু থাকে না
     * (ছোট alt চিহ্ন হাইড, Gboard-এর মতো নিট অ্যান্ড ক্লিন)।
     * The key itself has a TRANSPARENT background (no box at all);
     * only the spacebar and Enter key get a pill background via [bg].
     *
     * Tap types the main letter. Long-press opens the alt popup
     * ([onLongClick] gets the key view as anchor); picking an item
     * in the popup types the secondary symbol. If [holdRepeat] is
     * set (Delete key), the key uses touch handling instead of a
     * click: press deletes once, holding repeats it (see
     * startHoldRepeat), lifting the finger stops it — so a quick
     * tap still deletes exactly one character.
     */
    // v2.7.28 (৭) — কি-প্রেস preview বাবল: একটাই PopupWindow,
    // বারবার বানানো নয় (দ্রুত টাইপিংয়ে ভারী হতো); টেক্সট/
    // আইকন কন্টেন্ট চাপের কি অনুযায়ী বদলায়।
    // v2.7.29 (৩) — preview বাবল ডিলিট: কি-প্রেসের ধূসর
    // shade-ই ফিডব্যাক (বাবলের পপআপ/ভিউ/ফাংশন সব তোলা)।
    // v2.7.28 (৭) — Shift চেপে ধরে অন্য কি টাইপ করলে
    // refreshShiftVisual() শিফটের ব্যাকগ্রাউন্ড রিসেট করে
    // — চেপে থাকা Shift-এর pressed shade মুছে যেত। এই
    // ফ্ল্যাগ থাকলে রিসেটটা চাপের সময় হয় না।
    private var shiftKeyPressedVisual: Boolean = false

    // v2.7.28 (৭) — চাপা কি-র রং: স্বাভাবিক রং থেকে স্পষ্ট
    // আলাদা হতে হবে — স্পেস পিল (#5F6368) হলে আরও হালকা
    // (#80868B), স্বচ্ছ কি হলে #5F6368 (কালো ব্যাকগ্রাউন্ডে
    // চোখে পড়ে), সাদা কি হলে #E8EAED/#DADCE0।
    private fun keyPressedColor(hasPillBg: Boolean): Int = when {
        keyColour == "white" -> if (darkTheme) Color.parseColor("#E8EAED") else Color.parseColor("#DADCE0")
        hasPillBg -> if (darkTheme) Color.parseColor("#80868B") else Color.parseColor("#BDC1C6")
        darkTheme -> Color.parseColor("#5F6368")
        else -> Color.parseColor("#D0D0D0")
    }

    private fun makeKeyView(
        label: String,
        alt: String?,
        weight: Float,
        textSizeSp: Float,
        onClick: () -> Unit,
        onLongClick: ((View) -> Unit)? = null,
        bg: GradientDrawable? = null,
        textColorOverride: Int? = null,
        holdRepeat: (() -> Unit)? = null,
        // v2.5.16 — iconRes থাকলে লেখার বদলে ধূসর vector
        // আইকন দেখায় (🌐/😀-এর জায়গায়); rowHeightDp দিয়ে
        // সারির উচ্চতা বদলানো যায় (বাংলা কি ছোট করতে)।
        // v2.5.17 — iconSizeDp: Shift/Enter-এর তীর বড় (২৮dp)।
        iconRes: Int? = null,
        rowHeightDp: Int = keyHeightDp,
        iconSizeDp: Int = 24,
        sideMarginDp: Int = 2,
        // v2.7.2 — পিক্সেলে নিখুঁত উচ্চতা (বাংলা/ইংরেজি সমান
        // করতে): দিলে dp(rowHeightDp)-র বদলে এটাই কি-র উচ্চতা হয়।
        rowHeightPx: Int? = null,
        // v2.7.19 (৪) — contentBorder প্যারামিটার তোলা হলো:
        // কোনো কি-তেই আর বর্ডার নেই।
        // v2.7.15 (৪) — প্যাডের ".:?"-এর অক্ষরগুলোর মাঝে
        // ফাঁক (glyphSpacing, em এককে) — চাপানো দেখাত।
        glyphSpacing: Float = 0f,
        // v2.7.36 (2) — bold: লেবেল বোল্ড (↺ কার-বাতিল)।
        bold: Boolean = false,
        // v2.7.39 (2) — সোয়াইপে ওয়ার্ড ডিলিট: শুধু DELETE কি-তে
        // (অক্ষরের কীবোর্ড + চিহ্নের পেজ); প্যাডের ⌫-এ নয়।
        swipeWordDelete: Boolean = false,
        // v2.7.42 (4) — স্পেসবার চিকন পিল: কি-র উচ্চতার ~৬৫%,
        // মাঝখানে — ট্যাপ এরিয়া পুরো সারিই থাকে (কি-র FrameLayout
        // পুরো উচ্চতায়, শুধু ধূসর পিলটা চিকন)।
        isSpacePill: Boolean = false,
        // v2.7.43 (7) — নিচের সারির বাটনের কনটেন্ট পিলের
        // নিচের লাইনে (bottom-align)।
        bottomAlignContent: Boolean = false,
        // শেষ প্যারামিটার — আগের positional কলগুলো না ভাঙতে।
    ): View {
        // v2.5.17 — Gboard-এর মতো overlap লেআউট: ছোট বিকল্প চিহ্ন
        // (৯sp, আগের সাইজই) কি-র উপরের ডান কোণে, আর মূল অক্ষর
        // (পূর্ণ সাইজ) কি-র মাঝখানে — একটার উপরে আরেকটা বসে,
        // তাই ছোট কি-তেও (বাংলা ০.৮/০.৬ স্কেল) লেখা আঁটে।
        // প্যাডিং/মার্জিন/আইকনের সাইজও আর ছোট করা হয় না।
        val key = FrameLayout(this).apply {
            // v2.7.42 (4) — স্পেসবারে bg কি-তে নয়, ভেতরের পিলে বসে
            // (নিচে spacePillView) — কি-র পটভূমি স্বচ্ছ থাকে।
            if (bg != null && !isSpacePill) background = bg else setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(0, rowHeightPx ?: dp(rowHeightDp), weight).apply {
                setMargins(dp(sideMarginDp), dp(keyVerticalMarginDp), dp(sideMarginDp), dp(keyVerticalMarginDp))
            }
            isClickable = true
            isFocusable = false
        }
        // v2.7.28 (৭) — চাপা কি-র shade: DOWN-এ কি-র রং
        // বদলায়; UP/CANCEL-এ সরে যায়। তিনটে টাচ-পথেই
        // (hold-repeat, glide, plain) একই হুক — কোনো কি বাদ
        // যায় না। long-press ফুটলে (alt পপআপ খুললে) shade
        // সরে যায় — পপআপের হাইলাইটই তখন ফিডব্যাক।
        // v2.7.29 (৩) — preview বাবল ডিলিট: shade-ই যথেষ্ট।
        val keyNormalBg: android.graphics.drawable.Drawable? = bg
        val keyHasPillBg = bg != null && keyColour != "white"
        val keyPressedBg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = keyCornerRadius()
            setColor(keyPressedColor(keyHasPillBg))
        }
        // v2.7.29 (৩) — বাবল নেই: চাপের ফিডব্যাক শুধু shade।
        // v2.7.42 (4) — স্পেসবারের চিকন পিল: bg-টা কি-র নয়, ভেতরের
        // পিল ভিউয়ের — চাপের shade-ও পিলেই বদলায় (কি-র পুরো উচ্চতায় নয়)।
        val spacePillView: View? = if (isSpacePill && bg != null) {
            View(this).apply {
                background = bg
                val keyH = rowHeightPx ?: dp(rowHeightDp)
                val pillH = (keyH * 0.65f).toInt()
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, pillH
                ).apply { gravity = Gravity.CENTER_VERTICAL }
            }
        } else null
        spacePillView?.let { key.addView(it) }

        fun setKeyPressedVisual(pressed: Boolean) {
            if (pressed) {
                if (spacePillView != null) spacePillView.background = keyPressedBg
                else key.background = keyPressedBg
                if (iconRes == R.drawable.ic_shift_outline) shiftKeyPressedVisual = true
            } else {
                if (spacePillView != null) {
                    if (keyNormalBg != null) spacePillView.background = keyNormalBg
                } else {
                    if (keyNormalBg != null) key.background = keyNormalBg
                    else key.setBackgroundColor(Color.TRANSPARENT)
                }
                if (iconRes == R.drawable.ic_shift_outline) shiftKeyPressedVisual = false
            }
        }
        // v2.5.18 — alt চিহ্ন হাইড: কি-তে অক্ষর ছাড়া আর কিছু
        // থাকে না (Gboard-এর মতো নিট অ্যান্ড ক্লিন)। `alt`
        // প্যারামিটার রাখা হয়েছে — long-press পপআপে ওই চিহ্নটাই
        // দেখায়, শুধু কি-র উপরে আর দেখায় না।
        val mainView: View = if (iconRes != null) {
            ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(textColorOverride ?: textColor())
                scaleType = ImageView.ScaleType.CENTER_INSIDE
            }
        } else {
            TextView(this).apply {
                text = label
                textSize = textSizeSp
                // v2.7.36 (2) — bold লেবেল (↺) মোটা দেখায়।
                if (bold) setTypeface(null, Typeface.BOLD)
                if (glyphSpacing != 0f) setLetterSpacing(glyphSpacing)
                setTextColor(textColorOverride ?: textColor())
                gravity = Gravity.CENTER
                // v2.5.19 — লেবেল কখনো দুই লাইনে ভাঙবে না (নম্বর
                // প্যাডের "ABC" এভাবে ভেঙে গিয়েছিল)।
                maxLines = 1
                setPadding(0, 0, 0, 0)
            }
        }
        // v2.7.43 (7) — নিচের সারির বাটন স্পেসবারের পিলের
        // নিচের লাইনে: পিলের নিচের কিনারা কি-র নিচের কিনারা
        // থেকে (keyH - pillH)/2 উপরে; কনটেন্টের নিচের কিনারা
        // সেই লাইনে বসবে (bottom-align)। স্পেসবারের লেবেল
        // (পিলের উপরে, মাঝখানে) বদলায় না।
        val keyHForAlign = rowHeightPx ?: dp(rowHeightDp)
        val pillBottomMarginPx = (keyHForAlign - (keyHForAlign * 0.65f).toInt()) / 2
        key.addView(
            mainView,
            if (iconRes != null) {
                FrameLayout.LayoutParams(dp(iconSizeDp), dp(iconSizeDp)).apply {
                    if (bottomAlignContent && !isSpacePill) {
                        gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                        bottomMargin = pillBottomMarginPx
                    } else {
                        gravity = Gravity.CENTER
                    }
                }
            } else if (bottomAlignContent && !isSpacePill) {
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    gravity = Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM
                    bottomMargin = pillBottomMarginPx
                }
            } else {
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                ).apply { gravity = Gravity.CENTER }
            }
        )
        // v2.7.17 — ছোট বিকল্প চিহ্ন (long-press-এর অক্ষর/চিহ্ন):
        // সেটিংসে চালু থাকলে কি-র উপরের ডান কোণে ৯sp-তে দেখায়
        // (v2.5.17-এর overlap লেআউট — মূল অক্ষর মাঝখানে, ছোট
        // চিহ্ন কোণে; কি-র সাইজ/ওজন বদলায় না); বন্ধ থাকলে
        // (ডিফল্ট) আগের মতোই কিছু দেখায় না।
        if (showKeyAlts && alt != null && iconRes == null) {
            val altView = TextView(this).apply {
                text = alt
                textSize = 9f
                setTextColor(altTextColor())
                gravity = Gravity.TOP or Gravity.END
                setPadding(dp(3), dp(2), dp(3), 0)
                maxLines = 1
            }
            key.addView(
                altView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }
        if (holdRepeat != null) {
            // v2.7.9 (১) — মাল্টি-টাচ: শুধু এই কি-তে নামা
            // pointer-ই ট্র্যাক করো (actionMasked + pointerId)।
            var holdPointerId = -1
            // v2.7.39 (2) — সোয়াইপ-ড্র্যাগের শুরু/শেষ ধাপের x।
            var holdDownX = 0f
            var deleteWordSwipeLastX = 0f
            key.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        holdPointerId = event.getPointerId(0)
                        holdDownX = event.getX(0)
                        deleteWordSwipeMode = false
                        noteTouchDown(holdPointerId)
                        startHoldRepeat(holdRepeat)
                        setKeyPressedVisual(true)
                        true
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        val idx = event.actionIndex
                        if (holdPointerId == -1 &&
                            event.getX(idx) in 0f..key.width.toFloat() &&
                            event.getY(idx) in 0f..key.height.toFloat()
                        ) {
                            holdPointerId = event.getPointerId(idx)
                            holdDownX = event.getX(idx)
                            deleteWordSwipeMode = false
                            noteTouchDown(holdPointerId)
                            startHoldRepeat(holdRepeat)
                            setKeyPressedVisual(true)
                        }
                        true
                    }
                    // v2.7.39 (2) — বামে সোয়াইপ: ২৪dp টানলে
                    // ওয়ার্ড মোড চালু (এক শব্দ মোছে); তারপর
                    // প্রতি আরও ২৪dp বামে আরেক শব্দ। বামে টেনে
                    // থেমে থাকলে hold-repeat-এর টিকগুলো শব্দ
                    // মুছতেই থাকে (ওয়ার্ড অটো-ডিলিট)। ডানে
                    // সরলে কিছু হয় না (অক্ষর মোডই থাকে)।
                    MotionEvent.ACTION_MOVE -> {
                        if (swipeWordDelete && holdPointerId != -1) {
                            val idx = event.findPointerIndex(holdPointerId)
                            if (idx >= 0) {
                                val x = event.getX(idx)
                                if (!deleteWordSwipeMode) {
                                    if (x <= holdDownX - dp(24)) {
                                        deleteWordSwipeMode = true
                                        deleteWordSwipeLastX = x
                                        deleteWordBeforeCursor()
                                    }
                                } else if (x <= deleteWordSwipeLastX - dp(24)) {
                                    deleteWordSwipeLastX = x
                                    deleteWordBeforeCursor()
                                }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (holdPointerId != -1) {
                            noteTouchUp(holdPointerId)
                            holdPointerId = -1
                        }
                        deleteWordSwipeMode = false
                        stopHoldRepeat()
                        setKeyPressedVisual(false)
                        true
                    }
                    MotionEvent.ACTION_POINTER_UP -> {
                        if (event.getPointerId(event.actionIndex) == holdPointerId) {
                            noteTouchUp(holdPointerId)
                            holdPointerId = -1
                            deleteWordSwipeMode = false
                            stopHoldRepeat()
                            setKeyPressedVisual(false)
                        }
                        true
                    }
                    else -> true
                }
            }
        } else if (onLongClick != null) {
            // v2.7.0 — glide-select (Gboard-style): একটাই টাচ
            // স্ট্রিমে ট্যাপ আর long-press দুটোই চলে। DOWN-এ
            // long-press টাইমার শুরু হয়; টাইমার ফোটার আগে আঙুল
            // তুললে = ট্যাপ (মূল কি টাইপ হয়)। টাইমার ফুটলে alt
            // পপআপ খোলে; আঙুল না তুলে উপরে/পাশে সরালে (MOVE)
            // যেই alt-এর উপরে আঙুল থাকে সেটা হাইলাইট হয়; আঙুল
            // তুললে (UP) হাইলাইট করা alt টাইপ হয় — v2.7.15
            // থেকে আঙুল কোনো alt-এর উপরে না থাকলেও নিকটতম
            // alt-ই হাইলাইট থাকে, তাই তুললেই সেটা বসে।
            // v2.7.6 — টাইমার ফোটার আগে আঙুল স্লপের
            // বাইরে সরলে শুধু long-press বাতিল হয়, ট্যাপ নয়
            // (দ্রুত টাইপিংয়ে আঙুল সরে গেলেও অক্ষর বসবে);
            // ট্যাপ বাতিল হয় শুধু আঙুল কি-র এলাকা থেকে অনেক
            // দূরে সরে গেলে (tapFarOutsideKey)।
            // v2.7.9 (১) — মাল্টি-টাচ: এই কি-র টাচটা কোন
            // pointer-এর, সেটা id দিয়ে ট্র্যাক করো (দ্বিতীয়
            // আঙুলের ACTION_POINTER_DOWN/UP আলাদা করে ধরো —
            // আগে সেগুলো else-এ পড়ে ট্যাপটাই হারিয়ে যেত);
            // rawX/rawY pointer-০-এর হয় বলে এই pointer-এর
            // স্থানাঙ্ক ভিউ-লোকাল x/y + স্ক্রিন-অবস্থান থেকে
            // হিসাব করো (glidePointerRaw)।
            val longClick = onLongClick
            var glideLpFired = false
            var glideLpCancelled = false
            var glideDownX = 0f
            var glideDownY = 0f
            var glidePointerId = -1
            val glideLpRunnable = Runnable {
                if (!glideLpCancelled) {
                    glideLpFired = true
                    // v2.7.28 (৭) — long-press ফুটলে shade/preview
                    // সরে যাও — alt পপআপই এখন ফিডব্যাক।
                    setKeyPressedVisual(false)
                    longClick(key)
                }
            }
            fun glidePointerRaw(event: MotionEvent, id: Int): Pair<Float, Float> {
                val idx = event.findPointerIndex(id)
                val loc = IntArray(2)
                key.getLocationOnScreen(loc)
                return if (idx >= 0) {
                    (loc[0] + event.getX(idx)) to (loc[1] + event.getY(idx))
                } else {
                    event.rawX to event.rawY
                }
            }
            fun glideStartDown(event: MotionEvent, id: Int) {
                glideLpFired = false
                glideLpCancelled = false
                glidePointerId = id
                val (rx, ry) = glidePointerRaw(event, id)
                glideDownX = rx
                glideDownY = ry
                noteTouchDown(id)
                setKeyPressedVisual(true)
                key.postDelayed(
                    glideLpRunnable,
                    ViewConfiguration.getLongPressTimeout().toLong()
                )
            }
            fun glideFinishUp(event: MotionEvent, id: Int) {
                key.removeCallbacks(glideLpRunnable)
                setKeyPressedVisual(false)
                val (rx, ry) = glidePointerRaw(event, id)
                if (glideLpFired) {
                    // v2.7.6 — পপআপ দেখিয়ে তারপর বসানো:
                    // একটাই alt থাকলে সেটাই বসে, একাধিক
                    // থাকলে হাইলাইট করা alt বসে।
                    if (altPopupAlts.size == 1) {
                        val only = altPopupAlts[0]
                        // v2.7.28 (৪) — একটাই alt হলেও slide-off
                        // ক্যানসেল: হাইলাইট -1 হলে কিছু বসবে না
                        // (highlight পড়ো dismiss-এর আগে — dismiss
                        // সেটা -1 করে দেয়)।
                        val hl = altPopupHighlighted
                        dismissAltPopup()
                        if (hl == 0) commitAlt(only)
                    } else {
                        commitHighlightedAltPopup()
                    }
                } else if (!tapFarOutsideKey(key, rx, ry)) {
                    onClick()
                }
                // v2.7.9 (১) — কমিটের পর তবে টাচ-দাগ মুছো:
                // কমিটের সময় pointer এখনো ডাউন ধরা থাকে বলে
                // rebuild স্থগিত থাকে (onCharKey-র সারি-বদল
                // pointer উঠলে তবে চলে)।
                noteTouchUp(id)
                glideLpFired = false
                glidePointerId = -1
            }
            key.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        glideStartDown(event, event.getPointerId(0))
                        true
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        val idx = event.actionIndex
                        // শুধু এই কি-র উপরে নামা আঙুলই ধরো।
                        if (glidePointerId == -1 &&
                            event.getX(idx) in 0f..key.width.toFloat() &&
                            event.getY(idx) in 0f..key.height.toFloat()
                        ) {
                            glideStartDown(event, event.getPointerId(idx))
                        }
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val id = glidePointerId
                        if (id != -1) {
                            val (rx, ry) = glidePointerRaw(event, id)
                            if (glideLpFired) {
                                highlightAltPopupAt(rx, ry)
                            } else if (!glideLpCancelled) {
                                val slop = ViewConfiguration.get(this).scaledTouchSlop
                                if (kotlin.math.abs(rx - glideDownX) > slop ||
                                    kotlin.math.abs(ry - glideDownY) > slop
                                ) {
                                    // v2.7.6 — স্লপের বাইরে সরলে শুধু
                                    // long-press বাতিল হয়; ট্যাপ
                                    // বাতিল হয় না (দ্রুত টাইপিং)।
                                    glideLpCancelled = true
                                    key.removeCallbacks(glideLpRunnable)
                                }
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (glidePointerId != -1) glideFinishUp(event, glidePointerId)
                        true
                    }
                    MotionEvent.ACTION_POINTER_UP -> {
                        val id = event.getPointerId(event.actionIndex)
                        if (id == glidePointerId) glideFinishUp(event, id)
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        key.removeCallbacks(glideLpRunnable)
                        setKeyPressedVisual(false)
                        if (glideLpFired) dismissAltPopup()
                        if (glidePointerId != -1) {
                            noteTouchUp(glidePointerId)
                            glidePointerId = -1
                        }
                        glideLpFired = false
                        true
                    }
                    else -> true
                }
            }
        } else {
            // v2.7.9 (১) — সাদা কি-তেও টাচ-লিসনার (OnClickListener
            // নয়): দ্রুত টাইপিংয়ে আঙুল একটু সরে গেলেও ট্যাপ
            // বসবে (tapFarOutsideKey-এর নিয়ম — অক্ষরের কি-র
            // মতোই), আর মাল্টি-টাচে দ্বিতীয় আঙুলও ধরা হবে।
            var plainPointerId = -1
            // v2.7.42 (1a) — DOWN-কমিট: অক্ষর DOWN-এই বসে
            // (Gboard-ধাঁচে), UP-এ আর কমিট নয় — ডাবল-কমিট
            // রোধে UP শুধু পরিষ্কার করে (shade off, pointer
            // ছাড়া, ব্লকড id সরানো)।
            fun plainFinishUp(event: MotionEvent, id: Int) {
                setKeyPressedVisual(false)
                noteTouchUp(id)
                plainPointerId = -1
                downCommitBlockedPointers.remove(id)
            }
            key.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        plainPointerId = event.getPointerId(0)
                        noteTouchDown(plainPointerId)
                        setKeyPressedVisual(true)
                        // v2.7.42 (1a) — DOWN-কমিট: noteTouchDown-এর
                        // পরে কমিট, যাতে requestRowsRefresh আঙুল
                        // ডাউন থাকতে স্থগিত থাকে (আগের মতোই)।
                        // add() true ফিরলেই (নতুন pointer) কমিট —
                        // স্লাইডে নতুন কি-তে DOWN এলে id আগেই
                        // ব্লকড থাকে, তাই কমিট হয় না।
                        if (downCommitBlockedPointers.add(plainPointerId)) {
                            key.performClick()
                            onClick()
                        }
                        true
                    }
                    MotionEvent.ACTION_POINTER_DOWN -> {
                        val idx = event.actionIndex
                        if (plainPointerId == -1 &&
                            event.getX(idx) in 0f..key.width.toFloat() &&
                            event.getY(idx) in 0f..key.height.toFloat()
                        ) {
                            plainPointerId = event.getPointerId(idx)
                            noteTouchDown(plainPointerId)
                            setKeyPressedVisual(true)
                            if (downCommitBlockedPointers.add(plainPointerId)) {
                                key.performClick()
                                onClick()
                            }
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (plainPointerId != -1) plainFinishUp(event, plainPointerId)
                        true
                    }
                    MotionEvent.ACTION_POINTER_UP -> {
                        val id = event.getPointerId(event.actionIndex)
                        if (id == plainPointerId) plainFinishUp(event, id)
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        setKeyPressedVisual(false)
                        if (plainPointerId != -1) {
                            // v2.7.42 (1a) — স্লাইড-CANCEL (সারি এখনো
                            // এই pointer ট্র্যাক করছে — gapTouchTargets-এ
                            // আছে) হলে id ব্লকডই থাকে, যাতে পরের
                            // স্লাইড-DOWN কমিট না করে; আসল ক্যানসেল
                            // (সারি ট্র্যাক করছে না) হলে ব্লক ছাড়ো।
                            if (gapTouchTargets[plainPointerId] == null) downCommitBlockedPointers.remove(plainPointerId)
                            noteTouchUp(plainPointerId)
                            plainPointerId = -1
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        return key
    }

    /** v2.7.9 (১) — টাচ-ট্র্যাকিং: pointer ডাউন হলে id
     *  জমা হয়, উঠলে/বাতিল হলে মুছে যায়। কোনো pointer ডাউন
     *  থাকা অবস্থায় rebuild (removeAllViews) চলবে না —
     *  স্থগিত রিফ্রেশ সব pointer উঠলে তবে চলবে (dispatch-এর
     *  মাঝখানে ভিউ নষ্ট হয় না — handler-এ post করে চালানো হয়)। */
    private fun noteTouchDown(pointerId: Int) {
        activeTouchPointers.add(pointerId)
    }

    private fun noteTouchUp(pointerId: Int) {
        activeTouchPointers.remove(pointerId)
        if (activeTouchPointers.isEmpty()) {
            voiceDotsHandler.post { runPendingRefreshes() }
        }
    }

    private fun runPendingRefreshes() {
        if (activeTouchPointers.isNotEmpty()) return
        if (pendingRowRefresh) {
            pendingRowRefresh = false
            refreshRowsInPlace()
        }
        if (pendingKarRowRefresh) {
            pendingKarRowRefresh = false
            refreshKarRowInPlace()
        }
        if (pendingKeyboardRefresh) {
            pendingKeyboardRefresh = false
            refreshKeyboardNow()
        }
    }

    /** v2.7.9 (১) — সারি নতুন করে বানানো স্থগিত করা যায়:
     *  pointer ডাউন থাকলে পরে করো (নইলে চলমান টাচের ভিউ
     *  নষ্ট হয়ে ট্যাপ হারায়); না থাকলে এখনই। */
    private fun requestRowsRefresh() {
        if (activeTouchPointers.isEmpty()) refreshRowsInPlace()
        else pendingRowRefresh = true
    }

    /** v2.7.42 (1b) — কার-রো বদলে শুধু ১ম সারি জায়গাতেই
     *  বদলাও — পুরো কীবোর্ড (৪০টা কি) নতুন করে বানিও না।
     *  কার-রো শুধু বাংলা non-shift লেআউটের ১ম সারি, তাই
     *  সেটাই একমাত্র সারি যা বদলায়। শর্ত না মিললে
     *  (বাংলা নয় / শিফট / সারি নেই) পুরো রিফ্রেশে ফিরে
     *  যাও (আগের আচরণ)। আঙুল ডাউন থাকলে স্থগিত
     *  (requestRowsRefresh-এর মতোই)। */
    private fun requestKarRowRefresh() {
        if (mode != Mode.BANGLA || shift) { requestRowsRefresh(); return }
        if (activeTouchPointers.isEmpty()) refreshKarRowInPlace()
        else pendingKarRowRefresh = true
    }

    private fun refreshKarRowInPlace() {
        val container = rowsContainerView as? LinearLayout ?: return
        if (container.childCount == 0) { requestRowsRefresh(); return }
        val oldRow = container.getChildAt(0) as? LinearLayout ?: run { requestRowsRefresh(); return }
        // ১ম সারির কি-গুলো রেজিস্ট্রি থেকে সরাও (নষ্ট ভিউয়ের
        // লেবেল বদলাবে না) — Char কি-গুলো letterKeyViews /
        // keyViewDefs-এ থাকে; KAR_CANCEL (Special) থাকে না।
        val oldKeys = (0 until oldRow.childCount).mapNotNull { oldRow.getChildAt(it) }
        for (kv in oldKeys) keyViewDefs.remove(kv)
        val oldLabels = oldKeys.mapNotNull { (it as? android.view.ViewGroup)?.getChildAt(0) as? TextView }.toSet()
        if (oldLabels.isNotEmpty()) letterKeyViews.removeAll { (labelView, _) -> labelView in oldLabels }
        container.removeViewAt(0)
        // ১ম সারি নতুন করে বানাও (addLetterRows-এর মতোই,
        // শুধু ১ম সারি — কার-রো থাকলে কার-রূপ, নইলে স্বরবর্ণ)।
        val row1Keys = if (karRowConsonant != null) karRowDefs(karRowConsonant!!)
            else GboardBanglaLayout.row1.map { UiKey.Char(it) }
        val banglaRowPx = banglaRowHeights().first
        addRow(container, row1Keys, 22f, rowHeightPx = banglaRowPx, hideAlts = true)
        // addRow শেষে যোগ করে — ০ নম্বর জায়গায় নিয়ে যাও।
        val newRow = container.getChildAt(container.childCount - 1)
        container.removeViewAt(container.childCount - 1)
        container.addView(newRow, 0)
        refreshShiftVisual()
    }

    /** v2.7.9 (১) — সারির ফাঁকায় (কি-র মার্জিনে) পড়া টাচ
     *  সবচেয়ে কাছের কি-তে পাঠানো (Gboard-ধাঁচে — কোনো dead
     *  zone নেই)। pointerId → টার্গেট কি-র ম্যাপ; আঙুল সরে
     *  গেলে MOVE-এ টার্গেট বদলায় (পুরনোটায় CANCEL, নতুনটায়
     *  DOWN); আঙুল তোলার সময় ম্যাপ করা কি-তেই UP যায়। */
    /** v2.7.10 (১) — প্রেডিক্টিভ কি-টার্গেট (Gboard/
     *  SwiftKey-ধাঁচে, রক্ষণশীল): চলতি ওয়ার্ডের শেষ ১–২ অক্ষর
     *  (prefix) দেখে পরের অক্ষরের সম্ভাবনা — ছোট bigram
     *  টেবিল (ইংরেজি + বাংলা আলাদা)। বুস্ট শুধু স্পষ্ট
     *  প্রেডিকশনে (সেরা প্রার্থী দ্বিতীয়জনের চেয়ে পরিষ্কারভাবে
     *  এগিয়ে — top ≥ 1.5×second আর top ≥ 4); সম্ভাবনা অস্পষ্ট
     *  হলে কোনো বুস্ট নয় — v2.7.9-এর জ্যামিতিক nearest-key
     *  নিয়মই চলে। বুস্ট capped (factor 0.7 — দূরত্ব সর্বোচ্চ
     *  ~১.৪ গুণ কমে), তাই পাশের কি-র মাঝখানে স্পষ্ট টাচ
     *  পড়লে সেই কি-ই জেতে। কি চোখে বদলায় না — শুধু অদৃশ্য
     *  টাচ-এরিয়া বাড়ে; শুধু চলতি ওয়ার্ডের ভেতরে প্রযোজ্য
     *  (স্পেস/শব্দের সীমানায় currentWord() খালি → বুস্ট নেই)।
     *  per-user টাইপিং-অভ্যাস শেখা এই ভার্সনে নেই (পরের ধাপ)। */
    private val predictiveBoostFactor = 0.7f
    private val bigramEn: Map<String, List<Pair<String, Int>>> = mapOf(
        "q" to listOf("u" to 10),
        "w" to listOf("h" to 8, "a" to 2, "e" to 2),
        "t" to listOf("h" to 9, "o" to 3, "a" to 3),
        "th" to listOf("h" to 9, "e" to 3, "a" to 3),
        "st" to listOf("o" to 7, "a" to 3, "e" to 3, "r" to 2),
        "an" to listOf("d" to 7, "t" to 3, "e" to 2),
        "in" to listOf("g" to 8, "t" to 3, "e" to 2),
        "ti" to listOf("o" to 7, "n" to 3, "e" to 3),
        "io" to listOf("n" to 8, "u" to 2),
        "al" to listOf("l" to 7, "s" to 2, "e" to 2),
        "ou" to listOf("t" to 7, "r" to 3, "s" to 2),
        "ow" to listOf("e" to 5, "n" to 2, "s" to 2),
        "ar" to listOf("e" to 8, "t" to 3, "a" to 2),
        "ch" to listOf("e" to 7, "a" to 3, "i" to 2),
        "sh" to listOf("e" to 7, "a" to 3, "i" to 2),
        "qu" to listOf("e" to 6, "i" to 3, "a" to 2),
        "he" to listOf("r" to 7, "n" to 3, "a" to 2),
        "ha" to listOf("v" to 7, "s" to 3, "t" to 2),
        "wa" to listOf("s" to 7, "t" to 3, "n" to 2),
        "wi" to listOf("t" to 7, "l" to 3, "n" to 2),
        "se" to listOf("n" to 7, "e" to 3, "r" to 2),
        "co" to listOf("m" to 7, "n" to 3, "u" to 2),
        "pr" to listOf("o" to 7, "e" to 3, "i" to 2),
        "tr" to listOf("y" to 6, "a" to 3, "e" to 2),
        "cl" to listOf("o" to 6, "e" to 3, "a" to 2),
        "br" to listOf("o" to 6, "e" to 3, "i" to 2),
        "gr" to listOf("o" to 6, "e" to 3, "a" to 2),
        "fr" to listOf("o" to 6, "e" to 3, "i" to 2),
        "sp" to listOf("e" to 6, "a" to 3, "o" to 2),
        "cr" to listOf("e" to 6, "o" to 3, "a" to 2),
        "sm" to listOf("a" to 6, "i" to 3, "o" to 2),
        "sw" to listOf("e" to 6, "i" to 3, "a" to 2),
        "tw" to listOf("o" to 6, "e" to 3, "i" to 2),
        "dr" to listOf("a" to 6, "e" to 3, "o" to 2),
        "gl" to listOf("o" to 6, "a" to 3, "e" to 2),
        "sn" to listOf("o" to 6, "a" to 3, "e" to 2),
        "sk" to listOf("i" to 6, "y" to 2, "e" to 2),
        "ng" to listOf("e" to 6, "s" to 2, "l" to 2),
        "es" to listOf("t" to 7, "s" to 3, "e" to 2),
        "is" to listOf("t" to 6, "h" to 2, "s" to 2),
        "ll" to listOf("y" to 6, "e" to 3, "o" to 2),
        "ss" to listOf("e" to 6, "i" to 2, "o" to 2),
        "oo" to listOf("k" to 6, "d" to 3, "n" to 2),
        "ai" to listOf("n" to 7, "r" to 3, "l" to 2),
        "ie" to listOf("v" to 6, "n" to 3, "s" to 2),
        "gh" to listOf("t" to 6, "e" to 2, "o" to 2),
        "ph" to listOf("o" to 6, "e" to 3, "a" to 2),
        "kn" to listOf("o" to 6, "e" to 3, "i" to 2),
        "wr" to listOf("i" to 6, "o" to 3, "a" to 2),
        "nt" to listOf("e" to 7, "o" to 3, "s" to 2),
        "nd" to listOf("e" to 7, "s" to 3, "o" to 2),
        "ve" to listOf("r" to 7, "d" to 3, "n" to 2),
        "pe" to listOf("r" to 7, "o" to 3, "n" to 2),
        "be" to listOf("t" to 7, "c" to 3, "n" to 2),
        "le" to listOf("t" to 7, "s" to 3, "r" to 2),
        "te" to listOf("r" to 7, "s" to 3, "n" to 2),
        "ne" to listOf("x" to 6, "s" to 3, "w" to 2),
        "we" to listOf("l" to 6, "r" to 3, "n" to 2),
        "ce" to listOf("n" to 6, "r" to 3, "s" to 2),
        "di" to listOf("f" to 6, "s" to 3, "n" to 2),
        "si" to listOf("n" to 6, "d" to 3, "t" to 2),
        "mi" to listOf("n" to 6, "s" to 3, "r" to 2),
        "li" to listOf("n" to 6, "s" to 3, "k" to 2),
        "ri" to listOf("n" to 6, "g" to 3, "s" to 2),
        "fi" to listOf("n" to 6, "r" to 3, "s" to 2),
        "pi" to listOf("n" to 6, "c" to 3, "e" to 2),
        "gi" to listOf("v" to 6, "n" to 3, "r" to 2),
        "ki" to listOf("n" to 6, "d" to 3, "s" to 2),
        "hi" to listOf("s" to 7, "m" to 3, "n" to 2),
        "ni" to listOf("n" to 6, "g" to 3, "t" to 2),
        "vi" to listOf("e" to 6, "s" to 3, "o" to 2),
        "on" to listOf("e" to 8, "t" to 3, "g" to 2),
        "or" to listOf("e" to 7, "d" to 3, "o" to 2),
        "at" to listOf("e" to 8, "t" to 3, "i" to 2),
        "re" to listOf("a" to 7, "s" to 3, "t" to 2),
        "en" to listOf("d" to 7, "t" to 3, "e" to 2)
    )
    private val bigramBn: Map<String, List<Pair<String, Int>>> = run {
        val m = mutableMapOf<String, List<Pair<String, Int>>>()
        // ব্যঞ্জনবর্ণের পর সবচেয়ে সম্ভাব্য আকার — 'া' (কা, বা, মা...)।
        for (c in "কখগঘচছজঝটঠডঢতথদধনপফবভমযরলশষসহড়য়") {
            m[c.toString()] = listOf("া" to 6, "ি" to 3, "ে" to 3, "ো" to 2)
        }
        m["া"] = listOf("ম" to 6, "ন" to 3, "র" to 3, "ল" to 3, "ক" to 2)
        m["ি"] = listOf("ম" to 6, "ন" to 3, "র" to 2, "ল" to 2, "ত" to 2)
        m["ে"] = listOf("ম" to 6, "ন" to 3, "র" to 2, "ল" to 2, "ত" to 2)
        m["ো"] = listOf("ন" to 6, "ম" to 3, "র" to 2, "ল" to 2, "ক" to 2)
        m["্"] = listOf("র" to 7, "ত" to 3, "ক" to 2, "য" to 2, "ল" to 2)
        m["অ"] = listOf("ন" to 6, "ম" to 3, "ক" to 2, "ত" to 2, "ব" to 2)
        m["আ"] = listOf("ম" to 7, "ক" to 3, "ন" to 3, "র" to 2, "ল" to 2, "প" to 2)
        m["এ"] = listOf("ক" to 6, "ম" to 3, "ন" to 2, "ট" to 2, "স" to 2, "ল" to 2)
        m["ও"] = listOf("ন" to 5, "ম" to 2, "র" to 2)
        m
    }

    private fun predictiveFactorFor(key: View): Float {
        val def = keyViewDefs[key] ?: return 1f
        return predictiveFactors[def.output.lowercase()] ?: 1f
    }

    private fun dictCurrentWord(): String {
        val field = dictActiveField() ?: return ""
        val text = field.text?.toString() ?: return ""
        val cursor = field.selectionStart.coerceAtLeast(0).coerceAtMost(text.length)
        val before = text.substring(0, cursor).takeLast(40)
        return before.split(' ', '\n', '\t', ',', '.', '।', '!', '?').lastOrNull() ?: ""
    }

    private fun refreshPredictiveFactors() {
        // ডিকশনারি Add মোডে অ্যাপের ফিল্ড নয়, Add-এর ঘরের
        // চলতি ওয়ার্ড দেখো (সেখানেই টাইপ হচ্ছে)।
        val word = if (mode == Mode.DICTIONARY && dictAddMode) dictCurrentWord() else currentWord()
        val lower = word.lowercase()
        if (lower.isEmpty()) {
            predictiveFactors = emptyMap()
            return
        }
        val table = if (mode == Mode.BANGLA ||
            (mode == Mode.DICTIONARY && dictAddLang == Mode.BANGLA)
        ) bigramBn else bigramEn
        // শেষ ২ অক্ষর আগে দেখো, না মিললে শেষ ১ অক্ষর।
        val candidates = table[lower.takeLast(2)] ?: table[lower.takeLast(1)] ?: run {
            predictiveFactors = emptyMap()
            return
        }
        val sorted = candidates.sortedByDescending { it.second }
        val top = sorted[0]
        val second = sorted.getOrNull(1)?.second ?: 0
        predictiveFactors =
            if (top.second >= 4 && top.second * 2 >= second * 3) {
                mapOf(top.first to predictiveBoostFactor)
            } else {
                emptyMap()
            }
    }

    private fun nearestKeyInRow(row: LinearLayout, x: Float, y: Float): View? {
        var best: View? = null
        var bestDist = Float.MAX_VALUE
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            val dx = when {
                x < child.left -> (child.left - x).toFloat()
                x > child.right -> (x - child.right).toFloat()
                else -> 0f
            }
            val dy = when {
                y < child.top -> (child.top - y).toFloat()
                y > child.bottom -> (y - child.bottom).toFloat()
                else -> 0f
            }
            val d = dx * dx + dy * dy
            // v2.7.10 (১) — প্রেডিক্টিভ বুস্ট: সম্ভাব্য পরের
            // অক্ষরের কি-র effective দূরত্ব ছোট (factor < 1) —
            // অদৃশ্য টাচ-এরিয়া বড়; কি-র ভেতরে স্পষ্ট টাচে d=0
            // বলে প্রেডিকশন কখনো স্পষ্ট টাচ চুরি করে না।
            val factor = predictiveFactorFor(child)
            val effD = d * factor * factor
            if (effD < bestDist) {
                bestDist = effD
                best = child
            }
        }
        return best
    }

    private fun dispatchGapEventToKey(key: View, event: MotionEvent, pointerId: Int, action: Int) {
        val idx = event.findPointerIndex(pointerId)
        if (idx < 0) return
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = pointerId })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            x = event.getX(idx) - key.left
            y = event.getY(idx) - key.top
            pressure = event.getPressure(idx)
            size = event.getSize(idx)
        })
        val ev = MotionEvent.obtain(
            event.downTime, event.eventTime, action, 1, props, coords,
            event.metaState, event.buttonState, event.xPrecision, event.yPrecision,
            event.deviceId, event.edgeFlags, event.source, event.flags
        )
        key.dispatchTouchEvent(ev)
        ev.recycle()
    }

    private fun onKeyRowTouch(row: LinearLayout, event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val id = event.getPointerId(idx)
                // v2.7.10 (১) — নতুন টাচে চলতি ওয়ার্ড দেখে
                // ফ্যাক্টর হিসাব করো (প্রতি কি-স্ট্রোকে একবার);
                // MOVE-এ একই ফ্যাক্টরই ব্যবহার হয়।
                refreshPredictiveFactors()
                val target = nearestKeyInRow(row, event.getX(idx), event.getY(idx)) ?: return true
                gapTouchTargets[id] = target
                noteTouchDown(id)
                dispatchGapEventToKey(target, event, id, MotionEvent.ACTION_DOWN)
            }
            MotionEvent.ACTION_MOVE -> {
                for ((id, oldTarget) in gapTouchTargets.toMap()) {
                    val idx = event.findPointerIndex(id)
                    if (idx < 0) continue
                    val target = nearestKeyInRow(row, event.getX(idx), event.getY(idx)) ?: oldTarget
                    if (target !== oldTarget) {
                        dispatchGapEventToKey(oldTarget, event, id, MotionEvent.ACTION_CANCEL)
                        gapTouchTargets[id] = target
                        dispatchGapEventToKey(target, event, id, MotionEvent.ACTION_DOWN)
                    } else {
                        dispatchGapEventToKey(target, event, id, MotionEvent.ACTION_MOVE)
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_CANCEL -> {
                val idx = event.actionIndex
                val id = event.getPointerId(idx)
                val target = gapTouchTargets.remove(id)
                if (target != null) {
                    dispatchGapEventToKey(
                        target, event, id,
                        if (event.actionMasked == MotionEvent.ACTION_CANCEL) MotionEvent.ACTION_CANCEL
                        else MotionEvent.ACTION_UP
                    )
                    noteTouchUp(id)
                }
            }
        }
        return true
    }

    /** v2.7.6 — ট্যাপ বাতিল হবে শুধু আঙুল কি-র এলাকা থেকে
     *  অনেক দূরে সরে গেলে (এক কি-র চওড়া/উঁচু পর্যন্ত সরে
     *  গেলেও ট্যাপ ধরা হবে, Gboard-ধাঁচে — দ্রুত টাইপিংয়ে
     *  H থেকে I-তে যাওয়ার সময় আঙুল সরে যায় বলে)। */
    private fun tapFarOutsideKey(key: View, rawX: Float, rawY: Float): Boolean {
        val loc = IntArray(2)
        key.getLocationOnScreen(loc)
        val w = key.width
        val h = key.height
        return rawX < loc[0] - w || rawX > loc[0] + 2 * w ||
            rawY < loc[1] - h || rawY > loc[1] + 2 * h
    }

    /** v2.7.19 (১) — অক্ষরের কীবোর্ডের স্পেসবার: subtype-এর
     *  হুবহু নাম — ইংরেজিতে "English (US)", বাংলায়
     *  "বাংলা (বাংলাদেশ)" (strings.xml-এ আগে থেকেই আছে:
     *  subtype_english / subtype_bangla)। v2.7.23 (১০) —
     *  এখন সব স্পেসবারেই পুরো নাম (চিহ্নের পেজ, ইমোজি,
     *  ফ্রেজ-সহ); সাইজ প্রতিটা স্পেসবারের সাথে ফিট করে
     *  (বাংলা হোম ৩f-এ ১২sp মাপা — আঁটে)। */
    private fun spaceLabelFull(): String {
        val langMode = if (mode == Mode.DICTIONARY && dictAddMode) dictAddLang
            else if (mode == Mode.BANGLA || mode == Mode.ENGLISH) mode else lastLangMode
        return if (langMode == Mode.BANGLA) getString(R.string.subtype_bangla)
            else getString(R.string.subtype_english)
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
    private fun addRow(root: LinearLayout, keys: List<UiKey>, textSizeSp: Float = 22f, heightScale: Float = 1f, tight: Boolean = false, rowHeightPx: Int? = null, hideAlts: Boolean = false, leftSpacerWeight: Float = 0f, rightSpacerWeight: Float = 0f, bottomAlign: Boolean = false) {
        // v2.5 — letter rows use the default size (26f), which now
        // follows the Settings font-size choice (Small 24 / Medium 26
        // / Large 28). The English number row uses the same default
        // (v2.7.0 — it used to pass a hardcoded 18f, so the digits
        // looked much smaller than the letters). Symbol rows pass
        // their own size.
        // v2.5.17 — লেখার সাইজ ছোট করা যাবে না (v2.5.16-এ এটাই
        // ভুল ছিল — বাংলায় অক্ষর ছোট দেখাত)। কি ছোট হলেও
        // অক্ষর ইংরেজির সমান বড় থাকবে, Gboard-এর মতো।
        val rowTextSize = if (textSizeSp == 22f) keyFontSizeSp else textSizeSp
        val rowKeyHeight = (keyHeightDp * heightScale).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        // v2.7.43 (2) — stagger (Gboard-ধাঁচে): সারির শুরুতে
        // ফাঁকা spacer — কি-গুলো আধা কি ডানে সরে, নিচের সারি
        // উপরের সারির বরাবর থাকে না (Q-র নিচে A নয়, P-র
        // নিচে L নয়)। স্পেসার নিজে কি নয় — টাচ রাউটিং
        // (onKeyRowTouch) কি-গুলোর হিসেবেই চলে।
        if (leftSpacerWeight > 0f) {
            row.addView(
                View(this),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, leftSpacerWeight)
            )
        }
        for (k in keys) {
            when (k) {
                is UiKey.Char -> {
                    val def = k.def
                    // v2.2 — Bangla mode shows BENGALI letters on the
                    // keys, like Gboard: the label is the Bengali
                    // character the key types (output / shiftOutput).
                    // English mode keeps the English letters.
                    // v2.5.18 — ইংরেজি অক্ষর বড় হাতের দেখায়
                    // (Q W E R T Y, Gboard-এর মতো) — শুধু দেখানো;
                    // টাইপের আউটপুট আগের মতোই ছোট হাতের
                    // (onCharKey def.output ব্যবহার করে)। বাংলা
                    // অক্ষরে কেস নেই, তাই বাংলা আগের মতোই।
                    // v2.7.7 (১) — নম্বর কি-তে Shift প্রযোজ্য
                    // নয় (লেবেলেও নয়): সবসময় 1-0 (বাংলায় ১-০)।
                    // (১৫) — শিফট বন্ধ থাকলে ইংরেজি অক্ষর ছোট
                    // হাতের দেখায়, চালু থাকলে বড় হাতের
                    // (Gboard-ধাঁচে); বাংলা শাখা আগের মতোই।
                    // v2.7.8 (৫) — হিসাবটা labelForKey()-এ (এক
                    // জায়গায়) — নতুন কি বানানো আর জায়গাতেই
                    // লেবেল বদলানো, দুটোতেই একই ফল।
                    val label = labelForKey(def)
                    // v2.3 — small secondary symbol in the key corner.
                    // The layout's own alt (long-press types it).
                    val alt = def.alt
                    // v2.5.18 — long-press-এ Gboard-এর মতো পপআপ:
                    // alt সরাসরি টাইপ হয় না, পপআপে বড় করে দেখায়।
                    // v2.7.5 — একটাই hidden alt থাকলে চেপে ধরলেই
                    // সেটা অটো বসে (পপআপ নয়, সোয়াইপ নয়); একাধিক
                    // alt থাকলে আগের মতো পপআপ + গ্লাইড-সিলেক্ট।
                    val longPress: ((View) -> Unit)? =
                        if (alt != null) {
                            { anchor -> handleAltLongPress(anchor, listOf(alt)) }
                        } else {
                            null
                        }
                    // v2.5.16 — সাদা কি: সাদা ব্যাকগ্রাউন্ড + গাঢ়
                    // লেখা; ডার্ক কি আগের মতোই flat/transparent।
                    val letterBg = if (keyColour == "white") letterKeyBg() else null
                    // v2.7.18 (২) — বাংলা কি-তে corner alt লেবেল
                    // কখনোই আঁকবে না (সুইচ ON থাকলেও না) — শুধু
                    // ইংরেজি কি-তে দেখায়। long-press পপআপ/
                    // auto-commit-এর alt ডাটা অপরিবর্তিত।
                    val keyView = makeKeyView(
                        label, if (hideAlts) null else alt, k.weight, rowTextSize, { onCharKey(def) }, longPress,
                        bg = letterBg, textColorOverride = keyTextColor(),
                        rowHeightDp = rowKeyHeight,
                        rowHeightPx = rowHeightPx,
                        sideMarginDp = if (tight) 1 else 2
                    )
                    // v2.7.8 (৫) — লেবেল-ভিউটা রেজিস্ট্রিতে রাখো,
                    // যাতে কেস বদলাতে ভিউ না বানিয়ে text বদলানো
                    // যায় (makeKeyView-এর child 0-ই লেবেল TextView)।
                    val labelView = (keyView as? android.view.ViewGroup)?.getChildAt(0) as? TextView
                    if (labelView != null) letterKeyViews.add(labelView to def)
                    keyViewDefs[keyView] = def
                    row.addView(keyView)
                }
                is UiKey.Special -> {
                    // v2.5.17 — ফাংশন কি-র লেখাও ছোট করা যাবে না।
                    // v2.7.3 — ব্যাকস্পেস (⌫) লেটার কি-র সমান:
                    // আগে 17f ছিল, অক্ষর keyFontSizeSp (26f) —
                    // তাই ব্যাকস্পেস ছোট দেখাত।
                    // v2.7.14 (৪) — কি-তে দেওয়া সাইজ থাকলে সেটাই।
                    val size = k.textSizeSp ?: when (k.type) {
                        SpecialKey.SPACE -> 13f
                        SpecialKey.DELETE -> keyFontSizeSp
                        else -> 17f
                    }
                    // v2.7.3 — Space/Enter-এর ধূসর পিল ব্যাকগ্রাউন্ড
                    // বাদ: রেক্ট্যাঙ্গুলার বক্স, ব্যাকগ্রাউন্ড
                    // ট্রান্সপারেন্ট (লেবেল/তীর আগের মতোই দেখাবে)।
                    // v2.7.8 (১) — Shift-ও সবসময় স্বচ্ছ থাকে
                    // (চালু থাকলেও ভরাট নয়)।
                    val pillBg: GradientDrawable? = when (k.type) {
                        // v2.7.5 — Space: সাদা বর্ডার তুলে হালকা ধূসর
                        // ভরাট — বর্ডার ছাড়াই এরিয়াটা বোঝা যায়।
                        SpecialKey.SPACE -> GradientDrawable().apply {
                            shape = GradientDrawable.RECTANGLE
                            // v2.7.6 — স্পেস বার কি-শেপ মানে:
                            // Rounded হলে অক্ষরের কি-র মতোই গোল।
                            cornerRadius = keyCornerRadius()
                            setColor(spaceFillColor())
                        }
                        // v2.7.8 (১) — Shift: কোনো বর্ডার নেই,
                        // ব্যাকগ্রাউন্ড সবসময় স্বচ্ছ; শুধু তীরের
                        // আইকন বদলায় (refreshShiftVisual)।
                        SpecialKey.SHIFT -> shiftKeyBackground(effectiveShift())
                        // v2.7.19 (৪) — সব কি-র বর্ডার তোলা হলো:
                        // Enter/?123-এর হেয়ারলাইন বর্ডার আর নেই —
                        // অন্য কি-র মতোই ট্রান্সপারেন্ট (else -> null)।
                        else -> null
                    }
                    val textOverride =
                        if (k.type == SpecialKey.ENTER) enterTextColor() else null
                    // v2.7.39 (2) — DELETE hold-repeat মোড-সচেতন:
                    // সোয়াইপ মোডে থাকলে টিকগুলো অক্ষরের বদলে
                    // পুরো শব্দ মোছে (বামে টেনে হোল্ড = ওয়ার্ড
                    // অটো-ডিলিট)।
                    val holdRepeat: (() -> Unit)? =
                        if (k.type == SpecialKey.DELETE) {
                            { if (deleteWordSwipeMode) deleteWordBeforeCursor() else onSpecialKey(SpecialKey.DELETE) }
                        } else {
                            null
                        }
                    // v2.5.16 — 🌐/😀 emoji নয়, ধূসর vector আইকন।
                    // v2.5.17 — Shift আর Enter-ও বড় তীর আইকনে।
                    val iconRes = when (k.type) {
                        SpecialKey.LANG -> R.drawable.ic_globe
                        SpecialKey.EMOJI -> R.drawable.ic_smiley
                        SpecialKey.SHIFT -> R.drawable.ic_shift_outline
                        SpecialKey.DELETE -> R.drawable.ic_backspace
                        SpecialKey.ENTER -> R.drawable.ic_enter
                        else -> null
                    }
                    // v2.5.17 — Shift/Enter-এর তীর বড় করে (২৮dp)।
                    // v2.7.6 — Shift-এর তীর আরও বড়/চওড়া (৩২dp):
                    // মুরাদ চান কি-টা চওড়া হোক, তীরের পেটের
                    // দিকটা স্পষ্ট দেখাক; Enter ২৮dp-ই থাকে।
                    // v2.7.46 (1)(3) — নিচের সারির গ্লোব/ইমোজি ২৪dp → ২৮dp
                    // (Enter-এর সমান, অক্ষরের ভার মেলে); ব্যাকস্পেস
                    // ৩২dp (Shift তীরের সমান — ⌫ লেখা নয়, ভেক্টর)।
                    val iconSizeDp = when (k.type) {
                        SpecialKey.SHIFT -> 32
                        SpecialKey.DELETE -> 32
                        SpecialKey.ENTER -> 28
                        SpecialKey.LANG -> 28
                        SpecialKey.EMOJI -> 28
                        else -> 24
                    }
                    // v2.5.16 — LANG কি হোল্ড করলে ইনপুট মেথড
                    // পিকার খোলে (অন্য কীবোর্ড বেছে নেওয়া যায়)।
                    val longPress: ((View) -> Unit)? =
                        if (k.type == SpecialKey.LANG) {
                            { _ -> showInputMethodPicker() }
                        } else if (k.type == SpecialKey.DOT) {
                            // v2.7.7 (৭) — ডট কি চেপে ধরলে ১৬টা
                            // চিহ্নের পপআপ (glide-select)।
                            { anchor -> showDotPopup(anchor) }
                        } else {
                            null
                        }
                    val keyView = makeKeyView(
                            k.label, null, k.weight, size,
                            { onSpecialKey(k.type) }, longPress,
                            pillBg, textOverride, holdRepeat,
                            iconRes, rowKeyHeight, iconSizeDp,
                            sideMarginDp = if (tight && k.type != SpecialKey.SPACE) 1 else 2,
                            rowHeightPx = rowHeightPx,
                            // v2.7.36 (2) — ↺ বোল্ড (অক্ষরের মতো মোটা)।
                            bold = k.type == SpecialKey.KAR_CANCEL,
                            swipeWordDelete = k.type == SpecialKey.DELETE,
                            // v2.7.42 (4) — সব লেআউটের স্পেসবার একই shared SPACE কোডে
                            // চিকন পিল হয় (বাংলা/ইংরেজি/চিহ্ন/ইমোজি/ফ্রেজ)।
                            isSpacePill = k.type == SpecialKey.SPACE,
                            // v2.7.43 (7) — নিচের সারির বাটন পিলের
                            // নিচের লাইনে (স্পেসবার নিজে নয়)।
                            bottomAlignContent = bottomAlign && k.type != SpecialKey.SPACE
                        )
                    if (k.type == SpecialKey.SHIFT) {
                        shiftKeyView = keyView
                        shiftIconView =
                            (keyView as? android.view.ViewGroup)?.getChildAt(0) as? ImageView
                    }
                    row.addView(keyView)
                }
            }
        }
        if (rightSpacerWeight > 0f) {
            row.addView(
                View(this),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, rightSpacerWeight)
            )
        }
        // v2.7.9 (১) — ফাঁকায় টাচ সবচেয়ে কাছের কি-তে যায়
        // (dead zone নেই) — onKeyRowTouch দেখো।
        row.setOnTouchListener { _, event -> onKeyRowTouch(row, event) }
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

    // ---------- v2.5.17 — টুলবার মেনু প্যানেল + ড্র্যাগ-ড্রপ ----------

    /** প্যানেলে দেখানোর জন্য প্রতিটি টুলবার ফিচারের বাংলা নাম। */
    private val toolbarItemLabels = mapOf(
        "mode" to "Mode",
        "grammar" to "Grammar",
        "tone" to "Tone",
        "askai" to "Ask AI",
        "rewrite" to "Rewrite",
        "clipboard" to "Clipboard",
        "paste" to "Paste",
        "copy" to "Copy",
        "cut" to "Cut",
        "undo" to "Undo",
        "redo" to "Redo",
        "selectall" to "Select All",
        "dictionary" to "Dictionary",
        "translate" to "Translate",
        "settings" to "Settings"
    )

    private fun toolbarItemType(item: String): SpecialKey? = when (item) {
        "mode" -> SpecialKey.MODE
        "grammar" -> SpecialKey.GRAMMAR
        "tone" -> SpecialKey.TONE
        "askai" -> SpecialKey.ASKAI
        "rewrite" -> SpecialKey.REWRITE
        "clipboard" -> SpecialKey.CLIPBOARD
        "paste" -> SpecialKey.PASTE
        "copy" -> SpecialKey.COPY
        "cut" -> SpecialKey.CUT
        "undo" -> SpecialKey.UNDO
        "redo" -> SpecialKey.REDO
        "selectall" -> SpecialKey.SELECT_ALL
        "dictionary" -> SpecialKey.DICTIONARY
        "translate" -> SpecialKey.TRANSLATE
        "settings" -> SpecialKey.SETTINGS
        else -> null
    }

    private fun toolbarItemIconRes(item: String): Int? = when (item) {
        "mode" -> R.drawable.ic_mode
        "tone" -> R.drawable.ic_tone
        "grammar" -> R.drawable.ic_grammar
        "askai" -> R.drawable.ic_askai
        "clipboard" -> R.drawable.ic_clipboard
        "paste" -> R.drawable.ic_paste
        "copy" -> R.drawable.ic_copy
        "cut" -> R.drawable.ic_cut
        "settings" -> R.drawable.ic_settings
        // v2.7.4 — Rewrite/Undo/Redo আগে টেক্সট গ্লিফ (↻/↩/↪)
        // ছিল — ছোট আর চিকন দেখাত; এখন মোটা vector আইকন।
        "rewrite" -> R.drawable.ic_rewrite
        "undo" -> R.drawable.ic_undo
        "redo" -> R.drawable.ic_redo
        "selectall" -> R.drawable.ic_select_all
        "dictionary" -> R.drawable.ic_dictionary
        "translate" -> R.drawable.ic_translate
        else -> null
    }

    // v2.7.4 — Rewrite/Undo/Redo আর গ্লিফ নয়, vector আইকন
    // (toolbarItemIconRes দেখো) — তাই এখান থেকে বাদ।
    // v2.7.32 (2) - Grammar/Ask AI-ও এখন vector আইকন (ic_grammar /
    // ic_askai) — গ্লিফ আর নেই, তাই এখানে কিছু থাকে না।
    private fun toolbarItemGlyph(item: String): String? = when (item) {
        else -> null
    }

    /** টুলবার আইটেমের আইকন ভিউ (vector বা monochrome গ্লিফ)। */
    private fun toolbarItemIconView(item: String): View {
        val iconRes = toolbarItemIconRes(item)
        return if (iconRes != null) {
            ImageView(this).apply {
                setImageResource(iconRes)
                setColorFilter(textColor())
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                layoutParams = LinearLayout.LayoutParams(dp(24), dp(24))
            }
        } else {
            TextView(this).apply {
                text = toolbarItemGlyph(item) ?: ""
                textSize = 18f
                setTextColor(textColor())
                gravity = Gravity.CENTER
            }
        }
    }

    /** ফিচার প্যানেল (v2.7.41 (2) — Gboard-ধাঁচে মিনিমাল):
     *  টুলবারে থাকা আইটেম আর নিচে দেখায় না — প্যানেলে শুধু
     *  টুলবারে নেই এমন টুলগুলোই থাকে ("More features")।
     *  একটা টুল যেকোনো এক জায়গাতেই দেখাবে — বারে অথবা
     *  প্যানেলে, দুই জায়গায় কখনো নয়। কার্ডে ট্যাপ করলে
     *  ফিচারটা চলে; long-press করে ড্র্যাগ করলে টুলবারে
     *  তোলা যায় (আর বারের টুল টেনে এনে ছাড়লে প্যানেলে
     *  চলে যায় — onPanelDrag দেখো)। */
    private fun buildToolbarPanel(): ScrollView {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor())
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val visible = toolbarOrder
        // v2.7.12 (৪) — লুকানো আইটেমের ক্রমও সেভ করা
        // (hiddenToolbarOrder) — প্যানেলে ড্র্যাগ করে
        // সাজানো যাবে, TOOLBAR_ITEMS-এর ডিফল্ট ক্রম নয়।
        val hidden = SettingsStore.hiddenToolbarOrder(this, visible)
        if (hidden.isNotEmpty()) {
            panel.addView(sectionHeader("More features"))
            panel.addView(featureGrid(hidden, "hidden"))
        }
        panel.setOnDragListener { v, event -> onPanelDrag(v, event) }
        // v2.7.37 (7) — ইনসারশন গাইড: প্যানেলের ওপরে ভাসমান
        // খাড়া দাগ (দাঁড়ির মতো) — FrameLayout-এ প্যানেলের
        // ওপরে বসে, প্যানেলের লেআউট নাড়ে না; শুরুতে লুকানো।
        val indicator = View(this).apply {
            setBackgroundColor(textColor())
            visibility = View.GONE
        }
        panelDragIndicatorView = indicator
        val panelFrame = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(
                panel,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
            )
            addView(indicator)
        }
        // v2.7.1 — প্যানেল কীবোর্ড এরিয়ার ভেতরেই খুলবে: নির্দিষ্ট
        // উচ্চতার ScrollView (অক্ষরের ৫ সারির সমান) — খুললে মোট
        // উচ্চতা বাড়ে না, তাই উইন্ডো উপরে (অ্যাপের কনটেন্টের
        // উপরে) ওঠে না; কনটেন্ট লম্বা হলে ভেতরে স্ক্রল হয়।
        return ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                // v2.7.42 (3) — প্যানেলের উচ্চতা সারি-এলাকার নির্দিষ্ট
                // উচ্চতার সমান (অক্ষরের কীবোর্ডের সমান)।
                rowsAreaHeightPx()
            )
            visibility = if (toolbarPanelOpen) View.VISIBLE else View.GONE
            addView(panelFrame)
        }
    }

    private fun sectionHeader(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(altTextColor())
        setPadding(dp(8), dp(6), dp(8), dp(2))
    }

    /** ৫ কলামের কার্ড-গ্রিড (সারি করে LinearLayout দিয়ে)।
     *  v2.7.36 (3) — ৪ → ৫ কলাম: 'More Features' (৮টা) হয়
     *  ৫+৩। v2.7.41 (2) — প্যানেলে এখন একটাই গ্রিড ("hidden")
     *  থাকে — "In toolbar" ভাগ তোলা হলো; section প্যারামিটার
     *  ড্র্যাগ-ড্রপের টার্গেট-হিসেবের জন্য রইল। */
    private fun featureGrid(items: List<String>, section: String): LinearLayout {
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = section
        }
        for (chunk in items.chunked(PANEL_GRID_COLUMNS)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (item in chunk) {
                row.addView(
                    featureCard(item),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(3), dp(3), dp(3), dp(3))
                    }
                )
            }
            // শেষ সারি ৫-এর কম হলে ফাঁকা জায়গা পূরণ (কার্ড সমান থাকে)।
            repeat(PANEL_GRID_COLUMNS - chunk.size) {
                row.addView(
                    View(this),
                    LinearLayout.LayoutParams(0, 0, 1f)
                )
            }
            grid.addView(row)
        }
        return grid
    }

    private fun featureCard(item: String): LinearLayout {
        val type = toolbarItemType(item)
        // v2.7.32 (5) — কার্ডের ধূসর ব্যাকগ্রাউন্ড নেই — ট্রান্সপারেন্ট;
        // শুধু আইকন + লেবেল থাকে।
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(10), dp(4), dp(10))
            // v2.7.34 (5) — চাপলে ধূসর ট্যাপ-ব্যাকগ্রাউন্ড (keyShape
            // অনুযায়ী রাউন্ড/স্কয়ার), টুলবার আইকনের মতোই।
            background = toolbarRippleBg()
        }
        card.addView(toolbarItemIconView(item))
        card.addView(TextView(this).apply {
            text = toolbarItemLabels[item] ?: item
            textSize = 12f
            setTextColor(textColor())
            gravity = Gravity.CENTER
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, dp(4), 0, 0)
        })
        card.setOnClickListener {
            // v2.7.35 (4) — ধূসর ফিডব্যাকটা দেখা যাক: প্যানেল
            // বন্ধ + অ্যাকশন ১২০ms দেরি (সাজেশন-ট্যাপ ফ্ল্যাশের
            // মতো) — নইলে ক্লিকের সাথেই প্যানেল বন্ধ হয়ে
            // ripple কাটা পড়ে, ধূসরটা চোখে পড়ে না। গার্ড:
            // এর মধ্যে প্যানেল বন্ধ হয়ে গেলে (আরেকটা কার্ড/
            // ব্যাক) অ্যাকশন আর চলবে না।
            voiceDotsHandler.postDelayed({
                if (!toolbarPanelOpen) return@postDelayed
                closeToolbarPanel()
                if (type != null) onSpecialKey(type)
            }, 120)
        }
        card.setOnLongClickListener {
            startToolbarDrag(card, item)
            true
        }
        return card
    }

    private fun toggleToolbarPanel() {
        toolbarPanelOpen = !toolbarPanelOpen
        // দুটো প্যানেল একসাথে কখনো খোলে না।
        if (toolbarPanelOpen) modePanelOpen = false
        refreshKeyboard()
    }

    private fun closeToolbarPanel() {
        toolbarPanelOpen = false
        toolbarPanelView?.visibility = View.GONE
        // v2.7.41 (1) — Mode মেনু প্যানেলটাও একই সাথে বন্ধ
        // (দুটো প্যানেল একই জায়গায় খোলে; যেকোনো টুল চাপলে
        // দুটোই বন্ধ হয় — onSpecialKey-এর শুরুতে এটা ডাকা হয়)।
        modePanelOpen = false
        modePanelView?.visibility = View.GONE
        rowsContainerView?.visibility = View.VISIBLE
        // v2.7.7 (১৩) — প্যানেল বন্ধ হলে মেনু বাটন আবার গ্রিড
        // (ভয়েস চালু থাকলে ✕ থাকে — আইকনটা refreshMenuButton
        // updateStripState-এর ভেতর থেকে ঠিক করে)।
        updateStripState()
    }

    /** v2.7.41 (1) — Mode মেনু প্যানেল: একটা Mode বাটন,
     *  চাপলে টুলবারের নিচে (অক্ষরের সারির জায়গায়, ফিচার
     *  প্যানেলের মতোই) এই মেনু খোলে — Original / Refine /
     *  Professional, তিনটা সারি। বর্তমান মোড বোল্ড + ডানে
     *  "✓" দিয়ে চেনা যায়। সারিতে ট্যাপ করলে সেই মোড
     *  SettingsStore.tone-এ সেভ হয়, প্যানেল বন্ধ হয়ে
     *  কীবোর্ডে ফেরে। মোড একটাই সেটিং — ভয়েস টাইপিং আর
     *  Tone বাটন দুটোই এটা মানে, তাই কীবোর্ড থেকে বদলালে
     *  দুটোরই মোড বদলাবে। */
    /** v2.7.42 (2) — Mode প্যানেল নতুন ডিজাইন: হেডার 'AI Writing
     *  Mode' (১৮sp বোল্ড, Clipboard/Dictionary হেডারের মতো — ১৩sp
     *  ধূসর sectionHeader নয়); নিচে তিন মোড একটাই সারিতে পাশাপাশি —
     *  প্রতিটার আগে রেডিও বাটন (গোল বৃত্ত, সিলেক্টেডটায় ভরা);
     *  ✓ উঠে গেছে (রেডিও-ই চিহ্ন)। মোডের নাম ১৪sp (এক লাইনে
     *  আঁটাতে — ৩২০dp ফোনেও ধরে: সবচেয়ে চওড়া কেস ~৩০৫dp)।
     *  প্যানেলের উচ্চতা v2.7.43 (5)-এ পুরো সারি-এলাকা
     *  (rowsAreaHeightPx — কমপ্যাক্ট dp(96) বাতিল): তিন
     *  মোড উপরে, নিচে ফাঁকা — কীবোর্ড কখনো ছোট হয় না।
     *  ট্যাপে selectMode (সেভ + বন্ধ) — আগের মতোই। */
    /** v2.7.46 (5) — মোডের বর্ণনা (হুবহু, ইংরেজিতে) — Mode প্যানেলে দেখায়। */
    private fun modeDescription(tone: String): String = when (tone) {
        "Original" -> "Original keeps your words exactly as you spoke them. Only punctuation is added and obvious typos are fixed. Nothing is rephrased."
        "Refine" -> "Refine turns your speech into fluent, natural writing. Fillers, false starts and repetitions are removed, and grammar and punctuation are fixed \u2014 your tone and meaning stay the same."
        "Professional" -> "Professional rewrites your words in a formal, professional tone. Your meaning and content stay exactly the same \u2014 only the style becomes formal."
        else -> ""
    }

    private fun buildModePanel(): ScrollView {
        val list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bgColor())
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        list.addView(TextView(this).apply {
            text = "AI Writing Mode"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor())
            setPadding(dp(8), dp(2), dp(8), dp(6))
        })
        val current = SettingsStore.tone(this)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        for (tone in SettingsStore.TONES) {
            val isCurrent = tone == current
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(6), dp(12), dp(6), dp(12))
                background = toolbarRippleBg()
            }
            cell.addView(ImageView(this).apply {
                setImageResource(if (isCurrent) R.drawable.ic_radio_on else R.drawable.ic_radio_off)
                setColorFilter(textColor())
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                layoutParams = LinearLayout.LayoutParams(dp(20), dp(20))
            })
            cell.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(4), 0)
            })
            cell.addView(TextView(this).apply {
                text = tone
                textSize = 14f
                setTypeface(null, if (isCurrent) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(textColor())
            })
            cell.setOnClickListener { selectMode(tone) }
            row.addView(cell)
        }
        list.addView(row)
        // v2.7.46 (5) — সিলেক্ট করা মোডের বর্ণনা (উপরের বড় বক্স)
        // + কোন মোড সিলেক্ট করা আছে (নিচের ছোট বক্স)। মোড বদলালে
        // selectMode-এর refreshKeyboard() প্যানেলটা আবার বানায়,
        // তাই বর্ণনা/সিলেক্টেড লেখা নিজে নিজে হালনাগাদ হয়।
        list.addView(TextView(this).apply {
            text = modeDescription(current)
            textSize = 14f
            setTextColor(textColor())
            setPadding(dp(8), dp(10), dp(8), dp(4))
        })
        list.addView(TextView(this).apply {
            text = "$current mode selected"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor())
            setPadding(dp(8), dp(4), dp(8), dp(4))
        })
        return ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                // v2.7.43 (5) — Mode প্যানেল পুরো সারি-এলাকার
                // উচ্চতায় (কমপ্যাক্ট dp(96) বাতিল): তিনটা
                // মেনু উপরে, নিচে ফাঁকা — কীবোর্ড কখনো ছোট
                // হয় না (সাইজ সব অবস্থায় একই)।
                rowsAreaHeightPx()
            )
            visibility = if (modePanelOpen) View.VISIBLE else View.GONE
            addView(list)
        }
    }

    private fun toggleModePanel() {
        modePanelOpen = !modePanelOpen
        // দুটো প্যানেল একসাথে কখনো খোলে না।
        if (modePanelOpen) toolbarPanelOpen = false
        refreshKeyboard()
    }

    private fun closeModePanel() {
        modePanelOpen = false
        modePanelView?.visibility = View.GONE
        rowsContainerView?.visibility = View.VISIBLE
        updateStripState()
    }

    /** Mode বাছা হলো: সেভ করো — প্যানেল খোলাই থাকে (v2.7.46 (5):
     *  অটো-ক্লোজ বন্ধ; বন্ধ হয় শুধু Mode বাটন/Back-এ)। রেডিও +
     *  বর্ণনা + সিলেক্টেড লেখা refreshKeyboard()-এ হালনাগাদ হয়। */
    private fun selectMode(tone: String) {
        if (tone !in SettingsStore.TONES) return
        SettingsStore.prefs(this).edit().putString("tone", tone).apply()
        refreshKeyboard()
    }

    /** টুলবার আইটেমের ড্র্যাগ শুরু (long-press থেকে)। */
    // v2.7.38 (2) — ভাসমান বাদ: ছায়া কার্ডের ধূসর
    // প্রেস-ব্যাকগ্রাউন্ড সহ মুভ করে (মুরাদ, ৪ ডিসেম্বর
    // ১২:১৭) — লিফট/ছোট করা নয়, টাচ-পয়েন্ট ছায়ার
    // মাঝখানে; ধূসর দেখেই বোঝা যাবে কোন বাটন মুভ হচ্ছে।
    private fun startToolbarDrag(view: View, itemKey: String): Boolean {
        val data = ClipData.newPlainText("toolbar-item", itemKey)
        return view.startDragAndDrop(data, GreyDragShadowBuilder(view), null, 0)
    }

    /** v2.7.38 (2) — ধূসর ড্র্যাগ-ছায়া: ছায়া কার্ডের
     *  আসল মাপে (১.০×), টাচ-পয়েন্ট মাঝখানে — ভাসমান
     *  নয়। প্রথমে toolbarRippleBg-এর ধূসর (রং +
     *  keyShape-এর cornerRadius) আঁকা হয়, তারপর কার্ডটা
     *  তার উপরে — চাপলে বাটনের নিচে যে ধূসর আসে, সেই
     *  ধূসর সহই বাটনটা মুভ করে। ইনসারশন গাইড (দাঁড়ির
     *  দাগ) আগের মতোই onPanelDrag-এ থাকে। */
    private inner class GreyDragShadowBuilder(view: View) : View.DragShadowBuilder(view) {
        override fun onProvideShadowMetrics(size: Point, touch: Point) {
            val v = this.view ?: return
            size.set(v.width, v.height)
            touch.set(v.width / 2, v.height / 2)
        }
        override fun onDrawShadow(canvas: Canvas) {
            val v = this.view ?: return
            val grey = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = if (keyShape == "square") 0f else dp(10).toFloat()
                setColor(if (darkTheme) Color.argb(0x66, 0x9A, 0xA0, 0xA6) else Color.argb(0x55, 0x5F, 0x63, 0x68))
            }
            grey.setBounds(0, 0, v.width, v.height)
            grey.draw(canvas)
            v.draw(canvas)
        }
    }

    /** টুলবারের উপরে ড্রপ: প্যানেল থেকে টানা আইটেম বারে যোগ হয়
     *  (ছাড়ার জায়গা অনুযায়ী ক্রমে), আর বারের আইটেম টেনে
     *  এনে ছাড়লে সেটা ওই জায়গায় সরে যায়। */
    private fun onToolbarDrag(event: android.view.DragEvent, xOffset: Float = 0f): Boolean {
        val toolbar = toolbarView ?: return false
        when (event.action) {
            android.view.DragEvent.ACTION_DRAG_STARTED -> {
                if (event.clipDescription?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) == true) {
                    toolbar.setBackgroundColor(specialBg())
                    return true
                }
                return false
            }
            android.view.DragEvent.ACTION_DRAG_ENTERED -> {
                toolbar.setBackgroundColor(specialBg())
                return true
            }
            android.view.DragEvent.ACTION_DRAG_EXITED -> {
                toolbar.setBackgroundColor(bgColor())
                return true
            }
            android.view.DragEvent.ACTION_DROP -> {
                toolbar.setBackgroundColor(bgColor())
                val itemKey = event.clipData?.getItemAt(0)?.text?.toString() ?: return true
                if (itemKey !in SettingsStore.TOOLBAR_ITEMS) return true
                // ছাড়ার x থেকে বারের কোন জায়গায় বসবে বের করো:
                // v2.7.7 — টুলবারের children এখন [মেনু][আইটেম…]
                // [মাঝের কন্টেইনার][মাইক], তাই পুরনো index-গণনা
                // (1 until childCount-1) আর চলে না — শুধু আসল
                // আইটেম ভিউগুলোর x দেখে বসাও (xOffset = ড্র্যাগ
                // লিসনার যে ভিউতে লাগানো তার x; মাঝের
                // কন্টেইনার থেকে এলে তার x যোগ হয়)।
                val dropX = event.x + xOffset
                var insertAt = toolbarOrder.size
                for ((idx, child) in toolbarButtonViews.values.withIndex()) {
                    if (dropX < child.x + child.width / 2f) {
                        insertAt = idx
                        break
                    }
                }
                // v2.7.13 (৬) — টুলবারে সর্বোচ্চ ৫টা টুল: প্যানেল
                // থেকে নতুন আইটেম (আগে ছিল না) যোগ হবে না —
                // টোস্ট দেখাবে; ভেতরে রিঅর্ডার (আগে থেকে থাকা
                // আইটেম) বাধা পাবে না।
                // v2.7.40 (2) — সর্বোচ্চ এখন ৬টা।
                if (itemKey !in toolbarOrder && toolbarOrder.size >= SettingsStore.MAX_VISIBLE_TOOLBAR_ITEMS) {
                    toast("Max 6 tools allowed")
                    return true
                }
                val newOrder = toolbarOrder.toMutableList()
                newOrder.remove(itemKey)
                newOrder.add(insertAt.coerceIn(0, newOrder.size), itemKey)
                toolbarOrder = newOrder
                SettingsStore.saveToolbarOrder(this, newOrder)
                // v2.7.6 — ড্রপের পর প্যানেল খোলাই থাকবে (বন্ধ
                // হবে না) — মুরাদ যত খুশি বাটন অ্যারেঞ্জ করবেন;
                // বন্ধ হবে শুধু মেনু বাটনে দ্বিতীয়বার ক্লিক করলে।
                // toolbarPanelOpen সত্যি থাকে বলে refreshKeyboard()
                // প্যানেল খোলা রেখেই নতুন অর্ডারে ভিউ বানায়।
                refreshKeyboard()
                return true
            }
            android.view.DragEvent.ACTION_DRAG_ENDED -> {
                toolbar.setBackgroundColor(bgColor())
                return true
            }
            else -> return false
        }
    }

    /** v2.7.12 (৪) — প্যানেলের উপরে ড্রপ (v2.7.41 (2) — এখন
     *  একটাই ভাগ, "More features"): টুলবারের আইটেম টেনে এনে
     *  ছাড়লে সেটা টুলবার থেকে সরে প্যানেলে যায়; প্যানেলের
     *  ভেতরে ছাড়লে শুধু প্যানেলের ক্রম বদলায় (সেভ হয়)।
     *  টুলবারে তোলা যায় শুধু বারের উপরে ড্রপ করে
     *  (onToolbarDrag)। ড্রপের জায়গা থেকে কোন অবস্থান
     *  (panelDropTarget) বের করা হয়।
     *  v2.7.37 (7) — টানার সময় ইনসারশন গাইড (দাঁড়ির মতো
     *  খাড়া দাগ) দেখায় — ACTION_DRAG_LOCATION-এ
     *  panelDropTarget-এর হিসাবেই জায়গা বের করে, তাই দাগ
     *  আর আসল ড্রপ একই জায়গায় থাকে। */
    private fun onPanelDrag(panelView: View, event: android.view.DragEvent): Boolean {
        when (event.action) {
            android.view.DragEvent.ACTION_DRAG_STARTED -> {
                panelDragLastTarget = null
                return event.clipDescription?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) == true
            }
            android.view.DragEvent.ACTION_DRAG_LOCATION -> {
                // v2.7.37 (7) — আঙুলের সাথে সাথে ইনসারশন
                // গাইড সরাও — panelDropTarget-এর হিসাবেই,
                // তাই দাগের জায়গা = ড্রপের জায়গা। একই
                // টার্গেটে বারবার লেআউট করো না।
                val target = panelDropTarget(panelView, event.x, event.y)
                if (target == null) {
                    hidePanelDragIndicator()
                } else if (target != panelDragLastTarget) {
                    panelDragLastTarget = target
                    showPanelDragIndicator(panelView, target)
                }
                return true
            }
            android.view.DragEvent.ACTION_DRAG_EXITED -> {
                hidePanelDragIndicator()
                return true
            }
            android.view.DragEvent.ACTION_DRAG_ENDED -> {
                hidePanelDragIndicator()
                return true
            }
            android.view.DragEvent.ACTION_DROP -> {
                hidePanelDragIndicator()
                val itemKey = event.clipData?.getItemAt(0)?.text?.toString() ?: return true
                if (itemKey !in SettingsStore.TOOLBAR_ITEMS) return true
                val target = panelDropTarget(panelView, event.x, event.y)
                if (target == null) {
                    // জায়গা বের করা না গেলে আগের আচরণ:
                    // টুলবারের আইটেম হলে শুধু সরিয়ে দাও।
                    if (itemKey in toolbarOrder) {
                        val newOrder = toolbarOrder.toMutableList()
                        newOrder.remove(itemKey)
                        toolbarOrder = newOrder
                        SettingsStore.saveToolbarOrder(this, newOrder)
                        refreshKeyboard()
                    }
                    return true
                }
                // v2.7.41 (2) — প্যানেলে এখন একটাই ভাগ
                // ("hidden"): টুলবারের আইটেম টেনে এনে ছাড়লে
                // সেটা টুলবার থেকে সরে প্যানেলে যায়; প্যানেলের
                // ভেতরে ছাড়লে শুধু প্যানেলের ক্রম বদলায়।
                // v2.7.37 (7) — forward-ড্র্যাগের এক-ঘর ভুল ঠিক
                // করো (panelDropFinalIndex দেখো): remove()-এর
                // পর তালিকা এক ঘর ছোট হয়।
                val finalIndex = panelDropFinalIndex(target, itemKey)
                val hidden = SettingsStore.hiddenToolbarOrder(this, toolbarOrder).toMutableList()
                hidden.remove(itemKey)
                hidden.add(finalIndex.coerceIn(0, hidden.size), itemKey)
                SettingsStore.saveHiddenToolbarOrder(this, hidden)
                if (itemKey in toolbarOrder) {
                    val newOrder = toolbarOrder.toMutableList()
                    newOrder.remove(itemKey)
                    toolbarOrder = newOrder
                    SettingsStore.saveToolbarOrder(this, newOrder)
                }
                // v2.7.6 — ড্রপের পর প্যানেল খোলাই থাকবে (১ নম্বর দেখো)।
                refreshKeyboard()
                return true
            }
            else -> return false
        }
    }

    /** v2.7.37 (7) — ড্রপের আসল ইনসারশন ইনডেক্স: rawIndex
     *  হলো পয়েন্টার-জায়গার সীমানা (টানা আইটেমসহ তালিকায়
     *  গণনা); টানা আইটেমটা একই ভাগে থাকলে আর সীমানার আগে
     *  থাকলে remove()-এর পর তালিকা এক ঘর ছোট হয় — তাই
     *  final = raw - 1। ইন্ডিকেটর raw সীমানায় দেখায়,
     *  আইটেম final জায়গায় বসে — দুটো একই সীমানা।
     *  (আগে forward-ড্র্যাগে আইটেম দেখানো জায়গার এক ঘর
     *  পরে বসত।) v2.7.41 (2) — প্যানেলে এখন একটাই ভাগ
     *  ("hidden"), তাই section প্যারামিটার আর নেই। */
    private fun panelDropFinalIndex(rawIndex: Int, itemKey: String): Int {
        val list = SettingsStore.hiddenToolbarOrder(this, toolbarOrder)
        val cur = list.indexOf(itemKey)
        return if (cur >= 0 && cur < rawIndex) rawIndex - 1 else rawIndex
    }

    /** v2.7.37 (7) — ইনসারশন গাইডের জায়গা: (x, y, height)
     *  — প্যানেল-কোঅর্ডিনেটে (FrameLayout-এ প্যানেল 0,0-তে
     *  থাকে বলে একই)। rawIndex-এর সীমানায় খাড়া দাগ:
     *  শুরুতে, দুই কার্ডের মাঝে, বা একদম শেষে। খালি ভাগে
     *  (size 0) বা মাপ না হলে null — দাগ দেখানো যায় না। */
    private fun panelIndicatorPosition(panelView: View, rawIndex: Int): Triple<Int, Int, Int>? {
        val panel = panelView as? ViewGroup ?: return null
        var grid: ViewGroup? = null
        for (i in 0 until panel.childCount) {
            val child = panel.getChildAt(i)
            if ((child.tag as? String) == "hidden") { grid = child as? ViewGroup; break }
        }
        val g = grid ?: return null
        val size = SettingsStore.hiddenToolbarOrder(this, toolbarOrder).size
        if (size == 0 || g.childCount == 0) return null
        val cols = PANEL_GRID_COLUMNS
        var row = rawIndex / cols
        var col = rawIndex % cols
        if (rawIndex >= size && col == 0) { row -= 1; col = cols }
        if (row < 0) { row = 0; col = 0 }
        if (row >= g.childCount) { row = g.childCount - 1; col = cols }
        val rowView = g.getChildAt(row) ?: return null
        if (rowView.width <= 0) return null
        val x = g.left + col * (rowView.width / cols)
        val y = g.top + rowView.top
        return Triple(x, y, rowView.height)
    }

    /** v2.7.37 (7) — ইনসারশন গাইড দেখাও (৩dp চওড়া,
     *  textColor() — কালো/সাদা দুই ব্যাকগ্রাউন্ডেই চোখে
     *  পড়ে); লুকানো = GONE + টার্গেট রিসেট। */
    private fun showPanelDragIndicator(panelView: View, rawIndex: Int) {
        val pos = panelIndicatorPosition(panelView, rawIndex) ?: return
        val (x, y, h) = pos
        val v = panelDragIndicatorView ?: return
        v.layoutParams = FrameLayout.LayoutParams(dp(3), h).apply {
            leftMargin = x - dp(1)
            topMargin = y
        }
        v.visibility = View.VISIBLE
    }
    private fun hidePanelDragIndicator() {
        panelDragIndicatorView?.visibility = View.GONE
        panelDragLastTarget = null
    }

    /** v2.7.12 (৪) — প্যানেলের ড্রপ-জায়গা থেকে কোন অবস্থানে
     *  (index) বসবে বের করো। v2.7.41 (2) — প্যানেলে এখন একটাই
     *  ভাগ ("hidden"), তাই section আর ফেরে না — শুধু index।
     *  grid-এর সারি/কলাম থেকে হিসাব (৫ কলামের গ্রিড,
     *  v2.7.37 (7) — v2.7.36-এর ৫ কলামে panelDropTarget
     *  ৪ কলামেই আটকে ছিল — এটাই ঠিক করা হলো) —
     *  হেডার/খালি জায়গায় পড়লে ভাগের শেষে বসে। */
    private fun panelDropTarget(panelView: View, x: Float, y: Float): Int? {
        val panel = panelView as? ViewGroup ?: return null
        var targetGrid: ViewGroup? = null
        for (i in 0 until panel.childCount) {
            val child = panel.getChildAt(i)
            if ((child.tag as? String) != "hidden") continue
            if (y >= child.top && y <= child.bottom) {
                targetGrid = child as ViewGroup
                break
            }
            if (y > child.bottom) {
                targetGrid = child as ViewGroup
            }
        }
        val grid = targetGrid ?: return null
        val size = SettingsStore.hiddenToolbarOrder(this, toolbarOrder).size
        val gy = y - grid.top
        val gx = x - grid.left
        var rowIndex = -1
        for (r in 0 until grid.childCount) {
            val row = grid.getChildAt(r)
            if (gy >= row.top && gy <= row.bottom) {
                rowIndex = r
                break
            }
        }
        if (rowIndex < 0) {
            // grid-এর নিচে পড়লে ভাগের শেষে।
            return size
        }
        val row = grid.getChildAt(rowIndex)
        val col = if (row.width > 0) ((gx / row.width.toFloat()) * PANEL_GRID_COLUMNS).toInt().coerceIn(0, PANEL_GRID_COLUMNS - 1) else 0
        return (rowIndex * PANEL_GRID_COLUMNS + col).coerceIn(0, size)
    }

    // ---------- v2.5.17 — নিচের ন্যাভিগেশন বার কীবোর্ডের রঙে ----------

    /** IME উইন্ডোর ন্যাভিগেশন বার (⌄ চিহ্নের জায়গা) কীবোর্ডের
     *  ব্যাকগ্রাউন্ডের রঙে মেলানো — Gboard-এর মতো। নাহলে সেটা
     *  কালো থেকে যায়, ডার্ক ধূসর কীবোর্ডের নিচে আলাদা দেখায়।
     *  থিম বদলালে buildView() আবার চললে এটাও আবার সেট হয়।
     *  (InputMethodService.getWindow() একটি Dialog দেয়, তাই
     *  আসল Window পেতে window.window পথে যেতে হয়।) */
    private fun applyWindowColors() {
        val w = window?.window ?: return
        w.navigationBarColor = bgColor()
        // লাইট থিমে ন্যাভ বারের আইকন/⌄ যাতে দেখা যায়।
        WindowInsetsControllerCompat(w, w.decorView).isAppearanceLightNavigationBars = !darkTheme
    }

    /** v2.7.42 (1b) — বাংলা সারির উচ্চতা (addLetterRows-এর
     *  হিসাব, এক জায়গায়): ৫ অক্ষরের সারি + নিচের সারি =
     *  ইংরেজির মোট উচ্চতা (পিক্সেলে হুবহু)। ফেরে (১ম সারির
     *  কি-উচ্চতা, নিচের সারির কি-উচ্চতা) — ভাগশেষ নিচের সারিতে। */
    /** v2.7.42 (3) — সারি-এলাকার নির্দিষ্ট উচ্চতা (সব লেআউটের
     *  মান): স্ট্রিপ (৩২dp) বাদে কীবোর্ডের বাকি অংশ — অক্ষরের
     *  মোট সারি-উচ্চতা। নম্বর-সারি ON হলে ৫ সারি, OFF হলে ৪ সারি —
     *  সেটিং বদলালে সব লেআউট একসাথে বদলায়। */
    private fun rowsAreaHeightPx(): Int {
        val rows = if (showNumberRow) 5 else 4
        return rows * (dp(keyHeightDp) + 2 * dp(keyVerticalMarginDp))
    }

    private fun banglaRowHeights(): Pair<Int, Int> {
        val marginPx = dp(keyVerticalMarginDp)
        val englishRowPx = dp(keyHeightDp) + 2 * marginPx
        val englishRows = if (showNumberRow) 5 else 4
        val englishTotalPx = englishRows * englishRowPx
        val banglaKeyPx = englishTotalPx - dp(keyHeightDp) - 12 * marginPx
        return (banglaKeyPx / 5) to (dp(keyHeightDp) + banglaKeyPx % 5)
    }

    private fun addLetterRows(root: LinearLayout) {
        val isBangla = mode == Mode.BANGLA
        if (isBangla) {
            // v2.3 — Gboard direct Bengali layout: the alphabet in
            // order, exactly like Murad's Gboard screenshot. (v2.5.15 —
            // Bijoy layout deleted; this is the only Bangla layout.)
            // v2.5.17 — Gboard-এর মতো বাংলা মূল লেয়ারে নম্বরের
            // সারি নেই: ৫ সারি অক্ষর (row1-4 + row5)। নম্বর
            // পাওয়া যাবে ?১২৩ সিম্বল লেয়ারে আর কি-র উপরের
            // ছোট বিকল্প চিহ্ন long-press করে। showNumberRow
            // এখন শুধু ইংরেজি লেআউটে প্রযোজ্য।
            // v2.7.2 — বাংলা/ইংরেজি মোট উচ্চতা হুবহু সমান
            // (পিক্সেলে হিসাব): আগে banglaScale (৪/৫ বা ৩/৫)
            // শুধু কি-র উচ্চতা স্কেল করত; প্রতি সারির ৩dp+৩dp
            // মার্জিন স্কেল হতো না — বাংলায় ৬ সারি, ইংরেজিতে
            // ৫ সারি বলে এক সারির মার্জিন (+৬dp) বেশি জমত, আর
            // (K×০.৮).toInt()-এর truncation-ও প্রতি সারিতে
            // ~১dp হারাত — তাই বাংলা ২–৬dp লম্বা হতো (নম্বর
            // সারি অফ থাকলে ৬–১২dp)। এখন ইংরেজির মোট উচ্চতা
            // থেকে হিসাব: নিচের সারি পূর্ণ keyHeightDp রাখা হয়,
            // বাকিটা ৫ অক্ষরের সারিতে ভাগ হয়; ভাগশেষ (০–৪px)
            // নিচের সারিতে যোগ হয়, তাই মোট উচ্চতা পিক্সেলে
            // হুবহু মেলে। লেখার সাইজে হাত দেওয়া হয় না।
            val (banglaRowPx, banglaBottomPx) = banglaRowHeights()
            if (shift) {
                // Shift layer: vowel signs, hasanta/conjuncts, numerals.
                addRow(root, GboardBanglaLayout.shiftRow1.map { UiKey.Char(it) }, 22f, rowHeightPx = banglaRowPx, hideAlts = true)
                addRow(root, GboardBanglaLayout.shiftRow2.map { UiKey.Char(it) }, 22f, rowHeightPx = banglaRowPx, hideAlts = true, leftSpacerWeight = 0.5f, rightSpacerWeight = 0.5f)
                addRow(root, GboardBanglaLayout.shiftRow3.map { UiKey.Char(it) }, 22f, rowHeightPx = banglaRowPx, hideAlts = true, leftSpacerWeight = 0.5f, rightSpacerWeight = 0.5f)
                addRow(root, GboardBanglaLayout.shiftRow4.map { UiKey.Char(it) }, 22f, rowHeightPx = banglaRowPx, hideAlts = true, leftSpacerWeight = 0.5f, rightSpacerWeight = 0.5f)
                addRow(
                    root,
                    listOf(UiKey.Special(SpecialKey.SHIFT, "⇪", 1.5f)) +
                        GboardBanglaLayout.shiftRow5.map { UiKey.Char(it) } +
                        listOf(UiKey.Special(SpecialKey.DELETE, "⌫", 1.8f)),
                    22f, rowHeightPx = banglaRowPx, hideAlts = true
                )
            } else {
                // v2.7.18 (৫) — কার-রো: ব্যঞ্জন টাইপের পর
                // উপরের সারি সেই ব্যঞ্জনের কার-রূপ হয়
                // ([ব্যঞ্জন, কা, কি, কী, কু, কূ, কে, কৈ, কো, কৌ])।
                val row1Keys = if (karRowConsonant != null) {
                    karRowDefs(karRowConsonant!!)
                } else {
                    GboardBanglaLayout.row1.map { UiKey.Char(it) }
                }
                addRow(root, row1Keys, 22f, rowHeightPx = banglaRowPx, hideAlts = true)
                addRow(root, GboardBanglaLayout.row2.map { UiKey.Char(it) }, 22f, rowHeightPx = banglaRowPx, hideAlts = true, leftSpacerWeight = 0.5f, rightSpacerWeight = 0.5f)
                addRow(root, GboardBanglaLayout.row3.map { UiKey.Char(it) }, 22f, rowHeightPx = banglaRowPx, hideAlts = true, leftSpacerWeight = 0.5f, rightSpacerWeight = 0.5f)
                addRow(root, GboardBanglaLayout.row4.map { UiKey.Char(it) }, 22f, rowHeightPx = banglaRowPx, hideAlts = true, leftSpacerWeight = 0.5f, rightSpacerWeight = 0.5f)
                addRow(
                    root,
                    listOf(UiKey.Special(SpecialKey.SHIFT, "⇧", 1.5f)) +
                        GboardBanglaLayout.row5.map { UiKey.Char(it) } +
                        listOf(UiKey.Special(SpecialKey.DELETE, "⌫", 1.8f)),
                    22f, rowHeightPx = banglaRowPx, hideAlts = true
                )
            }
            addBottomRow(root, isBangla = true, bottomRowHeightPx = banglaBottomPx)
            return
        }
        // English — unchanged row structure.
        val numbers = EnglishLayout.numberRow
        val r1 = EnglishLayout.row1
        val r2 = EnglishLayout.row2
        val r3 = EnglishLayout.row3

        // v2.7.0 — নম্বর সারির সংখ্যা (১–০) অক্ষরের কি-র চেয়ে
        // অনেক ছোটো দেখাত: এই সারিটা হার্ডকোড 18f পাঠাত, আর
        // অক্ষরের সারিগুলো ডিফল্ট 22f → keyFontSizeSp (Medium-এ
        // 26sp) পায়। এখন নম্বর সারিও ডিফল্ট সাইজেই বসে — একই
        // ফন্ট (keyFontSizeSp) আর একই উচ্চতা (keyHeightDp,
        // heightScale 1f) — দেখতে অক্ষরের সারির মতোই লাগে।
        // বাংলা লেআউটে নম্বর সারি নেই (হাত দেওয়া হয়নি); নম্বর
        // প্যাডের (?১২৩) ফন্ট নিয়ম (v2.6.2) আলাদা — ওটাও অক্ষত।
        if (showNumberRow) addRow(root, numbers.map { UiKey.Char(it) })
        addRow(root, r1.map { UiKey.Char(it) })
        // v2.7.43 (2) — A সারি আধা কি ভেতরে (Gboard-ধাঁচে)।
        addRow(root, r2.map { UiKey.Char(it) }, leftSpacerWeight = 0.5f, rightSpacerWeight = 0.5f)
        addRow(
            root,
            listOf(UiKey.Special(SpecialKey.SHIFT, if (shift) "⇪" else "⇧", 1.5f)) +
                r3.map { UiKey.Char(it) } +
                listOf(UiKey.Special(SpecialKey.DELETE, "⌫", 1.8f))
        )
        addBottomRow(root, isBangla)
    }

    /**
     * Bottom row, Gboard-style: ?123, globe (language switch), emoji,
     * Space pill (language name), '.', blue Enter pill. The mic is NOT
     * here any more — in v2.3 it sits at the top-right of the toolbar.
     */
    private fun addBottomRow(root: LinearLayout, isBangla: Boolean, bottomRowHeightPx: Int? = null) {
        // v2.5.19 — স্পেস বার বড়: ?১২৩/গ্লোব/ইমোজি চাপানো,
        // ডট/Enter-ও কাছাকাছি — স্পেস ৩f থেকে ৪f।
        // v2.7.18 (৫) — বাংলা letter লেআউটের বটম রো-তে
        // কার-বাতিল বাটন ("✕", ১.০f): স্পেস ৪f → ৩f, মোট
        // ৯.৪f অপরিবর্তিত। ইংরেজি বটম রো অপরিবর্তিত।
        val bottomKeys = if (isBangla) {
            listOf(
                UiKey.Special(SpecialKey.SYMBOLS, "?১২৩", 1.2f, textSizeSp = keyFontSizeSp - 6f),
                UiKey.Special(SpecialKey.LANG, "", 1.0f),
                UiKey.Special(SpecialKey.EMOJI, "", 1.0f),
                UiKey.Special(SpecialKey.SPACE, spaceLabelFull(), 3f, textSizeSp = 12f),
                // v2.7.36 (2) — ↺ অক্ষরের কি-র সমান সাইজ
                // (keyFontSizeSp, 26sp) + বোল্ড — আগে 17f পেত,
                // চিকন আর ছোট দেখাত (⌫-এর v2.7.3 ফিক্সের মতো)।
                UiKey.Special(SpecialKey.KAR_CANCEL, "↺", 1.0f, textSizeSp = keyFontSizeSp),
                UiKey.Special(SpecialKey.DOT, "।", 0.9f, textSizeSp = keyFontSizeSp),
                UiKey.Special(SpecialKey.ENTER, "⏎", 1.3f)
            )
        } else {
            listOf(
                UiKey.Special(SpecialKey.SYMBOLS, "?123", 1.2f, textSizeSp = keyFontSizeSp - 6f),
                UiKey.Special(SpecialKey.LANG, "", 1.0f),
                UiKey.Special(SpecialKey.EMOJI, "", 1.0f),
                UiKey.Special(SpecialKey.SPACE, spaceLabelFull(), 4f, textSizeSp = 12f),
                UiKey.Special(SpecialKey.DOT, ".", 0.9f, textSizeSp = keyFontSizeSp),
                UiKey.Special(SpecialKey.ENTER, "⏎", 1.3f)
            )
        }
        addRow(root, bottomKeys, tight = false, rowHeightPx = bottomRowHeightPx, bottomAlign = true)
    }

    /** v2.5.17 — নম্বর মোড Gboard-এর মতো: পেজ ০ = নম্বর প্যাড
     *  (মাঝে ৩×৩ বড় নম্বর, বামে + − *, ডানে % ⏎ ⌫, নিচে
     *  / ABC , !?# ০ = . Enter), পেজ ১ = বাকি চিহ্ন।
     *  ভাষা অনুযায়ী নম্বর: বাংলায় ১২৩, ইংরেজিতে 123। */
    private fun addSymbolRows(root: LinearLayout) {
        // v2.7.12 (২) — ডিকশনারি Add মোডে চিহ্নের কীবোর্ড
        // Add-এর ভাষায় (dictAddLang) খুলবে, অ্যাপের ভাষায় নয়।
        val isBangla = if (mode == Mode.DICTIONARY && dictAddMode) dictAddLang == Mode.BANGLA else lastLangMode == Mode.BANGLA
        if (symbolsPage == 1) {
            // চিহ্নের পেজ: বাকি চিহ্নগুলো, আগের সারিগুলোই।
            // v2.7.42 (3) — চিহ্নের পেজের ৪ সারি + নিচের সারি =
            // সারি-এলাকার নির্দিষ্ট উচ্চতা (বাংলা-ধাঁচে স্কেল):
            // নম্বর-সারি ON হলে আগের মতোই (প্রতি সারি
            // keyHeightDp), OFF হলে ৪ সারি ছোট হয় — ভাগশেষ
            // নিচের সারিতে।
            val symbolKeyPx = rowsAreaHeightPx() - dp(keyHeightDp) - 10 * dp(keyVerticalMarginDp)
            val symbolRowPx = symbolKeyPx / 4
            val symbolBottomPx = dp(keyHeightDp) + symbolKeyPx % 4
            addRow(root, SymbolsLayout.row1.map { UiKey.Char(it) }, rowHeightPx = symbolRowPx)
            addRow(root, SymbolsLayout.row2.map { UiKey.Char(it) }, rowHeightPx = symbolRowPx)
            addRow(root, SymbolsLayout.row3.map { UiKey.Char(it) }, rowHeightPx = symbolRowPx)
            // v2.7.15 (১) — row ৪-এর শেষ সেলে ⌫ (Layouts.kt-র
            // row4-এ এখন ৯টা চিহ্ন; € তোলা) — UiKey.Special
            // DELETE বলে addRow-ই একে অক্ষরের ব্যাকস্পেসের
            // মতো বানায় (keyFontSizeSp সাইজ, হোল্ডে একটানা
            // ডিলিট, সিলেকশন একবারে মোছে); সেল অন্য চিহ্নের
            // সমান ১/১০ চওড়া।
            addRow(root, SymbolsLayout.row4.map { UiKey.Char(it) } +
                UiKey.Special(SpecialKey.DELETE, "⌫", 1.0f), rowHeightPx = symbolRowPx)
            addRow(
                root,
                listOf(
                    // v2.7.16 (১/৩) — ABC ২২sp (keyFontSizeSp -
                    // ৪f: ২০ ছোট, ২৪ বড় — মাঝামাঝি, ১২৩-এর
                    // হুবহু সমান দেখায়); স্পেস ৫f → ৪f, তার
                    // আর Enter-এর মাঝে ডট ('.') ১.০f — ট্যাপে
                    // '.' বসে, লং-প্রেসে ডট পপআপ (addRow-এর
                    // DOT হ্যান্ডলিং থেকেই আসে); মোট ৮.৫f-ই থাকে।
                    // v2.7.20 (2) — Bangla mode: "বাং", English: "ABC" (label only).
                    UiKey.Special(SpecialKey.ABC, if (isBangla) "বাং" else "ABC", 1.2f, textSizeSp = keyFontSizeSp - 4f),
                    UiKey.Special(SpecialKey.SYMBOLS_PAGE, if (isBangla) "১২৩" else "123", 1.0f, textSizeSp = keyFontSizeSp - 2f),
                    UiKey.Special(SpecialKey.SPACE, spaceLabelFull(), 4f, textSizeSp = 12f),
                    UiKey.Special(SpecialKey.DOT, ".", 1.0f, textSizeSp = keyFontSizeSp - 2f),
                    UiKey.Special(SpecialKey.ENTER, "⏎", 1.3f)
                ),
                tight = true, rowHeightPx = symbolBottomPx, bottomAlign = true
            )
            return
        }
        // নম্বর প্যাড।
        // v2.5.19 — প্যাড টল: ৪ সারি x padH = ৫ সারি x keyHeightDp,
        // যাতে মোট উচ্চতা অক্ষরের কীবোর্ডের সমান হয়।
        // v2.7.42 (3) — প্যাডের উচ্চতা সারি-এলাকার নির্দিষ্ট উচ্চতা
        // থেকে: ৪ সারি × (padH + ৬dp মার্জিন) = rowsArea — ভাগশেষ
        // নিচের সারিতে (আগে padH = keyHeightDp×৫/৪ ছিল — নম্বর-
        // সারি ON-এ ৬dp কম, OFF-এ ৪৪dp বেশি হতো)।
        val rowsAreaDp = (if (showNumberRow) 5 else 4) * (keyHeightDp + 2 * keyVerticalMarginDp)
        val padH = (rowsAreaDp - 4 * 2 * keyVerticalMarginDp) / 4
        val padBottomH = padH + (rowsAreaDp - 4 * 2 * keyVerticalMarginDp) % 4
        // v2.6.2 — প্যাডের ফন্ট দুই সাইজে: এক অক্ষরের কি
        // (নম্বর, +, %, /, ×, –, =, ., ,) একটু বড়
        // (keyFontSizeSp + 2f); একাধিক অক্ষরের কি ("ABC",
        // "?123") একটু ছোটো (keyFontSizeSp - 2f) — বড়
        // সাইজে "?123" কি-তে আঁটে না (ক্লিপ হয়ে "?" দেখাত),
        // ছোটো করলে পুরো দেখায়। উচ্চতা padH আগের মতোই
        // (keyHeightDp × 5/4) — অক্ষরের কীবোর্ডের মোট
        // উচ্চতার সমান থাকে, তাই কমানো হয়নি।
        val padSingleSp = keyFontSizeSp + 2f
        val padMultiSp = keyFontSizeSp - 2f
        val d = if (isBangla) {
            listOf("১", "২", "৩", "৪", "৫", "৬", "৭", "৮", "৯", "০")
        } else {
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
        }
        // v2.6.1 — কি-গুলো রেফারেন্স (Gboard-ধাঁচের) স্যাম্পল
        // অনুযায়ী মুভ করা (থিম আমাদেরটাই): উপরের ব্লক: বাম কলাম
        // (+ % /), মাঝে ৩×৩ নম্বর, ডান কলাম (× – ⌫)।
        val pad = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val leftCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (op in listOf("+", "%", "/")) {
            leftCol.addView(makePadKey(op, padSingleSp, rowHeightDp = padH, onClick = { onCharKey(KeyDef(op, op)) }))
        }
        pad.addView(
            leftCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.8f)
        )
        val midCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        for (r in 0 until 3) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (c in 0 until 3) {
                val ch = d[r * 3 + c]
                row.addView(
                    makeKeyView(ch, null, 1f, padSingleSp, { onCharKey(KeyDef(ch, ch)) }, rowHeightDp = padH)
                )
            }
            midCol.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        pad.addView(
            midCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 3.6f)
        )
        val rightCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        rightCol.addView(makePadKey("×", padSingleSp, rowHeightDp = padH, onClick = { onCharKey(KeyDef("×", "×")) }))
        rightCol.addView(
            makePadKey("–", padSingleSp, rowHeightDp = padH,
                onClick = { onCharKey(KeyDef("-", "-")) })
        )
        rightCol.addView(
            makePadKey("⌫", padSingleSp, holdRepeat = { onSpecialKey(SpecialKey.DELETE) }, rowHeightDp = padH,
                onClick = { onSpecialKey(SpecialKey.DELETE) })
        )
        pad.addView(
            rightCol,
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f)
        )
        root.addView(pad)
        // v2.6.2 — নিচের সারি: একটাই পূর্ণ-চওড়া সারি (ABC , ?123 ০ = .
        // ENTER) — আগের "/" কি-টা বাদ, "!?" এখন "?123" (অ্যাকশন একই —
        // SYMBOLS_PAGE টগল)। ওজন মোট 5.7f (প্যাডের মোট প্রস্থের সমান)।
        // "0"-র অ্যালাইনমেন্ট (v2.6.1-এর ভুল শুধরে): উপরের ব্লকে বাম
        // কলাম 0.8f + মাঝের ৩×৩ 3.6f (এক কলাম 1.2f) + ডান কলাম
        // 1.3f — মাঝের নম্বর কলামের (২–৫–৮) স্প্যান [2.0, 3.2],
        // কেন্দ্র 2.6f (৪৫.৬%, ৫০% নয়)। তাই নিচের সারিতে "0"-র
        // বামে (ABC + "," + "?123") = 0.8 + 1.2 = 2.0f, "0" =
        // 1.2f, ডানে ("=" + "." + ENTER) = 1.2 + 1.3 = 2.5f —
        // "0"-র স্প্যান [2.0, 3.2] মাঝের কলামের স্প্যানের হুবহু সমান।
        // ফন্ট: লেবেল ১ অক্ষরের হলে padSingleSp, একাধিক অক্ষরের
        // হলে padMultiSp। থিম আমাদেরটাই: ট্রান্সপারেন্ট Enter, padH উচ্চতা।
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        val bottomKeys: List<Triple<String, Float, () -> Unit>> = listOf(
            // v2.7.13 (৫) — ABC/?123 সরু (০.৮৫f → ০.৭f);
            // ছাড়া জায়গা ","-কে (০.৩f → ০.৬f) — বাম গ্রুপ
            // মোট ২.০f-ই থাকে, তাই "0" ২-৫-৮-এর নিচে মাঝখানেই
            // থাকে (v2.6.2-এর ফিক্স অক্ষত)।
            // v2.7.20 (2) — Bangla mode: "বাং", English: "ABC" (label only).
            Triple(if (isBangla) "বাং" else "ABC", 0.7f, { onSpecialKey(SpecialKey.ABC) }),
            Triple(",", 0.6f, { onCharKey(KeyDef(",", ",")) }),
            // v2.7.14 (৫) — প্যাডের "?123" (০.৭f সেলে ক্লিপ হয়ে
            // "?" দেখাত) বদলে ".:?" — দেখলেই বোঝা যাবে চিহ্নের
            // লেআউট খোলে; শুধু প্যাডেই, হোমের ?123 অপরিবর্তিত।
            Triple(".:?", 0.7f, { onSpecialKey(SpecialKey.SYMBOLS_PAGE) }),
            Triple(d[9], 1.2f, { onCharKey(KeyDef(d[9], d[9])) }),
            Triple("=", 0.7f, { onCharKey(KeyDef("=", "=")) }),
            Triple(".", 0.5f, { onCharKey(KeyDef(".", ".")) })
        )
        for ((label, w, action) in bottomKeys) {
            bottom.addView(
                // v2.7.19 (৪) — প্যাডের ".:?"-এর বর্ডার তোলা
                // হলো (v2.7.11-এর টাইট বর্ডার আর নেই)।
                makeKeyView(label, null, 1f, if (label.length > 1) padMultiSp else padSingleSp, action,
                    // v2.7.19 (৪) — ".:?"-এর টাইট বর্ডার তোলা হলো।
                    // v2.7.15 (৪) — ".:?"-এর অক্ষরগুলোর মাঝে
                    // একটু ফাঁক (0.1em) — চাপানো দেখাত; সেল
                    // ০.৭f, লেবেল আর বর্ডার আগের মতোই।
                    glyphSpacing = if (label == ".:?") 0.1f else 0f),
                LinearLayout.LayoutParams(0, dp(padBottomH), w).apply {
                    setMargins(dp(2), dp(keyVerticalMarginDp), dp(2), dp(keyVerticalMarginDp))
                }
            )
        }
        // v2.7.5 — প্যাডের Enter-ও ধূসর পিল নয়: ট্রান্সপারেন্ট
        // রেক্ট্যাঙ্গুলার বক্স। v2.7.19 (৪) — বর্ডার তোলা হলো
        // (v2.7.11-এর টাইট বর্ডার আর নেই)।
        bottom.addView(
            makeKeyView("⏎", null, 1f, keyFontSizeSp, { onSpecialKey(SpecialKey.ENTER) },
                null, null, enterTextColor(), null, R.drawable.ic_enter, padBottomH, 28),
            LinearLayout.LayoutParams(0, dp(padBottomH), 1.3f).apply {
                setMargins(dp(2), dp(keyVerticalMarginDp), dp(2), dp(keyVerticalMarginDp))
            }
        )
        root.addView(bottom)
    }

    /** নম্বর প্যাডের সরু কলামের কি: উল্লম্ব কলামে বসে, তাই
     *  প্রস্থ MATCH_PARENT, উচ্চতা কি-র উচ্চতাই। */
    private fun makePadKey(
        label: String,
        textSizeSp: Float,
        onLongClick: ((View) -> Unit)? = null,
        bg: GradientDrawable? = null,
        textColorOverride: Int? = null,
        holdRepeat: (() -> Unit)? = null,
        iconRes: Int? = null,
        iconSizeDp: Int = 24,
        rowHeightDp: Int = keyHeightDp,
        onClick: () -> Unit
    ): View {
        val v = makeKeyView(
            label, null, 1f, textSizeSp, onClick, onLongClick,
            bg, textColorOverride, holdRepeat, iconRes, rowHeightDp, iconSizeDp
        )
        v.layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(rowHeightDp)
        ).apply {
            setMargins(dp(2), dp(keyVerticalMarginDp), dp(2), dp(keyVerticalMarginDp))
        }
        return v
    }

    private fun addEmojiRows(root: LinearLayout) {
        // v2.7.42 (3) — ইমোজি গ্রিড নির্দিষ্ট উচ্চতার ScrollView-এ:
        // ৬ সারি ইমোজি + নিচের সারি = ৭ সারি হতো (অক্ষরের চেয়ে
        // ~১০০dp লম্বা) — এখন গ্রিড স্ক্রল হয়, নিচের সারি স্থির,
        // মোট উচ্চতা অক্ষরের সমান।
        val rowPx = dp(keyHeightDp) + 2 * dp(keyVerticalMarginDp)
        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (chunk in EmojiList.emojis.chunked(8)) {
            addRow(grid, chunk.map { UiKey.Char(KeyDef(it, it)) })
        }
        val gridScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                // v2.7.46 (4) — ইমোজি মোডে টুলবার/স্ট্রিপ (৩২dp) নেই,
                // তাই গ্রিড ৩২dp লম্বা: মোট উচ্চতা অক্ষরের কীবোর্ডের
                // সমান (৩২+২৩০+১২dp) — কীবোর্ড আর নিচে নামে না।
                rowsAreaHeightPx() - rowPx + dp(32)
            )
            addView(grid)
        }
        root.addView(gridScroll)
        addRow(
            root,
            listOf(
                UiKey.Special(SpecialKey.ABC, "ABC", 1.5f),
                UiKey.Special(SpecialKey.LANG, if (lastLangMode == Mode.BANGLA) "EN" else "BN", 1.2f),
                UiKey.Special(SpecialKey.SPACE, spaceLabelFull(), 2.5f, textSizeSp = 12f),
                UiKey.Special(SpecialKey.ENTER, "⏎", 1.5f),
                // v2.5.18 — নিচের সারির একদম ডানে DELETE বাটন
                // (অক্ষরের সারির ব্যাকস্পেসের মতোই দেখতে ও কাজ
                // করে — ট্যাপে একটা মোছে, চেপে ধরলে একটানা মোছে,
                // সিলেকশন থাকলে একসাথে মোছে)। SPACE-এর weight
                // কমিয়ে জায়গা করা হয়েছে, সারি ভাঙবে না।
                UiKey.Special(SpecialKey.DELETE, "⌫", 1.5f)
            ),
            bottomAlign = true
        )
    }

    /**
     * v2.7.0 — Gboard-style clipboard panel: header ("Clipboard"
     * title + on/off switch + edit button), "1 item deleted / Undo"
     * bar after a delete, "Pinned" section, "Recent" section with
     * one rounded card per item (tap = paste into the field).
     * Edit mode (pencil) shows Pin/Unpin + delete on each card.
     * History is persistent (SettingsStore.clipboardItems), so items
     * survive the keyboard/app being closed and reopened.
     * v2.7.1 — প্যানেল ফুল স্ক্রিন হতো: আইটেমের এরিয়া এখন
     * নির্দিষ্ট উচ্চতার ScrollView-এ (কীবোর্ডের এরিয়া ছাড়ায় না),
     * কার্ডগুলো ২–৩ কলামের গ্রিডে, প্রিভিউ ২ লাইনে "..." দিয়ে ছোটো।
     * v2.7.3 — হুবহু Gboard-এর মতো: নিচের ABC/স্পেস/Enter সারি
     * পুরোপুরি বাদ (তিনটা বাটনের একটাও নেই); হেডারের বাম পাশে
     * ব্যাক অ্যারো (←) — চাপলে মেইন কীবোর্ডে ফেরে।
     */
    /**
     * v2.7.0 — Gboard-style clipboard panel: header ("Clipboard"
     * title + on/off switch + edit button), "1 item deleted / Undo"
     * bar after a delete, "Pinned" section, "Recent" section with
     * one rounded card per item (tap = paste into the field).
     * Edit mode (pencil) shows Pin/Unpin + delete on each card.
     * History is persistent (SettingsStore.clipboardItems), so items
     * survive the keyboard/app being closed and reopened.
     * v2.7.1 — প্যানেল ফুল স্ক্রিন হতো: আইটেমের এরিয়া এখন
     * নির্দিষ্ট উচ্চতার ScrollView-এ (কীবোর্ডের এরিয়া ছাড়ায় না),
     * কার্ডগুলো ২–৩ কলামের গ্রিডে, প্রিভিউ ২ লাইনে "..." দিয়ে ছোটো।
     * v2.7.3 — হুবহু Gboard-এর মতো: নিচের ABC/স্পেস/Enter সারি
     * পুরোপুরি বাদ (তিনটা বাটনের একটাও নেই); হেডারের বাম পাশে
     * ব্যাক অ্যারো — চাপলে মেইন কীবোর্ডে ফেরে।
     * v2.7.7 (১০) — প্যানেলের মোট উচ্চতা নরমাল কীবোর্ডের
     * সমান: স্ট্রিপ সারি (৩২dp) + অক্ষরের সারিগুলোর এলাকা
     * (ইংরেজি মোট উচ্চতা — বাংলা v2.7.2-এ হুবহু সমান)।
     * হেডার/Undo বার উপরে, আইটেমের ScrollView বাকি জায়গা
     * ভরে (weight 1) — মোট উচ্চতা এক পিক্সেলও কমে না।
     * (১১) — হেডারে 'Clear' বাটন: পিন করা আইটেম রেখে শুধু
     * আনপিন করা হিস্ট্রি মোছে, Undo বারে ফেরানো যায়।
     * (১২) — ব্যাক বাটন আর '←' টেক্সট নয়, আউটলাইন +
     * ভরা ব্যাক-অ্যারো ভেক্টর আইকন (ic_back_arrow_filled)।
     */
    /** v2.7.10 (২) — ডিকশনারি প্যানেল (টুলবারে — v2.7.9-এ
     *  সেটিংসে বসানো ভুল ছিল, মুরাদের সংশোধন): ক্লিপবোর্ড
     *  প্যানেলের মতো নির্দিষ্ট উচ্চতায় (স্ট্রিপ ৩২dp + সারি)
     *  কীবোর্ডের ভেতরেই খোলে — তালিকা অবস্থায় কীবোর্ডের
     *  সাইজ বদলায় না। Add অবস্থায় উপরে দুটো ঘর (শর্টকাট +
     *  শব্দ) + Save থাকে, নিচে অক্ষরের সারি — Add-এর এক সারি
     *  জায়গা বলে কীবোর্ড সেই সময়টুকু সামান্য লম্বা হয়,
     *  Save/Cancel-এ আগের সাইজে ফেরে। ডেটা আগের মতোই
     *  SharedPreferences `dictionary_entries` (JSON) —
     *  আগে সেভ করা এন্ট্রি হারায় না। */
    private fun addDictionaryRows(root: LinearLayout) {
        val rowsPx = (if (showNumberRow) 5 else 4) * (dp(keyHeightDp) + 2 * dp(keyVerticalMarginDp))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = if (dictAddMode) {
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            } else {
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    // v2.7.42 (3) — মোট উচ্চতা সারি-এলাকার নির্দিষ্ট
                    // উচ্চতার সমান (অক্ষরের কীবোর্ডের সমান)।
                    rowsPx
                )
            }
        }
        if (dictAddMode) addDictionaryAddRows(panel) else addDictionaryListRows(panel)
        root.addView(panel)
    }

    private fun addDictionaryListRows(panel: LinearLayout) {
        // ---- Header (v2.7.32 (3)): ব্যাক তীর নেই — টাইটেল বামে,
        // "+ Add" মাঝখানে (সেন্টার), ✕ ডানে (ক্লোজ উইন্ডো)।
        val header = FrameLayout(this).apply {
            setPadding(dp(8), dp(2), dp(8), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        // v2.7.32 (3) — ব্যাক তীর (←) তোলা হলো।
        header.addView(TextView(this).apply {
            text = "Dictionary"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor())
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.START or Gravity.CENTER_VERTICAL
            )
        })
        // "+ Add" only on the manual tab (Learned entries are
        // saved from the suggestion strip, not typed here).
        if (dictTab == 0) {
            header.addView(TextView(this).apply {
                text = "+ Add"
                textSize = 15f
                setTextColor(textColor())
                setPadding(dp(10), dp(8), dp(10), dp(8))
                // v2.7.34 (5) — চাপলে ধূসর ট্যাপ-ব্যাকগ্রাউন্ড।
                background = toolbarRippleBg()
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER
                )
                setOnClickListener {
                    dictAddMode = true
                    dictAddSymbols = false
                    dictDraftShortcut = ""
                    dictDraftWord = ""
                    dictActiveFieldId = 0
                    dictPendingPreBase = null
                    dictPendingPreBaseFieldId = -1
                    dictPendingPreBasePos = -1
                    refreshKeyboard()
                }
            })
        }
        // ✕ — ক্লোজ উইন্ডো: প্যানেল বন্ধ করে মেইন কীবোর্ডে ফিরে
        // (আগের ←-এর কাজটাই করে)।
        header.addView(TextView(this).apply {
            text = "✕"
            textSize = 18f
            setTextColor(textColor())
            setPadding(dp(14), dp(8), dp(14), dp(8))
            // v2.7.34 (5) — চাপলে ধূসর ট্যাপ-ব্যাকগ্রাউন্ড, তারপর ক্লোজ।
            background = toolbarRippleBg()
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.CENTER_VERTICAL
            )
            setOnClickListener {
                mode = lastLangMode
                toolbarPanelOpen = false
                refreshKeyboard()
            }
        })
        panel.addView(header)
        // v2.7.20 (3) — dictionary tabs: "Dictionary" (manual,
        // as before) and "Learned Dictionary" (saved emails /
        // phones / addresses, each with Delete).
        val tabsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(0), dp(8), dp(4))
        }
        fun addDictTab(label: String, selected: Boolean, onTap: () -> Unit) {
            tabsRow.addView(TextView(this).apply {
                text = label
                textSize = 15f
                setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(textColor())
                alpha = if (selected) 1f else 0.6f
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { onTap() }
            })
        }
        addDictTab("Dictionary", dictTab == 0) { if (dictTab != 0) { dictTab = 0; refreshKeyboard() } }
        addDictTab("Learned Dictionary", dictTab == 1) { if (dictTab != 1) { dictTab = 1; refreshKeyboard() } }
        panel.addView(tabsRow)

        if (dictTab == 1) {
            addLearnedDictionaryRows(panel)
            return
        }
        val entries = SettingsStore.dictionaryEntries(this)
        if (entries.isEmpty()) {
            panel.addView(TextView(this).apply {
                text = "No shortcuts yet — tap + Add to save one"
                textSize = 15f
                setTextColor(textColor())
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(16), dp(8), dp(16))
            })
            return
        }
        // আইটেমের এরিয়া: বাকি জায়গা ভরা ScrollView (weight 1) —
        // প্যানেলের মোট উচ্চতা নির্দিষ্ট বলে কীবোর্ড ছোট হয় না।
        val listScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val listCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(8))
        }
        for (entry in entries) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
            }
            row.addView(TextView(this).apply {
                text = entry.shortcut + " → " + entry.word
                textSize = 16f
                setTextColor(textColor())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = "Delete"
                textSize = 14f
                setTextColor(textColor())
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener {
                    val current = SettingsStore.dictionaryEntries(this@NexaKeyboardService).toMutableList()
                    current.removeAll { it.shortcut == entry.shortcut }
                    SettingsStore.saveDictionaryEntries(this@NexaKeyboardService, current)
                    dictionaryEntries = current
                    // v2.7.38 (6) — ডিলিটে পুরো কীবোর্ড রিবিল্ড
                    // নয় (রিবিল্ডে নতুন ScrollView ০ থেকে শুরু
                    // করে তালিকা উপরে চলে যেত) — শুধু ওই রো-টাই
                    // সরিয়ে দাও; ScrollView একই থাকে, স্ক্রল
                    // যেখানে ছিল সেখানেই থাকে। তালিকা একদম
                    // খালি হলে রিবিল্ড (খালি অবস্থার লেখা)।
                    if (current.isEmpty()) refreshKeyboard() else listCol.removeView(row)
                }
            })
            listCol.addView(row)
        }
        listScroll.addView(listCol)
        panel.addView(listScroll)
    }

    /** v2.7.20 (3) — Learned Dictionary tab: the saved items,
     *  each with Delete. Empty state explains how to save. */
    private fun addLearnedDictionaryRows(panel: LinearLayout) {
        val entries = SettingsStore.learnedDictionaryEntries(this)
        if (entries.isEmpty()) {
            panel.addView(TextView(this).apply {
                text = "Nothing saved yet — type an email or phone number, then tap its \"-marked suggestion to save it here"
                textSize = 15f
                setTextColor(textColor())
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(16), dp(8), dp(16))
            })
            return
        }
        val listScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            )
        }
        val listCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(8))
        }
        for (entry in entries) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
            }
            row.addView(TextView(this).apply {
                text = entry
                textSize = 16f
                setTextColor(textColor())
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = "Delete"
                textSize = 14f
                setTextColor(textColor())
                setPadding(dp(10), dp(8), dp(10), dp(8))
                setOnClickListener {
                    val current = SettingsStore.learnedDictionaryEntries(this@NexaKeyboardService).toMutableList()
                    current.removeAll { it.equals(entry, ignoreCase = true) }
                    SettingsStore.saveLearnedDictionaryEntries(this@NexaKeyboardService, current)
                    learnedDictionaryEntries = current
                    // v2.7.38 (6) — ম্যানুয়াল ট্যাবের মতোই: শুধু
                    // ওই রো-টাই সরিয়ে দাও, রিবিল্ড নয় — স্ক্রল
                    // যেখানে ছিল সেখানেই থাকে। তালিকা একদম
                    // খালি হলে রিবিল্ড (খালি অবস্থার লেখা)।
                    if (current.isEmpty()) refreshKeyboard() else listCol.removeView(row)
                }
            })
            listCol.addView(row)
        }
        listScroll.addView(listCol)
        panel.addView(listScroll)
    }

    private fun addDictionaryAddRows(panel: LinearLayout) {
        // ---- Header: title + Cancel (v2.7.36 (5) — বামের ←
        // তীর বাদ; ডানের Cancel-ই Add মোড থেকে তালিকায় ফেরে) ----
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(6))
        }
        header.addView(TextView(this).apply {
            text = "Add shortcut"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(TextView(this).apply {
            text = "Cancel"
            textSize = 15f
            setTextColor(textColor())
            setPadding(dp(10), dp(8), dp(10), dp(8))
            setOnClickListener {
                dictAddMode = false
                dictDraftShortcut = ""
                dictDraftWord = ""
                dictActiveFieldId = -1
                dictFlushPendingPreBase()
                refreshKeyboard()
            }
        })
        panel.addView(header)

        // ---- Fields: shortcut + word + Save (এক সারিতে) ----
        val fieldsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(6))
        }
        dictShortcutField = makeDictField("Shortcut", dictDraftShortcut, 0, 1f)
        dictWordField = makeDictField("Word", dictDraftWord, 1, 1.5f)
        fieldsRow.addView(dictShortcutField)
        fieldsRow.addView(dictWordField)
        fieldsRow.addView(TextView(this).apply {
            text = "Save"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setOnClickListener { dictSaveEntry() }
        })
        panel.addView(fieldsRow)

        // ---- Letter rows (Add-এর ভাষায়) / symbol rows (?123):
        // v2.7.12 (২) — Add মোডে ?123 চাপলে চিহ্নের কীবোর্ড
        // (addSymbolRows — নম্বর প্যাড / বাকি চিহ্ন) খুলবে;
        // চিহ্নের কি-গুলো dictCommitChar পথে Add-এর ঘরেই বসে।
        // mode সাময়িকভাবে Add-এর ভাষায় বদলে অক্ষরের সারি
        // বানাও, তারপর ফেরাও।
        if (dictAddSymbols) {
            addSymbolRows(panel)
        } else {
            val savedMode = mode
            val savedLangMode = lastLangMode
            mode = dictAddLang
            addLetterRows(panel)
            mode = savedMode
            lastLangMode = savedLangMode
        }
        // ফোকাস করা ঘরে কার্সর ফেরাও (রিবিল্ডে হারিয়ে যায়)।
        val active = dictActiveField()
        active?.post {
            active.requestFocus()
            val len = active.text?.length ?: 0
            active.setSelection(len)
        }
    }

    private fun makeDictField(hint: String, draft: String, fieldId: Int, weight: Float): EditText {
        return EditText(this).apply {
            this.hint = hint
            setText(draft)
            textSize = 16f
            setTextColor(textColor())
            setHintTextColor(Color.parseColor("#80868B"))
            // কীবোর্ডের ভেতরের ঘর — ট্যাপে সিস্টেম কীবোর্ড
            // দেখানোর চেষ্টা করবে না।
            showSoftInputOnFocus = false
            isSingleLine = true
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, weight).apply {
                setMargins(dp(2), 0, dp(2), 0)
            }
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) {
                    dictActiveFieldId = fieldId
                    dictFlushPendingPreBase()
                }
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (fieldId == 0) dictDraftShortcut = s?.toString() ?: ""
                    else dictDraftWord = s?.toString() ?: ""
                }
            })
        }
    }

    private fun dictActiveField(): EditText? = when (dictActiveFieldId) {
        0 -> dictShortcutField
        1 -> dictWordField
        else -> null
    }

    private fun dictAppend(field: EditText, text: String) {
        val start = field.selectionStart.coerceAtLeast(0)
        val end = field.selectionEnd.coerceAtLeast(start)
        field.text?.replace(start, end, text)
        // খসড়া আপডেট করো (রিবিল্ডে যাতে না হারায়)।
        if (field === dictShortcutField) dictDraftShortcut = field.text.toString()
        else if (field === dictWordField) dictDraftWord = field.text.toString()
    }

    private fun dictCommitChar(def: KeyDef) {
        val field = dictActiveField() ?: return
        // Add মোডে অটো-শিফট নয় — শুধু হাতে চাপা Shift/ক্যাপস লক
        // (অ্যাপের ফিল্ড বাক্যের শুরুতে থাকলেও প্রথম অক্ষর ছোট
        // হাতেরই বসবে); নম্বর কি-তে Shift নয় (v2.7.7-এর নিয়ম)।
        val effShift = (capsLock || shift) && !isDigitKey(def)
        val out = if (effShift) def.shiftOutput ?: def.output else def.output
        val outIsConsonant = if (effShift) def.shiftIsConsonant else def.isConsonant
        val outIsPreBase = if (effShift) def.shiftIsPreBase else def.isPreBase
        if (dictAddLang == Mode.BANGLA) {
            dictCommitBangla(field, out, outIsConsonant, outIsPreBase)
        } else {
            dictFlushPendingPreBase()
            dictAppend(field, out)
        }
        if (effShift && !capsLock) {
            shift = false
            if (dictAddLang == Mode.BANGLA) requestRowsRefresh() else refreshShiftVisual()
        }
        updateSuggestions()
    }

    /** commitBangla-ধাঁচে, কিন্তু অ্যাপের ফিল্ডের বদলে Add-এর
     *  ঘরে: pre-base চিহ্ন (ি/ে/ৈ) কার্সরের আগের অক্ষর ব্যঞ্জনবর্ণ
     *  হলে তাতেই জুড়ে বসে; নইলে ধরে রাখা হয় (ঘরে দেখিয়ে) —
     *  পরের ব্যঞ্জনবর্ণে জুড়ে বসে, অন্য অক্ষরে চিহ্নের পরেই বসে। */
    private fun dictCommitBangla(field: EditText, out: String, isConsonant: Boolean, isPreBase: Boolean) {
        if (isPreBase) {
            dictFlushPendingPreBase()
            val cursor = field.selectionStart.coerceAtLeast(0)
            val before = field.text?.toString()?.getOrNull(cursor - 1)
            if (before != null && isBengaliConsonant(before)) {
                dictAppend(field, out)
            } else {
                dictPendingPreBase = out
                dictPendingPreBaseFieldId = dictActiveFieldId
                dictPendingPreBasePos = cursor
                dictAppend(field, out)
            }
        } else if (dictPendingPreBase != null && dictPendingPreBaseFieldId == dictActiveFieldId) {
            val pending = dictPendingPreBase!!
            dictPendingPreBase = null
            dictPendingPreBaseFieldId = -1
            val pos = dictPendingPreBasePos
            dictPendingPreBasePos = -1
            val atPos = field.text?.toString()?.getOrNull(pos)
            if (isConsonant && pos >= 0 && atPos?.toString() == pending) {
                // ধরে রাখা চিহ্নটা মুছে ব্যঞ্জনবর্ণ+চিহ্ন বসাও।
                field.text?.delete(pos, (pos + 1).coerceAtMost(field.text?.length ?: 0))
                field.text?.insert(pos, out + pending)
                field.setSelection((pos + out.length + pending.length).coerceAtMost(field.text?.length ?: 0))
                if (field === dictShortcutField) dictDraftShortcut = field.text.toString()
                else if (field === dictWordField) dictDraftWord = field.text.toString()
            } else {
                dictAppend(field, out)
            }
        } else {
            dictAppend(field, out)
        }
    }

    private fun dictCommitAlt(alt: String) {
        val field = dictActiveField() ?: return
        if (dictAddLang == Mode.BANGLA) {
            val ch = alt.firstOrNull()
            dictCommitBangla(
                field, alt,
                isConsonant = ch != null && isBengaliConsonant(ch),
                isPreBase = alt == "ি" || alt == "ে" || alt == "ৈ"
            )
        } else {
            dictFlushPendingPreBase()
            dictAppend(field, alt)
        }
        updateSuggestions()
    }

    private fun dictCommitText(text: String) {
        val field = dictActiveField() ?: return
        dictFlushPendingPreBase()
        dictAppend(field, text)
        updateSuggestions()
    }

    private fun dictDeleteChar() {
        val field = dictActiveField() ?: return
        if (dictPendingPreBase != null && dictPendingPreBaseFieldId == dictActiveFieldId) {
            // ধরে রাখা pre-base চিহ্নটাই মুছে ফেলো।
            val pos = dictPendingPreBasePos
            dictPendingPreBase = null
            dictPendingPreBaseFieldId = -1
            dictPendingPreBasePos = -1
            if (pos >= 0) {
                field.text?.delete(pos, (pos + 1).coerceAtMost(field.text?.length ?: 0))
                field.setSelection(pos.coerceAtMost(field.text?.length ?: 0))
                if (field === dictShortcutField) dictDraftShortcut = field.text.toString()
                else if (field === dictWordField) dictDraftWord = field.text.toString()
            }
            return
        }
        val start = field.selectionStart.coerceAtLeast(0)
        val end = field.selectionEnd.coerceAtLeast(start)
        if (start != end) {
            field.text?.delete(start, end)
        } else if (start > 0) {
            field.text?.delete(start - 1, start)
        }
        if (field === dictShortcutField) dictDraftShortcut = field.text.toString()
        else if (field === dictWordField) dictDraftWord = field.text.toString()
    }

    private fun dictFlushPendingPreBase() {
        // চিহ্নটা ঘরে আগেই বসানো আছে — শুধু ধরে রাখা অবস্থাটা
        // ছাড়ো (commitBangla-র flush-এর সমতুল্য)।
        dictPendingPreBase = null
        dictPendingPreBaseFieldId = -1
        dictPendingPreBasePos = -1
    }

    private fun dictSaveEntry() {
        val shortcut = dictDraftShortcut.trim()
        val word = dictDraftWord.trim()
        if (shortcut.isEmpty() || word.isEmpty()) {
            toast("Enter both a shortcut and a word")
            return
        }
        val updated = SettingsStore.dictionaryEntries(this).toMutableList()
        updated.removeAll { it.shortcut == shortcut }
        updated.add(0, SettingsStore.DictionaryEntry(shortcut, word))
        SettingsStore.saveDictionaryEntries(this, updated)
        dictionaryEntries = updated
        dictAddMode = false
        dictDraftShortcut = ""
        dictDraftWord = ""
        dictActiveFieldId = -1
        dictFlushPendingPreBase()
        refreshKeyboard()
    }

    private fun addClipboardRows(root: LinearLayout) {
        // Pick up whatever is on the system clipboard right now
        // (belt & braces — the listener already saves every copy,
        // but this catches a clip set before the service started).
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val current = try {
            cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        } catch (e: Exception) {
            null
        }
        if (!current.isNullOrBlank() && SettingsStore.isClipboardEnabled(this) &&
            current !in clipboardReAddSuppressed
        ) {
            SettingsStore.addClipboardItem(this, current)
        }

        // v2.7.42 (3) — প্যানেলের মোট উচ্চতা সারি-এলাকার
        // নির্দিষ্ট উচ্চতার সমান (অক্ষরের কীবোর্ডের সমান — স্ট্রিপ
        // ৩২dp এর বাইরে, তাই dp(32) যোগ করা ভুল ছিল);
        // হেডারটা তার ভেতরেই, ScrollView বাকিটা নেয়।
        val rowsPx = (if (showNumberRow) 5 else 4) * (dp(keyHeightDp) + 2 * dp(keyVerticalMarginDp))
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                rowsPx
            )
        }
        root.addView(panel)

        // ---- Header (v2.7.32 (4)): ব্যাক বাটন নেই — টাইটেল, তারপরই
        // চিকন মনোক্রোম সুইচ, তারপর Clear, Edit, ✕ (ক্লোজ উইন্ডো) ----
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(2), dp(8), dp(6))
        }
        // v2.7.32 (4) — ব্যাক বাটন (←) তোলা হলো।
        header.addView(TextView(this).apply {
            text = "Clipboard"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor())
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        // v2.7.34 (6b) — "Clipboard" লেখা আর সুইচের মাঝে ফাঁক
        // (আগে একবারে লেগে থাকত)।
        header.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(10), 0)
        })
        // v2.7.35 (2) — সুইচের আসল চেহারা: প্লেইন চিকন
        // দাগের মতো লাইন + বল — Switch উইজেট নয় (সেটা
        // ট্র্যাককে ১dp স্ট্রোকের বক্স হিসেবে আঁকে, বল বক্সের
        // ভেতরে থাকে — ফোনে বক্সই দেখা যেত)।
        // v2.7.37 (3a) — সুইচ আরও ছোট: কনটেইনার ২৮×২৮dp,
        // লাইন ২৮×৪dp (পুরুত্ব ৪dp একই), বল ১২dp — লাইনের
        // উপর-নিচে ৪dp করে বাইরে থাকে। চেহারা একই (প্লেইন
        // চিকন লাইন + বল বাইরে)।
        val switchOn = SettingsStore.isClipboardEnabled(this)
        header.addView(FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(28), dp(28))
            addView(View(this@NexaKeyboardService).apply {
                setBackgroundColor(
                    Color.argb(
                        64, Color.red(textColor()), Color.green(textColor()), Color.blue(textColor())
                    )
                )
                layoutParams = FrameLayout.LayoutParams(dp(28), dp(4), Gravity.CENTER_VERTICAL)
            })
            addView(View(this@NexaKeyboardService).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(textColor())
                }
                layoutParams = FrameLayout.LayoutParams(dp(12), dp(12)).apply {
                    gravity = Gravity.CENTER_VERTICAL or if (switchOn) Gravity.END else Gravity.START
                }
            })
            isClickable = true
            setOnClickListener {
                SettingsStore.setClipboardEnabled(this@NexaKeyboardService, !switchOn)
                clipboardEditMode = false
                refreshKeyboard()
            }
        })
        // v2.7.7 (১১) — প্যানেলেই 'Clear clipboard history':
        // এক চাপে আনপিন করা হিস্ট্রি মুছে যাবে (পিন করা
        // আইটেম থাকবে); Undo বারে ফেরানো যাবে।
        // v2.7.37 (3b) — সুইচের পর Clear-এর আগের ফাঁক
        // ৮→১৬dp (মুরাদ, 4 Dec 10:41 — ফাঁক আরও বড়)।
        header.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(16), 0)
        })
        header.addView(TextView(this).apply {
            text = "Clear"
            textSize = 14f
            setTextColor(textColor())
            // v2.7.37 (3c) — সমান সেল (weight 1): Clear/
            // Edit/Done/✕-এর সেন্টার-থেকে-সেন্টার দূরত্ব ঠিক
            // সমান থাকে; লেখা সেলের মাঝখানে।
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            setPadding(dp(6), dp(8), dp(6), dp(8))
            // v2.7.34 (5) — চাপলে ধূসর ট্যাপ-ব্যাকগ্রাউন্ড।
            background = toolbarRippleBg()
            setOnClickListener { clearClipboardHistoryFromPanel() }
        })
        // v2.7.37 (3c) — দুটো সমান স্পেসার তোলা হলো:
        // Clear/Edit/Done/✕ এখন নিজেরাই সমান ওজনের সেল।
        // v2.7.34 (7) — Edit এখন "Edit" লেখা (Sample 3, মুরাদের
        // বাছাই, 4 Dec 04:05) — আইকন নয়। আগের ক্লিপবোর্ড+পেনসিল
        // ImageView অদৃশ্য ছিল (২৮×২৮dp ভিউ + ১৪dp প্যাডিং =
        // আইকনের জায়গা ০dp) — এই বদলে বাগটাও গেল। "Done" (এডিট
        // মোডে) একই জায়গায় আসে।
        header.addView(TextView(this).apply {
            text = "Edit"
            textSize = 14f
            setTextColor(textColor())
            // v2.7.37 (3c) — সমান সেল (weight 1)।
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            setPadding(dp(6), dp(8), dp(6), dp(8))
            // v2.7.34 (5) — চাপলে ধূসর ট্যাপ-ব্যাকগ্রাউন্ড।
            background = toolbarRippleBg()
            visibility = if (clipboardEditMode) View.GONE else View.VISIBLE
            setOnClickListener {
                clipboardEditMode = !clipboardEditMode
                refreshKeyboard()
            }
        })
        header.addView(TextView(this).apply {
            text = "Done"
            textSize = 18f
            setTextColor(textColor())
            // v2.7.37 (3c) — সমান সেল (weight 1); এডিট মোডে
            // Edit-এর জায়গাতেই আসে, তাই সেলের হিসাব একই।
            // প্যাডিং dp(2): "Done" ১৮sp-ই ৩২০dp ফোনের সেলে
            // (৫১.৮dp, Noto Bold মাপে) ধরে — dp(6) হলে
            // ৪.৪dp কম পড়ত; লেখা মাঝখানে থাকে বলে দেখতে
            // কোনো ফারাক নেই (ripple পুরো সেল জুড়ে)।
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            setPadding(dp(2), dp(8), dp(2), dp(8))
            // v2.7.34 (5) — চাপলে ধূসর ট্যাপ-ব্যাকগ্রাউন্ড।
            background = toolbarRippleBg()
            visibility = if (clipboardEditMode) View.VISIBLE else View.GONE
            setOnClickListener {
                clipboardEditMode = !clipboardEditMode
                refreshKeyboard()
            }
        })

        // ✕ — ক্লোজ উইন্ডো (v2.7.32 (4)): প্যানেল বন্ধ করে মেইন
        // কীবোর্ডে ফিরে (আগের ←-এর কাজটাই করে)।
        header.addView(TextView(this).apply {
            text = "✕"
            textSize = 18f
            setTextColor(textColor())
            // v2.7.37 (3c) — সমান সেল (weight 1)।
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
            setPadding(dp(6), dp(8), dp(6), dp(8))
            // v2.7.34 (5) — চাপলে ধূসর ট্যাপ-ব্যাকগ্রাউন্ড, তারপর ক্লোজ।
            background = toolbarRippleBg()
            setOnClickListener {
                mode = lastLangMode
                clipboardEditMode = false
                toolbarPanelOpen = false
                refreshKeyboard()
            }
        })
        panel.addView(header)

        if (!SettingsStore.isClipboardEnabled(this)) {
            panel.addView(TextView(this).apply {
                text = "Clipboard is off — turn it on to save what you copy"
                textSize = 15f
                setTextColor(textColor())
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(16), dp(8), dp(16))
            })
            return
        }

        // ---- Undo bars: single delete / history cleared ----
        val deleted = deletedClipboardItem
        if (deleted != null) {
            addClipboardUndoBar(panel, "1 item deleted") {
                SettingsStore.insertClipboardItemAt(
                    this@NexaKeyboardService, deletedClipboardIndex, deleted
                )
                deletedClipboardItem = null
                deletedClipboardIndex = -1
                refreshKeyboard()
            }
        }
        val cleared = clearedClipboardItems
        if (cleared != null) {
            addClipboardUndoBar(panel, "History cleared") {
                for ((idx, item) in cleared.sortedBy { it.first }) {
                    SettingsStore.insertClipboardItemAt(this@NexaKeyboardService, idx, item)
                }
                clearedClipboardItems = null
                refreshKeyboard()
            }
        }

        // v2.7.7 (১০) — আইটেমের এরিয়া: বাকি জায়গা ভরা
        // ScrollView (weight 1) — প্যানেলের মোট উচ্চতা
        // নির্দিষ্ট বলে কীবোর্ড ছোট হয় না; ভেতরে ২–৩ কলামের গ্রিড।
        val itemsScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0, 1f
            )
        }
        val itemsInner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        itemsScroll.addView(itemsInner)
        panel.addView(itemsScroll)

        val items = SettingsStore.clipboardItems(this)
        val pinned = items.filter { it.pinned }
        val recent = items.filter { !it.pinned }
        if (items.isEmpty()) {
            itemsInner.addView(TextView(this).apply {
                text = "Clipboard is empty — copy something first"
                textSize = 16f
                setTextColor(textColor())
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(16), dp(8), dp(16))
            })
        } else {
            if (pinned.isNotEmpty()) {
                itemsInner.addView(clipboardSectionLabel("Pinned"))
                addClipboardGrid(itemsInner, pinned)
            }
            if (recent.isNotEmpty()) {
                itemsInner.addView(clipboardSectionLabel("Recent"))
                addClipboardGrid(itemsInner, recent)
            }
        }
    }

    /** v2.7.7 — ক্লিপবোর্ড Undo বার ("1 item deleted" /
     *  "History cleared" + Undo) — আগের ধাঁচেই। */
    private fun addClipboardUndoBar(parent: LinearLayout, label: String, onUndo: () -> Unit) {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = clipboardCardBackground()
            setPadding(dp(12), dp(10), dp(12), dp(10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(4), dp(4), dp(4), dp(8)) }
        }
        bar.addView(TextView(this).apply {
            text = label
            textSize = 15f
            setTextColor(textColor())
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        bar.addView(TextView(this).apply {
            text = "Undo"
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor())
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                clipboardUndoDismissRunnable?.let { clipboardUndoHandler.removeCallbacks(it) }
                clipboardUndoDismissRunnable = null
                onUndo()
            }
        })
        parent.addView(bar)
        // v2.7.10 (7) — বার ৫ সেকেন্ড দেখিয়ে নিজে নিজে যাবে
        // (আগে dismiss ছিল না বলে থেকে যেত); Undo চাপলে বা
        // নতুন বার এলে পুরনো টাইমার বাতিল হয়।
        clipboardUndoDismissRunnable?.let { clipboardUndoHandler.removeCallbacks(it) }
        val dismiss = Runnable {
            clipboardUndoDismissRunnable = null
            if (clearedClipboardItems != null || deletedClipboardItem != null) {
                clearedClipboardItems = null
                deletedClipboardItem = null
                refreshKeyboard()
            }
        }
        clipboardUndoDismissRunnable = dismiss
        clipboardUndoHandler.postDelayed(dismiss, 5000)
    }

    /** v2.7.7 (১১) — প্যানেল থেকেই হিস্ট্রি ক্লিয়ার: পিন
     *  করা আইটেম থেকে যায়, শুধু আনপিন করা হিস্ট্রি মোছে;
     *  Undo বারে ফেরানো যায়। */
    private fun clearClipboardHistoryFromPanel() {
        val removed = SettingsStore.clearUnpinnedClipboardHistory(this)
        if (removed.isEmpty()) {
            toast("Clipboard history is already empty")
            return
        }
        clearedClipboardItems = removed
        deletedClipboardItem = null
        deletedClipboardIndex = -1
        // v2.7.10 (7) — মুছে ফেলা লেখাগুলো প্যানেল বানানোর সময়
        // সিস্টেম ক্লিপবোর্ড থেকে আবার হিস্ট্রিতে ফিরে আসবে না।
        clipboardReAddSuppressed.addAll(removed.map { it.second.text })
        refreshKeyboard()
    }

    private fun clipboardSectionLabel(text: String): TextView = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.parseColor("#8A9BB0"))
        setPadding(dp(8), dp(10), dp(8), dp(4))
    }

    private fun clipboardCardBackground(): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(Color.parseColor("#1E293B"))
        cornerRadius = dp(12).toFloat()
    }

    /** v2.7.1 — ক্লিপবোর্ড গ্রিডের কলাম সংখ্যা: চওড়া স্ক্রিনে
     *  ৩, সরুতে ২ (প্রিভিউ দেখেই বোঝা যাবে কোনটা পেস্ট করছেন)। */
    private fun clipboardColumns(): Int {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        return if (widthDp >= 340) 3 else 2
    }

    /** এক সেকশনের আইটেমগুলো গ্রিডে সাজানো (প্রতি সারিতে
     *  [clipboardColumns]টা কার্ড)। */
    private fun addClipboardGrid(parent: LinearLayout, items: List<SettingsStore.ClipboardItem>) {
        val cols = clipboardColumns()
        for (chunk in items.chunked(cols)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (item in chunk) {
                row.addView(
                    clipboardCard(item),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                )
            }
            // শেষ সারি কলামের চেয়ে কম হলে ফাঁকা জায়গা পূরণ।
            repeat(cols - chunk.size) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 0, 1f))
            }
            parent.addView(row)
        }
    }

    /** One clipboard card: rounded, text preview — first part only
     *  (up to 2 lines, "..." if longer; the FULL text is pasted on
     *  tap). "Pinned" tag under pinned items. In edit mode the card
     *  shows Pin/Unpin + delete below the preview; tap does nothing
     *  in edit mode. Paste goes back to letters (v2.5.14 rule: the
     *  pasted item leaves the suggestion bar but stays in history). */
    private fun clipboardCard(item: SettingsStore.ClipboardItem): LinearLayout {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = clipboardCardBackground()
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setOnClickListener {
                if (clipboardEditMode) return@setOnClickListener
                pushUndoSnapshot()
                currentInputConnection?.commitText(item.text, 1)
                SettingsStore.addClipboardItem(this@NexaKeyboardService, item.text)
                lastPastedClipboardText = item.text
                clipboardChipDirty = true
                mode = lastLangMode
                toolbarPanelOpen = false
                clipboardEditMode = false
                refreshKeyboard()
            }
        }
        card.addView(TextView(this).apply {
            text = item.text.replace(Regex("\\s+"), " ").take(80)
            textSize = 14f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(textColor())
        })
        if (item.pinned) {
            card.addView(TextView(this).apply {
                text = "Pinned"
                textSize = 12f
                setTextColor(Color.parseColor("#8A9BB0"))
                setPadding(0, dp(4), 0, 0)
            })
        }
        if (clipboardEditMode) {
            val footer = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(6), 0, 0)
            }
            footer.addView(TextView(this).apply {
                text = if (item.pinned) "Unpin" else "Pin"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(textColor())
                setPadding(0, dp(4), dp(12), dp(4))
                setOnClickListener {
                    SettingsStore.setClipboardItemPinned(
                        this@NexaKeyboardService, item.text, !item.pinned
                    )
                    refreshKeyboard()
                }
            })
            footer.addView(TextView(this).apply {
                text = "✕"
                textSize = 16f
                setTextColor(textColor())
                setPadding(dp(4), dp(2), dp(4), dp(4))
                setOnClickListener {
                    val all = SettingsStore.clipboardItems(this@NexaKeyboardService)
                    deletedClipboardIndex = all.indexOfFirst { it.text == item.text }
                    deletedClipboardItem = item
                    clearedClipboardItems = null
                    clipboardReAddSuppressed.add(item.text)
                    SettingsStore.deleteClipboardItem(this@NexaKeyboardService, item.text)
                    refreshKeyboard()
                }
            })
            card.addView(footer)
        }
        return card
    }

    /** The ABC / space / Enter row at the bottom of the clipboard
     *  panel — ABC goes back to letters. */
    private fun addPhraseRows(root: LinearLayout) {
        val phrases = SettingsStore.quickPhrases(this)
        // v2.7.42 (3) — ফ্রেজের তালিকা নির্দিষ্ট উচ্চতার ScrollView-এ
        // (বেশি ফ্রেজে স্ক্রল হয়), নিচের সারি স্থির — মোট উচ্চতা
        // অক্ষরের সমান।
        val rowPx = dp(keyHeightDp) + 2 * dp(keyVerticalMarginDp)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (phrase in phrases) {
            list.addView(makeButton(phrase, 1f, false, 16f, {
                pushUndoSnapshot()
                currentInputConnection?.commitText("$phrase ", 1)
                mode = lastLangMode
                toolbarPanelOpen = false
                refreshKeyboard()
            }))
        }
        val phraseScroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                rowsAreaHeightPx() - rowPx
            )
            addView(list)
        }
        root.addView(phraseScroll)
        addRow(
            root,
            listOf(
                UiKey.Special(SpecialKey.ABC, "ABC", 1.5f),
                UiKey.Special(SpecialKey.SPACE, spaceLabelFull(), 4f, textSizeSp = 12f),
                UiKey.Special(SpecialKey.ENTER, "⏎", 1.5f)
            )
        )
    }

    // ---------- Undo / Redo ----------

    private fun textBeforeCursor(): String =
        currentInputConnection?.getTextBeforeCursor(500, 0)?.toString() ?: ""

    // v2.7.42 (1c-iii) — Undo স্ন্যাপশট মিরর থেকে: ফিল্ডের
    // লেখা (কার্সরের আগের ৫০০ অক্ষর) স্থানীয়ভাবে ধরা থাকলে
    // আর IPC পড়তে হয় না। মিরর null হলে (অজানা/বাতিল) একবার
    // IPC পড়ে মিরর বসিয়ে নাও — তারপরের কি-স্ট্রোকগুলো মিররই
    // ব্যবহার করে। মিরর শুধু সহজ কমিটে (অক্ষর/স্পেস/ডট/
    // এক-অক্ষর ডিলিট) আপডেট হয়; জটিল পথে (পেস্ট/AI/Undo/
    // সাজেশন/কম্পোজিং) বাতিল হয়, আর onUpdateSelection-এ
    // দৈর্ঘ্য না মিললে বাতিল হয় — ভুল স্ন্যাপশট বসে না।
    private fun pushUndoSnapshot() {
        val text = fieldTextMirror ?: textBeforeCursor().also { fieldTextMirror = it }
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
            toast("Nothing more to undo")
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
            toast("Nothing more to redo")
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

    /** v2.7.5 — টুলবারে Select All: বর্তমান ফিল্ডের সব লেখা
     *  সিলেক্ট করো — তারপর ব্যাকস্পেস দিলেই সব মুছে যাবে।
     *  লেখা না থাকলে কিছু করে না (হালকা টোস্ট)। */
    private fun selectAllText() {
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(100000, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(100000, 0)?.toString() ?: ""
        val total = before.length + after.length
        if (total == 0) {
            toast("Nothing to select")
            return
        }
        ic.setSelection(0, total)
        updateSuggestions()
    }

    /** Long-press a key: type its small secondary symbol. A Latin
     *  letter is never typed in Bangla mode (safety guard — the
     *  direct layout has no Latin alternates). */
    private fun commitAlt(alt: String) {
        if (mode == Mode.BANGLA && alt.length == 1 && alt[0] in 'a'..'z') return
        // v2.7.10 (২) — ডিকশনারি Add মোডে লং-প্রেস/ডট
        // পপআপের চিহ্নও Add-এর ঘরে বসে (অ্যাপের ফিল্ডে নয়)।
        if (mode == Mode.DICTIONARY && dictAddMode) {
            dictCommitAlt(alt)
            return
        }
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

    /** v2.5.18 — long-press পপআপ (Gboard-এর মতো): কি চেপে ধরলে
     *  তার উপরে ছোট একটা পপআপে alt চিহ্নটা বড় করে দেখায়।
     *  একাধিক alt থাকলে সবগুলো পাশাপাশি সারি করে দেখায়।
     *  কোনোটাতে ট্যাপ করলে সেটা টাইপ হয়; বাইরে ট্যাপ করলে বা
     *  ব্যাক চাপলে পপআপ বন্ধ হয়, কিছু টাইপ হয় না।
     *  v2.7.0 — glide-select: পপআপ আর focusable নয়, যাতে কি-র
     *  টাচ স্ট্রিম (MOVE/UP) কি-তেই থাকে — আঙুল না তুলে উপরে
     *  সোয়াইপ করে যেই alt-এর উপরে আঙুল থাকবে সেটা হাইলাইট হয়,
     *  ছাড়লে সেটাই টাইপ হয় (highlightAltPopupAt /
     *  commitHighlightedAltPopup দেখো)। সরাসরি ট্যাপও আগের
     *  মতোই কাজ করে (item-এর OnClickListener)। ব্যাক চাপলে
     *  পপআপ বন্ধ হয় — onKeyDown দেখো। */
    /** v2.7.6 — long-press-এ alt বসানো: পপআপটা কি-র উপরে
     *  দেখিয়ে তারপর বসবে। একটাই alt থাকলে আঙুল তুললেই সেটা
     *  বসে (পপআপ দেখানো ছাড়া নয়); একাধিক alt থাকলে আগের
     *  মতো পপআপ + গ্লাইড-সিলেক্ট (আঙুল তুললে হাইলাইট করা
     *  alt বসে — makeKeyView-র ACTION_UP দেখো)। */
    private fun handleAltLongPress(anchor: View, alts: List<String>) {
        showAltPopup(anchor, alts)
    }

    private fun showAltPopup(anchor: View, alts: List<String>) {
        dismissAltPopup()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(if (keyColour == "white") Color.parseColor("#FFFFFF") else specialBg())
            }
        }
        val itemViews = mutableListOf<TextView>()
        for (alt in alts) {
            val tv = TextView(this).apply {
                text = alt
                textSize = 28f
                setTextColor(keyTextColor())
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(10), dp(16), dp(10))
            }
            tv.setOnClickListener {
                commitAlt(alt)
                dismissAltPopup()
            }
            row.addView(tv)
            itemViews.add(tv)
        }
        // v2.7.15 (৭) — প্রথম আইটেমটাই anchor কি-র উপরে
        // বসবে (centerItemIndex = ০) আর খুললেই সিলেক্ট
        // থাকবে — ডট পপআপের ","-এর মতো; আঙুল নড়লে
        // highlightAltPopupAt নিকটতম আইটেমে নিয়ে যায়।
        showAltPopupWindow(anchor, row, itemViews, alts, centerItemIndex = 0)
        setAltPopupHighlight(0)
    }

    /** v2.7.7 (৭) — ডট (.) কি লং-প্রেস: গোল বাবল পপআপে
     *  ১৬টা চিহ্ন — উপরে `& % + " - : ' @`, নিচে
     *  `; / ( ) # ! , ?` (ঠিক এই ক্রমে)। ইন্ডিকেটর প্রথমে
     *  কমার (,) উপরে থাকে; সোয়াইপে (glide-select) অন্য
     *  চিহ্নে নেওয়া যায়; ছাড়লে সেটা বসে। রং/হাইলাইট
     *  NexaKeyboard-এর নিজের লং-প্রেস পপআপের মতোই
     *  (showAltPopup-এর স্টাইল) — নীল নয়। */
    private val dotPopupSymbols = listOf(
        listOf("&", "%", "+", "\"", "-", ":", "'", "@"),
        listOf(";", "/", "(", ")", "#", "!", ",", "?")
    )

    private fun showDotPopup(anchor: View) {
        dismissAltPopup()
        val grid = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(if (keyColour == "white") Color.parseColor("#FFFFFF") else specialBg())
            }
        }
        val itemViews = mutableListOf<TextView>()
        val all = dotPopupSymbols.flatten()
        for (rowSymbols in dotPopupSymbols) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            for (sym in rowSymbols) {
                // v2.7.15 (৫) — চিহ্ন ছোট (২৮sp → ২০sp,
                // প্যাডিং ১৬/১০dp → ৮/৬dp): ৮টা চিহ্নের সারি
                // ≈৪১৬dp হয়ে @ আর ? কাটা যেত; এখন ১৬টা
                // চিহ্নই পপআপের ভেতরে আঁটে।
                val tv = TextView(this).apply {
                    text = sym
                    textSize = 20f
                    setTextColor(keyTextColor())
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(6), dp(8), dp(6))
                }
                tv.setOnClickListener {
                    commitAlt(sym)
                    dismissAltPopup()
                }
                row.addView(tv)
                itemViews.add(tv)
            }
            grid.addView(row)
        }
        // v2.7.15 (৬) — ","-এর আইটেমটাই anchor (ডট কি)-র
        // ঠিক উপরে বসবে (centerItemIndex) — তাই চাপ ধরলেই
        // কমা সিলেক্ট থাকে, আর আঙুলের নড়াচড়া (row/column
        // ম্যাপিং, highlightAltPopupAt) "," থেকেই শুরু হয়।
        showAltPopupWindow(anchor, grid, itemViews, all, centerItemIndex = all.indexOf(","))
        // ইন্ডিকেটর প্রথমে কমার (,) উপরে।
        setAltPopupHighlight(all.indexOf(","))
    }

    /** লং-প্রেস পপআপের উইন্ডো বসানো (alt পপআপ আর ডট
     *  পপআপ — দুটোতেই একই): কি-র উপরে মাঝখানে, non-focusable
     *  (v2.7.0): পপআপ ফোকাস নেয় না, তাই কি-র টাচ স্ট্রিম
     *  ভাঙে না; বাইরের টাচ কীবোর্ডে যায়। */
    private fun showAltPopupWindow(anchor: View, content: View, itemViews: List<TextView>, alts: List<String>, centerItemIndex: Int = -1) {
        val popup = PopupWindow(
            content,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
            false
        )
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.elevation = dp(8).toFloat()
        popup.setOnDismissListener {
            if (altPopup === popup) {
                altPopup = null
                altPopupItemViews = emptyList()
                altPopupAlts = emptyList()
                altPopupHighlighted = -1
            }
        }
        altPopup = popup
        altPopupItemViews = itemViews
        altPopupAlts = alts
        altPopupHighlighted = -1
        altPopupGlideWasInside = false
        // কি-র উপরে মাঝখানে বসানো: মাপ নিয়ে শো করানো।
        content.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        // v2.7.15 (৫/৬/৭) — পপআপের অবস্থান: centerItemIndex
        // দেওয়া থাকলে ওই আইটেমের কেন্দ্র anchor কি-র কেন্দ্রের
        // ঠিক উপরে বসবে (ডট পপআপে "," — চাপ ধরলেই কমা
        // সিলেক্ট থাকে; একক-alt পপআপে প্রথম আইটেম) — না
        // থাকলে আগের মতো পপআপটা anchor-এর মাঝখানে বসবে।
        // যেভাবেই বসুক, পপআপ স্ক্রিনের ভেতরেই থাকবে (আগে
        // চওড়া পপআপ ডানদিকে কাটা যেত — @ আর ? দেখা যেত না)।
        val anchorLoc = IntArray(2)
        anchor.getLocationOnScreen(anchorLoc)
        val anchorCenterX = anchorLoc[0] + anchor.width / 2
        val margin = dp(4)
        val screenW = resources.displayMetrics.widthPixels
        val desiredLeft = if (centerItemIndex in itemViews.indices) {
            // আইটেমটার পপআপের ভেতরে বাম থেকে দূরত্ব: ওই সারিতে
            // তার আগের ভাইদের measuredWidth-এর যোগফল (measure-র
            // পর left এখনো ০, তাই হাতে হিসাব) + নিজের অর্ধেক।
            val item = itemViews[centerItemIndex]
            val row = item.parent as? android.view.ViewGroup
            var offsetX = 0
            if (row != null) {
                for (i in 0 until row.childCount) {
                    val child = row.getChildAt(i)
                    if (child === item) break
                    offsetX += child.measuredWidth
                }
            }
            anchorCenterX - (offsetX + item.measuredWidth / 2)
        } else {
            anchorCenterX - content.measuredWidth / 2
        }
        val maxLeft = (screenW - content.measuredWidth - margin).coerceAtLeast(margin)
        val popupLeft = desiredLeft.coerceIn(margin, maxLeft)
        val xOff = popupLeft - anchorLoc[0]
        val yOff = -(anchor.height + content.measuredHeight + dp(8))
        popup.showAsDropDown(anchor, xOff, yOff)
    }

    /** v2.7.7 — পপআপে একটাই আইটেম হাইলাইট করো (ইন্ডিকেটর)। */
    private fun setAltPopupHighlight(index: Int) {
        altPopupHighlighted = index
        for ((i, tv) in altPopupItemViews.withIndex()) {
            tv.background = if (i == index) {
                GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(8).toFloat()
                    setColor(altHighlightBg())
                }
            } else {
                null
            }
        }
    }

    private fun dismissAltPopup() {
        altPopup?.dismiss()
        altPopup = null
        altPopupItemViews = emptyList()
        altPopupAlts = emptyList()
        altPopupHighlighted = -1
        altPopupGlideWasInside = false
    }

    /** v2.7.0 — glide-select: হাইলাইট করা alt-এর ব্যাকগ্রাউন্ড
     *  (পপআপের সারির রং থেকে আলাদা, দুই থিমেই চোখে পড়ে)। */
    private fun altHighlightBg() =
        if (darkTheme) Color.parseColor("#80868B") else Color.parseColor("#BDC1C6")

    /** v2.7.0 — glide-select: আঙুলের স্ক্রিন পজিশন থেকে পপআপের
     *  যেই item-এর উপরে আঙুল আছে সেটা হাইলাইট করো (একটাই)।
     *  v2.7.15 (৬/৭) — আঙুল কোনো item-এর উপরে না থাকলেও
     *  হাইলাইট আর মুছে যায় না: নিকটতম item-ই হাইলাইট হয়
     *  (row/column ম্যাপিং — সারি আঙুলের y অনুযায়ী, কলাম
     *  ওই সারিতে x-এর সবচেয়ে কাছের item)। তাই ডট চেপে
     *  ধরে হাত ডানে/বামে/উপরে নিলে সিলেকশন সেদিকেই যায়,
     *  আর কি-র উপরে থাকা আঙুলেও শুরুর সিলেকশন (ডটে ",",
     *  অন্য কিতে প্রথম item) টিকে থাকে।
     *  v2.7.28 (৪) — slide-off-to-cancel: পপআপে ঢুকে
     *  বেরিয়ে এলে, বা পপআপে না ঢুকেই ৪৮dp-র বাইরে গেলে,
     *  হাইলাইট মুছে যায় (-1) — ছাড়লে কিছু বসে না।
     *  হাইলাইট করা item-এর index ফেরত দেয়; পপআপ না
     *  থাকলে -1। */
    private fun highlightAltPopupAt(rawX: Float, rawY: Float): Int {
        val popup = altPopup ?: return -1
        if (!popup.isShowing) return -1
        if (altPopupItemViews.isEmpty()) return -1
        val loc = IntArray(2)
        val pad = dp(6)
        for ((i, tv) in altPopupItemViews.withIndex()) {
            tv.getLocationOnScreen(loc)
            if (rawX >= loc[0] - pad && rawX <= loc[0] + tv.width + pad &&
                rawY >= loc[1] - pad && rawY <= loc[1] + tv.height + pad
            ) {
                altPopupGlideWasInside = true
                if (i != altPopupHighlighted) setAltPopupHighlight(i)
                return i
            }
        }
        // v2.7.28 (৪) — slide-off-to-cancel: আঙুল পপআপের
        // বাইরে গেলে আর নিকটতম চিহ্নে snap নয় —
        // (ক) পপআপে ঢুকে বেরিয়ে এলে হাইলাইট মুছে যাও
        // (ছাড়লে কিছু বসবে না — commitHighlightedAltPopup
        // -1-এ কিছু টাইপ করে না); (খ) পপআপে না ঢুকেই অনেক
        // দূরে সরে গেলেও (পপআপের চারদিকে ৪৮dp-র বাইরে)
        // মুছে যাও। কি-র উপরে থাকা আঙুল (পপআপের
        // কাছাকাছি) আগের মতোই শুরুর সিলেকশন ধরে রাখে —
        // হোল্ড করে না নড়ে ছাড়লে ডটে "," বসে (আগের
        // আচরণ অক্ষত)।
        if (altPopupGlideWasInside) {
            if (altPopupHighlighted != -1) setAltPopupHighlight(-1)
            return -1
        }
        val positions = altPopupItemViews.mapIndexed { i, tv ->
            tv.getLocationOnScreen(loc)
            Triple(i, loc[0] + tv.width / 2f, loc[1] + tv.height / 2f)
        }
        // পপআপের চারদিকে ৪৮dp-র বাইরে আঙুল গেলে মুছে যাও
        // (পপআপে না ঢুকেই দূরে সরে যাওয়া — ক্যানসেল)।
        var pLeft = Int.MAX_VALUE
        var pRight = Int.MIN_VALUE
        var pTop = Int.MAX_VALUE
        var pBottom = Int.MIN_VALUE
        for (tv in altPopupItemViews) {
            tv.getLocationOnScreen(loc)
            if (loc[0] < pLeft) pLeft = loc[0]
            if (loc[0] + tv.width > pRight) pRight = loc[0] + tv.width
            if (loc[1] < pTop) pTop = loc[1]
            if (loc[1] + tv.height > pBottom) pBottom = loc[1] + tv.height
        }
        val far = dp(48)
        if (rawX < pLeft - far || rawX > pRight + far ||
            rawY < pTop - far || rawY > pBottom + far
        ) {
            if (altPopupHighlighted != -1) setAltPopupHighlight(-1)
            return -1
        }
        // কাছাকাছি থাকলে আগের মতোই নিকটতম item-ই
        // হাইলাইট হয় (সারি আঙুলের y অনুযায়ী, কলাম ওই
        // সারিতে x-এর সবচেয়ে কাছের item-এর কেন্দ্র)।
        val midY = (positions.minOf { it.third } + positions.maxOf { it.third }) / 2f
        val rowItems = positions.filter { if (rawY < midY) it.third < midY else it.third >= midY }
            .ifEmpty { positions }
        val nearest = rowItems.minByOrNull { kotlin.math.abs(it.second - rawX) } ?: return altPopupHighlighted
        if (nearest.first != altPopupHighlighted) setAltPopupHighlight(nearest.first)
        return nearest.first
    }

    /** v2.7.0 — glide-select: আঙুল তুললে হাইলাইট করা alt থাকলে
     *  সেটা টাইপ করো, না থাকলে কিছু টাইপ করো না। পপআপ সবসময়
     *  বন্ধ করো। কিছু টাইপ হলে true ফেরত দেয়। */
    private fun commitHighlightedAltPopup(): Boolean {
        val idx = altPopupHighlighted
        val alts = altPopupAlts
        dismissAltPopup()
        if (idx in alts.indices) {
            commitAlt(alts[idx])
            return true
        }
        return false
    }

    /** v2.7.19 (১০) — ইংরেজিতে বাক্যের শুরু কি না: ফিল্ড খালি,
     *  নতুন লাইন, বা যতিচিহ্ন (. । ? !) + তার পরের স্পেস।
     *  শুধু ফুলস্টপ (স্পেস ছাড়া) বাক্যের শুরু নয় — ইমেইলে
     *  ".com" লিখলে C বড় হাতের হতো (v2.7.19-এ ঠিক হলো)।
     *  trimEnd()-এর পরে '\n' কখনো মেলে না, তাই নতুন লাইন
     *  আলাদা করে দেখা হয় (আগের t.endsWith('\n') মৃত কোড ছিল)। */
    private fun isSentenceStart(): Boolean {
        if (mode != Mode.ENGLISH) return false
        val beforeText = currentInputConnection?.getTextBeforeCursor(30, 0)?.toString()
        if (beforeText == null) {
            // v2.7.23 (৫) — WhatsApp-এর সার্চ ফিল্ড
            // getTextBeforeCursor-এ null দেয় (Telegram/
            // Messenger "" দেয়), তাই এখানে এলে অটো-শিফট
            // বন্ধ হয়ে যেত (ছোট হাতের টাইপ + খালি তীর)।
            // Gboard-ধাঁচে ফিল্ডের caps-নির্দেশনা
            // (initialCapsMode) দেখো: sentence caps চাইলে
            // বাক্যের শুরু ধরে নাও।
            val caps = currentInputEditorInfo?.initialCapsMode ?: 0
            return (caps and TextUtils.CAP_MODE_SENTENCES) != 0
        }
        val before = beforeText
        if (before.isEmpty()) return true
        if (before.endsWith('\n')) return true
        val t = before.trimEnd()
        if (t.isEmpty()) return true
        // যতিচিহ্নের ঠিক পরেই স্পেস (বা ট্যাব) থাকতে হবে।
        if (!before.endsWith(' ') && !before.endsWith('\t')) return false
        return t.endsWith('.') || t.endsWith('।') || t.endsWith('?') || t.endsWith('!')
    }

    /** অটো-শিফট চালু কি না (শুধু ইংরেজি মোড, বাক্যের শুরু,
     *  মুরাদ নিজে অফ না করে থাকলে)। */
    private fun autoShiftActive(): Boolean =
        mode == Mode.ENGLISH && !autoShiftSuppressed && isSentenceStart()

    /** আসল Shift অবস্থা: হাতে চাপা Shift, ক্যাপস লক, বা অটো-শিফট। */
    private fun effectiveShift(): Boolean = shift || capsLock || autoShiftActive()

    /** v2.7.7 (১) — নম্বর কি (এক অক্ষরের 0–9 / ০–৯): Shift
     *  এদের উপর প্রযোজ্য নয় — লেবেলেও নয়, টাইপেও নয়। */
    private fun isDigitKey(def: KeyDef): Boolean =
        def.output.length == 1 && (def.output[0] in '0'..'9' || def.output[0] in '০'..'৯')

    /** অটো-ক্যাপিটাল শুধু ইংরেজি অক্ষরের কি-তে (a–z) — নম্বর/
     *  চিহ্নের কি-তে Shift-এর নিজের আউটপুটই থাকবে। */
    private fun isAutoCapitalLetter(def: KeyDef): Boolean =
        mode == Mode.ENGLISH && def.output.length == 1 && def.output[0] in 'a'..'z'

    /** v2.7.6 — Shift কি-র ব্যাকগ্রাউন্ড: বর্ডার নেই (v2.7.5-এর
     *  ২dp বর্ডার ভুল ছিল — মুরাদ বর্ডার চাননি); চালু থাকলে
     *  (হাতে Shift / অটো-শিফট / ক্যাপস লক) ভেতরটা ভরা
     *  (ইনফিল), বন্ধ থাকলে ট্রান্সপারেন্ট। */
    /** v2.7.8 (১) — Shift বাটন সবসময় স্বচ্ছ (অন্য অক্ষরের
     *  কি-র মতো): কোনো বর্ডার নেই, চালু থাকলেও ধূসর ভরাট
     *  নেই। শুধু তীরের আইকন বদলায় (refreshShiftVisual) —
     *  চালু থাকলে ভরা তীর, না থাকলে আউটলাইন তীর। `active`
     *  প্যারামিটারটা কল-সাইট অপরিবর্তিত রাখতে রাখা হয়েছে।
     *  (v2.7.5-এর বর্ডার আর v2.7.6-এর "চালু থাকলে ভেতরটা
     *  ভরা" — দুটোই মুরাদের কথার ভুল বোঝা ছিল।) */
    private fun shiftKeyBackground(active: Boolean): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = keyCornerRadius()
            setColor(Color.TRANSPARENT)
        }

    /** কি-র কোণার গোল: কি-শেপ সেটিং মানে (Rounded → ১০dp,
     *  Square → ০)। স্পেস/Shift/Enter-এর ব্যাকগ্রাউন্ডে ব্যবহার
     *  হয় (v2.7.6 — স্পেসে 0f হার্ডকোড করা ছিল বলে Rounded-এও
     *  স্কয়ার থাকত)। */
    private fun keyCornerRadius(): Float =
        if (keyShape == "square") 0f else dp(10).toFloat()

    /** v2.7.5 — Space বারের ভরাট: হালকা ধূসর (বর্ডার নেই)।
     *  v2.7.42 (4) — ~৪০% অস্বচ্ছ (alpha 0x66) — ধূসর ফিকে,
     *  শুধু লেবেলটাই (English (US) / বাংলা (বাংলাদেশ)) চোখে পড়ে। */
    private fun spaceFillColor(): Int {
        val c = specialBg()
        return (c and 0x00FFFFFF) or (0x66 shl 24)
    }

    // v2.7.19 (৪) — কি-র বর্ডার-ড্রয়েবলগুলো মোছা হলো
    // (enterBorderBackground / padKeyBorderBackground /
    // enterBorderWidthPx): কোনো কি-তেই আর বর্ডার নেই।

    // v2.7.31 — এখানে শুধু-তীরের ফাংশনটা ছিল (নিজের আলাদা
    // ক্যাশে ছিল) — তোলা হলো। তীর+লেবেলের একটাই ফাংশন এখন
    // refreshShiftVisual() (onUpdateSelection-এর ঠিক নিচে)।

    /** v2.7.8 (৫) — কি-র লেবেলের হিসাব এক জায়গায়: addRow-এ
     *  নতুন কি বানানোর সময় আর refreshLetterLabelsInPlace()-এ
     *  জায়গাতেই লেবেল বদলানোর সময় — দুটোতেই হুবহু একই
     *  লেবেল আসবে (নম্বর কি-তে Shift নয়, বাংলায় Shift-সারি,
     *  ইংরেজিতে শিফট থাকলে বড় হাতের, না থাকলে ছোট হাতের)। */
    /** v2.7.10 (২) — ডিকশনারি Add মোডে অক্ষরের লেবেল
     *  অ্যাপের ফিল্ডের অটো-শিফট নয়, শুধু হাতে চাপা Shift/
     *  ক্যাপস লক দেখায় — Add-এর ঘরে প্রথম অক্ষর যাতে বড়
     *  হাতের না হয়ে যায়; বাকি সব মোডে effectiveShift()।
     *  (mode == dictAddLang শাখাটা Add-এর সারি বানানোর সময়
     *  temp-switch-এর জন্য — তখনো অ্যাপের অটো-শিফট নয়।) */
    private fun labelShiftActive(): Boolean =
        if (dictAddMode && (mode == Mode.DICTIONARY || mode == dictAddLang)) (shift || capsLock) else effectiveShift()

    // v2.7.31 — লেবেলের মানটা কলার থেকে আসে (refreshShiftVisual
    // একই মুহূর্তের একই হিসাব পাঠায়); সারি বানানোর সময়
    // (addRow) ওই মুহূর্তের হিসাবে লেবেল — নিচের wrapper।
    private fun labelForKey(def: KeyDef, labelShift: Boolean): String =
        if (isDigitKey(def)) {
            def.output
        } else if (mode == Mode.BANGLA) {
            // v2.7.18 (৫) — কার-রো-র সেলের লেবেল পুরো রূপ
            // ("কি", "কা") — output শুধু কার-চিহ্ন ("ি", "া")।
            // সাধারণ বাংলা কি-তে label == output, তাই ফল একই।
            if (labelShift) def.shiftLabel ?: def.label else def.label
        } else if (labelShift && def.shiftLabel != null) {
            def.shiftLabel
        } else if (def.output.length == 1 && def.output[0] in 'a'..'z') {
            def.label
        } else {
            def.label.uppercase()
        }

    private fun labelForKey(def: KeyDef): String = labelForKey(def, labelShiftActive())

    /** v2.7.8 (৫) — অক্ষরের লেবেল জায়গাতেই বদলাও, সারি নতুন
     *  করে না বানিয়ে: removeAllViews() করলে ঠিক সেই মুহূর্তে
     *  আসা দ্রুত দ্বিতীয় ট্যাপের ভিউটা নষ্ট হয়ে ট্যাপটা হারিয়ে
     *  যায় (v2.7.7-এর ১৫ নম্বর কাজের বাগ — 'HI'-তে I ওঠে না)।
     *  শুধু ইংরেজি/চিহ্নের সারিতে চলে — বাংলায় Shift-সারি
     *  আলাদা KeyDef দিয়ে বানানো বলে rebuild-ই লাগে। */
    // v2.7.31 — লেবেলের মানটা refreshShiftVisual() থেকে আসে
    // (একই মুহূর্তের একই হিসাব); এখানে আর নিজে হিসাব হয় না,
    // ক্যাশেও লেখা হয় না — ক্যাশে শুধু refreshShiftVisual()-এ।
    private fun refreshLetterLabelsInPlace(labelShift: Boolean) {
        for ((labelView, def) in letterKeyViews) {
            labelView.text = labelForKey(def, labelShift)
        }
    }

    /** v2.7.6 — শুধু অক্ষরের সারিগুলো জায়গাতেই নতুন করে
     *  বানাও (টুলবার/স্ট্রিপ/প্যানেল অক্ষত থাকে) — বাংলায়
     *  Shift সারি বদলায় বলে অক্ষর বসার পর এটা লাগে; পুরো
     *  কীবোর্ড rebuild (refreshKeyboard) করলে দ্রুত
     *  টাইপিংয়ে পরের ট্যাপ হারিয়ে যেত। */
    private fun refreshRowsInPlace() {
        val container = rowsContainerView as? LinearLayout ?: return
        // v2.7.8 (৫) — পুরনো সারি মুছলে লেবেল-রেজিস্ট্রিও
        // মুছবে — নইলে নষ্ট ভিউয়ের text বদলাতে গিয়ে ভুল হবে।
        letterKeyViews.clear()
        keyViewDefs.clear()
        // v2.7.31 — সারি আবার বানালে Shift কি-ও নতুন ভিউ হয়;
        // লেজের refreshShiftVisual(fromRowRebuild = true) নতুন
        // ভিউয়ে তীর বসিয়ে দেবে (লেবেল বিল্ডেই ঠিক আছে)।
        container.removeAllViews()
        when (mode) {
            Mode.BANGLA, Mode.ENGLISH -> addLetterRows(container)
            Mode.SYMBOLS -> addSymbolRows(container)
            Mode.EMOJI -> addEmojiRows(container)
            Mode.CLIPBOARD -> addClipboardRows(container)
            Mode.DICTIONARY -> addDictionaryRows(container)
            Mode.PHRASES -> addPhraseRows(container)
        }
        // v2.7.31 — নতুন ভিউয়ে তীর বসাও (লেবেল বিল্ডের সময়েই
        // ঠিক মান দিয়ে বানানো হয়েছে — এখানে আবার বদলাতে গেলে
        // বাংলায় rebuild-এর লুপ হতো)।
        refreshShiftVisual(fromRowRebuild = true)
    }

    private fun onCharKey(def: KeyDef) {
        closeToolbarPanel()
        dismissAltPopup()
        // v2.7.10 (২) — ডিকশনারি Add মোডে অক্ষর অ্যাপের
        // ফিল্ডে নয়, Add-এর ফোকাস করা ঘরে বসে (কীবোর্ডের
        // ভেতরে) — অ্যাপের input connection লাগে না।
        if (mode == Mode.DICTIONARY && dictAddMode) {
            dictCommitChar(def)
            return
        }
        val ic = currentInputConnection ?: return
        // v2.7.18 — স্ট্রিপ নিয়ম: অক্ষর টাইপ শুরু হলেই
        // স্ট্রিপ সাজেশন অবস্থায় যায় (টুলবার ফেরে শুধু স্পেসে)।
        // v2.7.26 (L5) — নতুন অক্ষর টাইপ করলেই latch খোলে:
        // সাজেশন আবার চালু হয় (আগের মতোই)।
        if (mode == Mode.BANGLA || mode == Mode.ENGLISH) {
            stripTypingActive = true
            stripLatchedToMenus = false
        }
        pushUndoSnapshot()
        // v2.7.4 — অটো-ক্যাপিটাল: বাক্যের শুরুতে (শুধু ইংরেজি,
        // শুধু অক্ষরের কি) Shift যেন চালু — নম্বর/চিহ্নের কি-তে
        // হাতে চাপা Shift-এর আউটপুটই থাকবে।
        // v2.7.5 — ক্যাপস লক থাকলে সেটাই জেতে; অক্ষর বসলে
        // ক্যাপস লক অফ হয় না (শুধু Shift চাপলেই অফ)।
        // v2.7.7 (১) — নম্বর কি-তে Shift প্রযোজ্য নয়:
        // Shift+1 চাপলেও "1" বসবে, "!" নয়।
        val effShift = (capsLock || shift || (autoShiftActive() && isAutoCapitalLetter(def))) && !isDigitKey(def)
        var out = if (effShift) def.shiftOutput ?: def.output else def.output
        var outIsConsonant = if (effShift) def.shiftIsConsonant else def.isConsonant
        var outIsPreBase = if (effShift) def.shiftIsPreBase else def.isPreBase
        // v2.7.17 (২) — Gboard-ধাঁচে কার-রূপ: বাংলায় Shift বন্ধ
        // থাকলে ব্যঞ্জনবর্ণের ঠিক পরে স্বরবর্ণের কি চাপলে পূর্ণ
        // স্বরবর্ণ নয়, তার কার-রূপ বসবে (ক + আ = কা, ক + ই = কি);
        // অ-র কার নেই বলে ব্যঞ্জনবর্ণের পরে অ চাপলে কিছুই বসবে
        // না (অন্তর্নিহিত স্বর আগেই আছে)। শব্দের শুরুতে, স্পেস/
        // বিরামচিহ্নের পরে, স্বরবর্ণের পরে, কার-চিহ্নের পরে বা
        // হসন্তের পরে পূর্ণ স্বরবর্ণই বসবে (আগের মতোই)।
        if (mode == Mode.BANGLA && !effShift && out.length == 1 &&
            out[0] in "অআইঈউঊঋএঐওঔ"
        ) {
            // v2.7.18 (৫) — কার বাতিলের পরের একটা স্বরবর্ণ
            // পূর্ণ বসবে (ক + ই = কই, কি নয়) — একবারের
            // নিয়ম; ফ্ল্যাগটা এই স্বরবর্ণেই ক্লিয়ার হয়।
            val dismissedOnce = karDismissedOnce
            karDismissedOnce = false
            if (!dismissedOnce) {
                val beforeText = ic.getTextBeforeCursor(2, 0)?.toString()
                if (endsWithKarBaseConsonant(beforeText)) {
                    if (out == "অ") return
                    val kar = karForVowel(out)
                    if (kar != null) {
                        out = kar
                        outIsConsonant = false
                        outIsPreBase = kar == "ি" || kar == "ে" || kar == "ৈ"
                    }
                }
            }
        }

        // v2.7.42 (1c-iii) — মিররের ডেল্টা: commitBangla-র
        // আগের pendingPreBase ধরে রাখো (কার-ডেল্টা হিসাবের জন্য)।
        val prePending = pendingPreBase
        if (mode == Mode.BANGLA) {
            commitBangla(out, outIsConsonant, outIsPreBase)
        } else {
            ic.commitText(out, 1)
        }
        // v2.7.42 (1c-iii) — কমিটের পর মিরর আপডেট করো:
        // composing-এ গেলে (pendingPreBase ঝুলে থাকলে) মিরর
        // বাতিল — getTextBeforeCursor কম্পোজিং লেখা ধরে কিনা
        // অনিশ্চিত, তাই নিরাপদে বাতিল; নইলে ডেল্টা যোগ করো।
        if (pendingPreBase != null) {
            fieldTextMirror = null
        } else if (fieldTextMirror != null) {
            val delta = if (mode == Mode.BANGLA) {
                if (outIsPreBase) (prePending ?: "") + out
                else if (prePending != null) { if (outIsConsonant) out + prePending else prePending + out }
                else out
            } else out
            fieldTextMirror = (fieldTextMirror!! + delta).takeLast(500)
        }

        // v2.7.18 (৫) — কার-রো আপডেট: বাংলা letter মোডে
        // (shift OFF) ব্যঞ্জন টাইপের পর উপরের সারি সেই
        // ব্যঞ্জনের কার-রূপ হয়; স্বরবর্ণ/কার টাইপের পর সারি
        // আবার স্বরবর্ণে ফেরে। কার-সেলের ট্যাপও এখান দিয়েই
        // সারি ফেরায় (output কার-চিহ্ন, ব্যঞ্জন নয়)।
        if (mode == Mode.BANGLA && !effShift) {
            val karBase = karBaseForOutput(def)
            if (karBase != null) {
                karDismissedOnce = false
                if (karRowConsonant != karBase) {
                    karRowConsonant = karBase
                    requestKarRowRefresh()
                }
            } else if (karRowConsonant != null) {
                karRowConsonant = null
                requestKarRowRefresh()
            }
        }

        // যেকোনো অক্ষর বসলেই অটো-শিফটের suppression রিসেট —
        // পরের বাক্যের শুরুতে আবার অটো-শিফট চালু হবে।
        autoShiftSuppressed = false
        if (effShift && !capsLock) {
            shift = false
            // v2.7.8 (৫) — সারি নতুন করে বানালে (removeAllViews)
            // দ্রুত দ্বিতীয় ট্যাপ হারিয়ে যায় ('HI'-তে I ওঠে
            // না): ইংরেজিতে লেবেল জায়গাতেই বদলাও (v2.7.6-এর
            // HH/HI ফিক্সের ধারাবাহিকতা); বাংলায় Shift-সারি
            // আলাদা বলে rebuild-ই লাগে।
            if (mode == Mode.BANGLA) requestRowsRefresh() else refreshShiftVisual()
        }
        updateSuggestions()
    }

    private fun onSpecialKey(type: SpecialKey) {
        // v2.7.41 (1) — Mode বাটন: প্যানেল টগল — closeToolbarPanel()
        // (নিচে) মোড-প্যানেলও বন্ধ করে, তাই টগলের আগে এখানেই
        // ধরা হলো; নইলে খোলা প্যানেলে Mode চাপলে বন্ধ না হয়ে
        // আবার খুলত।
        if (type == SpecialKey.MODE) {
            dismissAltPopup()
            toggleModePanel()
            return
        }
        closeToolbarPanel()
        dismissAltPopup()
        val ic = currentInputConnection
        // v2.7.10 (২) — ডিকশনারি Add মোডে বিশেষ কি-গুলো
        // অ্যাপের ফিল্ডে নয়, Add-এর ঘরে কাজ করে: LANG = Add-এর
        // ভাষা বদলায়; SYMBOLS = চিহ্নের কীবোর্ড খোলে (v2.7.12);
        // EMOJI যাওয়া যাবে না (আগে Save/Cancel করতে হবে);
        // ENTER = Save; SPACE/DOT = ঘরে বসে;
        // DELETE = ঘরের লেখা মোছে। SHIFT এই শাখায় পড়ে না —
        // আগের মতোই টগল হয়; ABC = চিহ্নের কীবোর্ড থেকে অক্ষরে ফেরে।
        if (mode == Mode.DICTIONARY && dictAddMode) {
            when (type) {
                SpecialKey.LANG -> {
                    dictFlushPendingPreBase()
                    dictAddLang = if (dictAddLang == Mode.BANGLA) Mode.ENGLISH else Mode.BANGLA
                    shift = false
                    capsLock = false
                    autoShiftSuppressed = false
                    requestRowsRefresh()
                    return
                }
                SpecialKey.SYMBOLS -> {
                    // v2.7.12 (২) — Add মোডেও ?123 চাপলে
                    // চিহ্নের কীবোর্ড (সিম্বল পেজ / নম্বর প্যাড)
                    // খুলবে — চিহ্নের কি-গুলো Add-এর সক্রিয়
                    // ঘরেই বসবে (dictCommitChar পথে); ABC-তে
                    // অক্ষরে ফেরা যায়।
                    dictAddSymbols = true
                    symbolsPage = 0
                    requestRowsRefresh()
                    return
                }
                SpecialKey.EMOJI -> {
                    toast("Save or cancel the dictionary entry first")
                    return
                }
                SpecialKey.ABC -> {
                    // v2.7.12 (২) — চিহ্নের কীবোর্ড খোলা
                    // থাকলে ABC চাপলে অক্ষরে ফেরা যায়
                    // (ডিকশনারি থেকে বের হয় না)।
                    if (dictAddSymbols) {
                        dictAddSymbols = false
                        requestRowsRefresh()
                        return
                    }
                }
                SpecialKey.SYMBOLS_PAGE -> {
                    // v2.7.12 (২) — চিহ্নের দুই পেজের মধ্যে
                    // টগল (নম্বর প্যাড ↔ বাকি চিহ্ন)।
                    if (dictAddSymbols) {
                        symbolsPage = 1 - symbolsPage
                        requestRowsRefresh()
                        return
                    }
                }
                SpecialKey.ENTER -> {
                    dictSaveEntry()
                    return
                }
                SpecialKey.SPACE -> {
                    dictCommitText(" ")
                    return
                }
                SpecialKey.DOT -> {
                    dictCommitText(if (dictAddLang == Mode.BANGLA) "।" else ".")
                    return
                }
                SpecialKey.DELETE -> {
                    dictDeleteChar()
                    return
                }
                else -> {}
            }
        }
        // v2.7.18 — স্ট্রিপ নিয়ম: টুলবার ফেরে শুধু স্পেসে।
        if (type == SpecialKey.SPACE) stripTypingActive = false
        // v2.7.18 (৫) — কার-রো/বাতিল-ফ্ল্যাগ: স্পেস/ডট/
        // এন্টার/ডিলিট চাপলে কার-রো সরে যায় (এগুলো নিজে
        // সারি রিবিল্ড করে না, তাই এখানে রিফ্রেশ লাগে)।
        if (type == SpecialKey.SPACE || type == SpecialKey.DOT ||
            type == SpecialKey.ENTER || type == SpecialKey.DELETE
        ) {
            if (karRowConsonant != null || karDismissedOnce) {
                karRowConsonant = null
                karDismissedOnce = false
                requestKarRowRefresh()
            }
        }
        // v2.7.18 (৫) — শিফট/ভাষা/মোড-বদল নিজেই সারি
        // রিবিল্ড করে — কার-রো/বাতিল-ফ্ল্যাগ শুধু সাফ করলেই
        // হবে। মোড-বদলে (সিম্বল/ইমোজি/ক্লিপবোর্ড/ডিকশনারি/
        // ABC) স্ট্রিপ-টাইপিং অবস্থাও সাফ হয় (ফিরে এলে
        // টুলবার দেখাবে) — শিফট/ভাষা বদলে স্ট্রিপ অক্ষত থাকে।
        if (type == SpecialKey.SHIFT || type == SpecialKey.LANG ||
            type == SpecialKey.SYMBOLS || type == SpecialKey.SYMBOLS_PAGE ||
            type == SpecialKey.ABC || type == SpecialKey.EMOJI ||
            type == SpecialKey.CLIPBOARD || type == SpecialKey.DICTIONARY ||
            type == SpecialKey.PHRASES
        ) {
            karRowConsonant = null
            karDismissedOnce = false
        }
        if (type == SpecialKey.SYMBOLS || type == SpecialKey.SYMBOLS_PAGE ||
            type == SpecialKey.ABC || type == SpecialKey.EMOJI ||
            type == SpecialKey.CLIPBOARD || type == SpecialKey.DICTIONARY ||
            type == SpecialKey.PHRASES
        ) {
            stripTypingActive = false
        }
        when (type) {
            SpecialKey.SHIFT -> {
                // v2.7.5 — ক্যাপস লক (Gboard-ধাঁচে): ৩৫০ms-এর
                // ভেতরে দ্বিতীয় ট্যাপ = ক্যাপস লক টগল (সব অক্ষর
                // বড় হাতের, শুধু Shift চাপলেই অফ); একক ট্যাপ =
                // শুধু পরের অক্ষর বড় হাতের (আগের মতো)। ক্যাপস
                // লক চালু থাকলে একক ট্যাপে সেটা বন্ধ হয়।
                val now = SystemClock.uptimeMillis()
                val doubleTap = now - lastShiftTapTime < 350L
                lastShiftTapTime = now
                if (doubleTap) {
                    capsLock = !capsLock
                    shift = false
                    autoShiftSuppressed = false
                } else if (capsLock) {
                    capsLock = false
                    shift = false
                } else if (autoShiftActive() && !shift) {
                    // v2.7.4 — অটো-শিফট চালু থাকলে (বাক্যের শুরু)
                    // Shift চাপা মানে সেটা অফ করা — মুরাদের ইচ্ছাই
                    // জিতবে; নইলে আগের মতো টগল।
                    autoShiftSuppressed = true
                } else {
                    shift = !shift
                }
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
                        // v2.7.42 (1c-iii) — মিরর থেকে এক অক্ষর কমাও।
                        if (ic != null && fieldTextMirror != null) fieldTextMirror = fieldTextMirror!!.dropLast(1)
                    }
                }
                // v2.7.4 — মুছে বাক্যের শুরুতে ফিরলে অটো-শিফট
                // আবার চালু হবে (suppression রিসেট)।
                autoShiftSuppressed = false
                // v2.7.23 (৬) — শব্দ মুছে খালি হলে স্ট্রিপ
                // মেনুতে ফেরে (স্পেসের মতো): WhatsApp সার্চে
                // শব্দ মুছে খালি করলেও স্ট্রিপ সাজেশনে আটকে
                // থাকত। শুধু DELETE-এই — "."-এর পর (ডিলিট
                // নয়) আগের মতোই সাজেশনে থাকে (v2.7.18)।
                if (currentWord().isEmpty()) stripTypingActive = false
                updateSuggestions()
            }
            SpecialKey.KAR_CANCEL -> dismissKarRow()
            SpecialKey.LANG -> {
                flushPending()
                mode = if (mode == Mode.BANGLA) Mode.ENGLISH else Mode.BANGLA
                lastLangMode = mode
                shift = false
                capsLock = false
                autoShiftSuppressed = false
                refreshKeyboard()
            }
            SpecialKey.SYMBOLS -> {
                flushPending()
                mode = Mode.SYMBOLS
                symbolsPage = 0
                shift = false
                capsLock = false
                autoShiftSuppressed = false
                toolbarPanelOpen = false
                refreshKeyboard()
            }
            SpecialKey.SYMBOLS_PAGE -> {
                // নম্বর প্যাড ↔ চিহ্নের পেজ।
                symbolsPage = 1 - symbolsPage
                refreshKeyboard()
            }
            SpecialKey.ABC -> {
                flushPending()
                mode = lastLangMode
                clipboardEditMode = false
                toolbarPanelOpen = false
                shift = false
                capsLock = false
                autoShiftSuppressed = false
                refreshKeyboard()
            }
            SpecialKey.EMOJI -> {
                flushPending()
                mode = Mode.EMOJI
                toolbarPanelOpen = false
                refreshKeyboard()
            }
            SpecialKey.CLIPBOARD -> {
                flushPending()
                mode = Mode.CLIPBOARD
                toolbarPanelOpen = false
                refreshKeyboard()
            }
            SpecialKey.DICTIONARY -> {
                flushPending()
                mode = Mode.DICTIONARY
                toolbarPanelOpen = false
                refreshKeyboard()
            }
            SpecialKey.PHRASES -> {
                flushPending()
                mode = Mode.PHRASES
                toolbarPanelOpen = false
                refreshKeyboard()
            }
            SpecialKey.SPACE -> {
                flushPending()
                // v2.7.13 (১) — শব্দ শেষ হলো: শেখো (ফ্রিকোয়েন্সি + bigram)।
                learnCurrentWord()
                pushUndoSnapshot()
                ic?.commitText(" ", 1)
                // v2.7.42 (1c-iii) — মিররে স্পেস যোগ করো।
                if (ic != null && fieldTextMirror != null) fieldTextMirror = (fieldTextMirror!! + " ").takeLast(500)
                updateSuggestions()
            }
            SpecialKey.DOT -> {
                flushPending()
                // v2.7.13 (১) — শব্দ শেষ হলো: শেখো।
                learnCurrentWord()
                pushUndoSnapshot()
                ic?.commitText(if (mode == Mode.BANGLA) "।" else ".", 1)
                // v2.7.42 (1c-iii) — মিররে ডট/দাঁড়ি যোগ করো।
                if (ic != null && fieldTextMirror != null) fieldTextMirror = (fieldTextMirror!! + if (mode == Mode.BANGLA) "।" else ".").takeLast(500)
                updateSuggestions()
            }
            SpecialKey.ENTER -> {
                flushPending()
                // v2.7.13 (১) — শব্দ শেষ হলো: শেখো।
                learnCurrentWord()
                ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
                ic?.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
                // v2.7.42 (1c-iii) — Enter-এর পর ফিল্ডের লেখা
                // এডিটর বদলায় (নতুন লাইন/সাবমিট) — মিরর বাতিল।
                fieldTextMirror = null
            }
            SpecialKey.MIC -> toggleVoiceTyping()
            // v2.7.41 (1) — MODE এখানে আসে না (ফাংশনের শুরুতে
            // ধরা হয় — toggleModePanel); when exhaustive রাখতে
            // শুধু এই শাখাটা আছে।
            SpecialKey.MODE -> { }
            SpecialKey.GRAMMAR -> runGrammarFix()
            SpecialKey.TONE -> runToneChange()
            SpecialKey.REWRITE -> runRewrite()
            SpecialKey.ASKAI -> runAskAi()
            SpecialKey.TRANSLATE -> runTranslate()
            SpecialKey.SETTINGS -> openSettings()
            SpecialKey.PASTE -> doPaste()
            SpecialKey.COPY -> doCopy()
            SpecialKey.CUT -> doCut()
            SpecialKey.UNDO -> doUndo()
            SpecialKey.REDO -> doRedo()
            SpecialKey.SELECT_ALL -> selectAllText()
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

    /** v2.7.17 (২) — কার-রূপের জন্য ব্যঞ্জনবর্ণ: isBengaliConsonant-এর
     *  সেট + ৎ (স্পেকের rows 2–5-এর তালিকা অনুযায়ী); ং/ঃ-এর পরে
     *  কার বসে না বলে ওরা এই সেটে নেই। */
    private fun isKarBaseConsonant(ch: Char): Boolean =
        isBengaliConsonant(ch) || ch == '\u09CE'

    /** v2.7.17 (২) — পূর্ণ স্বরবর্ণ → তার কার-রূপ (Gboard-ধাঁচে)।
     *  অ-র কোনো কার নেই (null ফেরে → ব্যঞ্জনবর্ণের পরে অ চাপলে
     *  কিছুই বসবে না)। */
    private fun karForVowel(vowel: String): String? = when (vowel) {
        "আ" -> "া"
        "ই" -> "ি"
        "ঈ" -> "ী"
        "উ" -> "ু"
        "ঊ" -> "ূ"
        "ঋ" -> "ৃ"
        "এ" -> "ে"
        "ঐ" -> "ৈ"
        "ও" -> "ো"
        "ঔ" -> "ৌ"
        else -> null
    }

    /** v2.7.17 (২) — ফিল্ডের শেষ grapheme-টা কার-রূপের যোগ্য
     *  ব্যঞ্জনবর্ণ কি না: ড়/ঢ়/য় Layouts.kt-তে ড + নুকতা
     *  (U+09BC) হিসেবে থাকে, তাই শেষ অক্ষর নুকতা হলে তার
     *  আগেরটা দেখতে হয়। */
    private fun endsWithKarBaseConsonant(before: CharSequence?): Boolean {
        if (before.isNullOrEmpty()) return false
        val last = before[before.length - 1]
        if (last == '\u09BC' && before.length >= 2) {
            return isKarBaseConsonant(before[before.length - 2])
        }
        return isKarBaseConsonant(last)
    }

    /** v2.7.18 (৫) — কার-রো-র ১০ সেল: [খালি ব্যঞ্জন, ব্যঞ্জন+া,
     *  +ি, +ী, +ু, +ূ, +ে, +ৈ, +ো, +ৌ] — স্বরবর্ণের ক্রমে
     *  (অ আ ই ঈ উ ঊ এ ঐ ও ঔ)। প্রথম সেলটা KAR_CANCEL
     *  (খালি ব্যঞ্জন চাপলে কার-রো সরে যায়); বাকি ৯টা কার-সেল
     *  (label পুরো রূপ "কি", output শুধু কার "ি" — ি/ে/ৈ
     *  pre-base, commitBangla পথে বসে)। */
    private fun karRowDefs(consonant: String): List<UiKey> {
        val kars = listOf(
            "া" to false, "ি" to true, "ী" to false, "ু" to false,
            "ূ" to false, "ে" to true, "ৈ" to true, "ো" to false, "ৌ" to false
        )
        val cells = mutableListOf<UiKey>()
        cells.add(UiKey.Special(SpecialKey.KAR_CANCEL, consonant, 1.0f, textSizeSp = keyFontSizeSp))
        for ((kar, preBase) in kars) {
            cells.add(UiKey.Char(KeyDef(consonant + kar, kar, isPreBase = preBase)))
        }
        return cells
    }

    /** v2.7.18 (৫) — টাইপ করা কি-টা কার-রো খোলার মতো ব্যঞ্জন
     *  কিনা: একক কার-বেইজ ব্যঞ্জন (ড়/ঢ়/য় নুকতাসহ), বা
     *  shiftRow3-র ক্ষ (যুক্তাক্ষর; v2.7.19-এ row5 থেকে তোলা)। */
    private fun karBaseForOutput(def: KeyDef): String? {
        val out = def.output
        val base = out.removeSuffix("\u09BC")
        return when {
            base.length == 1 && isKarBaseConsonant(base[0]) -> out
            out == "ক্ষ" -> out
            else -> null
        }
    }

    /** v2.7.18 (৫) — কার-রো বাতিল: সারি আবার স্বরবর্ণে ফেরে;
     *  পরের একটা স্বরবর্ণ পূর্ণ বসবে (one-shot)। কার না
     *  থাকলে কিছু করে না। */
    private fun dismissKarRow() {
        if (karRowConsonant == null && !karDismissedOnce) return
        karRowConsonant = null
        karDismissedOnce = true
        requestKarRowRefresh()
    }

    /** v2.7.9 (১) — rebuild স্থগিত করা যায়: কোনো pointer
     *  ডাউন থাকলে ভিউ নতুন করে বানালে চলমান টাচের ভিউ
     *  নষ্ট হয়ে ট্যাপ হারায় — তাই সব pointer উঠলে তবে
     *  বানাবে (noteTouchUp থেকে চলে); না থাকলে এখনই। */
    private fun refreshKeyboard() {
        if (activeTouchPointers.isEmpty()) refreshKeyboardNow()
        else pendingKeyboardRefresh = true
    }

    private fun refreshKeyboardNow() {
        dismissAltPopup()
        stopHoldRepeat()
        setInputView(buildView())
        // v2.7.20 (4) — built view's fingerprint updated: the
        // fingerprint now includes mode, so a manual mode change
        // (e.g. ?123) followed by refresh must not cause another
        // rebuild on the next onStartInputView.
        lastBuiltLayoutFingerprint = currentLayoutFingerprint()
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
            toast("Clipboard is empty")
            return
        }
        pushUndoSnapshot()
        currentInputConnection?.commitText(text, 1)
        SettingsStore.addClipboardItem(this, text)
        // v2.5.14 — টুলবারের 📥 দিয়ে পেস্ট করলেও চিপে আর দেখাবে না।
        lastPastedClipboardText = text
        clipboardChipDirty = true
        updateSuggestions()
    }

    /** v2.7.40 (2) — Copy: সিলেকশন থাকলে সিলেক্ট করা অংশ,
     *  না থাকলে ফিল্ডের পুরো লেখা (Copy All); ফিল্ড খালি
     *  থাকলে কপি করার কিছু নেই। ক্লিপবোর্ডে বসানো হয় —
     *  clipboardListener নিজে থেকে চিপ + হিস্ট্রি আপডেট
     *  করে। নোটিশ: উপরের ব্যানারে (toast), সাজেশন বারে নয়। */
    private fun doCopy() {
        val target = readCopyCutTarget()
        if (target == null) {
            toast("কপি করার মতো কিছু নেই")
            return
        }
        copyToClipboard(target.text)
        toast("কপি করা হয়েছে")
    }

    /** v2.7.40 (2) — Cut: সিলেকশন থাকলে সিলেক্ট করা অংশ
     *  কপি করে মুছে ফেলো; না থাকলে ফিল্ডের পুরো লেখা কপি
     *  করে এক ক্লিকে মুছে ফেলো (Cut All — Select All +
     *  Backspace লাগে না)। মোছার আগে undo-স্ন্যাপশট, যাতে
     *  Undo-তে ফেরানো যায়। ফিল্ড খালি থাকলে কাট করার
     *  কিছু নেই। নোটিশ: উপরের ব্যানারে (toast)। */
    private fun doCut() {
        val target = readCopyCutTarget()
        if (target == null) {
            toast("কাট করার মতো কিছু নেই")
            return
        }
        pushUndoSnapshot()
        copyToClipboard(target.text)
        val ic = currentInputConnection
        if (target.isWholeField) {
            // পুরো ফিল্ড: সিলেকশন না করে সরাসরি মোছো (কিছু
            // ফিল্ডে setSelection কাজ করে না) — পড়া লেখার
            // দৈর্ঘ্য দিয়েই মোছো।
            val before = ic?.getTextBeforeCursor(100000, 0)?.length ?: 0
            val after = ic?.getTextAfterCursor(100000, 0)?.length ?: 0
            ic?.deleteSurroundingText(before, after)
        } else {
            // সিলেকশন: খালি কমিট করলেই সিলেকশন মুছে যায়।
            ic?.commitText("", 1)
        }
        toast("কাট করা হয়েছে")
        updateSuggestions()
    }

    /** v2.7.40 (2) — ক্লিপবোর্ডে লেখা বসাও (Copy/Cut-এর
     *  ভাগ করা অংশ)। */
    private fun copyToClipboard(text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        cm?.setPrimaryClip(ClipData.newPlainText("NexaKeyboard", text))
    }

    /** v2.7.40 (2) — ফিল্ড থেকে Copy/Cut-এর লক্ষ্য পড়ো:
     *  সিলেকশন → সেটাই; না থাকলে পুরো ফিল্ড; ফিল্ড খালি
     *  থাকলে null। সিদ্ধান্তটা pure copyCutTarget()-এ। */
    private fun readCopyCutTarget(): CopyCutTarget? {
        val ic = currentInputConnection ?: return null
        val selected = try { ic.getSelectedText(0)?.toString() } catch (e: Exception) { null }
        val before = try { ic.getTextBeforeCursor(100000, 0)?.toString() ?: "" } catch (e: Exception) { "" }
        val after = try { ic.getTextAfterCursor(100000, 0)?.toString() ?: "" } catch (e: Exception) { "" }
        return copyCutTarget(selected, before, after)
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
        // v2.7.7 (৯) — মাইক চাপলে (শোনা শুরু/থামা — দুই
        // চাপেই) ছোট একটা ভাইব্রেশন।
        vibrateMic()
        if (isVoiceListening) stopVoiceTyping() else startVoiceTyping()
    }

    /** v2.7.7 (৯) — মাইকের ভাইব্রেশন (~৫০ms): Vibrator
     *  সার্ভিস দিয়ে — ফোনের হ্যাপটিক সেটিং বন্ধ থাকলেও
     *  এটা ভাইব্রেট করে (performHapticFeedback নয়)। */
    private fun vibrateMic() {
        try {
            val vib = getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator ?: return
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                vib.vibrate(android.os.VibrationEffect.createOneShot(50, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(50)
            }
        } catch (e: Exception) {
        }
    }

    /** v2.6.0 — ভয়েস টাইপিং থামানো (ডিসপ্যাচার): Gemini-অডিও
     *  মোডে থাকলে অডিও-থামার ফ্লো, না থাকলে আগের recognizer ফ্লো। */
    private fun stopVoiceTyping() {
        if (voiceUseGeminiAudio) {
            stopGeminiAudioVoiceTyping()
            return
        }
        stopRecognizerVoiceTyping()
    }

    /** v2.7.41 (5) — চাংক-স্ট্রিমিংয়ের অবস্থা পরিষ্কার করো
     *  (নতুন সেশন শুরুতে / ক্যান্সেলে)। */
    private fun resetVoiceChunks() {
        voiceChunkTexts.clear()
        voiceChunkSentBytes = 0
        voiceChunkInFlight = false
        voiceChunkFailed = false
    }

    /** v2.7.41 (5) — রেকর্ডার একটা চাংক-সীমানা জানালো
     *  (রেকর্ড-থ্রেড থেকে আসে): মেইন থ্রেডে পোস্ট করে পাঠাও। */
    private fun onVoiceChunkCut(cutBytes: Int) {
        voiceDotsHandler.post { sendVoiceChunk(cutBytes) }
    }

    /** v2.7.41 (5) — একটা চাংক Gemini-কে পাঠাও: [sentBytes,
     *  cutBytes) টুকরো। একসাথে একটাই চাংক-কল চলে; ব্যস্ত
     *  থাকলে এই কাট বাদ যায় — পরের কাটে ওই অডিওটাও যাবে
     *  (sentBytes এগোয় শুধু সফল কলে)। ব্যর্থ হলে ফলব্যাকের
     *  জন্য ফ্ল্যাগ রাখো — অডিও হারাবে না, থামার সময় পুরো
     *  অডিও পাঠানো হবে। লাইভ-ইন্টারিম লেখা দেখানো হয় না
     *  (বাতিল করা পদ্ধতি — ফাইনাল লেখার লেটেন্সি কমে না,
     *  আর বাংলা রিকগনাইজার ভুল লেখা দেখায়)। */
    private fun sendVoiceChunk(cutBytes: Int) {
        if (!isVoiceListening || !voiceUseGeminiAudio) return
        val recorder = geminiAudioRecorder ?: return
        if (voiceChunkInFlight || voiceChunkFailed) return
        val session = geminiAudioSession
        val pcm = recorder.snapshotPcm()
        if (cutBytes <= voiceChunkSentBytes || cutBytes > pcm.size) return
        val key = SettingsStore.geminiKey(this)
        if (key.isBlank()) return
        voiceChunkInFlight = true
        val chunkWav = GeminiAudioRecorder.pcmToWavBytes(pcm.copyOfRange(voiceChunkSentBytes, cutBytes))
        GeminiClient.transcribeAudio(chunkWav, key, SettingsStore.tone(this) == "Original", SettingsStore.tone(this) == "Professional") { result ->
            if (session != geminiAudioSession) return@transcribeAudio
            voiceChunkInFlight = false
            when (result) {
                is GeminiClient.GeminiResult.Ok -> {
                    val text = result.text.trim()
                    if (text.isNotEmpty()) voiceChunkTexts.add(text)
                    voiceChunkSentBytes = cutBytes
                }
                is GeminiClient.GeminiResult.Fail -> {
                    voiceChunkFailed = true
                }
            }
        }
    }

    /** v2.7.41 (5) — Gemini-অডিও উত্তরের কমন হ্যান্ডলিং
     *  (থামার সময়ের ফুল-অডিও কল আর টেইল-কল — দুই পথেই):
     *  নতুন সেশন শুরু হয়ে গিয়ে থাকলে পুরনো উত্তর আর বসানো
     *  যাবে না। সফল হলে লেখা ফিল্ডে বসে; ব্যর্থ হলে কারণসহ
     *  জানিয়ে ফোনের ভয়েসে ফেরা হয়। */
    private fun onGeminiAudioResult(result: GeminiClient.GeminiResult, session: Int) {
        if (session != geminiAudioSession) return
        if (!isVoiceListening) stopMicAnimation()
        val target = currentInputConnection
        when (result) {
            is GeminiClient.GeminiResult.Ok -> {
                val text = result.text.trim()
                if (text.isNotEmpty() && target != null) {
                    pushUndoSnapshot()
                    target.commitText("$text ", 1)
                    updateSuggestions()
                } else if (target != null) {
                    // v2.7.8 (৮) — Gemini কিছু শোনেনি/কিছু
                    // লেখার মতো পায়নি: কিছুই বসবে না।
                    showVoiceNoInput()
                }
            }
            is GeminiClient.GeminiResult.Fail -> {
                // v2.7.5 — ব্যর্থতা নীরবে নয়: লম্বা টোস্টে
                // কারণসহ জানাও, তারপর ফোনের ভয়েসে ফেরো।
                // v2.7.43 (1) — Gemini এখন শুধু ফলব্যাক
                // (recognizer না থাকলে): recognizer থাকলে
                // তবেই ফোনের ভয়েসে ফেরো, নইলে শুধু জানাও।
                if (SpeechRecognizer.isRecognitionAvailable(this)) {
                    toast("Gemini audio failed (${result.reason}) — try speaking again with phone voice typing")
                    startRecognizerVoiceTyping()
                } else {
                    toast("Gemini audio failed (${result.reason})")
                }
            }
        }
    }

    /**
     * v2.6.0 — Gemini-অডিও থামানো: রেকর্ড থামিয়ে WAV bytes
     * পড়ে temp ফাইল মুছে ফেলো (অডিও ফোনে রাখা হয় না), তারপর
     * মাইক "লিখছে" অ্যানিমেশনে যায়, Gemini-কে ট্রান্সক্রাইব করতে দাও।
     * উত্তর এলে পুরো লেখা একবারে ফিল্ডে বসে (বলার সময় ফিল্ডে
     * কিছু ওঠে না — আগের commitVoiceBuffer আচরণের মতো)।
     * ব্যর্থ হলে পুরনো SpeechRecognizer ফ্লো শুরু হয়, যাতে
     * আবার বললেই লেখা ওঠে।
     * v2.7.41 (5) — চাংক-স্ট্রিমিং থাকলে থামার পর শুধু টেইল
     * পাঠানো হয় (নিচে দেখো) — ফুল-অডিও কল শুধু ফলব্যাকে।
     */
    private fun stopGeminiAudioVoiceTyping() {
        val recorder = geminiAudioRecorder
        geminiAudioRecorder = null
        voiceUseGeminiAudio = false
        isVoiceListening = false
        updateMicIcon()
        // v2.7.8 (৮) — থামার সময় recognizer-পথের বাফারও
        // পরিষ্কার থাকবে, যাতে আগের সেশনের লেখা এই নীরব
        // সেশনে (বা পরের সেশনে) না আসে।
        voiceSegments.clear()
        voicePendingPartial = null
        voiceSegmentSaved = ""
        val session = geminiAudioSession
        val wav = try {
            recorder?.stop()
        } catch (e: Exception) {
            null
        }
        if (wav == null || !wav.exists() || wav.length() <= 44) {
            // কিছু বলা হয়নি / রেকর্ড হয়নি — কিছুই বসবে না;
            // টুলবারে সংক্ষিপ্ত সময় "কোন ভয়েস ইনপুট পাওয়া
            // যায়নি" লেখা আসবে (v2.7.8 — টোস্ট নয়)।
            wav?.delete()
            showVoiceNoInput()
            return
        }
        val audioBytes = try {
            wav.readBytes()
        } catch (e: Exception) {
            null
        }
        wav.delete()
        if (audioBytes == null || audioBytes.size <= 44) {
            // v2.7.8 (৮) — পড়ার মতো অডিও নেই: কিছুই বসবে না।
            showVoiceNoInput()
            return
        }
        if (!wavSpeechLike(audioBytes)) {
            // v2.7.22 (2) — কথা নয় (খুব ছোট রেকর্ডিং / নীরব /
            // একটানা শব্দ): Gemini-কে ডাকলে সে মনগড়া লেখা
            // বানাত — তাই Gemini-কে না ডেকে, কিছু না বসিয়ে,
            // স্ট্রিপে জানিয়ে দাও (v2.7.8-এর RMS-গেটের বদলে)।
            showVoiceNoInput()
            return
        }
        val key = SettingsStore.geminiKey(this)
        if (key.isBlank()) {
            // থামার মাঝে কী মুছে গেলে Gemini-অডিও চলবে না —
            // পুরনো ফ্লো-ই চলবে।
            toast("No Gemini key set — phone voice typing will run")
            stopMicAnimation()
            startRecognizerVoiceTyping()
            return
        }
        startMicAnimationWriting()
        // v2.7.3 — Tone = Original হলে verbatim ট্রান্সক্রিপশন
        // (হুবহু লেখা, ব্যাকরণ ঠিক নয়); Refine হলে আগের মতো।
        // v2.7.4 — Professional হলে ট্রান্সক্রিপশনের পর প্রফেশনাল
        // ঢঙে নতুন করে লেখা (একটাই কল, postAudio-র প্রম্পটেই)।
        val verbatim = SettingsStore.tone(this) == "Original"
        val professional = SettingsStore.tone(this) == "Professional"
        // v2.7.41 (5) — চাংক-স্ট্রিমিং: বলার সময় সফল চাংক
        // থাকলে থামার পর শুধু শেষ টুকরোটা (টেইল) পাঠাতে হয় —
        // চাংকের লেখা + টেইলের লেখা জোড়া দিলেই পুরো লেখা।
        // টেইল খুব ছোট হলে (থামার ঠিক আগে কাটা হয়েছে) আর
        // কোনো কল লাগে না — চাংকের লেখাই বসে। চাংক না থাকলে
        // বা কোনো চাংক ব্যর্থ হলে আগের মতো পুরো অডিও পাঠানো হয়।
        val useChunks = voiceChunkTexts.isNotEmpty() && !voiceChunkFailed && voiceChunkSentBytes > 0
        if (useChunks) {
            val tailStart = (44 + voiceChunkSentBytes).coerceAtMost(audioBytes.size)
            val tailPcm = audioBytes.copyOfRange(tailStart, audioBytes.size)
            if (tailPcm.size < minVoiceTailBytes) {
                // টেইল প্রায় নেই — চাংকের লেখাই পুরো লেখা।
                onGeminiAudioResult(GeminiClient.GeminiResult.Ok(voiceChunkTexts.joinToString(" ")), session)
            } else {
                val tailWav = GeminiAudioRecorder.pcmToWavBytes(tailPcm)
                GeminiClient.transcribeAudio(tailWav, key, verbatim, professional) { result ->
                    if (session != geminiAudioSession) return@transcribeAudio
                    when (result) {
                        is GeminiClient.GeminiResult.Ok -> {
                            val tailText = result.text.trim()
                            val full = (voiceChunkTexts + listOf(tailText)).filter { it.isNotEmpty() }.joinToString(" ")
                            onGeminiAudioResult(GeminiClient.GeminiResult.Ok(full), session)
                        }
                        is GeminiClient.GeminiResult.Fail -> {
                            // টেইল ব্যর্থ — পুরো অডিও একবার
                            // পাঠিয়ে দেখো (আগের আচরণ)।
                            GeminiClient.transcribeAudio(audioBytes, key, verbatim, professional) { fullResult ->
                                onGeminiAudioResult(fullResult, session)
                            }
                        }
                    }
                }
            }
        } else {
            GeminiClient.transcribeAudio(audioBytes, key, verbatim, professional) { result ->
                onGeminiAudioResult(result, session)
            }
        }
    }

    /** v2.6.0 — ৪ মিনিটের সীমায় রেকর্ড নিজে থামলে থামার ফ্লো চালাও। */
    private fun onGeminiAudioMaxDuration() {
        if (!isVoiceListening || !voiceUseGeminiAudio) return
        toast("4 minutes up — writing…")
        stopVoiceTyping()
    }

    /** চূড়ান্তভাবে (recognizer) ভয়েস টাইপিং থামানো: restart রদ,
     *  recognizer destroy, মিউট খোলা, স্ট্যাটাস ও মাইক আইকন স্বাভাবিক।
     *  v2.7.44 (2) — graceful stop: সাথে সাথে destroy নয় —
     *  stopListening() ডেকে চলতি সেগমেন্টের onResults/onError-এর
     *  জন্য অপেক্ষা করা হয় (থামার সাথে সাথে মাইক চাপলে শেষের
     *  ২-৩ শব্দ বাদ যেত — destroy চলতি সেগমেন্টটাই মেরে
     *  ফেলত)। থামার সময় isVoiceListening সত্যি থাকে, যাতে
     *  listener-এর isCurrent() গার্ড onResults/onError মানে;
     *  ওরাই finishRecognizerStop() ডেকে থামা শেষ করে। ২
     *  সেকেন্ডে কিছু না এলে timeout-ই থামা শেষ করে। */
    private fun stopRecognizerVoiceTyping() {
        // ডাবল-ট্যাপ গার্ড: থামা চলতেই থাকলে আবার থামা নয়।
        if (voiceStopping) return
        voiceStopping = true
        voiceRestartRunnable?.let { voiceRestartHandler.removeCallbacks(it) }
        voiceRestartRunnable = null
        // চূড়ান্ত হচ্ছে দেখাও (লেখার অ্যানিমেশন)।
        startMicAnimationWriting()
        val rec = speechRecognizer
        if (rec == null) {
            finishRecognizerStop()
            return
        }
        try {
            rec.stopListening()
        } catch (e: Exception) {
            finishRecognizerStop()
            return
        }
        // চলতি সেগমেন্টের onResults/onError না এলে ২ সেকেন্ড
        // পরেও থামা শেষ হবেই (আটকে থাকবে না)।
        val timeout = Runnable { if (voiceStopping) finishRecognizerStop() }
        voiceStopTimeoutRunnable = timeout
        voiceRestartHandler.postDelayed(timeout, 2000)
    }

    /** v2.7.44 (2) — graceful stop-এর শেষ ধাপ (onResults /
     *  onError / timeout থেকে ডাকা হয়): থামা শেষ — recognizer
     *  destroy, মিউট খোলা, স্ট্যাটাস ও মাইক আইকন স্বাভাবিক,
     *  জমানো লেখা ঠিক করে বসানো। */
    private fun finishRecognizerStop() {
        if (!voiceStopping) return
        voiceStopping = false
        voiceStopTimeoutRunnable?.let { voiceRestartHandler.removeCallbacks(it) }
        voiceStopTimeoutRunnable = null
        isVoiceListening = false
        voiceDetectedLanguage = null
        voiceRestartAttempts = 0
        voiceUnknownErrorStreak = 0
        voiceErrorStreak = 0
        speechRecognizer?.destroy()
        speechRecognizer = null
        setVoiceBeepsMuted(false)
        updateMicIcon()
        // v2.5.11 — থামার সময় জমানো লেখা ঠিক করে বসাও (থাকলে)।
        // commitVoiceBuffer নিজেই মাইক অ্যানিমেশন বদলায় (লেখার
        // অ্যানিমেশন) বা বন্ধ করে, তাই এখানে কিছু ডাকা হয় না।
        commitVoiceBuffer()
    }

    // v2.7.13 (৩) — micButtonBg()/menuButtonBg() তোলা:
    // মাইক আর ☰-র গোল ব্যাকগ্রাউন্ড আর নেই (মুরাদ ১৭:৪০) —
    // দুটো বাটনই এখন অন্য টুলবার আইকনের মতো ট্রান্সপারেন্ট।

    /** টুলবারের মাইক আইকন: শুনতে থাকলে লাল tint, না শুনলে
     *  নরমাল ধূসর tint (v2.5.16 — WhatsApp-ধাঁচের vector
     *  আইকন, 🎤/🔴 emoji নয়)। */
    private fun updateMicIcon() {
        micButtonView?.setColorFilter(
            if (isVoiceListening) Color.parseColor("#FF3B30") else textColor()
        )
    }

    /** v2.7.5 — ভয়েস ক্যান্সেল: রেকর্ডিং থামাও, জমানো ভয়েস
     *  বাফার মুছে ফেলো, কিছুই লেখা বসবে না। Gemini "লিখছে"
     *  পর্যায়ে থাকলেও (উত্তর আসার আগে) ক্যান্সেল করলে ওই
     *  উত্তরের লেখা আর বসবে না (সেশন নম্বর বাড়িয়ে দাও)।
     *  মাইক বাটন চাপা = থামা + লেখা বসা (আগের মতোই) —
     *  ক্যান্সেল = মাইক চেপে ধরা (লং-প্রেস, v2.7.6)। */
    private fun cancelVoiceTyping() {
        // v2.7.44 (2) — ক্যান্সেল: চলতি graceful stop থাকলে
        // সেটা বাতিল (timeout আর ফায়ার করবে না) — ক্যান্সেল
        // মানেই সাথে সাথে destroy, কমিট ছাড়াই (আগের মতোই)।
        voiceStopping = false
        voiceStopTimeoutRunnable?.let { voiceRestartHandler.removeCallbacks(it) }
        voiceStopTimeoutRunnable = null
        // v2.7.8 (৮) — ক্যান্সেল করলে "কোন ভয়েস ইনপুট
        // পাওয়া যায়নি" লেখাটাও সাথে সাথে সরে যাবে।
        clearVoiceNoInput()
        // v2.7.9 (৬) — ক্যান্সেল: নীরব-শেষের মেসেজ আর আসবে না।
        voiceNoInputAllowed = false
        if (!isVoiceListening && micAnimState == 0) return
        // চলতি Gemini উত্তরের লেখা যাতে আর না বসে।
        voiceCommitSession++
        geminiAudioSession++
        // জমানো কথা মুছে ফেলো — কিছুই বসবে না।
        voiceSegments.clear()
        voicePendingPartial = null
        voiceSegmentSaved = ""
        voiceDetectedLanguage = null
        // রেকর্ডিং/শোনা থামাও — কমিট ছাড়াই।
        geminiAudioRecorder?.let { rec ->
            try { rec.stop()?.delete() } catch (e: Exception) { }
        }
        geminiAudioRecorder = null
        voiceUseGeminiAudio = false
        resetVoiceChunks()
        speechRecognizer?.destroy()
        speechRecognizer = null
        voiceRestartRunnable?.let { voiceRestartHandler.removeCallbacks(it) }
        voiceRestartRunnable = null
        voiceRestartAttempts = 0
        voiceErrorStreak = 0
        voiceUnknownErrorStreak = 0
        isVoiceListening = false
        setVoiceBeepsMuted(false)
        updateMicIcon()
        stopMicAnimation()
        // v2.7.38 (4) — ক্যানসেলের মেসেজ উপরের ব্যানারে নয়,
        // সাজেশন বারের সেন্টারে (মুরাদ, ৪ ডিসেম্বর ১২:২২)।
        showStripVoiceMessage("বাতিল করা হয়েছে")
    }

    /** v2.7.3 — মাইক বাটনের অ্যানিমেশন, সাজেশন বারের
     *  "Listening…"/"Writing…" লেখার বদলে: শোনার সময় বাটন
     *  ধীরে পালস করে (বড়-ছোট হয়), লেখার সময়ও একই
     *  পালস — শুধু রং ধূসর/মনোক্রোম, দোলা নয় (v2.7.37
     *  (9), মুরাদ — দোলা "ঝাকাজাকি" লাগে)। শোনার সময়
     *  লাল + পালস, লেখার সময় ধূসর + পালস — রং দিয়েই
     *  বোঝা যাবে কোন পর্যায়ে আছে। থামলে বন্ধ হয়ে বাটন
     *  আগের মতো
     *  স্থির থাকে। দুই ভয়েস পথেই (recognizer + Gemini-অডিও)
     *  একই অ্যানিমেশন। v2.7.23 (৩) — v2.7.21-এ তোলা
     *  পালস ফিরছে; দোলা v2.7.37 (9)-এ তোলা হলো; ডট
     *  অ্যানিমেশন ফিরছে না। */
    private fun startMicAnimationListening() {
        if (micAnimState == 1 && micAnimator != null) return
        micAnimState = 1
        val view = micButtonView ?: return
        stopMicAnimatorOnly()
        micAnimator = ObjectAnimator.ofPropertyValuesHolder(
            view,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.3f, 1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.3f, 1f)
        ).apply {
            duration = 900
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
        updateStripState()
    }

    // v2.7.37 (9) — লেখার সময়ও পালস (শোনার মতোই
    // ১.০↔১.৩, ৯০০ms) — দোলা (rotation sway) নয়, মুরাদ
    // "ঝাকাজাকি" বলেছেন। আর updateMicIcon() এখানেই ডাকা
    // হয় — লেখার পর্যায়ে ঢোকামাত্র মাইক ধূসর/মনোক্রোম
    // হয় (আগে শুধু থামার পথের caller-এর উপর ভরসা ছিল,
    // তাই ফোনে লাল থেকে যেত); রিবিল্ডেও এই ফাংশনই
    // চলে, তাই ধূসর রিবিল্ড পেরিয়েও থাকে।
    private fun startMicAnimationWriting() {
        if (micAnimState == 2 && micAnimator != null) return
        micAnimState = 2
        val view = micButtonView ?: return
        stopMicAnimatorOnly()
        updateMicIcon()
        micAnimator = ObjectAnimator.ofPropertyValuesHolder(
            view,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.3f, 1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.3f, 1f)
        ).apply {
            duration = 900
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
        updateStripState()
    }

    private fun stopMicAnimatorOnly() {
        micAnimator?.cancel()
        micAnimator = null
        micButtonView?.apply { scaleX = 1f; scaleY = 1f; rotation = 0f }
    }

    /** অ্যানিমেশন বন্ধ + বাটন স্থির + সাজেশন বার রিফ্রেশ
     *  (আগে স্ট্যাটাস মোছার সময় এই রিফ্রেশটাই হতো)। */
    private fun stopMicAnimation() {
        micAnimState = 0
        stopMicAnimatorOnly()
        // v2.7.37 (9) — শেষ অবস্থা স্পষ্ট: স্থির + ধূসর।
        updateMicIcon()
        updateSuggestions()
    }

    /** v2.7.4 — AI বাটনের busy ইন্ডিকেটর: Rewrite/Ask AI/Grammar/
     *  Tone (Refine) চাপার পর Gemini উত্তর দিতে কয়েক সেকেন্ড নেয় —
     *  সেই সময় বাটনটাই পালস করে (scale ১.০↔১.২, ৭০০ms), যাতে
     *  বোঝা যায় কাজ চলছে। বাটন টুলবারে না থাকলে (লুকানো) কিছুই
     *  হয় না। উত্তর আসলে বা ব্যর্থ হলে stopAiBusy() থামায়। */
    private fun startAiBusy(key: SpecialKey) {
        val item = when (key) {
            SpecialKey.GRAMMAR -> "grammar"
            SpecialKey.TONE -> "tone"
            SpecialKey.REWRITE -> "rewrite"
            SpecialKey.ASKAI -> "askai"
            SpecialKey.TRANSLATE -> "translate"
            else -> return
        }
        val view = toolbarButtonViews[item] ?: return
        aiBusyKey = key
        stopAiBusyAnimatorOnly()
        aiBusyAnimator = ObjectAnimator.ofPropertyValuesHolder(
            view,
            PropertyValuesHolder.ofFloat("scaleX", 1f, 1.2f, 1f),
            PropertyValuesHolder.ofFloat("scaleY", 1f, 1.2f, 1f)
        ).apply {
            duration = 700
            repeatCount = ObjectAnimator.INFINITE
            start()
        }
    }

    private fun stopAiBusyAnimatorOnly() {
        aiBusyAnimator?.cancel()
        aiBusyAnimator = null
        aiBusyKey?.let { key ->
            val item = when (key) {
                SpecialKey.GRAMMAR -> "grammar"
                SpecialKey.TONE -> "tone"
                SpecialKey.REWRITE -> "rewrite"
                SpecialKey.ASKAI -> "askai"
                SpecialKey.TRANSLATE -> "translate"
                else -> null
            }
            item?.let { toolbarButtonViews[it]?.apply { scaleX = 1f; scaleY = 1f } }
        }
    }

    /** AI বাটনের busy অ্যানিমেশন বন্ধ + বাটন স্থির। সফল আর
     *  ব্যর্থ — দুই পথেই ডাকা হয়। */
    private fun stopAiBusy() {
        stopAiBusyAnimatorOnly()
        aiBusyKey = null
    }

    /**
     * v2.5.19 — শোনার intent বানানো (ভাষা প্যারামিটার দিয়ে):
     * EXTRA_LANGUAGE = শুরুর ভাষা (লেআউটের ভাষা, বা
     * onLanguageDetection-এ চেনা ভাষা); detection/switch extras
     * আগের মতোই থাকে — যে ফোনের recognizer মানে, সেখানে কাজ
     * করবে; না মানলে callback-ই ভাষা বদলায় (onVoiceLanguageDetected)।
     */
    private fun buildVoiceIntent(locale: Locale): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true)
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES,
                arrayListOf("bn-BD", "en-US")
            )
            putExtra(
                RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH,
                RecognizerIntent.LANGUAGE_SWITCH_BALANCED
            )
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES,
                arrayListOf("bn-BD", "en-US")
            )
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // v2.4 — partial results were handled in onPartialResults
            // but never actually requested, so the live "Listening…"
            // feedback often never appeared.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            // v2.5.12 — silence-সহনশীলতা কমানো (10000/5000ms
            // থেকে 4000/2000ms): স্বাভাবিক বিরতিতেই (২-৪ সেকেন্ড)
            // সেগমেন্ট শেষ হয়ে onResults দিয়ে জমা হবে — লম্বা
            // কথায় নিয়মিত জমা হয়, একটানা শোনা restart লুপে
            // চলতেই থাকে। এগুলো recognizer-কে দেওয়া hint; না
            // মানলে ক্ষতি নেই।
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000)
        }

    /**
     * v2.6.0 — ভয়েস টাইপিং শুরু (ডিসপ্যাচার)।
     * v2.7.43 (1) — SpeechRecognizer প্রাইমারি: recognizer
     * থাকলে সেটাই শুনবে (শোনা = recognizer, গোছানো = শুধু
     * Gemini, Refine/Professional-এ); recognizer না থাকলে
     * Gemini-অডিও ফলব্যাক (কী লাগবে, রেকর্ড শুরু হতে হবে)।
     */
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
            toast("Microphone permission not granted — open the NexaKeyboard app and allow it")
            openSettings()
            return
        }
        // v2.7.8 (৮) — নতুন সেশন: আগের "কোন ভয়েস ইনপুট
        // পাওয়া যায়নি" লেখা থাকলে সরিয়ে ফেলো।
        clearVoiceNoInput()
        // v2.7.9 (৬) — মাইক চাপা হয়েছে: এই সেশন নীরবে
        // শেষ হলে "কোন ভয়েস ইনপুট পাওয়া যায়নি" দেখানো যাবে।
        voiceNoInputAllowed = true
        // v2.7.22 (2) — সেশনের শুরু মনে রাখো (recognizer-পথের
        // খুব-ছোট-সেশন গেটের জন্য)।
        voiceSessionStartMs = SystemClock.uptimeMillis()
        // v2.7.43 (1) — SpeechRecognizer এখন প্রাইমারি শোনার
        // ইঞ্জিন (মুরাদ, ৫ ডিসেম্বর ১৮:৫১): Gemini শোনার
        // ভুল ("আসতেছি" → "হাসতেছি") প্রম্পট দিয়ে ঠেকানো
        // যায় না — শোনাটাই ঠিক হতে হবে। recognizer থাকলে
        // সেটাই শুনবে (Gemini তিন মোডেই গোছাবে — Original-এ
        // শুধু যতিচিহ্ন/বানান ঠিক করে, v2.7.44 (3)); recognizer
        // না থাকলে Gemini-অডিও ফলব্যাক।
        if (SpeechRecognizer.isRecognitionAvailable(this)) {
            startRecognizerVoiceTyping()
            return
        }
        // recognizer নেই — Gemini-অডিও ফলব্যাক (কী লাগবে)।
        val key = SettingsStore.geminiKey(this)
        if (key.isBlank()) {
            toast("Voice typing is not available on this phone — set a Gemini key in Settings, or use a phone with Google voice typing")
            return
        }
        val recorder = GeminiAudioRecorder(cacheDir) { onGeminiAudioMaxDuration() }
        // v2.7.41 (5) — চাংক-কাটের কলব্যাক (রেকর্ড-থ্রেড থেকে
        // আসে — onVoiceChunkCut মেইন থ্রেডে পোস্ট করে)।
        recorder.onChunkCut = { cutBytes -> onVoiceChunkCut(cutBytes) }
        if (!recorder.start()) {
            toast("Couldn't start audio recording — voice typing is not available on this phone")
            return
        }
        geminiAudioRecorder = recorder
        resetVoiceChunks()
        geminiAudioSession++
        voiceUseGeminiAudio = true
        isVoiceListening = true
        voiceDetectedLanguage = null
        startMicAnimationListening()
        updateMicIcon()
    }

    /** v2.6.0 — SpeechRecognizer-ভিত্তিক ভয়েস টাইপিং।
     *  v2.7.43 (1) — এখন এটাই প্রাইমারি শোনার ইঞ্জিন
     *  (recognizer থাকলে startVoiceTyping এটাই ডাকে);
     *  Gemini-অডিও ব্যর্থ হলেও এখানে ফেরা হয়। */
    private fun startRecognizerVoiceTyping() {
        // v2.7.44 (2) — নতুন সেশন: আগের graceful stop-এর
        // ফ্ল্যাগ/timeout থাকলে মুছে ফেলো (দ্রুত আবার মাইক
        // চাপলে পুরনো timeout নতুন সেশনকে থামাবে না)।
        voiceStopping = false
        voiceStopTimeoutRunnable?.let { voiceRestartHandler.removeCallbacks(it) }
        voiceStopTimeoutRunnable = null
        // v2.7.8 (৮) — ফলব্যাক সেশন শুরু হলেও আগের "কোন
        // ভয়েস ইনপুট পাওয়া যায়নি" লেখা সরিয়ে ফেলো।
        clearVoiceNoInput()
        // v2.7.9 (৬) — মাইক চাপা হয়েছে (ফলব্যাক সেশনও)।
        voiceNoInputAllowed = true
        // v2.7.22 (2) — নতুন সেশন: শুরুর সময় আর চূড়ান্ত-
        // ফলাফল ফ্ল্যাগ রিসেট।
        voiceSessionStartMs = SystemClock.uptimeMillis()
        voiceGotFinalResult = false
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            toast("Voice typing is not available on this phone")
            return
        }
        // v2.5.17 — শোনার ভাষা আর কীবোর্ডের লেআউট থেকে ঠিক
        // হয় না: recognizer নিজেই বলা ভাষা চিনবে (বাংলা/ইংরেজি)।
        // Android 13+ (API 33)-এর ভাষা-চেনা extra — Google-এর
        // recognizer এটা মানে (Gboard-ও এভাবেই করে):
        //   EXTRA_ENABLE_LANGUAGE_DETECTION = true +
        //   EXTRA_LANGUAGE_DETECTION_ALLOWED_LANGUAGES = ["bn-BD", "en-US"]
        //   EXTRA_ENABLE_LANGUAGE_SWITCH = LANGUAGE_SWITCH_BALANCED +
        //   EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES = ["bn-BD", "en-US"]
        // v2.5.19 — সংশোধন: মুরাদের ফোনে switch extra কাজ করেনি
        // (recognizer মানেনি), তাই শুধু এগুলোর উপর ভরসা নয় —
        // onLanguageDetection callback-ই (VoiceListener.java)
        // চেনা ভাষায় শোনা বদলে দেয়; এগুলো শুধু অতিরিক্ত হিসেবে
        // থাকে। সাবধান: EXTRA_SUPPORTED_LANGUAGES
        // এ কাজের extra নয় — ওটা ACTION_GET_LANGUAGE_DETAILS-এর
        // উত্তরে আসে, শোনার অনুরোধে দিলে recognizer উপেক্ষা করে
        // (Android ডক দেখে যাচাই করা)।
        // v2.7.44 (1) — EXTRA_LANGUAGE এখন আর লেআউটের ভাষা
        // নয় — শেষবার চেনা ভাষা (voiceLastLanguage, প্রথমবার
        // bn-BD); বলা ভাষা চিনলে callback-ই switch করে
        // (v2.5.19-এর পথ)। detection না ফায়ার করলেও
        // শেষবারের ভাষা দিয়ে শুরু হওয়ায় প্রথম সেগমেন্ট
        // ঠিক ভাষায় শোনা যায়।
        // v2.7.44 (1) — শোনার ভাষা আর লেআউট থেকে নয়:
        // শেষবার চেনা ভাষা (persisted — প্রথমবার bn-BD,
        // শুধু শুরুর জায়গা, ফিক্সড ডিফল্ট নয়) দিয়ে সেশন
        // শুরু; বলা ভাষা চিনলে onLanguageDetection callback
        // switch করে + persist করে (onVoiceLanguageDetected)।
        val tag = SettingsStore.voiceLastLanguage(this)
        val locale = Locale.forLanguageTag(tag)
        voiceDetectedLanguage = null
        voiceListeningLanguage = locale.toLanguageTag()
        voiceIntent = buildVoiceIntent(locale)
        isVoiceListening = true
        voiceErrorStreak = 0
        voiceRestartAttempts = 0
        voiceUnknownErrorStreak = 0
        setVoiceBeepsMuted(true)
        startMicAnimationListening()
        updateMicIcon()
        toast("Speak…")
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
            // v2.5.19 — Java হেলপার দিয়ে মোড়ানো: onLanguageDetection
            // callback ধরতে (kotlinc এই default মেথড override করতে পারে না)।
            recognizer.setRecognitionListener(
                VoiceListener(makeVoiceListener(recognizer)) { tag, confidence ->
                    onVoiceLanguageDetected(recognizer, tag, confidence)
                }
            )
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
        // v2.7.44 (2) — থামা চললে নতুন সেগমেন্ট শুরু নয়।
        if (voiceStopping) return
        voiceRestartRunnable?.let { voiceRestartHandler.removeCallbacks(it) }
        val r = Runnable {
            voiceRestartRunnable = null
            if (!isVoiceListening) return@Runnable
            if (!beginVoiceSegment()) {
                voiceRestartAttempts++
                if (voiceRestartAttempts >= 5) {
                    stopVoiceTyping()
                    toast("Couldn't start voice typing")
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
    /** v2.5.19 — recognizer বলা ভাষা চিনেছে (onLanguageDetection
     *  callback, Java হেলপার VoiceListener দিয়ে — kotlinc এই
     *  default মেথড override করতে পারে না)। চেনা ভাষা এখনকার
     *  শোনার ভাষার থেকে আলাদা হলে (bn-BD/en-US) intent আবার
     *  বানিয়ে সেই ভাষায় নতুন সেগমেন্ট শুরু করো — switch extra
     *  না মানলেও পরের কথা সঠিক ভাষায় শোনা যাবে। আত্মবিশ্বাস
     *  কম হলে ভুল switch ঠেকাও (confidence না জানালে UNKNOWN
     *  আসে — সেটা হলে চেনা ভাষাটাই নেওয়া হয়)। */
    private fun onVoiceLanguageDetected(owner: SpeechRecognizer, tag: String, confidence: Int) {
        if (!isVoiceListening || speechRecognizer !== owner) return
        if (confidence != SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_UNKNOWN &&
            confidence < SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_CONFIDENT
        ) return
        val detected = when {
            tag.startsWith("bn", ignoreCase = true) -> "bn-BD"
            tag.startsWith("en", ignoreCase = true) -> "en-US"
            else -> return
        }
        if (detected == voiceListeningLanguage) return
        voiceDetectedLanguage = detected
        voiceListeningLanguage = detected
        // v2.7.44 (1) — চেনা ভাষা মনে রাখো: পরের সেশন এই
        // ভাষাতেই শুরু হবে (লেআউট যাই হোক)।
        SettingsStore.setVoiceLastLanguage(this, detected)
        // চলতি সেগমেন্টের partial জমিয়ে নাও, তারপর নতুন ভাষায় শোনা।
        flushVoicePartial()
        voiceRestartRunnable?.let { voiceRestartHandler.removeCallbacks(it) }
        voiceRestartRunnable = null
        voiceIntent = buildVoiceIntent(Locale.forLanguageTag(detected))
        if (!beginVoiceSegment()) scheduleVoiceRestart()
    }

    private fun makeVoiceListener(owner: SpeechRecognizer): RecognitionListener =
        object : RecognitionListener {
            /** এই listener কি এখনো বর্তমান সেশনের? না হলে উপেক্ষা। */
            private fun isCurrent(): Boolean =
                isVoiceListening && speechRecognizer === owner

            override fun onReadyForSpeech(params: Bundle?) {
                if (!isCurrent()) return
                startMicAnimationListening()
            }
            override fun onBeginningOfSpeech() {
                if (!isCurrent()) return
                startMicAnimationListening()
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
                    // সাজেশন বারে কিছু বসবে না — মাইক বাটনের
                    // অ্যানিমেশনই দেখায় শোনা চলছে।
                    harvestVoicePartial(partial)
                    startMicAnimationListening()
                }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}

            // v2.5.19 — onLanguageDetection এখানে নয়, Java
            // হেলপার VoiceListener-এ ধরা হয় (kotlinc এই Java
            // default মেথড override করতে পারে না)। চেনা ভাষা
            // লেআউটের ভাষার থেকে আলাদা হলে শোনার ভাষা বদলে যায়
            // (onVoiceLanguageDetected দেখো) — v2.5.17-এ switch
            // extra-র উপর ভরসা করে এটা বাদ দেওয়া ভুল ছিল।
            override fun onError(error: Int) {
                // পুরনো recognizer-এর callback — নতুন সেশনকে ছোঁবে না।
                if (!isCurrent()) return
                // v2.5.12 — সেগমেন্ট error-এ শেষ হলেও (নীরবতা/
                // নেটওয়ার্ক/NO_MATCH) এর শেষ partial হারাবে না:
                // restart বা থামা — যেটাই হোক, তার আগে flush করো।
                // ERROR_CLIENT বাদ — ওটা আমাদের নিজের destroy-এর
                // সিগন্যাল, সেগমেন্ট শেষ হয়নি।
                if (error != SpeechRecognizer.ERROR_CLIENT) flushVoicePartial()
                // v2.7.44 (2) — থামা চললে error-এ restart নয় —
                // থামা শেষ করো (চলতি সেগমেন্টের flush উপরে হয়েই গেছে)।
                if (voiceStopping) { finishRecognizerStop(); return }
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
                        // v2.7.9 (৬) — পারমিশন/অডিও ব্যর্থতা নীরব-শেষ নয়।
                        voiceNoInputAllowed = false
                        stopVoiceTyping()
                        toast("Allow microphone permission — allow it in Settings")
                    }
                    SpeechRecognizer.ERROR_AUDIO -> {
                        // v2.7.9 (৬) — পারমিশন/অডিও ব্যর্থতা নীরব-শেষ নয়।
                        voiceNoInputAllowed = false
                        stopVoiceTyping()
                        toast("Microphone not found — check the mic")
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
                            toast("Internet needed — voice typing failed")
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
                            toast("Voice typing failed — try again")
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
                    // v2.7.44 (2) — থামা চললে restart নয়, থামা শেষ।
                    if (voiceStopping) { finishRecognizerStop(); return }
                    if (isVoiceListening) scheduleVoiceRestart()
                    return
                }
                // সফল ফলাফল — সব স্ট্রিক রিসেট।
                // v2.7.22 (2) — চূড়ান্ত ফলাফল এসেছে (partial-শুধু
                // সেশন থেকে আলাদা করা)।
                voiceGotFinalResult = true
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
                // v2.7.44 (2) — থামা চললে এই সেগমেন্টই শেষ:
                // restart নয়, থামা শেষ করো (সেগমেন্ট উপরে জমা হয়েই গেছে)।
                if (voiceStopping) { finishRecognizerStop(); return }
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
        // v2.7.20 (1) — commit-session guard: capture the session
        // number at entry — if a cancel (Back / screen-off /
        // app-switch) has happened, none of the synchronous commits
        // below may run either. The async refine paths already
        // check this session.
        val commitSessionAtEntry = voiceCommitSession
        flushVoicePartial()
        // v2.5.13 — জমানো লেখা বসানোর পর এই সেশনের জমানো-
        // অবস্থা রিসেট, যাতে পরের সেশন নতুন এন্ট্রি দিয়ে শুরু করে।
        voiceSegmentSaved = ""
        if (voiceSegments.isEmpty()) {
            // v2.7.8 (৮) — কিছু শোনা যায়নি: কিছুই বসবে না;
            // টুলবারে সংক্ষিপ্ত সময় "কোন ভয়েস ইনপুট পাওয়া
            // যায়নি" লেখা আসবে (টোস্ট নয়)।
            showVoiceNoInput()
            return
        }
        // v2.7.22 (2) — খুব ছোট সেশন (<800ms) আর কোনো চূড়ান্ত
        // ফলাফল আসেনি: partial-থেকে জমা লেখা (মাইকের দ্বিতীয়
        // ক্লিকে ট্যাপের শব্দে আসা ভুল partial) বসবে না —
        // "কোন ভয়েস ইনপুট পাওয়া যায়নি" দেখাও।
        if (!voiceGotFinalResult && SystemClock.uptimeMillis() - voiceSessionStartMs < 800) {
            voiceSegments.clear()
            voiceSegmentSaved = ""
            showVoiceNoInput()
            return
        }
        // v2.5.17 — লোকাল যতিচিহ্ন ফলব্যাকের ভাষা আর
        // কীবোর্ডের লেআউট থেকে নেওয়া হয় না (ইংরেজি লেআউটে
        // বাংলা বললে লেখা বাংলাতেই আসে) — প্রতিটা ভাগের লেখা
        // দেখে ধরা হয় (isBanglaSpoken)। Gemini refine-এর
        // প্রম্পটে কিছু বদলায়নি — সেটা আগের মতোই "keep the
        // same language as the transcript" বলে, বাংলা লেখায়
        // "।" আর ইংরেজিতে "." বসায়।
        // লিস্টের কপি রাখো — refine async, এর মধ্যে নতুন সেশনের
        // সেগমেন্ট জমতে পারে; সেগুলোর সাথে গুলিয়ে যাবে না।
        val segments = voiceSegments.toList()
        voiceSegments.clear()
        val ic = currentInputConnection
        if (ic == null) {
            // কীবোর্ড বন্ধ হয়ে গেছে — লেখা বসানোর জায়গা নেই।
            stopMicAnimation()
            return
        }
        // v2.7.44 (3) — Original-ও এখন Gemini দিয়ে যায়
        // (শুধু যতিচিহ্ন/বানান ঠিক করে, হুবহু লেখাই থাকে) —
        // v2.7.3-এর sync bypass তোলা হলো। কী না থাকলে নিচের
        // no-key শাখাই (toast + লোকাল যতিচিহ্ন) Original-কেও
        // সেভাবে বসায়।
        val key = SettingsStore.geminiKey(this)
        if (key.isBlank()) {
            // কী নেই — প্রতি সেগমেন্টে লোকাল যতিচিহ্ন বসিয়ে বসাও।
            // v2.7.5 — নীরবে নয়: কী না থাকায় AI refine হয়নি,
            // শোনা লেখাটাই বসেছে — স্পষ্ট করে জানাও।
            toast("No Gemini key — voice text kept as heard (set a key in Settings for AI refine)")
            // v2.7.20 (1) — no-key sync commit: never commit
            // after a cancel (this path had no session guard).
            if (commitSessionAtEntry != voiceCommitSession) {
                stopMicAnimation()
                return
            }
            pushUndoSnapshot()
            ic.commitText("${punctuateVoiceBuffer(segments, isBanglaSpoken(segments.joinToString(" ")))} ", 1)
            stopMicAnimation()
            updateSuggestions()
            return
        }
        // v2.7.3 — Gemini কাজ করছে — মাইক বাটন "লিখছে"
        // অ্যানিমেশনে যায়, যাতে বোঝা যায় আটকে যায়নি।
        startMicAnimationWriting()
        // v2.5.12 — লম্বা লেখা (৩০০০ অক্ষরের বেশি) একবারে refine
        // করলে ছাঁটা পড়তে বা timeout খেতে পারে — তাই সেগমেন্টের
        // সীমানায় ভাগ করে প্রতিটা ভাগ (~৩০০০ অক্ষর) আলাদা করে
        // refine করা হয়, তারপর refined ভাগগুলো জোড়া দিয়ে বসানো
        // হয়। ছোট লেখায় আগের মতোই একবারে refine হয়।
        // v2.7.5 — ক্যান্সেল সেশন (refineAndCommitVoice দেখো):
        // ক্যান্সেল করলে voiceCommitSession বাড়ে, এই উত্তরের
        // লেখা আর বসবে না।
        val commitSession = voiceCommitSession
        val chunks = splitVoiceSegments(segments)
        if (chunks.size <= 1) {
            refineAndCommitVoice(chunks.first(), key, isBanglaSpoken(chunks.first().joinToString(" ")))
            return
        }
        val refinedParts = mutableListOf<String>()
        var anyRefineFailed = false
        fun refineNext(index: Int) {
            if (index >= chunks.size) {
                // সব ভাগ শেষ — জোড়া দিয়ে একবারে বসাও।
                // v2.7.20 (1) — session guard on the final commit
                // too (it had none — only the chunk callbacks
                // were guarded).
                if (commitSession != voiceCommitSession) return
                if (!isVoiceListening) stopMicAnimation()
                val target = currentInputConnection ?: return
                pushUndoSnapshot()
                target.commitText("${refinedParts.joinToString(" ")} ", 1)
                if (anyRefineFailed) {
                    toast("Part of AI refine failed — the original text was kept for that part")
                }
                updateSuggestions()
                return
            }
            refineVoiceChunk(chunks[index].joinToString(" ").trim(), key) { result ->
                if (commitSession != voiceCommitSession) return@refineVoiceChunk
                when (result) {
                    is GeminiClient.GeminiResult.Ok -> refinedParts.add(result.text)
                    is GeminiClient.GeminiResult.Fail -> {
                        anyRefineFailed = true
                        refinedParts.add(punctuateVoiceBuffer(chunks[index], isBanglaSpoken(chunks[index].joinToString(" "))))
                    }
                }
                refineNext(index + 1)
            }
        }
        refineNext(0)
    }

    /** v2.7.4 — ভয়েস রিফাইনের এক জায়গা: Tone = Professional
     *  হলে একটাই কলে refine + প্রফেশনাল ঢঙে লেখা (দুটো কল
     *  করলে দেরি আর খরচ দুটোই বাড়ত); নইলে আগের refine। */
    private fun refineVoiceChunk(
        text: String,
        key: String,
        callback: (GeminiClient.GeminiResult) -> Unit
    ) {
        // v2.7.44 (3) — তিন মোডই Gemini দিয়ে যায়: Original =
        // হুবহু + যতিচিহ্ন/বানান, Professional = প্রফেশনাল,
        // নইলে Refine।
        if (SettingsStore.tone(this) == "Original") {
            GeminiClient.formatVoiceTextOriginalDetailed(text, key, callback)
        } else if (SettingsStore.tone(this) == "Professional") {
            GeminiClient.refineVoiceTextProfessionalDetailed(text, key, callback)
        } else {
            GeminiClient.refineVoiceTextDetailed(text, key, callback)
        }
    }

    /** v2.5.12 — একটাই ভাগের refine শেষে বসানো (ছোট লেখার পথ):
     *  Ok হলে refined লেখা, Fail হলে লোকাল যতিচিহ্নসহ আসল লেখা। */
    private fun refineAndCommitVoice(
        chunkSegments: List<String>,
        key: String,
        isBangla: Boolean
    ) {
        // v2.7.5 — ক্যান্সেল সেশন: ক্যান্সেল করলে voiceCommitSession
        // বাড়ে — তখন এই উত্তরের লেখা আর বসবে না।
        val commitSession = voiceCommitSession
        refineVoiceChunk(chunkSegments.joinToString(" ").trim(), key) { result ->
            if (commitSession != voiceCommitSession) return@refineVoiceChunk
            // রিফাইন শেষ হতে হতে নতুন সেশন শুরু হয়ে গিয়ে থাকলে
            // স্ট্যাটাস মোছা যাবে না — সেটা নতুন সেগমেন্টের "Listening…"।
            if (!isVoiceListening) stopMicAnimation()
            val target = currentInputConnection ?: return@refineVoiceChunk
            when (result) {
                is GeminiClient.GeminiResult.Ok -> {
                    pushUndoSnapshot()
                    target.commitText("${result.text} ", 1)
                }
                is GeminiClient.GeminiResult.Fail -> {
                    pushUndoSnapshot()
                    target.commitText("${punctuateVoiceBuffer(chunkSegments, isBangla)} ", 1)
                    // v2.7.5 — ব্যর্থতা নীরবে নয়: লম্বা টোস্টে
                    // কারণসহ জানাও (আসল লেখাটাই বসেছে)।
                    toast("AI refine failed (${result.reason}) — original text kept")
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

    /** v2.5.17 — এই লেখার ভাষা বাংলা কি না: বাংলা ইউনিকোড
     *  অক্ষর (U+0980–U+09FF) থাকলেই বাংলা, না থাকলে ইংরেজি।
     *  লোকাল যতিচিহ্ন ফলব্যাকে ("।" না ".") শুধু এটাই ভাষা
     *  ঠিক করে; Gemini refine নিজেই ভাষা ধরে। */
    private fun isBanglaSpoken(text: String): Boolean =
        text.any { it.code in 0x0980..0x09FF }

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

    /** v2.7.38 (7) — AI কাজের (Grammar/Tone/Rewrite/Ask AI)
     *  লক্ষ্য লেখা: ফিল্ডে লেখা সিলেক্ট করা থাকলে সিলেক্ট
     *  করা লেখাটাই (ফলাফল দিয়ে সিলেকশন বদলে যাবে); না
     *  থাকলে টেক্সটবক্সের সব লেখা (পুরো ফিল্ড, কার্সরের
     *  আগে+পরে) — শুধু শেষ বাক্য নয় (মুরাদ, ৪ ডিসেম্বর
     *  ১২:৫০)। আগের currentSentence() শেষ চিহ্নের পরের
     *  অংশটাই বাক্য ধরত — লেখা চিহ্ন দিয়ে শেষ হলে ওই
     *  অংশ খালি হয়ে "Type something first" আসত, যদিও
     *  বক্সে লেখা ছিল; পুরো ফিল্ড নিলে এই বাগ আপনাআপনি
     *  ঠিক হয় (পুরো লেখা কখনো খালি নয় — খালি ফিল্ডে
     *  আগের মতোই null)। translateTargetText()-এর ধাঁচে।
     *  ফেরত: (লেখা, সিলেকশন কি না, কার্সরের আগের
     *  দৈর্ঘ্য — সিলেকশনে 0)। */
    private fun aiTargetText(): Triple<String, Boolean, Int>? {
        val ic = currentInputConnection ?: return null
        val selected = ic.getSelectedText(0)?.toString()
        if (!selected.isNullOrEmpty()) return Triple(selected, true, 0)
        val before = ic.getTextBeforeCursor(10000, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(10000, 0)?.toString() ?: ""
        val full = before + after
        if (full.isBlank()) return null
        return Triple(full, false, before.length)
    }

    /** v2.7.38 (7) — AI ফলাফল বসানো: সিলেকশনে commitText-ই
     *  সিলেকশন বদলে দেয়; পুরো ফিল্ডে আগে পুরো লেখাটা
     *  মুছে (কার্সরের আগে+পরে) তারপর বসাতে হয়।
     *  replaceTranslateTarget-এর ধাঁচে। */
    private fun replaceAiTarget(text: String, isSelection: Boolean, beforeLength: Int) {
        val ic = currentInputConnection ?: return
        pushUndoSnapshot()
        if (!isSelection) {
            val before = ic.getTextBeforeCursor(10000, 0)?.length ?: beforeLength
            val after = ic.getTextAfterCursor(10000, 0)?.length ?: 0
            ic.deleteSurroundingText(before, after)
        }
        ic.commitText(text, 1)
        updateSuggestions()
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
        val (text, isSelection, length) = aiTargetText() ?: run {
            toast("Type something first")
            return
        }
        startAiBusy(SpecialKey.GRAMMAR)
        GeminiClient.fixGrammar(text, key) { corrected ->
            stopAiBusy()
            if (corrected == null) {
                toast("AI failed — try again")
                return@fixGrammar
            }
            replaceAiTarget(corrected, isSelection, length)
        }
    }

    // v2.7.4 — Tone এখন ৩টা: Original = কোনো বদল নয় (API কল
    // নয়), Refine = Gemini দিয়ে লেখা পরিষ্কার করা, Professional =
    // Gemini দিয়ে প্রফেশনাল/ফরমাল ঢঙে নতুন করে লেখা — তিনটেই
    // একই সেভ করা Gemini API কী দিয়ে (requireGeminiKey)।
    private fun runToneChange() {
        val tone = SettingsStore.tone(this)
        if (tone == "Original") {
            toast("Original — text will stay as it is")
            return
        }
        val key = requireGeminiKey() ?: return
        val (text, isSelection, length) = aiTargetText() ?: run {
            toast("Type something first")
            return
        }
        startAiBusy(SpecialKey.TONE)
        if (tone == "Professional") {
            GeminiClient.changeTone(text, "professional", key) { rewritten ->
                stopAiBusy()
                if (rewritten == null) {
                    toast("AI failed — try again")
                    return@changeTone
                }
                replaceAiTarget(rewritten, isSelection, length)
            }
        } else {
            GeminiClient.refineText(text, key) { rewritten ->
                stopAiBusy()
                if (rewritten == null) {
                    toast("AI failed — try again")
                    return@refineText
                }
                replaceAiTarget(rewritten, isSelection, length)
            }
        }
    }

    /** v2.5 — Rewrite: restate the current sentence in different
     *  words (same meaning), via Gemini. Same replace-the-sentence
     *  pattern as Grammar Fix / Tone Change. */
    private fun runRewrite() {
        val key = requireGeminiKey() ?: return
        val (text, isSelection, length) = aiTargetText() ?: run {
            toast("Type something first")
            return
        }
        startAiBusy(SpecialKey.REWRITE)
        GeminiClient.rewriteText(text, key) { rewritten ->
            stopAiBusy()
            if (rewritten == null) {
                toast("AI failed — try again")
                return@rewriteText
            }
            replaceAiTarget(rewritten, isSelection, length)
        }
    }

    /** v2.5 — Ask AI (Gemini), short Q&A only in this step: the
     *  typed sentence is the question, the short answer replaces
     *  it. No full Ask AI panel, no ChatGPT. */
    private fun runAskAi() {
        val key = requireGeminiKey() ?: return
        val (text, isSelection, length) = aiTargetText() ?: run {
            toast("Type the question first")
            return
        }
        startAiBusy(SpecialKey.ASKAI)
        GeminiClient.askAi(text, key) { answer ->
            stopAiBusy()
            if (answer == null) {
                toast("AI failed — try again")
                return@askAi
            }
            replaceAiTarget(answer, isSelection, length)
        }
    }

    /** v2.7.10 (5) — Translate-এর লক্ষ্য লেখা: ফিল্ডে লেখা
     *  সিলেক্ট করা থাকলে সিলেক্টেড অংশটুকু; না থাকলে ফিল্ডের
     *  পুরো লেখা (aiTargetText নয় — সেটা বর্তমান বাক্য নেয়)।
     *  ফেরত: (লেখা, সিলেকশন কি না, কার্সরের আগের দৈর্ঘ্য)। */
    private fun translateTargetText(): Triple<String, Boolean, Int>? {
        val ic = currentInputConnection ?: return null
        val selected = ic.getSelectedText(0)?.toString()
        if (!selected.isNullOrEmpty()) return Triple(selected, true, 0)
        val before = ic.getTextBeforeCursor(10000, 0)?.toString() ?: ""
        val after = ic.getTextAfterCursor(10000, 0)?.toString() ?: ""
        val full = before + after
        if (full.isBlank()) return null
        return Triple(full, false, before.length)
    }

    /** Translate-এর ফলাফল বসানো: সিলেকশনে commitText-ই
     *  সিলেকশন বদলে দেয়; পুরো ফিল্ডে আগে পুরো লেখাটা মুছে
     *  তারপর বসাতে হয় (কার্সর যেখানেই থাকুক)। */
    private fun replaceTranslateTarget(text: String, isSelection: Boolean, beforeLength: Int) {
        val ic = currentInputConnection ?: return
        pushUndoSnapshot()
        if (!isSelection) {
            val before = ic.getTextBeforeCursor(10000, 0)?.length ?: beforeLength
            val after = ic.getTextAfterCursor(10000, 0)?.length ?: 0
            ic.deleteSurroundingText(before, after)
        }
        ic.commitText(text, 1)
        updateSuggestions()
    }

    /** v2.7.10 (5) — Translate: সেভ করা Gemini API কী দিয়ে
     *  ভাষা চিনে অন্য ভাষায় (বাংলা<->ইংরেজি) অনুবাদ করে
     *  ফলাফলটা অটোমেটিক জায়গায় বসিয়ে দেয় (আগের লেখা
     *  ডিলিট হয়ে অনুবাদ বসে)। কী না থাকলে / Gemini ব্যর্থ
     *  হলে আসল লেখা অক্ষত থাকে; কাজ করার সময় বাটন পালস করে। */
    private fun runTranslate() {
        val key = requireGeminiKey() ?: return
        val (text, isSelection, length) = translateTargetText() ?: run {
            toast("Type something first")
            return
        }
        startAiBusy(SpecialKey.TRANSLATE)
        GeminiClient.translateText(text, key) { result ->
            stopAiBusy()
            when (result) {
                is GeminiClient.GeminiResult.Ok -> replaceTranslateTarget(result.text, isSelection, length)
                is GeminiClient.GeminiResult.Fail -> {
                    toast("Translate failed (${result.reason}) — text kept")
                }
            }
        }
    }

    // ---------- suggestions ----------

    private fun currentWord(): String {
        val text = try {
            currentInputConnection?.getTextBeforeCursor(40, 0)?.toString()
        } catch (_: Exception) {
            null
        } ?: return ""
        return currentWordFrom(text)
    }

    /** v2.7.39 (2) — ব্যাকস্পেস সোয়াইপে ওয়ার্ড ডিলিট: কার্সরের
     *  আগের পুরো শব্দ মোছে (শব্দের পরের স্পেস থাকলে সেটাও যায়,
     *  তাই একটার পর একটা সোয়াইপে শব্দ-স্পেস-শব্দ মুছতে থাকে,
     *  Gboard-ধাঁচে)। সিলেকশন থাকলে সিলেকশন মোছে (DELETE-এর
     *  মতো); pendingPreBase থাকলে composing শেষ করে (অক্ষর
     *  মোছে না — পরের ধাপে শব্দ মুছবে)। undo snapshot নিজে
     *  নেয় না — DOWN-এর snapshot-ই পুরো জেসচারটা ধরে (এক
     *  জেসচার = এক undo ধাপ)। */
    private fun deleteWordBeforeCursor() {
        val ic = currentInputConnection ?: return
        if (pendingPreBase != null) {
            pendingPreBase = null
            ic.finishComposingText()
            return
        }
        val selected = ic.getSelectedText(0)?.toString()
        if (!selected.isNullOrEmpty()) {
            ic.finishComposingText()
            ic.commitText("", 1)
            autoShiftSuppressed = false
            updateSuggestions()
            return
        }
        val text = textBeforeCursor()
        if (text.isEmpty()) return
        val trimmed = text.trimEnd()
        if (trimmed.isEmpty()) {
            ic.deleteSurroundingText(text.length, 0)
        } else {
            val idx = trimmed.indexOfLast { it == ' ' || it == '\n' || it == '\t' }
            ic.deleteSurroundingText(text.length - (idx + 1), 0)
        }
        autoShiftSuppressed = false
        if (currentWord().isEmpty()) stripTypingActive = false
        updateSuggestions()
    }

    // v2.7.32 (1) - ফিল্ডের লেখা থেকে চলতি শব্দ: updateSuggestions()
    // একবার পড়া ১০০-অক্ষরের লেখা থেকেও এটাই ব্যবহার হয় (শেষ ৪০)।
    private fun currentWordFrom(before: String?): String {
        val text = before ?: return ""
        val idx = text.indexOfLast {
            it == ' ' || it == '\n' || it == '\t' || it == ',' ||
                it == '.' || it == '।' || it == '!' || it == '?'
        }
        return if (idx >= 0) text.substring(idx + 1) else text
    }

    // ---------- v2.7.13 (১) — শেখা সাজেশন ----------
    // কীবোর্ড মুরাদের লেখা থেকে শেখে: কোন শব্দ বেশি লেখেন
    // (ফ্রিকোয়েন্সি) আর কোন শব্দের পর কোনটা লেখেন (bigram)।
    // শেখা সম্পূর্ণ ফোনের ভেতরেই (SettingsStore — JSON);
    // সুইচ বন্ধ থাকলে শেখাও বন্ধ, সাজেশনেও আসবে না।
    private var learnedWordsCache: MutableMap<String, SettingsStore.LearnedWord>? = null
    private var learnedBigramsCache: MutableList<SettingsStore.LearnedBigram>? = null
    // v2.7.42 (1d) — শেখা সেভ ব্যাচ করা: প্রতি শব্দে JSON
    // সেভ নয় — মেমরিতে জমিয়ে ২ সেকেন্ড ডিবাউন্স / ২০ শব্দ /
    // কীবোর্ড বন্ধে সেভ।
    private var learnSavePending = false
    private var learnUnsavedCount = 0
    private val learnSaveHandler = Handler(Looper.getMainLooper())
    private val learnSaveRunnable = Runnable { flushLearnedSave() }

    private fun ensureLearnedLoaded() {
        if (learnedWordsCache == null) {
            learnedWordsCache = SettingsStore.learnedWords(this)
                .associateBy { it.word.lowercase() }.toMutableMap()
        }
        if (learnedBigramsCache == null) {
            learnedBigramsCache = SettingsStore.learnedBigrams(this).toMutableList()
        }
    }

    /** শেখার যোগ্য শব্দ: অন্তত ২ অক্ষর, ৩০-এর বেশি নয়, অন্তত একটা অক্ষর থাকতে হবে (সংখ্যা/চিহ্ন-শুধু নয়)। */
    private fun isLearnWordOk(word: String): Boolean {
        if (word.length < 2 || word.length > 30) return false
        return word.any { it.isLetter() }
    }

    /** চলতি শব্দটা শেষ হলো (স্পেস/দাঁড়ি/এন্টার/সাজেশন-ট্যাপ) — শেখো: ফ্রিকোয়েন্সি + আগের শব্দের সাথে bigram। */
    /** v2.7.42 (1d) — বাকি থাকা শেখা ডেটা এখনই সেভ করো
     *  (কীবোর্ড বন্ধ / ধ্বংসের সময়)। */
    private fun flushLearnedSave() {
        if (!learnSavePending) return
        learnSavePending = false
        learnUnsavedCount = 0
        learnSaveHandler.removeCallbacks(learnSaveRunnable)
        ensureLearnedLoaded()
        SettingsStore.saveLearnedWords(this, learnedWordsCache!!.values.toList())
        SettingsStore.saveLearnedBigrams(this, learnedBigramsCache!!)
    }

    private fun learnCommittedWord(word: String, prevWord: String) {
        if (!SettingsStore.isLearnEnabled(this)) return
        if (!isLearnWordOk(word)) return
        ensureLearnedLoaded()
        val key = word.lowercase()
        val words = learnedWordsCache!!
        val old = words[key]
        words[key] = SettingsStore.LearnedWord(word, (old?.count ?: 0) + 1)
        val prev = prevWord.trim()
        if (prev.isNotEmpty() && isLearnWordOk(prev)) {
            val bigrams = learnedBigramsCache!!
            val idx = bigrams.indexOfFirst { it.prev.lowercase() == prev.lowercase() && it.next.lowercase() == key }
            if (idx >= 0) {
                val b = bigrams[idx]
                bigrams[idx] = b.copy(count = b.count + 1)
            } else {
                bigrams.add(SettingsStore.LearnedBigram(prev, word, 1))
            }
        }
        // v2.7.42 (1d) — প্রতি শব্দে JSON সেভ নয়: মেমরিতে
        // জমিয়ে রাখো, ২ সেকেন্ড বিরতিতে / ২০ শব্দে / কীবোর্ড
        // বন্ধে সেভ হবে (flushLearnedSave)।
        learnSavePending = true
        learnUnsavedCount++
        learnSaveHandler.removeCallbacks(learnSaveRunnable)
        if (learnUnsavedCount >= 20) flushLearnedSave()
        else learnSaveHandler.postDelayed(learnSaveRunnable, 2000)
    }

    /** ফিল্ডে কার্সরের আগের শব্দ (চলতি শব্দটা বাদে)। */
    private fun wordBeforeCurrentWord(current: String): String {
        val text = currentInputConnection?.getTextBeforeCursor(80, 0)?.toString() ?: return ""
        var t = text
        if (current.isNotEmpty() && t.endsWith(current)) t = t.substring(0, t.length - current.length)
        t = t.trimEnd()
        val idx = t.indexOfLast { it == ' ' || it == '\n' || it == '\t' || it == ',' || it == '.' || it == '।' || it == '!' || it == '?' }
        return if (idx >= 0) t.substring(idx + 1) else t
    }

    /** চলতি শব্দটা শেখো — স্পেস/দাঁড়ি/এন্টার চাপার ঠিক আগে ডাকো (শব্দটা এখনো ফিল্ডে আছে)। */
    private fun learnCurrentWord() {
        if (!SettingsStore.isLearnEnabled(this)) return
        // v2.7.32 (1) - ফিল্ডের লেখা একবারই পড়ো (১০০ অক্ষর): চলতি
        // শব্দ (শেষ ৪০), পড়া-যায়-কিনা, আর পুরো টোকেন — তিনটেই
        // এই এক read থেকে। null (WhatsApp) মানে word "" + অপঠনযোগ্য।
        val beforeText = try {
            currentInputConnection?.getTextBeforeCursor(100, 0)?.toString()
        } catch (_: Exception) {
            null
        }
        val word = currentWordFrom(beforeText?.takeLast(40))
        if (word.isEmpty()) return
        learnCommittedWord(word, wordBeforeCurrentWord(word))
    }

    /** চলতি prefix-এর সাথে মিলে এমন শেখা শব্দ — ফ্রিকোয়েন্সি বেশি আগে; টাইপ করা শব্দ ক্যাপিটালে শুরু হলে সাজেশনও ক্যাপিটালে। */
    private fun learnedPrefixSuggestions(prefix: String): List<String> {
        ensureLearnedLoaded()
        return learnedPrefixSuggestionsFrom(prefix, learnedWordsCache)
    }

    /** v2.7.42 (1c-i) — learnedPrefixSuggestions-এর pure রূপ:
     *  দেওয়া ম্যাপ (স্ন্যাপশট) থেকে মেলায় — লাইভ ক্যাশে
     *  ছোঁয় না, তাই ব্যাকগ্রাউন্ড থ্রেড থেকে ডাকা যায়। */
    private fun learnedPrefixSuggestionsFrom(prefix: String, words: Map<String, SettingsStore.LearnedWord>?): List<String> {
        if (words == null) return emptyList()
        val lower = prefix.lowercase()
        val capitalised = prefix.isNotEmpty() && prefix[0].isUpperCase()
        // v2.7.32 (1) - ক্যাশের কি-ই ছোট হাতের শব্দ (associateBy-তে
        // বানানো) — কি দিয়ে মেলাও, প্রতিটা এন্ট্রি নতুন করে
        // lowercase() নয়। আউটপুট আগের হুবহু।
        return words
            .filter { it.key.startsWith(lower) && it.key != lower }
            .values
            .sortedByDescending { it.count }
            .take(3)
            .map { if (capitalised) it.word.replaceFirstChar { c -> c.uppercaseChar() } else it.word }
    }

    /** আগের শব্দের পর যা লেখেন — bigram (যেমন "ভালো"-র পর "আছেন")। */
    // v2.7.18 (৮ বাতিল) — next-word ডিসপ্লে বাইপাস করা
    // হলো (updateSuggestions আর এটা ডাকে না); ডাটা
    // সংগ্রহ অক্ষত।
    private fun learnedNextWords(prevWord: String): List<String> {
        if (prevWord.isEmpty()) return emptyList()
        ensureLearnedLoaded()
        val prevLower = prevWord.lowercase()
        return learnedBigramsCache!!
            .filter { it.prev.lowercase() == prevLower }
            .sortedByDescending { it.count }
            .take(3)
            .map { it.next }
    }

    // v2.7.42 (1c-i) — ব্যাকগ্রাউন্ড সাজেশন গণনার ফল।
    private data class SuggestionComputeResult(
        val slots: List<SuggestionSlot>,
        val dictCenterSlot: SuggestionSlot?,
        val boldFlags: List<Boolean>
    )

    /** v2.7.42 (1c-i) — স্ন্যাপশট দিয়ে ডিকশনারিতে আছে কিনা
     *  (isInAnyDictionary-এর মতোই, কিন্তু লাইভ ফিল্ড নয় —
     *  ব্যাকগ্রাউন্ড থ্রেড থেকে ডাকার জন্য)। */
    private fun isKnownWordSnapshot(
        word: String,
        dictSet: Set<String>,
        learnedDictSet: Set<String>,
        learnedWords: Map<String, SettingsStore.LearnedWord>?
    ): Boolean {
        if (word.isEmpty()) return false
        val lower = word.lowercase()
        if (SuggestionEngine.isKnownWord(word)) return true
        if (lower in dictSet) return true
        if (lower in learnedDictSet) return true
        return learnedWords?.containsKey(lower) == true
    }

    /** v2.7.42 (1c-i) — সাজেশন গণনা (ব্যাকগ্রাউন্ড থ্রেডে):
     *  শেখা prefix + ইঞ্জিন (prefix/fuzzy) + স্লট সাজানো +
     *  বোল্ড-ফ্ল্যাগ। শুধু দেওয়া স্ন্যাপশট/মান পড়ে — লাইভ
     *  মিউটেবল ডেটা ছোঁয় না (থ্রেড-নিরাপদ)। ভিউয়ে হাত দেয় না। */
    private fun computeSuggestions(
        word: String,
        fullToken: String,
        isBangla: Boolean,
        enabled: Boolean,
        learnOn: Boolean,
        dictExpansion: String?,
        dictEntriesSnap: List<SettingsStore.DictionaryEntry>,
        learnedDictSnap: List<String>,
        learnedWordsSnap: Map<String, SettingsStore.LearnedWord>?
    ): SuggestionComputeResult {
        val learnedEntry: String? = if (learnOn) learnedSuggestionFor(fullToken, learnedDictSnap) else null
        val learnedPrefix = if (learnOn && word.isNotEmpty()) learnedPrefixSuggestionsFrom(word, learnedWordsSnap) else emptyList()
        val engineList = if (enabled && word.length >= 1) SuggestionEngine.suggest(word, isBangla) else emptyList()
        // v2.7.18 — ৩ স্লট ভরার ক্রম (v2.7.29-এ save-candidate
        // তোলা): ডিকশনারি এক্সপ্যানশন, Learned এন্ট্রি, টাইপ
        // করা শব্দ, prefix কমপ্লিশন, fuzzy সংশোধন, শেখা শব্দ।
        // বাম স্লটে টাইপ করা শব্দ আগের মতোই। next-word অফ।
        val merged = (engineList + learnedPrefix).distinctBy { it.lowercase() }
        val slotList = mutableListOf<SuggestionSlot>()
        if (dictExpansion != null) slotList.add(SuggestionSlot(dictExpansion, dictExpansion, SuggestionSlotKind.DICT))
        if (learnedEntry != null) slotList.add(SuggestionSlot(learnedEntry, learnedEntry, SuggestionSlotKind.LEARNED))
        if (word.isNotEmpty()) slotList.add(SuggestionSlot(word, word, SuggestionSlotKind.NORMAL))
        for (s in merged) slotList.add(SuggestionSlot(s, s, SuggestionSlotKind.NORMAL))
        val seenSlotValues = mutableSetOf<String>()
        val slots = slotList.filter { seenSlotValues.add(it.value.lowercase()) }.take(3)
        val dictCenterSlot = slots.firstOrNull { it.kind == SuggestionSlotKind.DICT || it.kind == SuggestionSlotKind.LEARNED }
        val dictSet = dictEntriesSnap.flatMap { listOf(it.word.lowercase(), it.shortcut.lowercase()) }.toSet()
        val learnedDictSet = learnedDictSnap.map { it.lowercase() }.toSet()
        val boldFlags = slots.map { isKnownWordSnapshot(it.value, dictSet, learnedDictSet, learnedWordsSnap) }
        return SuggestionComputeResult(slots, dictCenterSlot, boldFlags)
    }

    /** v2.7.42 (1c-i) — ব্যাকগ্রাউন্ড গণনার ফল মূল থ্রেডে
     *  ভিউয়ে বসাও (আগে updateSuggestions-এর ভেতরে সিঙ্ক্রোনাস
     *  হতো — গণনা আর ভিউ-আপডেট আলাদা হলো)। word = যে শব্দের
     *  জন্য এই ফল। */
    private fun applySuggestionResult(gen: Int, result: SuggestionComputeResult, word: String) {
        if (gen != suggestionGen) return
        val slots = result.slots
        suggestionSlots = slots
        dictCenterSlot = result.dictCenterSlot
        dictCenterSlot?.let {
            val (centerText, centerSize) = dictCenterDisplay(it.display)
            dictCenterView?.text = centerText
            dictCenterView?.textSize = centerSize
        } ?: run { dictCenterView?.text = "" }
        // v2.7.29 (১) — মাঝের স্লট সেরাই থাকে (অবস্থান
        // দিয়ে); বোল্ড আর এর উপর নির্ভর করে না।
        val middleIsBest = slots.size >= 2 && word.isNotEmpty()
        // v2.7.23 (৯) — দুই লাইনের স্লট আছে কিনা (নিচে
        // স্ট্রিপের উচ্চতা বাড়ানোর জন্য)।
        var twoLineSlot = false
        for (i in suggestionViews.indices) {
            val slot = slots.getOrNull(i)
            val isBold = result.boldFlags.getOrNull(i) == true
            val addable = slot != null && !isBold
            val (slotText, slotSize) = slot?.let {
                when (it.kind) {
                    SuggestionSlotKind.LEARNED -> learnedDisplay(it.display, slotView = suggestionViews[i], addPlus = addable)
                    else -> normalSlotDisplay(it.display, suggestionViews[i], addPlus = addable)
                }
            } ?: ("" to 16f)
            // '+' সুপারস্ক্রিপ্ট (ছোট করে, উপরে) — শুধু ডিসপ্লেতে।
            val displayText: CharSequence = if (addable && slotText.isNotEmpty()) {
                SpannableStringBuilder(slotText).apply {
                    val plusStart = length
                    append("+")
                    setSpan(SuperscriptSpan(), plusStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(RelativeSizeSpan(0.6f), plusStart, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            } else slotText
            suggestionViews[i].text = displayText
            suggestionViews[i].textSize = slotSize
            // Long entry (email) shows on two lines, split
            // before @; the real value stays in suggestionSlots.
            suggestionViews[i].maxLines = if (slotText.contains('\n')) 2 else 1
            if (slotText.contains('\n')) twoLineSlot = true
            suggestionViews[i].visibility = if (slotText.isNotEmpty()) View.VISIBLE else View.GONE
            // v2.7.29 (১) — বোল্ড মানে ডিকশনারিতে আছে
            // (বিল্ট-ইন / ম্যানুয়াল / Learned / অটো-শেখা);
            // না থাকলে নরমাল। মাঝের স্লট সেরাই থাকে —
            // অবস্থান দিয়ে, বোল্ড দিয়ে নয়।
            suggestionViews[i].setTypeface(null, if (isBold) Typeface.BOLD else Typeface.NORMAL)
        }
        // v2.7.23 (৯) — দুই লাইনের স্লট দেখা গেলে স্ট্রিপের
        // মাঝের কন্টেইনারের ৩২dp ছাদ তুলে দাও (WRAP_CONTENT),
        // নইলে দ্বিতীয় লাইন ("@gmail.com") ছাদের নিচে কাটা
        // পড়ে; এক লাইনে ফিরলে আবার ৩২dp।
        // v2.7.24 (২) — ডিকশনারি সেন্টার-ডিসপ্লে এক লাইনে:
        // লুকানো ৩-স্লট বক্সের দুই লাইনের জন্য center-এর
        // উচ্চতা বাড়বে না।
        if (dictCenterSlot != null) twoLineSlot = false
        val centerLp = toolbarCenterView?.layoutParams as? LinearLayout.LayoutParams
        if (centerLp != null) {
            val wantHeight = if (twoLineSlot) LinearLayout.LayoutParams.WRAP_CONTENT else dp(32)
            if (centerLp.height != wantHeight) {
                centerLp.height = wantHeight
                toolbarCenterView?.layoutParams = centerLp
            }
        }
        for (i in suggestionDividers.indices) {
            suggestionDividers[i].visibility =
                if (slots.getOrNull(i) != null && slots.getOrNull(i + 1) != null) View.VISIBLE else View.GONE
        }
        updateClipboardChip()
        updateStripState()
        // v2.7.31 — শিফটের চেহারা (তীর+লেবেল) একটাই
        // ফাংশন থেকে (refreshShiftVisual) — onUpdateSelection-ও
        // একই ফাংশন ডাকে, তাই তীর/লেবেল/টাইপ সবসময় মেলে।
        refreshShiftVisual()
    }

    private fun updateSuggestions() {
        // v2.7.7 — সাজেশন বার আর আলাদা সারি নয় (৬ নম্বর) —
        // শব্দের সাজেশন এখন টুলবারের একটাই স্ট্রিপে দেখায়
        // (updateStripState); SuggestionEngine-এর লজিক অক্ষত।
        val isBangla = mode == Mode.BANGLA
        val enabled = if (isBangla) autocorrectBangla else autocorrectEnglish
        // v2.7.32 (1) — ফিল্ডের লেখা একবারই পড়ো (১০০ অক্ষর): চলতি
        // শব্দ (শেষ ৪০), পড়া-যায়-কিনা, আর পুরো টোকেন — তিনটেই
        // এই এক read থেকে। null (WhatsApp) মানে word "" + অপঠনযোগ্য।
        val beforeText = try {
            currentInputConnection?.getTextBeforeCursor(100, 0)?.toString()
        } catch (_: Exception) {
            null
        }
        val word = currentWordFrom(beforeText?.takeLast(40))
        val fieldReadable = beforeText != null
        // v2.7.28 (১) — L4 bootstrap ঠিক: latch-এর
        // early-return-এর আগেই ক্লিপবোর্ড পড়ো — নইলে
        // latch আর্ম থাকলে (fresh open / WhatsApp সার্চ)
        // clipboardFullText কখনোই সেট হয় না, চিপ আসে না
        // (v2.7.27-এর S1-এ ভাঙা)। পেস্ট-করা লেখা ফেরে না —
        // updateClipboardChip() নিজেই pasted-দাগ দেখে।
        updateClipboardChip()
        // v2.7.29 (২) / v2.7.31 — শিফটের চেহারা (তীর+লেবেল)
        // latch-এর আগেই হিসাব করো (v2.7.28-এর চিপ-প্যাটার্ন):
        // খোলার সময় L4 early-return-এ refreshShiftVisual()
        // না চললে তীর/লেবেল ডিফল্ট/পুরনো চেহারা দেখায়, অথচ
        // টাইপ ক্যাপিটাল হয় — তীর, লেবেল আর টাইপ মেলে না।
        // স্ট্রিপ/latch-এ হাত নেই।
        refreshShiftVisual()
        // v2.7.24 (৩) — ফিল্ডের লেখা পড়া না গেলে (WhatsApp
        // সার্চ: getTextBeforeCursor null) সাজেশন কখনোই
        // আসতে পারে না — তবু stripTypingActive=true স্ট্রিপকে
        // সাজেশন অবস্থায় আটকে রাখত ("m" আটকে থাকা)। পড়া
        // না গেলে টাইপিং-অবস্থা সাফ করো — টুলবার দৃশ্যমান
        // থাকে, স্ট্রিপ আটকায় না।
        if (word.isEmpty() && !fieldReadable) {
            stripTypingActive = false
            // v2.7.26 (L3) — অপঠনযোগ্য ফিল্ডে মেনুতে ফিরলেও
            // latch বসাও (ডিলিট/ব্যাক-হোল্ডের tick-এও ফিরবে না)।
            stripLatchedToMenus = true
        }
        // v2.7.25 (F3) — শব্দ খালি + ফিল্ড অপঠনযোগ্য হলে
        // শুরুতেই স্পষ্টভাবে সব সাজেশন-ভিউ মুছে দাও
        // (স্লট-লুপের ওপর ভরসা নয় — stale "m" যেন আর
        // দেখাতে না পারে)।
        if (word.isEmpty() && !fieldReadable) {
            for (v in suggestionViews) v.text = ""
            dictCenterView?.text = ""
            dictCenterSlot = null
        }
        // v2.7.26 (L4) — latch: একবার মেনুতে আটকালে নতুন
        // অক্ষর না টাইপ করা পর্যন্ত সাজেশন গণনাই করো না —
        // ভিউ মুছে, স্লট খালি করে, মেনুতে ফিরে যাও। ডিলিট/
        // ব্যাক-হোল্ডের tick, ফিল্ড-রিফ্রেশ — কোনো পথেই
        // সাজেশন ফিরে আসতে পারবে না (দোলা/ব্লিংক বন্ধ)।
        // ক্লিপবোর্ড চিপ (শব্দ খালি থাকলে) ল্যাচের বাইরে —
        // কপি করা লেখার চিপ দেখাতে নরমাল ফ্লো চলবে (শব্দ
        // খালি হলে সাজেশন আসে না, তাই দোলা ফেরে না)।
        if (stripLatchedToMenus && !stripTypingActive &&
            !(clipboardFullText != null && word.isEmpty())
        ) {
            // v2.7.43 (3) — ফ্ল্যাশ চলমান সাজেশন/ডিকশনারি-ট্যাপের
            // ক্ষেত্রে ভিউ মুছো না: কমিটের updateSuggestions()
            // ভিউ মুছলে ধূসর ফ্ল্যাশটাই উধাও হবে — ক্লিনআপ
            // ফ্ল্যাশ-রানেবলের হাতে (১২০ms পরে)।
            if (stripFlashView != null && stripFlashViewIsStripContent) return
            for (v in suggestionViews) v.text = ""
            dictCenterView?.text = ""
            dictCenterSlot = null
            suggestionSlots = emptyList()
            updateStripState()
            return
        }
        // v2.7.9 (৫) — ডিকশনারি: চলতি ওয়ার্ডটা সেভ করা
        // শর্টকাটের সাথে হুবহু মিললে এক্সপ্যানশনটা অগ্রাধিকারের
        // স্লটে (প্রথমে) দেখাবে — অটোকারেক্ট অন/অফ যাই হোক।
        // ক্লিক করলে onSuggestionClicked শর্টকাটটা মুছে পুরো
        // শব্দটা বসায় (আগের মতোই)।
        // v2.7.12 (১) — শর্টকাট ম্যাচিং case-insensitive:
        // ক্যাপিটালে সেভ করা শর্টকাট স্মলে লিখলেও মিলবে
        // (সেভ করা শর্টকাটের কেস বদলায় না)।
        val dictExpansion = dictionaryEntries.firstOrNull { it.shortcut.equals(word, ignoreCase = true) }?.word
        dictionaryExpansion = dictExpansion
        // v2.7.42 (1c-i) — সাজেশন গণনা ব্যাকগ্রাউন্ডে: সস্তা
        // জিনিস (ডিকশনারি এক্সপ্যানশন, Learned এন্ট্রি) এখানেই,
        // ভারী গণনা (শেখা prefix + ইঞ্জিন fuzzy) ব্যাকগ্রাউন্ড
        // থ্রেডে — টাইপিং কখনো অপেক্ষা করে না।
        val learnOn = SettingsStore.isLearnEnabled(this)
        val fullToken = extractFullToken(beforeText ?: "")
        val learnedEntry: String? = if (learnOn) learnedSuggestionFor(fullToken, learnedDictionaryEntries) else null
        if (word.isEmpty() && dictExpansion == null && learnedEntry == null) {
            // কিছুই গণনার নেই — সিঙ্ক্রোনাসভাবে খালি করো।
            suggestionSlots = emptyList()
            dictCenterSlot = null
            for (v in suggestionViews) v.text = ""
            dictCenterView?.text = ""
            updateStripState()
            refreshShiftVisual()
            return
        }
        val gen = ++suggestionGen
        // পুরনো স্লট/ভিউ সিঙ্ক্রোনাসভাবে খালি করো — stale
        // ট্যাপে ভুল শব্দ বসবে না (নতুন ফল ~মিলিসেকেন্ডে আসে)।
        // updateStripState ডাকো না — স্ট্রিপের দৃশ্যমান অবস্থা
        // বদলাবে না; ফল এলে apply-ই করবে।
        suggestionSlots = emptyList()
        dictCenterSlot = null
        for (v in suggestionViews) v.text = ""
        dictCenterView?.text = ""
        val dictEntriesSnap = dictionaryEntries.toList()
        val learnedDictSnap = learnedDictionaryEntries.toList()
        val learnedWordsSnap = if (learnOn) { ensureLearnedLoaded(); learnedWordsCache?.toMap() } else null
        val wordSnap = word
        val isBanglaSnap = isBangla
        val enabledSnap = enabled
        val dictExpansionSnap = dictExpansion
        val fullTokenSnap = fullToken
        val bg = suggestionBgHandler
        if (bg == null) {
            // ব্যাকগ্রাউন্ড থ্রেড নেই (অস্বাভাবিক) — আগের মতো সিঙ্ক্রোনাস গণনা।
            val result = computeSuggestions(wordSnap, fullTokenSnap, isBanglaSnap, enabledSnap, learnOn, dictExpansionSnap, dictEntriesSnap, learnedDictSnap, learnedWordsSnap)
            applySuggestionResult(gen, result, wordSnap)
            return
        }
        bg.removeCallbacksAndMessages(null)
        bg.post {
            val result = computeSuggestions(wordSnap, fullTokenSnap, isBanglaSnap, enabledSnap, learnOn, dictExpansionSnap, dictEntriesSnap, learnedDictSnap, learnedWordsSnap)
            voiceDotsHandler.post { applySuggestionResult(gen, result, wordSnap) }
        }
    }

    /** v2.7.7 — ইউনিফায়েড স্ট্রিপের অবস্থা (৩/৪/৫ নম্বর):
     *  MENUS = টুলবারের ফিচার আইকন; SUGGESTIONS = টাইপের
     *  সময় ওয়ার্ড সাজেশন; VOICE = ভয়েস চলার সময়
     *  "এখনই বলুন"/"লেখা হচ্ছে" (center-এ, v2.7.35 (6));
     *  v2.7.18 — "."-এর পর currentWord() খালি হলেও
     *  স্ট্রিপ নিজে মেনুতে ফেরে না (টুলবার ফেরে শুধু স্পেসে)।
     *  সময় সাজেশন থাকলে সেটাই জেতে (চিপ নয়) — Gboard-ধাঁচে। */
    private enum class StripState { MENUS, SUGGESTIONS, VOICE, CHIP }

    /** v2.7.26 (N1) — আপডেটের নোটিশ: ভার্সন বদলালে কীবোর্ড
     *  প্রথমবার খুললেই একবার Toast দেখাও ("NexaKeyboard vX —
     *  নতুন ভার্সন ইনস্টল হয়েছে"), যাতে Settings না খুলেই
     *  বোঝা যায় নতুন ভার্সন এসেছে। প্রতি ভার্সনে একবারই —
     *  দেখানো ভার্সন lastShownVersion-এ রাখা হয়। */
    private fun maybeShowUpdateNotice() {
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName ?: return
        } catch (e: Exception) {
            return
        }
        val prefs = SettingsStore.prefs(this)
        if (prefs.getString("lastShownVersion", null) == version) return
        prefs.edit().putString("lastShownVersion", version).apply()
        toast("NexaKeyboard v$version — নতুন ভার্সন ইনস্টল হয়েছে")
    }

    /** v2.7.25 (F0) — জোর-করে মেনুতে ফেরা (forced return):
     *  ট্যাপ/অপঠনযোগ্য ফিল্ডে স্ট্রিপের সব দৃশ্যমান লেখা মুছে
     *  টুলবার ফেরাও — স্লট-ডেটা ছোঁয়া হয় না (কমিটের জন্য
     *  লাগতে পারে), শুধু ভিউ আর অবস্থা পরিষ্কার হয়। */
    private fun forceStripToMenus() {
        // v2.7.26 (L2) — মেনুতে ফেরার সাথে latch বসাও:
        // নতুন অক্ষর না টাইপ করা পর্যন্ত সাজেশন ফিরবে না।
        stripLatchedToMenus = true
        stripTypingActive = false
        dictCenterSlot = null
        for (v in suggestionViews) v.text = ""
        dictCenterView?.text = ""
        updateStripState()
    }

    private fun currentStripState(): StripState {
        if (toolbarPanelOpen || modePanelOpen) return StripState.MENUS
        if (isVoiceListening || micAnimState != 0) return StripState.VOICE
        // v2.7.8 (৮) — "কোন ভয়েস ইনপুট পাওয়া যায়নি" লেখা
        // দেখানোর সময়ও স্ট্রিপ VOICE অবস্থায় থাকে (স্ট্যাটাস
        // ভিউটা দেখায়), তারপর মেনু ফিরে আসে।
        if (voiceNoInputActive) return StripState.VOICE
        // v2.7.25 (F4) — শব্দ খালি + ফিল্ড অপঠনযোগ্য হলে
        // stale ভিউ-টেক্সট দেখে SUGGESTIONS-এ যেও না —
        // সরাসরি MENUS (voice-চেকগুলো আগেই হয়ে গেছে)।
        // v2.7.28 (১) — F4-তে চিপের ছাড়: কপি করা লেখা
        // থাকলে MENUS নয়, CHIP (নইলে WhatsApp সার্চে নতুন
        // কপির চিপ কখনোই আসত না — L4-ঠিকের পরও)। শব্দ
        // খালি বলে স্লট/সাজেশন-ভিউ খালি থাকে, তাই "m"-
        // আটকা ফেরে না — শুধু চিপ দেখায়।
        if (currentWord().isEmpty() && !isFieldTextReadable() && clipboardFullText == null) return StripState.MENUS
        // v2.7.18 — টাইপ শুরু হলে স্ট্রিপ সাজেশন অবস্থায়
        // থাকে ("." -র পরও মেনু নিজে থেকে ফেরে না) — টুলবার
        // ফেরে শুধু স্পেসবার চাপলে (stripTypingActive দেখো)।
        if (stripTypingActive) return StripState.SUGGESTIONS
        if (suggestionViews.any { it.text.isNotEmpty() }) return StripState.SUGGESTIONS
        if (clipboardFullText != null) return StripState.CHIP
        return StripState.MENUS
    }

    private fun updateStripState() {
        val center = toolbarCenterView ?: return
        val state = currentStripState()
        val showCenter = state != StripState.MENUS
        for (view in toolbarButtonViews.values) {
            view.visibility = if (showCenter) View.GONE else View.VISIBLE
        }
        // v2.7.24 (১) — v2.7.23-এর weight-1f বদলটা তুলে দেওয়া
        // হলো: no-input মেসেজ আর ভয়েস ইউনিটে নয় — center-এর
        // voiceNoInputView-এ এক লাইনে, মাঝখানে দেখায়; মেনু/
        // মাইক ফিক্সড ৪৮dp করে (v2.7.43 (6)) — বাটন দুটো আর
        // নড়ে না। no-input অবস্থায় ভয়েস ইউনিট GONE
        // (ক্যানসেল করার কিছু নেই — সেশন শেষ)।
        center.visibility = if (showCenter) View.VISIBLE else View.GONE
        suggestionsContainerView?.visibility =
            if (state == StripState.SUGGESTIONS && dictCenterSlot == null) View.VISIBLE else View.GONE
        // v2.7.24 (২) — ডিকশনারি এন্ট্রি থাকলে ৩-স্লট বক্সের
        // বদলে সেন্টার-করা পুরো-চওড়া dictCenterView দেখায়।
        dictCenterView?.visibility =
            if (state == StripState.SUGGESTIONS && dictCenterSlot != null) View.VISIBLE else View.GONE
        // v2.7.35 (6) — ভয়েস স্ট্যাটাস লেখা center-এ ("এখনই
        // বলুন"/"লেখা হচ্ছে") — পুরনো Cancel ইউনিট তোলা।
        voiceStatusTextView?.visibility =
            if (state == StripState.VOICE && !voiceNoInputActive) View.VISIBLE else View.GONE
        voiceNoInputView?.visibility = if (voiceNoInputActive) View.VISIBLE else View.GONE
        // v2.7.24 (১) — no-input এক লাইনে: আগের দুই লাইনের
        // স্লট থেকে center WRAP_CONTENT থেকে থাকলে ৩২dp-তে
        // ফেরাও (শুধু এই অবস্থায়)।
        if (voiceNoInputActive) {
            val centerLp = center.layoutParams as? LinearLayout.LayoutParams
            if (centerLp != null && centerLp.height != dp(32)) {
                centerLp.height = dp(32)
                center.layoutParams = centerLp
            }
        }
        // v2.7.35 (6) — মেনু বাটনের আইকন ভয়েস-সচেতন (✕/☰)।
        refreshMenuButton()
        clipboardChipView?.visibility =
            if (state == StripState.CHIP) View.VISIBLE else View.GONE
        // v2.7.35 (6) — স্ট্যাটাস লেখাটা স্থির (ডট নেই):
        // প্রতিবার স্ট্রিপ রিফ্রেশে পর্যায় থেকে বসাও — শোনার
        // সময় "এখনই বলুন", লেখার সময় "লেখা হচ্ছে"। "কোন
        // ভয়েস ইনপুট পাওয়া যায়নি" মেসেজটা showVoiceNoInput
        // নিজে বসায় (updateStripState-এর পরে), তাই এখানে
        // সেটা ছোঁয়া হয় না।
        if (state == StripState.VOICE && !voiceNoInputActive) {
            voiceStatusTextView?.text = if (micAnimState == 2) "লেখা হচ্ছে" else "এখনই বলুন"
        }
    }

    /** v2.7.35 (6) — মেনু বাটনের আইকন ভয়েস-সচেতন: ভয়েস চালু
     *  থাকলে (শুনছে বা লিখছে) বাটনটা ✕ দেখায় — চাপলে ভয়েস
     *  ক্যানসেল হয় (ক্লিকটা বাটন বানানোর সময়েই ভয়েস-সচেতন
     *  করা আছে); প্যানেল খোলা থাকলেও ✕; নইলে ☰। ভয়েস
     *  শেষ হলে (updateStripState-এর ভেতর থেকে ডাকা হয়)
     *  আবার ☰ ফিরে আসে — টুলবারও ফিরে আসে। */
    private fun refreshMenuButton() {
        val button = menuButtonView ?: return
        button.setImageResource(
            when {
                isVoiceListening || micAnimState != 0 -> R.drawable.ic_close
                toolbarPanelOpen || modePanelOpen -> R.drawable.ic_close
                else -> R.drawable.ic_menu_hamburger
            }
        )
    }

    // v2.7.35 (6) — পুরনো Cancel ইউনিট তোলা: "এখনই বলুন"/
    // "লেখা হচ্ছে" লেখাটা এখন center-এ, updateStripState-এ
    // পর্যায় থেকে স্থিরভাবে বসে (ডট ১→৫ লুপ আর নেই)।

    /** v2.7.8 (৮) — "কোন ভয়েস ইনপুট পাওয়া যায়নি" লেখা
     *  সরাও (নতুন সেশন শুরু হলে বা ক্যান্সেল করলে)। */
    private fun clearVoiceNoInput() {
        if (!voiceNoInputActive && voiceNoInputRunnable == null) return
        voiceNoInputRunnable?.let { voiceDotsHandler.removeCallbacks(it) }
        voiceNoInputRunnable = null
        voiceNoInputActive = false
        updateStripState()
    }

    /** v2.7.8 (৮) — কিছু শোনা যায়নি: কিছুই কমিট না করে
     *  টুলবারের স্ট্রিপে (যেখানে "এখনই বলুন"/"লেখা হচ্ছে"
     *  থাকে) সংক্ষিপ্ত সময় (২ সেকেন্ড) "কোন ভয়েস ইনপুট
     *  পাওয়া যায়নি" দেখাও, তারপর টুলবারের মেনু ফিরে আসবে।
     *  টোস্ট নয় — মুরাদ ০৯:২৪-এ পরিষ্কার করেছেন। */
    private fun showVoiceNoInput() {
        // v2.7.9 (৬) — গেট: মাইক না চাপলে কখনো নয় (ফিল্ড
        // বদল/কীবোর্ড লুকানো/রিবিল্ড থেকে আসা থামার পথে
        // commitVoiceBuffer খালি বাফারে এটা ডাকত — তাই মাইক
        // না চাপলেও লেখাটা আসত)। একবার দেখালে গেট বন্ধ।
        if (!voiceNoInputAllowed) return
        voiceNoInputAllowed = false
        // v2.7.35 (7) — লেখাটা এখন center-এর voiceNoInputView-এ
        // (ভয়েস ইউনিটে নয়): এক লাইনে, মাঝখানে; তিন ডট বাদ
        // গেল ("কোনো ভয়েস পাওয়া যায়নি"), সাইজ 16sp
        // ফিক্সড (v2.7.37 (4)(5)) — "এখনই বলুন"/"লেখা হচ্ছে"-র
        // সমান। ছোট লেখাটা ৩৬০dp ফোনের সেন্টারে (২৪০dp)
        // 16sp-তে ধরে (মাপা: ~১৭৩–১৮৫dp); ৩২০dp ফোনে (২১৩dp)-ও
        // ধরে।
        showStripVoiceMessage("কোনো ভয়েস পাওয়া যায়নি")
    }

    /** v2.7.38 (4) — স্ট্রিপের সেন্টারে সংক্ষিপ্ত বার্তা
     *  (২ সেকেন্ড): নো-ইনপুট ("কোনো ভয়েস পাওয়া যায়নি")
     *  আর ক্যানসেল ("বাতিল করা হয়েছে") — দুটোই একই ভিউতে
     *  (voiceNoInputView), ১৬sp নরমাল, সেন্টার, তারপর
     *  মেনুতে ফেরা। উপরের নোটিশ-ব্যানার নয় — মুরাদের
     *  নিয়ম: সব নির্দেশনা সাজেশন বারের ভেতরেই। */
    private fun showStripVoiceMessage(text: String) {
        clearVoiceNoInput()
        stopMicAnimation()
        voiceNoInputActive = true
        updateStripState()
        voiceNoInputView?.text = text
        voiceNoInputView?.textSize = 16f
        val r = Runnable {
            voiceNoInputActive = false
            voiceNoInputRunnable = null
            updateStripState()
        }
        voiceNoInputRunnable = r
        voiceDotsHandler.postDelayed(r, 2000)
    }

    /** v2.7.8 (৮) — WAV-এর PCM স্যাম্পলের RMS: নীরব
     *  রেকর্ডিং চেনা। নীরব অডিও Gemini-কে পাঠালে সে মনগড়া
     *  লেখা বানায় — তাই আগেই ধরা। RMS < 200 (16-bit full
     *  scale 32768-এর ~0.6%) মানে ঘরের নীরবতা/মাইকের নিজের
     *  নয়েজ — কথা নয় (সাধারণ কথা অনেক জোরে, RMS হাজারের
     *  ঘরে)। 44 বাইটের WAV হেডার বাদ দিয়ে হিসাব।
     *  v2.7.22 (2) — fromByte/toByte: রেঞ্জ-ভিত্তিক RMS
     *  (wavSpeechLike ট্রিম করা অংশ আর 100ms উইন্ডো মাপে)। */
    private fun wavRms(audioBytes: ByteArray, fromByte: Int = 44, toByte: Int = audioBytes.size): Double {
        if (toByte <= fromByte || audioBytes.size <= 44) return 0.0
        var sum = 0.0
        var n = 0
        var i = fromByte
        while (i + 1 < toByte) {
            val sample = ((audioBytes[i].toInt() and 0xFF) or (audioBytes[i + 1].toInt() shl 8)).toShort().toInt()
            sum += sample.toDouble() * sample.toDouble()
            n++
            i += 2
        }
        if (n == 0) return 0.0
        return kotlin.math.sqrt(sum / n)
    }

    /** v2.7.22 (2) — রেকর্ডিংয়ে আসল কথা আছে কিনা — শুধু
     *  জোর (RMS) নয়, তিনটে শর্ত একসাথে:
     *  (ক) দৈর্ঘ্য ≥ 800ms — এর চেয়ে ছোট মানে মাইকে দ্বিতীয়
     *  ক্লিক (ক্যানসেল করতে গিয়ে থামা); এত ছোট ক্লিপে
     *  ট্যাপের শব্দই RMS-এ জেতে, Gemini মনগড়া লেখা বানায়
     *  (মুরাদ ১৭:৫৪ — <1s-এ দ্বিতীয় ক্লিকেও "লেখা হচ্ছে" এসে
     *  লেখা বসে যেত)।
     *  (খ) শুরু 150ms আর শেষ 100ms বাদ দিয়ে RMS ≥ 200 —
     *  মাইক চাপা/ছাড়ার ট্যাপের শব্দ বাদ (v2.7.8-এর গেট)।
     *  (গ) 100ms উইন্ডোতে কথা-ধাঁচের ওঠানামা: সবচেয়ে জোর
     *  উইন্ডো RMS ≥ 600 আর max/mean ≥ 1.5 — দোকানের একটানা
     *  শব্দে (ফ্যান/কোলাহল) সব উইন্ডো প্রায় সমান, RMS 200
     *  ছাড়ালেও কথার peak থাকে না (মুরাদ ১৭:৫২/১৭:৫৬ —
     *  মাঝে মাঝে নীরবেও লেখা বসে যেত)।
     *  16 kHz mono 16-bit → 32000 bytes/sec (32 bytes/ms)।
     *  শর্ত না মিললে Gemini-কে ডাকা হয় না — "কোন ভয়েস
     *  ইনপুট পাওয়া যায়নি" দেখায় (আগের আচরণ অক্ষত)। */
    private fun wavSpeechLike(audioBytes: ByteArray): Boolean {
        val pcmBytes = audioBytes.size - 44
        if (pcmBytes < 800 * 32) return false
        val trimStart = 44 + 150 * 32
        val trimEnd = audioBytes.size - 100 * 32
        if (trimEnd <= trimStart) return false
        if (wavRms(audioBytes, trimStart, trimEnd) < 200.0) return false
        var maxWin = 0.0
        var sumWin = 0.0
        var winCount = 0
        var w = trimStart
        while (w + 3200 <= trimEnd) {
            val r = wavRms(audioBytes, w, w + 3200)
            if (r > maxWin) maxWin = r
            sumWin += r
            winCount++
            w += 3200
        }
        if (winCount == 0) return false
        val meanWin = sumWin / winCount
        if (maxWin < 600.0) return false
        if (meanWin <= 0.0 || maxWin / meanWin < 1.5) return false
        return true
    }

    // v2.7.3 — setVoiceStatus ডিলিট: স্ট্যাটাস লেখা আর সাজেশন
    // বারে দেখানো হয় না — মাইক বাটনের অ্যানিমেশনই অবস্থা বোঝায়
    // (startMicAnimationListening/Writing, stopMicAnimation)।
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
        val chipText = clipboardChipTextView ?: return
        // v2.7.32 (1) - ক্লিপবোর্ড না বদলালে (dirty নয়) আবার পড়ো না —
        // আগের clipboardFullText/চিপের লেখাই থাকে।
        if (!clipboardChipDirty) return
        clipboardChipDirty = false
        val text = try {
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        } catch (e: Exception) {
            null
        }
        if (text.isNullOrEmpty()) {
            clipboardFullText = null
            return
        }
        // v2.7.14 (২) — persisted দাগও দেখো: রিস্টার্টের পর
        // মেমরির var null থাকলেও সেভ করা মান থাকে।
        val pasted = lastPastedClipboardText ?: SettingsStore.lastPastedClipboard(this)
        if (text == pasted) {
            // ইতিমধ্যে পেস্ট করা হয়েছে — চিপে আর দেখাবে না।
            clipboardFullText = null
            return
        }
        clipboardFullText = text
        val flat = text.replace(Regex("\\s+"), " ")
        val preview = if (flat.length > 20) flat.take(20) + "…" else flat
        chipText.text = preview
        // v2.7.7 — চিপের visibility আর এখানে বদলায় না;
        // updateStripState() স্ট্রিপের অবস্থা দেখে বসায়।
    }

    // v2.7.28 (৫) — সাজেশন/ডিকশনারি/চিপ ট্যাপের ফ্ল্যাশ:
    // ট্যাপ করা আইটেমের জায়গায় ধূসর রেকট্যাঙ্গেল (Gboard-
    // ধাঁচে) ~১২০ms দেখিয়ে তারপর কমিট — স্ট্রিপ রিফ্রেশ
    // সাথে সাথে মুছে গেলে ফ্ল্যাশ চোখে পড়ত না। একসাথে
    // একটাই pending ফ্ল্যাশ (দ্রুত দুই ট্যাপে আগেরটা বাতিল
    // — শেষ ট্যাপটাই জেতে, দুইবার কমিট হয় না)।
    private var stripFlashRunnable: Runnable? = null
    private var stripFlashView: View? = null
    // v2.7.43 (3) — ফ্ল্যাশের ভিউটা স্ট্রিপ-কনটেন্ট
    // (সাজেশন স্লট / dictCenterView) নাকি চিপ — ক্লিনআপ
    // আর L4 গার্ডের জন্য।
    private var stripFlashViewIsStripContent: Boolean = false
    private var stripFlashViewWasChip: Boolean = false
    private fun stripFlashColor(): Int =
        if (darkTheme) Color.parseColor("#3C4043") else Color.parseColor("#DADCE0")
    private fun runAfterStripFlash(view: View, block: () -> Unit) {
        // v2.7.43 (3) — কমিট সাথে সাথে হয় বলে একই ভিউতে
        // আবার ট্যাপ হলে দ্বিতীয় কমিট নয় (আগে দেরির কারণে
        // বাতিলই দ্বিতীয় কমিট ঠেকাত)।
        if (stripFlashView === view && stripFlashRunnable != null) return
        stripFlashRunnable?.let { stripFlashView?.removeCallbacks(it) }
        stripFlashView?.let { it.background = null }
        stripFlashRunnable = null
        stripFlashView = null
        stripFlashViewIsStripContent = view === suggestionViews.getOrNull(0)
            || view === suggestionViews.getOrNull(1)
            || view === suggestionViews.getOrNull(2)
            || view === dictCenterView
        stripFlashViewWasChip = view === clipboardChipView
        view.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(4).toFloat()
            setColor(stripFlashColor())
        }
        // v2.7.43 (3) — কমিট সাথে সাথে (ট্যাপের ফিডব্যাক —
        // ধূসর — একই সময়ে দেখায়); ক্লিনআপ ~১২০ms পরে।
        block()
        val r = Runnable {
            val wasChip = stripFlashViewWasChip
            stripFlashRunnable = null
            stripFlashView = null
            stripFlashViewIsStripContent = false
            stripFlashViewWasChip = false
            view.background = null
            // ফ্ল্যাশ-ক্লিনআপ: এই ১২০ms-এ কি টাইপ হলে
            // onCharKey ল্যাচ (stripLatchedToMenus) মুছে
            // দিয়েছে — তখন মেনুতে ফেরা নয় (নতুন সাজেশন
            // মুছবে না)।
            if (stripLatchedToMenus) forceStripToMenus()
            // চিপের পেস্টে updateSuggestions() ফ্ল্যাশের
            // সময় থেমেছিল — এখন চিপ লুকাবে।
            if (wasChip) updateSuggestions()
        }
        stripFlashRunnable = r
        stripFlashView = view
        view.postDelayed(r, 120)
    }

    /** Tapping the clipboard chip pastes the FULL copied text. */
    private fun onClipboardChipClicked() {
        // v2.7.28 (৫) — চিপেও ধূসর ফ্ল্যাশ দেখিয়ে তারপর পেস্ট।
        val chip = clipboardChipView
        if (chip != null) runAfterStripFlash(chip) { pasteClipboardChip() }
        else pasteClipboardChip()
    }

    private fun pasteClipboardChip() {
        val text = clipboardFullText ?: return
        pushUndoSnapshot()
        currentInputConnection?.commitText(text, 1)
        SettingsStore.addClipboardItem(this, text)
        // v2.5.14 — পেস্ট হয়ে গেল: চিপে আর দেখাবে না।
        lastPastedClipboardText = text
        clipboardChipDirty = true
        // v2.7.43 (3) — চিপে ফ্ল্যাশ চললে স্ট্রিপ রিফ্রেশ
        // ক্লিনআপে (১২০ms পরে) — এখনই রিফ্রেশ করলে চিপ
        // লুকিয়ে ধূসর ফ্ল্যাশটাই উধাও হবে।
        if (stripFlashView === clipboardChipView && stripFlashRunnable != null) return
        updateSuggestions()
    }

    private fun onSuggestionClicked(suggestion: String) {
        if (suggestion.isEmpty()) return
        val ic = currentInputConnection
        // v2.7.25 (F2) — কানেকশন নেই বলে শুধু ফিরো না —
        // স্ট্রিপ জোর করে মেনুতে ফেরাও (ট্যাপের কাজ শেষ)।
        if (ic == null) {
            forceStripToMenus()
            return
        }
        // v2.7.24 (৩) — ফিল্ডের লেখা পড়া না গেলে (WhatsApp
        // সার্চ: getTextBeforeCursor null) ট্যাপে সাজেশন
        // বসিও না — ফিল্ডে লেখাটা আগেই আছে, আবার বসালে
        // ডুপ্লিকেট হবে ("m" → "mm")। শুধু স্ট্রিপ মেনুতে
        // ফেরাও।
        if (currentWord().isEmpty() && !isFieldTextReadable()) {
            stripTypingActive = false
            updateSuggestions()
            return
        }
        pushUndoSnapshot()
        val word = currentWord()
        val prevWord = wordBeforeCurrentWord(word)
        if (word.isNotEmpty()) ic.deleteSurroundingText(word.length, 0)
        pendingPreBase = null
        // v2.7.38 (5) — সাজেশন ট্যাপে শুধু শব্দটাই বসবে,
        // শেষে কোনো স্পেস নয় (মুরাদ, ৪ ডিসেম্বর ১২:২৬ —
        // স্পেস থাকলে "word ." হয়ে যেত; দরকার হলে তিনি
        // কীবোর্ড থেকেই স্পেস দেবেন)।
        ic.commitText(suggestion, 1)
        // v2.7.18 — সাজেশন ট্যাপে শব্দ + স্পেস বসে — স্পেস
        // চাপার মতোই, তাই টুলবার ফিরবে।
        stripTypingActive = false
        // v2.7.13 (১) — সাজেশন ট্যাপে বসানো শব্দটাও শেখো।
        learnCommittedWord(suggestion.trim(), prevWord)
        updateSuggestions()
    }

    /** v2.7.24 (৩) — ফিল্ডের লেখা পড়া যায় কিনা: WhatsApp
     *  সার্চের মতো ফিল্ডে getTextBeforeCursor null দেয় —
     *  সেখানে সাজেশন/ডিলিট/কমিটের হিসেব করা যায় না। */
    private fun isFieldTextReadable(): Boolean {
        return try {
            currentInputConnection?.getTextBeforeCursor(1, 0) != null
        } catch (_: Exception) {
            true
        }
    }

    // v2.7.43 (6) — স্ট্রিপের মেনু/মাইক বাটনের ফিক্সড চওড়া
    // (আইকন + অল্প প্যাডিং, ৪৮dp): কিনারার কাছে থাকে, মাঝের
    // টুলবারে বেশি জায়গা যায়। v2.7.40-এর ফিক্সড-চওড়া
    // নিয়ম (ড্রিফট নয়) অপরিবর্তিত — শুধু ১/৬ থেকে সরু।
    private fun stripSideWidthPx(): Int = dp(48)

    /** v2.7.24 (১/২) — সেন্টার কন্টেইনারের চওড়া (px):
     *  মাপা থাকলে সেটা, নইলে স্ক্রিনের প্রস্থ থেকে দুই
     *  পাশের মেনু/মাইক বাদ (v2.7.43 (6) — মেনু/মাইক
     *  ফিক্সড ৪৮dp করে, তাই সেন্টার = প্রস্থ - ৯৬dp —
     *  টুলের সংখ্যা যাই হোক)। */
    private fun centerWidthPx(): Int {
        toolbarCenterView?.width?.takeIf { it > 0 }?.let { return it }
        return (resources.displayMetrics.widthPixels - 2 * stripSideWidthPx())
    }

    /** v2.7.24 (২) — ডিকশনারি এন্ট্রির সেন্টার-ডিসপ্লে: পুরো
     *  লেখা এক লাইনে, সেন্টারের পুরো চওড়ায়; v2.7.37 (5) —
     *  16sp ফিক্সড (ছোট হয় না); এক লাইনে না ধরলে শুধু তখন
     *  ডট-ছোটকরণ (প্রথম ৩ + ".." + শেষের ৪)। */
    private fun dictCenterDisplay(value: String): Pair<String, Float> {
        val paint = Paint().apply {
            typeface = Typeface.DEFAULT
            isAntiAlias = true
        }
        paint.textSize = 16f * resources.displayMetrics.scaledDensity
        if (paint.measureText(value) <= centerWidthPx()) return value to 16f
        val core = if (value.length > 9) value.take(3) + ".." + value.takeLast(4) else value
        return core to 16f
    }

    /** v2.7.23 (৯) — লম্বা NORMAL স্লটের (ম্যানুয়াল ডিকশনারি
     *  এক্সপ্যানশন, যেমন exmurad@gmail.com) ফিট-ডিসপ্লে:
     *  learnedDisplay-এর মতোই — @-এর আগে বা মাঝের স্পেসে
     *  ভেঙে দুই লাইন, v2.7.37 (5) — 16sp ফিক্সড (ছোট হয়
     *  না); দুই লাইনেও না ধরলে শুধু তখন মাঝখানে ছোটকরণ
     *  (প্রথম ৩ + ".." + শেষের ৪)। ইনভার্টেড কমা কোথাও
     *  নেই (v2.7.29 (১))। আসল value বদলায়
     *  না — ক্লিকে suggestionSlots-এর value-ই বসে। */
    private fun normalSlotDisplay(value: String, slotView: TextView, addPlus: Boolean = false): Pair<String, Float> {
        val slotWidth = slotView.width.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels / 3 - dp(16))
        // Measure with a BOLD paint: the middle slot is bold, so
        // if it fits bold it fits in any slot.
        val paint = Paint().apply {
            typeface = Typeface.DEFAULT_BOLD
            isAntiAlias = true
        }
        fun fits(text: String, sizeSp: Float): Boolean {
            paint.textSize = sizeSp * resources.displayMetrics.scaledDensity
            // v2.7.36 (8) — '+'-এর চওড়াও ধরো (পূর্ণ সাইজে
            // মেপে — সুপারস্ক্রিপ্ট ছোট হয়, তাই রক্ষণশীল মাপ)।
            val probe = if (addPlus) "$text+" else text
            return probe.split('\n').all { paint.measureText(it) <= slotWidth }
        }
        val candidates = mutableListOf(value)
        val at = value.indexOf('@')
        if (at > 0) candidates.add(value.substring(0, at) + "\n" + value.substring(at))
        val space = value.indices.filter { value[it] == ' ' }
            .minByOrNull { kotlin.math.abs(it - value.length / 2) }
        if (space != null && space > 0 && space < value.length - 1) {
            candidates.add(value.substring(0, space) + "\n" + value.substring(space + 1))
        }
        // v2.7.36 (6) — 16sp ফিক্সড; দুই-লাইন ভাগ থাকবে;
        // ডট-ছোটকরণ শুধু তখনই যখন ১৬sp-এ দুই লাইনেও না ধরে।
        for (c in candidates) if (fits(c, 16f)) return c to 16f
        val core = if (value.length > 9) value.take(3) + ".." + value.takeLast(4) else value
        return core to 16f
    }

    /** v2.7.21 (2) — Learned Dictionary display. Rule, in
     *  order: (a) small entries show WHOLE, within two lines
     *  — split before @, or at a space near the middle; v2.7.36
     *  (5) — 16sp ফিক্সড (ছোট হয় না), NO truncation;
     *  (b) only a big entry that cannot fit in two lines even
     *  at 16sp is shortened in the middle: first 3 + ".." +
     *  last 4 (e.g. exm...com); (c) the whole thing is tried
     *  first — dots only when it cannot fit. Returns the display
     *  text and the text size to use. v2.7.29 (১) — ইনভার্টেড
     *  কমা আর কোথাও নেই (quoted প্যারামিটার তোলা)। */
    private fun learnedDisplay(value: String, slotView: TextView, addPlus: Boolean = false): Pair<String, Float> {
        val full = value
        val slotWidth = slotView.width.takeIf { it > 0 }
            ?: (resources.displayMetrics.widthPixels / 3 - dp(16))
        // Measure with a BOLD paint: the middle slot is bold, so
        // if it fits bold it fits in any slot.
        val paint = Paint().apply {
            typeface = Typeface.DEFAULT_BOLD
            isAntiAlias = true
        }
        fun fits(text: String, sizeSp: Float): Boolean {
            paint.textSize = sizeSp * resources.displayMetrics.scaledDensity
            // v2.7.36 (8) — '+'-এর চওড়াও ধরো (পূর্ণ সাইজে
            // মেপে — সুপারস্ক্রিপ্ট ছোট হয়, তাই রক্ষণশীল মাপ)।
            val probe = if (addPlus) "$text+" else text
            return probe.split('\n').all { paint.measureText(it) <= slotWidth }
        }
        val candidates = mutableListOf(full)
        val at = full.indexOf('@')
        if (at > 0) candidates.add(full.substring(0, at) + "\n" + full.substring(at))
        val space = full.indices.filter { full[it] == ' ' }
            .minByOrNull { kotlin.math.abs(it - full.length / 2) }
        if (space != null && space > 0 && space < full.length - 1) {
            candidates.add(full.substring(0, space) + "\n" + full.substring(space + 1))
        }
        // v2.7.36 (6) — 16sp ফিক্সড; ডট-ছোটকরণ শুধু তখনই
        // যখন ১৬sp-এ দুই লাইনেও না ধরে।
        for (c in candidates) if (fits(c, 16f)) return c to 16f
        val core = if (value.length > 9) value.take(3) + ".." + value.takeLast(4) else value
        return core to 16f
    }

    /** v2.7.20 (3) — whole token before the cursor: up to the
     *  last space / newline / tab (dots/@ included) — needed
     *  to catch a full email. */
    private fun fullTokenBeforeCursor(): String {
        val text = currentInputConnection?.getTextBeforeCursor(100, 0)?.toString() ?: return ""
        return extractFullToken(text)
    }

    /** v2.7.20 (3) — strip slot tap: a Learned entry replaces
     *  the current token with the whole entry; a normal slot
     *  commits as before. v2.7.29 (১) — সিঙ্গেল ট্যাপে শুধু
     *  কমিট, কখনো সেভ নয় (সেভ শুধু long-press-এ)। */
    private fun onSuggestionSlotClicked(index: Int, tappedView: View? = null) {
        // v2.7.28 (৫) — ট্যাপ করা ভিউ থাকলে ধূসর ফ্ল্যাশ
        // দেখিয়ে তারপর কমিট; ফ্ল্যাশ ছাড়া ডাকলে আগের
        // মতোই সরাসরি।
        if (tappedView != null) {
            // v2.7.43 (3) — স্লটটা ধরে রাখো, সাথে সাথে কমিট
            // করো (ফ্ল্যাশ-হেলপারের block-এ); মেনুতে ফেরা
            // ক্লিনআপে (১২০ms পরে) — forceStripToMenus()
            // আগে ডাকলে সাজেশন-ভিউ লুকিয়ে ধূসর ফ্ল্যাশটাই
            // উধাও হবে। dictCenterView-এর ট্যাপও এই পথেই
            // আসে (onSuggestionSlotClicked(idx, it))।
            val slot = suggestionSlots.getOrNull(index)
            if (slot == null) {
                forceStripToMenus()
                return
            }
            runAfterStripFlash(tappedView) {
                // v2.7.25 (F1) — ট্যাপ করলেই জোর করে স্ট্রিপ
                // পরিষ্কার (ল্যাচ বসাও) — তবে ধূসর ফ্ল্যাশ
                // মুছে নয় (ফ্ল্যাশের নিজের ক্লিনআপ ১২০ms
                // পরে এটা করবে)।
                stripLatchedToMenus = true
                stripTypingActive = false
                when (slot.kind) {
                    SuggestionSlotKind.LEARNED -> commitLearnedEntry(slot.value)
                    SuggestionSlotKind.DICT -> onSuggestionClicked(slot.value)
                    SuggestionSlotKind.NORMAL -> onSuggestionClicked(slot.value)
                }
            }
            return
        }
        // v2.7.25 (F1) — ট্যাপ করলেই জোর করে স্ট্রিপ পরিষ্কার
        // (stale ভিউ-টেক্সট মুছে দাও); তারপর স্লট থাকলে
        // স্বাভাবিক কমিট — স্লট না থাকলে মেনুতেই ফেরো।
        val slot = suggestionSlots.getOrNull(index)
        forceStripToMenus()
        if (slot == null) return
        when (slot.kind) {
            SuggestionSlotKind.LEARNED -> commitLearnedEntry(slot.value)
            SuggestionSlotKind.DICT -> onSuggestionClicked(slot.value)
            SuggestionSlotKind.NORMAL -> onSuggestionClicked(slot.value)
        }
    }

    /** v2.7.29 (১) — ডিকশনারিতে আছে কিনা: বিল্ট-ইন
     *  শব্দতালিকা, ম্যানুয়াল Dictionary, Learned
     *  Dictionary বা অটো-শেখা শব্দ — যেকোনো একটায়
     *  থাকলেই সাজেশন বোল্ড হবে। */
    // v2.7.42 (1c-ii) — O(1) HashSet দিয়ে: বিল্ট-ইন শব্দ
    // (SuggestionEngine.knownWordsSet), ম্যানুয়াল/ Learned
    // ডিকশনারি (dictWordsSet / learnedDictWordsSet), অটো-শেখা
    // (learnedWordsCache-এর কি — Map-এ containsKey O(1))।
    // আগে প্রতি কি-স্ট্রোকে ৬ বার ২৬১৯ শব্দের linear স্ক্যান হতো।
    private fun isInAnyDictionary(word: String): Boolean {
        if (word.isEmpty()) return false
        val lower = word.lowercase()
        if (SuggestionEngine.isKnownWord(word)) return true
        if (lower in dictWordsSet) return true
        if (lower in learnedDictWordsSet) return true
        ensureLearnedLoaded()
        return learnedWordsCache?.containsKey(lower) == true
    }

    /** v2.7.29 (১) — Learned Dictionary-তে যোগ করো
     *  (চুপচাপ — টোস্ট/আপডেট কলার করবে)। নতুন যোগ
     *  হলে true ফেরে। */
    private fun addToLearnedDictionary(token: String): Boolean {
        if (token.isEmpty()) return false
        val current = SettingsStore.learnedDictionaryEntries(this).toMutableList()
        if (current.any { it.equals(token, ignoreCase = true) }) return false
        current.add(token)
        SettingsStore.saveLearnedDictionaryEntries(this, current)
        learnedDictionaryEntries = current
        return true
    }

    /** v2.7.29 (১) — সাজেশন long-press: ডিকশনারিতে নেই
     *  এমন শব্দ Learned Dictionary-তে সেভ হয় + টেক্সট
     *  বক্সেও বসে + পপআপ জানায়। ডিকশনারিতে থাকলে শুধু
     *  বসে (সেভ নয়, পপআপ নয়)। সিঙ্গেল ট্যাপে কখনো সেভ
     *  হয় না। true ফেরে — ট্যাপ-হ্যান্ডলার চলে না। */
    private fun onSuggestionSlotLongClicked(index: Int, view: View?): Boolean {
        val slot = suggestionSlots.getOrNull(index)
        if (slot == null) {
            forceStripToMenus()
            return true
        }
        val value = slot.value
        forceStripToMenus()
        if (!isInAnyDictionary(value)) {
            addToLearnedDictionary(value)
            toast("ডিকশনারিতে সেভ করা হয়েছে")
        }
        when (slot.kind) {
            SuggestionSlotKind.LEARNED -> commitLearnedEntry(value)
            SuggestionSlotKind.DICT -> onSuggestionClicked(value)
            SuggestionSlotKind.NORMAL -> onSuggestionClicked(value)
        }
        return true
    }

    /** v2.7.20 (3) — Learned entry tapped: the whole entry
     *  replaces the current whole token (dots/@ included) —
     *  currentWord() would only delete the part after the
     *  last dot. Not fed to learned_words (it is already in
     *  the Learned Dictionary). */
    private fun commitLearnedEntry(entry: String) {
        if (entry.isEmpty()) return
        val ic = currentInputConnection ?: return
        pushUndoSnapshot()
        val tokenLen = fullTokenBeforeCursor().length
        val delLen = if (tokenLen > 0) tokenLen else currentWord().length
        if (delLen > 0) ic.deleteSurroundingText(delLen, 0)
        pendingPreBase = null
        // v2.7.38 (5) — Learned এন্ট্রি ট্যাপেও শুধু এন্ট্রিটাই
        // বসবে, শেষে কোনো স্পেস নয় (onSuggestionClicked-এর
        // মতোই — সাজেশন ট্যাপে অটো-স্পেস বাদ)।
        ic.commitText(entry, 1)
        stripTypingActive = false
        updateSuggestions()
    }
}

/** v2.7.40 (2) — Copy/Cut-এর লক্ষ্য (pure, টেস্টযোগ্য — কোনো
 *  Android/InputConnection ছোঁয় না):
 *  - সিলেকশন থাকলে (খালি নয়) → সিলেক্ট করা অংশই।
 *  - সিলেকশন না থাকলে → ফিল্ডের পুরো লেখা (before + after)।
 *  - ফিল্ড খালি থাকলে → null (কপি/কাট করার কিছু নেই)।
 *  isWholeField = সিলেকশন নয়, পুরো ফিল্ড (Cut-এ মোছার
 *  পদ্ধতি আলাদা: পুরো ফিল্ড deleteSurroundingText-এ,
 *  সিলেকশন খালি commitText-এ)। */
data class CopyCutTarget(val text: String, val isWholeField: Boolean)

fun copyCutTarget(selected: String?, before: String, after: String): CopyCutTarget? {
    val sel = selected?.takeIf { it.isNotEmpty() }
    if (sel != null) return CopyCutTarget(sel, false)
    val whole = before + after
    if (whole.isEmpty()) return null
    return CopyCutTarget(whole, true)
}
