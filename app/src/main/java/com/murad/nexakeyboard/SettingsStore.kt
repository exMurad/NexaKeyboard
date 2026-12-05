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
 *  key_colour          String: "white" | "dark", default "dark"
 *  theme_preset        String, one of THEME_PRESETS names, default "Dark"
 *  key_font_size       String: "small" | "medium" | "large", default "medium"
 *  key_shape           String: "rounded" | "square", default "rounded"
 *  keyboard_height     String: "short" | "medium" | "tall", default "short"
 *                      (v2.4 — was "medium"; the keyboard was too tall and
 *                      covered the whole display, so "short" is now default)
 *  number_row          Boolean, default true (show the Bangla/English number row)
 *  show_key_alts       Boolean, default false (v2.7.17: show the small
 *                      long-press alt symbol on each key corner)
 *  tone                String: one of TONES ("Original" | "Refine" | "Professional")
 *  quick_phrases       String, JSON array of strings
 *  clipboard_history   String, JSON array of strings (last 10) — old format,
 *                      migrated once to clipboard_items below
 *  clipboard_items     String, JSON array of {"t": text, "p": pinned} (v2.7.0:
 *                      pinned items on top, unpinned trimmed to last 10)
 *  clipboard_enabled   Boolean, default true (Gboard-style clipboard on/off)
 *  learn_suggestions   Boolean, default true (v2.7.13 (১): learn
 *                      from typed words; off = no learning and no
 *                      learned suggestions)
 *  learned_words       String, JSON array of {"w": word, "c": count}
 *                      (v2.7.13 (১): word frequency, top 300)
 *  learned_bigrams     String, JSON array of {"p": prev, "n": next,
 *                      "c": count} (v2.7.13 (১): next-word, top 300)
 */
object SettingsStore {

    const val PREFS = "nexa_prefs"

    // Toolbar: the ordered list of VISIBLE toolbar items. Hidden items
    // are simply not in the list; Settings shows all items with a
    // show/hide checkbox so a hidden one can be brought back.
    // Keys: grammar, tone, askai, rewrite, translate, clipboard, paste,
    // undo, redo, selectall, settings. (v2.5: "askai" = Ask AI via Gemini — short
    // question/answer only, not a full Ask AI panel; "rewrite" =
    // Rewrite/Paraphrase via Gemini. No Translator in this step.)
    // Mic is NOT a toolbar item: it always sits at the toolbar's
    // right end, like Gboard.
    // v2.7.9 (৪) — Phrases টুলবার থেকে তোলা (মুরাদ ০৯:৫২):
    // TOOLBAR_ITEMS-এ আর নেই বলে প্যানেলেও আসবে না, আর
    // toolbarOrder()-এর known-ফিল্টারে সেভ করা তালিকা থেকেও
    // বাদ পড়বে। quick_phrases ডেটা অক্ষত (শুধু টুলবার থেকে সরানো)।
    val TOOLBAR_ITEMS = listOf(
        "mode", "grammar", "tone", "askai", "rewrite", "translate", "clipboard",
        "paste", "copy", "cut", "undo", "redo", "selectall", "dictionary", "settings"
    )
    /** v2.7.13 (৬) — টুলবারে সর্বোচ্চ ৫টা টুল (মেনু বাটন ☰ আর
     *  মাইক ফিক্সড — এই গণনায় আসে না, সরানোও যায় না)। ৫টার
     *  কম রাখা যাবে (০–৫), বেশির সুযোগ নেই।
     *  v2.7.40 (2) — সর্বোচ্চ ৬টা টুল (মেনু ☰ + মাইক আগের
     *  মতোই ফিক্সড, গণনায় আসে না); Copy/Cut যোগ হলো। */
    const val MAX_VISIBLE_TOOLBAR_ITEMS = 6
    // v2.5 default visible order (6 shortcuts): Grammar, Tone,
    // Ask AI, Rewrite, Clipboard, Settings. The older items
    // (phrases, paste, undo, redo) stay available in Settings —
    // they are hidden by default, not deleted.
    // v2.7.20 (6) — Default toolbar = Murad's current toolbar
    // (verified from his 2 Dec 16:20 screenshot order):
    // undo, redo, paste, clipboard, selectall (menu + mic are
    // fixed and not counted). A saved order still wins via
    // toolbarOrder(), so Murad's own phone keeps its order on
    // update; fresh installs get these 5. Max-5 cap unchanged.
    // v2.7.41 (1) — Mode button first (right after the ☰ menu):
    // default is now 6 tools = the max (mode, undo, redo, paste,
    // clipboard, selectall). A saved order gets "mode" inserted
    // first once, via the v2741 migration in toolbarOrder().
    val DEFAULT_TOOLBAR_ORDER = listOf(
        "mode", "undo", "redo", "paste", "clipboard", "selectall"
    )
    val DEFAULT_PHRASES = listOf("ছয়গাঁও ফার্মেসি", "ধন্যবাদ", "আসসালামু আলাইকুম")
    // v2.5.16 — শুধু ২টা টোন ছিল: Original আর Refine।
    // v2.7.4 — এখন ৩টা: Professional যোগ হলো (প্রফেশনাল/
    // ফরমাল ঢঙে নতুন করে লেখা)।
    val TONES = listOf("Original", "Refine", "Professional")
    val KEY_COLOURS = listOf("white", "dark")
    val KEY_SHAPES = listOf("rounded", "square")
    val KEYBOARD_HEIGHTS = listOf("short", "medium", "tall")

