package com.murad.nexakeyboard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * All NexaKeyboard v2 settings, stored in SharedPreferences "nexa_prefs".
 * No API key or user text is ever hardcoded here.
 *
 * Keys:
 *  gemini_api_key      String, empty = not set
 *  toolbar_order       String, comma list of VISIBLE toolbar item keys,
 *                      e.g. "grammar,tone,askai,rewrite,clipboard,settings";
 *                      hidden items are not in the list (default: see
 *                      DEFAULT_TOOLBAR_ORDER below)
 *  autocorrect_bangla  Boolean, default false
 *  autocorrect_english Boolean, default true
 *  dark_theme          Boolean, default true
 *  key_colour          String: "grey" | "dark" | "blue" | "green" |
 *                      "purple" | "warm", default "grey"
 *  theme_preset        String, one of THEME_PRESETS names, default "Gboard"
 *  key_font_size       String: "small" | "medium" | "large", default "medium"
 *  key_shape           String: "rounded" | "square", default "rounded"
 *  keyboard_height     String: "short" | "medium" | "tall", default "short"
 *                      (v2.4 — was "medium"; the keyboard was too tall and
 *                      covered the whole display, so "short" is now default)
 *  number_row          Boolean, default true (show the Bangla/English number row)
 *  bangla_layout       String: "gboard" | "bijoy", default "gboard"
 *                      (Gboard = direct Bengali alphabet layout;
 *                       Bijoy = old QWERTY mapping with English-letter keys)
 *  tone                String: one of TONES, or "Custom" (then
 *                      custom_tone holds the user's own tone text)
 *  custom_tone         String, the user's own tone text, default ""
 *  quick_phrases       String, JSON array of strings
 *  clipboard_history   String, JSON array of strings (last 10)
 */
object SettingsStore {

    const val PREFS = "nexa_prefs"

    // Toolbar: the ordered list of VISIBLE toolbar items. Hidden items
    // are simply not in the list; Settings shows all items with a
    // show/hide checkbox so a hidden one can be brought back.
    // Keys: grammar, tone, askai, rewrite, clipboard, phrases, paste,
    // undo, redo, settings. (v2.5: "askai" = Ask AI via Gemini — short
    // question/answer only, not a full Ask AI panel; "rewrite" =
    // Rewrite/Paraphrase via Gemini. No Translator in this step.)
    // Mic is NOT a toolbar item: it always sits at the toolbar's
    // right end, like Gboard.
    val TOOLBAR_ITEMS = listOf(
        "grammar", "tone", "askai", "rewrite", "clipboard",
        "phrases", "paste", "undo", "redo", "settings"
    )
    // v2.5 default visible order (6 shortcuts): Grammar, Tone,
    // Ask AI, Rewrite, Clipboard, Settings. The older items
    // (phrases, paste, undo, redo) stay available in Settings —
    // they are hidden by default, not deleted.
    val DEFAULT_TOOLBAR_ORDER = listOf(
        "grammar", "tone", "askai", "rewrite", "clipboard", "settings"
    )
    val DEFAULT_PHRASES = listOf("ছয়গাঁও ফার্মেসি", "ধন্যবাদ", "আসসালামু আলাইকুম")
    // v2.5 — CleverType's 13 tones.
    val TONES = listOf(
        "Professional", "Friendly", "Formal", "Casual", "Confident",
        "Polite", "Empathetic", "Funny", "Romantic", "Poetic",
        "Sarcastic", "Angry", "Flirty"
    )
    val KEY_COLOURS = listOf("grey", "dark", "blue", "green", "purple", "warm")
    val KEY_SHAPES = listOf("rounded", "square")
    val KEYBOARD_HEIGHTS = listOf("short", "medium", "tall")

    /** Theme presets (v2.5, CleverType-style): name, dark theme?, key colour. */
    data class ThemePreset(val name: String, val dark: Boolean, val keyColour: String)

    val THEME_PRESETS = listOf(
        ThemePreset("Gboard", true, "grey"),
        ThemePreset("Dark", true, "dark"),
        ThemePreset("Blue", true, "blue"),
        ThemePreset("Green", true, "green"),
        ThemePreset("Purple", true, "purple"),
        ThemePreset("Warm", false, "warm")
    )

    val KEY_FONT_SIZES = listOf("small", "medium", "large")

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // v2.5.13 — একাধিক Gemini API কী (মুরাদের ডিজাইন):
    // "gemini_api_keys" = JSON array, প্রতিটায় name, key,
    // active (ঠিক একটাই active)। পুরনো একক কী থাকলে সেটা
    // "Primary API Key" নামে active হিসেবে migrate হয়।
    // সব জায়গায় (TEST, ভয়েস refine, Grammar/Tone...) active
    // কী-টাই ব্যবহৃত হয়। পুরো কী কখনো স্ক্রিনে দেখানো হয় না —
    // কার্ডে শুধু মাস্ক করা রূপ (প্রথম ৬ + শেষ ৪ অক্ষর)।
    data class ApiKeyEntry(val name: String, val key: String, val active: Boolean)

    fun apiKeys(context: Context): List<ApiKeyEntry> {
        val raw = prefs(context).getString("gemini_api_keys", null)
        if (raw != null) {
            return try {
                val arr = JSONArray(raw)
                val out = mutableListOf<ApiKeyEntry>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val k = o.optString("key")
                    if (k.isBlank()) continue
                    out.add(
                        ApiKeyEntry(
                            o.optString("name").ifBlank { "API Key ${i + 1}" },
                            k, o.optBoolean("active", false)
                        )
                    )
                }
                normalizeApiKeys(out)
            } catch (e: Exception) {
                emptyList()
            }
        }
        // পুরনো একক কী থেকে migrate (একবারই — এরপর থেকে
        // "gemini_api_keys" থাকে, তাই আর migrate হবে না)।
        val old = prefs(context).getString("gemini_api_key", "") ?: ""
        if (old.isBlank()) return emptyList()
        val migrated = listOf(ApiKeyEntry("Primary API Key", old, true))
        saveApiKeys(context, migrated)
        return migrated
    }

    /** ঠিক একটাই active থাকবে: একটাও না থাকলে প্রথমটা active,
     *  একাধিক থাকলে প্রথমটাই শুধু active। */
    private fun normalizeApiKeys(list: List<ApiKeyEntry>): List<ApiKeyEntry> {
        if (list.isEmpty()) return list
        if (list.none { it.active }) return list.mapIndexed { i, e -> e.copy(active = i == 0) }
        var seenActive = false
        return list.map { e ->
            if (!e.active) e
            else if (!seenActive) { seenActive = true; e }
            else e.copy(active = false)
        }
    }

    fun saveApiKeys(context: Context, keys: List<ApiKeyEntry>) {
        val normalized = normalizeApiKeys(keys)
        val arr = JSONArray()
        normalized.forEach { e ->
            val o = org.json.JSONObject()
            o.put("name", e.name)
            o.put("key", e.key)
            o.put("active", e.active)
            arr.put(o)
        }
        val edit = prefs(context).edit()
        edit.putString("gemini_api_keys", arr.toString())
        // পুরনো একক-কী জায়গাটাও active কী দিয়ে সিঙ্ক রাখা হলো।
        edit.putString("gemini_api_key", normalized.firstOrNull { it.active }?.key ?: "")
        edit.apply()
    }

    /** ভয়েস refine / Grammar / Tone — সব জায়গায় active কী-টাই ব্যবহৃত হয়। */
    fun activeGeminiKey(context: Context): String =
        apiKeys(context).firstOrNull { it.active }?.key ?: ""

    /** Gemini কী-র ফরম্যাট: "AIza" (পুরনো Standard) বা "AQ." (নতুন Auth, ২০২৬ থেকে)। */
    fun isGeminiKeyFormat(key: String): Boolean =
        key.startsWith("AIza") || key.startsWith("AQ.")

    /** মাস্ক করা কী: প্রথম ৬ + ডট + শেষ ৪ অক্ষর — পুরো কী কখনো স্ক্রিনে দেখানো হয় না। */
    fun maskApiKey(key: String): String =
        if (key.length <= 10) "••••••••" else key.take(6) + "••••••••" + key.takeLast(4)

    fun geminiKey(context: Context): String = activeGeminiKey(context)

    fun hasGeminiKey(context: Context): Boolean = geminiKey(context).isNotBlank()

    fun saveGeminiKey(context: Context, key: String) {
        val list = apiKeys(context).toMutableList()
        val idx = list.indexOfFirst { it.active }
        if (idx >= 0) list[idx] = list[idx].copy(key = key.trim())
        else list.add(ApiKeyEntry("Primary API Key", key.trim(), true))
        saveApiKeys(context, list)
    }

    fun clearGeminiKey(context: Context) {
        saveApiKeys(context, emptyList())
    }

    fun toolbarOrder(context: Context): List<String> {
        val raw = prefs(context).getString("toolbar_order", null) ?: return DEFAULT_TOOLBAR_ORDER
        val list = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (list.isEmpty()) return DEFAULT_TOOLBAR_ORDER
        val known = TOOLBAR_ITEMS
        val ordered = list.filter { it in known }
        if (ordered.isEmpty()) return DEFAULT_TOOLBAR_ORDER
        // Migration from v2: the old saved list only had paste/undo/redo.
        // Keep that order, and put the newer items before it so
        // nothing disappears for existing users.
        val oldOnly = ordered.all { it in listOf("paste", "undo", "redo") }
        val withNew = if (oldOnly) {
            listOf("grammar", "tone", "askai", "rewrite", "clipboard", "phrases") + ordered
        } else {
            ordered
        }
        // v2.5 migration: users who saved a list before "askai" /
        // "rewrite" existed get them inserted in the default spots
        // (after Tone), instead of silently appended at the end.
        val result = withNew.toMutableList()
        if ("askai" !in result) {
            val afterTone = result.indexOf("tone")
            if (afterTone >= 0) result.add(afterTone + 1, "askai") else result.add(0, "askai")
        }
        if ("rewrite" !in result) {
            val afterAskAi = result.indexOf("askai")
            if (afterAskAi >= 0) result.add(afterAskAi + 1, "rewrite")
            else result.add("rewrite")
        }
        return result
    }

    fun saveToolbarOrder(context: Context, order: List<String>) {
        prefs(context).edit().putString("toolbar_order", order.joinToString(",")).apply()
    }

    fun autocorrectBangla(context: Context): Boolean =
        prefs(context).getBoolean("autocorrect_bangla", false)

    fun autocorrectEnglish(context: Context): Boolean =
        prefs(context).getBoolean("autocorrect_english", true)

    fun isDarkTheme(context: Context): Boolean =
        prefs(context).getBoolean("dark_theme", true)

    fun keyColour(context: Context): String =
        prefs(context).getString("key_colour", "grey") ?: "grey"

    fun keyShape(context: Context): String =
        prefs(context).getString("key_shape", "rounded") ?: "rounded"

    fun keyboardHeight(context: Context): String =
        prefs(context).getString("keyboard_height", "short") ?: "short"

    fun showNumberRow(context: Context): Boolean =
        prefs(context).getBoolean("number_row", true)

    /** Bangla layout: "gboard" (direct Bengali alphabet, default) or "bijoy". */
    fun banglaLayout(context: Context): String =
        prefs(context).getString("bangla_layout", "gboard") ?: "gboard"

    fun isBijoyLayout(context: Context): Boolean = banglaLayout(context) == "bijoy"

    fun tone(context: Context): String =
        prefs(context).getString("tone", "Professional") ?: "Professional"

    /** The user's own tone text, used when tone() == "Custom". */
    fun customTone(context: Context): String =
        prefs(context).getString("custom_tone", "") ?: ""

    fun saveCustomTone(context: Context, text: String) {
        prefs(context).edit().putString("custom_tone", text.trim()).apply()
    }

    /** The tone Gemini should actually use: the custom text when the
     *  user picked "Custom", otherwise the chosen preset tone. */
    fun effectiveTone(context: Context): String {
        val t = tone(context)
        if (t != "Custom") return t
        return customTone(context).ifBlank { "Professional" }
    }

    /** Theme preset name, default "Gboard". */
    fun themePreset(context: Context): String =
        prefs(context).getString("theme_preset", "Gboard") ?: "Gboard"

    fun themePresetDef(context: Context): ThemePreset =
        THEME_PRESETS.firstOrNull { it.name == themePreset(context) }
            ?: THEME_PRESETS.first()

    fun saveThemePreset(context: Context, name: String) {
        prefs(context).edit().putString("theme_preset", name).apply()
    }

    /** Key font size: "small" | "medium" | "large", default "medium". */
    fun keyFontSize(context: Context): String =
        prefs(context).getString("key_font_size", "medium") ?: "medium"

    fun saveKeyFontSize(context: Context, size: String) {
        prefs(context).edit().putString("key_font_size", size).apply()
    }

    fun quickPhrases(context: Context): List<String> {
        val raw = prefs(context).getString("quick_phrases", null) ?: return DEFAULT_PHRASES
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) out.add(arr.optString(i))
            out.filter { it.isNotEmpty() }.ifEmpty { DEFAULT_PHRASES }
        } catch (e: Exception) {
            DEFAULT_PHRASES
        }
    }

    fun saveQuickPhrases(context: Context, phrases: List<String>) {
        val arr = JSONArray()
        phrases.forEach { arr.put(it) }
        prefs(context).edit().putString("quick_phrases", arr.toString()).apply()
    }

    fun clipboardHistory(context: Context): List<String> {
        val raw = prefs(context).getString("clipboard_history", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) out.add(arr.optString(i))
            out.filter { it.isNotEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Add an item to the front of the clipboard history, keep last 10, de-duplicated. */
    fun addClipboardItem(context: Context, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val list = (listOf(clean) + clipboardHistory(context).filter { it != clean }).take(10)
        val arr = JSONArray()
        list.forEach { arr.put(it) }
        prefs(context).edit().putString("clipboard_history", arr.toString()).apply()
    }
}