    /** Theme preset: name, dark theme?, key colour. */
    data class ThemePreset(val name: String, val dark: Boolean, val keyColour: String)

    // v2.5.16 — শুধু ২টা প্রিসেট: White (লাইট থিম, সাদা কি)
    // আর Dark (ডার্ক থিম, ডার্ক কি)।
    val THEME_PRESETS = listOf(
        ThemePreset("White", false, "white"),
        ThemePreset("Dark", true, "dark")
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
        // v2.7.11 (৩) — টুলবার রিগ্রেশন: নতুন ফিচারের
        // মাইগ্রেশন (askai/rewrite/translate/selectall/
        // dictionary যোগ) আগে প্রতিবার toolbarOrder() পড়ার
        // সময় চলত — loadSettings() প্রতিটা onStartInputView-এ
        // চলে বলে মুরাদ টুলবার থেকে সরানো আইকন কিছুক্ষণ পর
        // নিজে নিজে ফিরে আসত। এখন মাইগ্রেশন শুধু একবার
        // (ফ্ল্যাগ "toolbar_migrated_v2711" — ফলাফল সেভও
        // করে দেওয়া হয়); তারপর সেভ করা অর্ডারই চূড়ান্ত —
        // সরানো আইকন আর ফেরে না। phrases-এর মতো সরানো
        // ফিচার known-ফিল্টারেই বাদ থাকে (v2.7.9-এর নিয়ম
        // অক্ষত)। নোট: আপগ্রেডের পর একবারের মাইগ্রেশনে ওই
        // ৫টা আইটেম (আগে সরানো থাকলেও) একবার ফিরে আসতে
        // পারে — আবার সরালে আর ফিরবে না।
        if (!prefs(context).getBoolean("toolbar_migrated_v2711", false)) {
            val result = migrateToolbarOrder(ordered)
            saveToolbarOrder(context, result)
            prefs(context).edit().putBoolean("toolbar_migrated_v2711", true).apply()
            return result.take(MAX_VISIBLE_TOOLBAR_ITEMS)
        }
        // v2.7.41 (1) — Mode button: once, put "mode" first in the
        // SAVED order too (a saved order would otherwise win and
        // Murad's phone would never show Mode in the toolbar —
        // only fresh installs get DEFAULT_TOOLBAR_ORDER). His
        // saved order has 5 tools, so inserting first makes 6 =
        // the max, nothing is dropped; a 6-tool saved order loses
        // its last item to the cap. Runs once (flag below).
        if (!prefs(context).getBoolean("toolbar_migrated_v2741_mode", false)) {
            if ("mode" !in ordered) {
                val withMode = (listOf("mode") + ordered).take(MAX_VISIBLE_TOOLBAR_ITEMS)
                saveToolbarOrder(context, withMode)
                prefs(context).edit().putBoolean("toolbar_migrated_v2741_mode", true).apply()
                return withMode
            }
            prefs(context).edit().putBoolean("toolbar_migrated_v2741_mode", true).apply()
        }
        return ordered.take(MAX_VISIBLE_TOOLBAR_ITEMS)
    }

    /** একবারের মাইগ্রেশন (v2.7.11): পুরনো সেভ করা অর্ডারে
     *  নতুন ফিচারগুলো তাদের ডিফল্ট জায়গায় বসাও — v2-এর
     *  paste/undo/redo-শুধু তালিকা, askai/rewrite,
     *  translate, selectall, dictionary। */
    private fun migrateToolbarOrder(ordered: List<String>): List<String> {
        val oldOnly = ordered.all { it in listOf("paste", "undo", "redo") }
        val withNew = if (oldOnly) {
            listOf("grammar", "tone", "askai", "rewrite", "clipboard") + ordered
        } else {
            ordered
        }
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
        if ("translate" !in result) {
            val afterRewrite = result.indexOf("rewrite")
            if (afterRewrite >= 0) result.add(afterRewrite + 1, "translate")
            else result.add("translate")
        }
        if ("selectall" !in result) {
            val afterRewrite = result.indexOf("rewrite")
            if (afterRewrite >= 0) result.add(afterRewrite + 1, "selectall")
            else result.add("selectall")
        }
        if ("dictionary" !in result) {
            val afterClipboard = result.indexOf("clipboard")
            if (afterClipboard >= 0) result.add(afterClipboard + 1, "dictionary")
            else result.add("dictionary")
        }
        return result
    }

    fun saveToolbarOrder(context: Context, order: List<String>) {
        // v2.7.13 (৬) — সেভ করার সময়ও ৫-এ ক্যাপ: পুরনো ৯-আইটেমের
        // অর্ডার থাকলে প্রথম ৫টাই টুলবারে থাকে, বাকিগুলো
        // hiddenToolbarOrder() দিয়ে More Features-এ যায় (মোছে না)।
        val capped = order.take(MAX_VISIBLE_TOOLBAR_ITEMS)
        prefs(context).edit().putString("toolbar_order", capped.joinToString(",")).apply()
    }

    /** v2.7.12 (৪) — "More Features"-এর ক্রম: টুলবারে
     *  দৃশ্যমান আইটেমের ক্রম `toolbar_order`-এ সেভ হয়;
     *  লুকানো আইটেমের ক্রম এতদিন সেভ হতো না — প্যানেলে
     *  সেগুলো TOOLBAR_ITEMS-এর ডিফল্ট ক্রমে দেখাত। এখন
     *  লুকানো ক্রমও সেভ হয় (`toolbar_hidden_order`) —
     *  প্যানেলে ড্র্যাগ করে সাজানো যাবে। সেভ করা তালিকায়
     *  নেই এমন নতুন ফিচার শেষে যোগ হয় (আগের মতোই);
     *  টুলবারে ওঠা আইটেম এখান থেকে বাদ থাকে। */
    fun hiddenToolbarOrder(context: Context, visible: List<String>): List<String> {
        val known = TOOLBAR_ITEMS.filter { it !in visible }
        val raw = prefs(context).getString("toolbar_hidden_order", null)
        val saved = raw?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
        val ordered = saved.filter { it in known }
        return ordered + known.filter { it !in ordered }
    }

    fun saveHiddenToolbarOrder(context: Context, order: List<String>) {
        prefs(context).edit().putString("toolbar_hidden_order", order.joinToString(",")).apply()
    }

    fun autocorrectBangla(context: Context): Boolean =
        prefs(context).getBoolean("autocorrect_bangla", false)

    fun autocorrectEnglish(context: Context): Boolean =
        prefs(context).getBoolean("autocorrect_english", true)

    fun isDarkTheme(context: Context): Boolean =
        prefs(context).getBoolean("dark_theme", true)

    // v2.5.16 — শুধু "white" | "dark"; আগের রং (grey/blue/…)
    // থাকলে "dark" ধরে নেওয়া হয়।
    fun keyColour(context: Context): String {
        val v = prefs(context).getString("key_colour", "dark") ?: "dark"
        return if (v in KEY_COLOURS) v else "dark"
    }

    fun keyShape(context: Context): String =
        prefs(context).getString("key_shape", "rounded") ?: "rounded"

    fun keyboardHeight(context: Context): String =
        prefs(context).getString("keyboard_height", "short") ?: "short"

    fun showNumberRow(context: Context): Boolean =
        prefs(context).getBoolean("number_row", true)

    /** v2.7.17 — কি-র উপরে ছোট বিকল্প চিহ্ন (long-press-এর
     *  অক্ষর/চিহ্ন, যেমন q-তে ১, ক-তে া) দেখাবে কি না।
     *  v2.5.18 থেকে লুকানো ছিল; ডিফল্ট বন্ধ (আগের মতোই লুকানো)। */
    fun showKeyAlts(context: Context): Boolean =
        prefs(context).getBoolean("show_key_alts", false)

    fun setShowKeyAlts(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("show_key_alts", enabled).apply()
    }

    // v2.7.4 — ডিফল্ট আবার "Refine" (v2.7.3-এ "Original" করা
    // হয়েছিল — মুরাদ বললেন ইনস্টলের পর Refine-ই থাকবে)।
    // আগের সেভ করা অচেনা টোন থাকলে "Refine" ধরে নেওয়া হয়।
    fun tone(context: Context): String {
        val t = prefs(context).getString("tone", "Refine") ?: "Refine"
        return if (t in TONES) t else "Refine"
    }

    // v2.7.44 (1) — শেষবার চেনা ভয়েসের ভাষা ("bn-BD" /
    // "en-US"): পরের ভয়েস সেশন এই ভাষাতেই শুরু হয় —
    // লেআউটের ভাষা আর শোনার ভাষা ঠিক করে না। প্রথমবার
    // "bn-BD" — শুধু শুরুর জায়গা, ফিক্সড ডিফল্ট নয়:
    // বলা ভাষা চিনলেই এটা বদলে যায়।
    fun voiceLastLanguage(context: Context): String {
        val t = prefs(context).getString("voice_last_language", "bn-BD") ?: "bn-BD"
        return if (t == "bn-BD" || t == "en-US") t else "bn-BD"
    }

    fun setVoiceLastLanguage(context: Context, tag: String) {
        if (tag == "bn-BD" || tag == "en-US") prefs(context).edit().putString("voice_last_language", tag).apply()
    }

    /** The tone Gemini should actually use. */
    fun effectiveTone(context: Context): String = tone(context)

    /** Theme preset name, default "Dark". */
    fun themePreset(context: Context): String {
        val t = prefs(context).getString("theme_preset", "Dark") ?: "Dark"
        return if (THEME_PRESETS.any { it.name == t }) t else "Dark"
    }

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

    /** v2.7.9 (৫) — ডিকশনারি: শর্টকাট → শব্দ (Gboard Personal
     *  Dictionary-ধাঁচে)। JSON array of {"s": shortcut,
     *  "w": word} under "dictionary_entries" (SharedPreferences —
     *  survives restarts). */
    data class DictionaryEntry(val shortcut: String, val word: String)

    fun dictionaryEntries(context: Context): List<DictionaryEntry> {
        val raw = prefs(context).getString("dictionary_entries", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<DictionaryEntry>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val s = o.optString("s")
                val w = o.optString("w")
                if (s.isNotEmpty() && w.isNotEmpty()) out.add(DictionaryEntry(s, w))
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveDictionaryEntries(context: Context, entries: List<DictionaryEntry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            val o = org.json.JSONObject()
            o.put("s", e.shortcut)
            o.put("w", e.word)
            arr.put(o)
        }
        prefs(context).edit().putString("dictionary_entries", arr.toString()).apply()
    }

    /** v2.7.20 (3) — Learned Dictionary (CleverType-style):
     *  tapping a "-marked save candidate in the suggestion
     *  strip saves the whole token (email/phone/address)
     *  here. Separate key ("learned_dictionary_entries")
     *  from manual dictionary_entries; the silent word
     *  frequency learning (learned_words, v2.7.13) stays
     *  separate. JSON array of strings, max 200. */
    fun learnedDictionaryEntries(context: Context): List<String> {
        val raw = prefs(context).getString("learned_dictionary_entries", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) out.add(arr.optString(i))
            out.filter { it.isNotEmpty() }
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveLearnedDictionaryEntries(context: Context, entries: List<String>) {
        val arr = JSONArray()
        entries.filter { it.isNotEmpty() }.take(200).forEach { arr.put(it) }
        prefs(context).edit().putString("learned_dictionary_entries", arr.toString()).apply()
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

    /** v2.7.0 — Gboard-style clipboard item: text + pinned flag.
     *  Stored as a JSON array of {"t": text, "p": pinned} under
     *  "clipboard_items" (SharedPreferences — survives keyboard/app
     *  restarts). Pinned items stay at the top and never count
     *  toward the 12-item unpinned limit. */
    data class ClipboardItem(val text: String, val pinned: Boolean)

    /** Clipboard on/off (Gboard-style toggle in the clipboard panel
     *  header). Off = new copies are not saved. Default on. */
    fun isClipboardEnabled(context: Context): Boolean =
        prefs(context).getBoolean("clipboard_enabled", true)

    fun setClipboardEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("clipboard_enabled", enabled).apply()
    }

    /** All saved items in display order: pinned first, then
     *  unpinned most-recent-first. Migrates the old plain-string
     *  list ("clipboard_history") once, as unpinned items. */
    fun clipboardItems(context: Context): List<ClipboardItem> {
        val rawNew = prefs(context).getString("clipboard_items", null)
        if (rawNew != null) {
            return try {
                val arr = JSONArray(rawNew)
                val out = mutableListOf<ClipboardItem>()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val t = o.optString("t")
                    if (t.isNotEmpty()) out.add(ClipboardItem(t, o.optBoolean("p", false)))
                }
                out
            } catch (e: Exception) {
                emptyList()
            }
        }
        val old = clipboardHistory(context)
        if (old.isEmpty()) return emptyList()
        val migrated = old.map { ClipboardItem(it, false) }
        saveClipboardItems(context, migrated)
        return migrated
    }

    private fun saveClipboardItems(context: Context, items: List<ClipboardItem>) {
        val arr = JSONArray()
        items.forEach { e ->
            val o = org.json.JSONObject()
            o.put("t", e.text)
            o.put("p", e.pinned)
            arr.put(o)
        }
        prefs(context).edit().putString("clipboard_items", arr.toString()).apply()
    }

    /** Add an item to the front of the unpinned history, keep last
     *  12 unpinned, de-duplicated. A pinned item copied again stays
     *  pinned where it is. */
    fun addClipboardItem(context: Context, text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val items = clipboardItems(context)
        val existing = items.firstOrNull { it.text == clean }
        if (existing != null && existing.pinned) return
        val rest = items.filter { it.text != clean }
        val pinned = rest.filter { it.pinned }
        val unpinned = (listOf(ClipboardItem(clean, false)) + rest.filter { !it.pinned }).take(12)
        saveClipboardItems(context, pinned + unpinned)
    }

    /** Delete one item (used by the clipboard panel, with Undo). */
    fun deleteClipboardItem(context: Context, text: String) {
        saveClipboardItems(context, clipboardItems(context).filter { it.text != text })
    }

    /** Put an item back at a position (Undo after delete). */
    fun insertClipboardItemAt(context: Context, index: Int, item: ClipboardItem) {
        val items = clipboardItems(context).toMutableList()
        items.removeAll { it.text == item.text }
        items.add(index.coerceIn(0, items.size), item)
        val pinned = items.filter { it.pinned }
        val unpinned = items.filter { !it.pinned }.take(12)
        saveClipboardItems(context, pinned + unpinned)
    }

    /** Pin/unpin: pinned items move to the top section; unpinned
     *  ones go back to the front of Recent. */
    fun setClipboardItemPinned(context: Context, text: String, pinned: Boolean) {
        val items = clipboardItems(context)
        val target = items.firstOrNull { it.text == text } ?: return
        val rest = items.filter { it.text != text }
        val pinnedList = rest.filter { it.pinned }.toMutableList()
        val unpinned = rest.filter { !it.pinned }.toMutableList()
        if (pinned) pinnedList.add(0, target.copy(pinned = true))
        else unpinned.add(0, target.copy(pinned = false))
        saveClipboardItems(context, pinnedList + unpinned.take(12))
    }

    /** Clear all clipboard history (Settings clear button). */
    fun clearClipboardHistory(context: Context) {
        prefs(context).edit().remove("clipboard_items").remove("clipboard_history").apply()
    }

    /** v2.7.7 (১১) — শুধু আনপিন করা হিস্ট্রি মুছে ফেলো, পিন
     *  করা আইটেম রেখে; মুছে ফেলা আইটেমগুলো (আগের index-সহ)
     *  ফেরত দাও, যাতে Undo-তে ফেরানো যায়। */
    fun clearUnpinnedClipboardHistory(context: Context): List<Pair<Int, ClipboardItem>> {
        val items = clipboardItems(context)
        val removed = items.mapIndexedNotNull { i, it -> if (!it.pinned) i to it else null }
        saveClipboardItems(context, items.filter { it.pinned })
        return removed
    }

    /** v2.7.14 (২) — শেষ পেস্ট করা ক্লিপবোর্ড লেখা (persisted):
     *  পেস্ট হয়ে গেলে চিপে আর দেখাবে না — অ্যাপ বন্ধ করে
     *  কীবোর্ড নতুন করে খুললেও নয়; নতুন কপি হলে মুছে যায়। */
    fun lastPastedClipboard(context: Context): String? =
        prefs(context).getString("last_pasted_clipboard", null)

    fun setLastPastedClipboard(context: Context, text: String?) {
        val e = prefs(context).edit()
        if (text == null) e.remove("last_pasted_clipboard") else e.putString("last_pasted_clipboard", text)
        e.apply()
    }

    /** v2.7.13 (১) — শেখা সাজেশন: কীবোর্ড মুরাদের লেখা থেকে
     *  শেখে — কোন শব্দ বেশি লেখেন (ফ্রিকোয়েন্সি) আর কোন
     *  শব্দের পর কোনটা লেখেন (bigram)। সব ফোনের ভেতরেই
     *  (SharedPreferences, JSON) — কোথাও পাঠানো হয় না।
     *  শীর্ষ ৩০০ শব্দ + ৩০০ bigram রাখা হয়। */
    data class LearnedWord(val word: String, val count: Int)
    data class LearnedBigram(val prev: String, val next: String, val count: Int)

    fun isLearnEnabled(context: Context): Boolean =
        prefs(context).getBoolean("learn_suggestions", true)

    fun setLearnEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean("learn_suggestions", enabled).apply()
    }

    fun learnedWords(context: Context): List<LearnedWord> {
        val raw = prefs(context).getString("learned_words", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<LearnedWord>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val w = o.optString("w")
                val c = o.optInt("c", 0)
                if (w.isNotEmpty() && c > 0) out.add(LearnedWord(w, c))
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveLearnedWords(context: Context, words: List<LearnedWord>) {
        val top = words.sortedByDescending { it.count }.take(300)
        val arr = JSONArray()
        top.forEach { e ->
            val o = org.json.JSONObject()
            o.put("w", e.word)
            o.put("c", e.count)
            arr.put(o)
        }
        prefs(context).edit().putString("learned_words", arr.toString()).apply()
    }

    fun learnedBigrams(context: Context): List<LearnedBigram> {
        val raw = prefs(context).getString("learned_bigrams", null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = mutableListOf<LearnedBigram>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val p = o.optString("p")
                val n = o.optString("n")
                val c = o.optInt("c", 0)
                if (p.isNotEmpty() && n.isNotEmpty() && c > 0) out.add(LearnedBigram(p, n, c))
            }
            out
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun saveLearnedBigrams(context: Context, bigrams: List<LearnedBigram>) {
        val top = bigrams.sortedByDescending { it.count }.take(300)
        val arr = JSONArray()
        top.forEach { e ->
            val o = org.json.JSONObject()
            o.put("p", e.prev)
            o.put("n", e.next)
            o.put("c", e.count)
            arr.put(o)
        }
        prefs(context).edit().putString("learned_bigrams", arr.toString()).apply()
    }

    /** শেখা ডেটা পুরো মুছে ফেলো (Settings-এর Clear বাটন)। */
    fun clearLearnedWords(context: Context) {
        prefs(context).edit().remove("learned_words").remove("learned_bigrams").apply()
    }
}
