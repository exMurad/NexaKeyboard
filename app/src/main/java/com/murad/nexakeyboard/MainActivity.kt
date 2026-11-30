package com.murad.nexakeyboard

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * NexaKeyboard Settings (v2.5).
 *
 * Sections (top to bottom): microphone permission, Gemini API key
 * (save / update / clear / REAL test that calls Gemini), enable /
 * pick keyboard, Tone chooser (13 tones + custom tone), per-language
 * autocorrect (Settings › Typing › Auto-correction › By language),
 * Bangla layout, theme editor (theme presets + key font size),
 * toolbar order (reorderable/hideable, incl. Ask AI + Rewrite),
 * Quick Phrases (add/delete), clipboard history (clear).
 *
 * The full API key is never displayed — only "saved" / "not set",
 * plus the last 4 characters so the user can see WHICH key is saved.
 * A key that does not start with "AIza" (old Standard key) or
 * "AQ." (new Auth key, from 2026) is NOT a Gemini API key, so
 * saving one shows a clear warning (but still saves it).
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQUEST_MIC = 1001
    }

    // Toolbar editor: every item, icon + name, in Settings.
    // The keyboard itself shows icons only, in the saved visible order.
    private val toolbarLabels = mapOf(
        "grammar" to "✎ Grammar Fix",
        "tone" to "🎭 Tone",
        "askai" to "✦ Ask AI (Gemini)",
        "rewrite" to "↻ Rewrite",
        "clipboard" to "📋 Clipboard",
        "phrases" to "💬 Phrases",
        "paste" to "📥 Paste",
        "undo" to "↩ Undo",
        "redo" to "↪ Redo",
        "settings" to "⚙️ Settings"
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        // v2.5.4-diag — super.onCreate-এর আগেই ক্র্যাশ হ্যান্ডলার
        // বসানো, যাতে AppCompat চালু হওয়ার সময়ের ক্র্যাশও
        // ধরা পড়ে CrashActivity দেখাতে পারে।
        CrashHandler.install(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // ---------- 0. Microphone permission (v2.4) ----------
        // Voice typing needs RECORD_AUDIO at RUNTIME — declaring it in
        // the manifest alone is not enough, and no code ever asked for
        // it, so the mic failed the instant it was tapped. Ask on
        // launch (with a Bengali explanation first) and show the
        // state in a visible row the user can come back to.
        refreshMicStatus()
        findViewById<Button>(R.id.btn_mic_permission).setOnClickListener {
            requestMicPermission()
        }
        if (!hasMicPermission()) {
            Toast.makeText(
                this, "ভয়েস টাইপিংয়ের জন্য মাইকের অনুমতি লাগবে",
                Toast.LENGTH_LONG
            ).show()
            requestMicPermission()
        }

        // ---------- 1. Enable / pick ----------
        findViewById<Button>(R.id.btn_enable).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<Button>(R.id.btn_pick).setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }

        // ---------- 0b. হেডার X (বন্ধ) বাটন — v2.5.13 ----------
        findViewById<ImageButton>(R.id.btn_close_settings).setOnClickListener {
            finish()
        }

        // ---------- 2. Gemini API key — v2.5.13 নতুন ডিজাইন
        // (মুরাদের ছবি): একাধিক কী, কার্ডে মাস্ক করা কী, ক্লিকে
        // active বদল, পেনসিলে এডিট, ট্র্যাশে ডিলিট, "+ নতুন key
        // যোগ করুন" বাটন, নিচে "টেস্ট করুন" + AI Studio লিংক।
        // পুরো কী কখনো স্ক্রিনে দেখানো হয় না।
        refreshApiKeyList()
        refreshKeyStatus()

        findViewById<Button>(R.id.btn_add_key).setOnClickListener {
            showKeyDialog(existing = null)
        }
        findViewById<Button>(R.id.btn_get_key).setOnClickListener {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com"))
            )
        }
        // v2.3 — Test now REALLY calls Gemini ("Say OK") and shows the
        // result. The button is disabled and the status shows
        // "Testing…" while the call runs, so the user is never left
        // with no result. v2.5.13 — active কী-টাই টেস্ট হয়।
        val btnTest = findViewById<Button>(R.id.btn_test_key)
        val statusView = findViewById<TextView>(R.id.text_key_status)
        btnTest.setOnClickListener {
            val key = SettingsStore.activeGeminiKey(this)
            if (key.isBlank()) {
                Toast.makeText(this, "No API key saved yet", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnTest.isEnabled = false
            statusView.text = "Testing… — Gemini-কে ডাকা হচ্ছে…"
            statusView.setTextColor(Color.parseColor("#8A9BB0"))
            GeminiClient.testKey(key) { result ->
                btnTest.isEnabled = true
                when (result) {
                    is GeminiClient.GeminiResult.Ok -> {
                        val reply = result.text.take(40)
                        statusView.text = "Test passed ✓ — Gemini is working (উত্তর: $reply)"
                        statusView.setTextColor(Color.parseColor("#22C55E"))
                        Toast.makeText(
                            this, "Test passed ✓ — Gemini is working",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    is GeminiClient.GeminiResult.Fail -> {
                        statusView.text = "Test failed: ${result.reason}"
                        statusView.setTextColor(Color.parseColor("#FF6B6B"))
                        Toast.makeText(
                            this, "Test failed: ${result.reason}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }

        // ---------- 3. Tone (v2.5 — CleverType-এর ১৩টি টোন + কাস্টম টোন) ----------
        val toneGroup = findViewById<RadioGroup>(R.id.radio_tone)
        val toneToId = mapOf(
            "Professional" to R.id.radio_tone_professional,
            "Casual" to R.id.radio_tone_casual,
            "Formal" to R.id.radio_tone_formal,
            "Friendly" to R.id.radio_tone_friendly,
            "Confident" to R.id.radio_tone_confident,
            "Polite" to R.id.radio_tone_polite,
            "Empathetic" to R.id.radio_tone_empathetic,
            "Funny" to R.id.radio_tone_funny,
            "Romantic" to R.id.radio_tone_romantic,
            "Poetic" to R.id.radio_tone_poetic,
            "Sarcastic" to R.id.radio_tone_sarcastic,
            "Angry" to R.id.radio_tone_angry,
            "Flirty" to R.id.radio_tone_flirty,
            "Custom" to R.id.radio_tone_custom
        )
        val customToneLayout = findViewById<LinearLayout>(R.id.layout_custom_tone)
        val editCustomTone = findViewById<EditText>(R.id.edit_custom_tone)
        editCustomTone.setText(SettingsStore.customTone(this))
        fun refreshCustomToneRow() {
            customToneLayout.visibility =
                if (SettingsStore.tone(this) == "Custom") View.VISIBLE else View.GONE
        }
        toneGroup.check(toneToId[SettingsStore.tone(this)] ?: R.id.radio_tone_professional)
        refreshCustomToneRow()
        toneGroup.setOnCheckedChangeListener { _, checkedId ->
            val tone = toneToId.entries.firstOrNull { it.value == checkedId }?.key ?: "Professional"
            SettingsStore.prefs(this).edit().putString("tone", tone).apply()
            refreshCustomToneRow()
        }
        findViewById<Button>(R.id.btn_save_custom_tone).setOnClickListener {
            val text = editCustomTone.text.toString().trim()
            if (text.isEmpty()) {
                Toast.makeText(this, "কাস্টম টোন লিখুন", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            SettingsStore.saveCustomTone(this, text)
            SettingsStore.prefs(this).edit().putString("tone", "Custom").apply()
            toneGroup.check(R.id.radio_tone_custom)
            refreshCustomToneRow()
            Toast.makeText(this, "কাস্টম টোন সেভ হয়েছে ✓", Toast.LENGTH_SHORT).show()
        }

        // ---------- 4. Autocorrect per language ----------
        val swBn = findViewById<Switch>(R.id.switch_autocorrect_bangla)
        val swEn = findViewById<Switch>(R.id.switch_autocorrect_english)
        swBn.isChecked = SettingsStore.autocorrectBangla(this)
        swEn.isChecked = SettingsStore.autocorrectEnglish(this)
        swBn.setOnCheckedChangeListener { _, checked ->
            SettingsStore.prefs(this).edit().putBoolean("autocorrect_bangla", checked).apply()
        }
        swEn.setOnCheckedChangeListener { _, checked ->
            SettingsStore.prefs(this).edit().putBoolean("autocorrect_english", checked).apply()
        }

        // ---------- Bangla layout: Gboard direct (default) or Bijoy ----------
        val layoutGroup = findViewById<RadioGroup>(R.id.radio_bangla_layout)
        val layoutToId = mapOf(
            "gboard" to R.id.radio_layout_gboard,
            "bijoy" to R.id.radio_layout_bijoy
        )
        layoutGroup.check(layoutToId[SettingsStore.banglaLayout(this)] ?: R.id.radio_layout_gboard)
        layoutGroup.setOnCheckedChangeListener { _, checkedId ->
            val v = layoutToId.entries.firstOrNull { it.value == checkedId }?.key ?: "gboard"
            SettingsStore.prefs(this).edit().putString("bangla_layout", v).apply()
        }

        // ---------- 5. Theme editor ----------
        val swTheme = findViewById<Switch>(R.id.switch_theme)
        swTheme.isChecked = SettingsStore.isDarkTheme(this)
        swTheme.setOnCheckedChangeListener { _, checked ->
            SettingsStore.prefs(this).edit().putBoolean("dark_theme", checked).apply()
        }

        val colourGroup = findViewById<RadioGroup>(R.id.radio_key_colour)
        val colourToId = mapOf(
            "grey" to R.id.radio_colour_grey,
            "dark" to R.id.radio_colour_dark,
            "blue" to R.id.radio_colour_blue,
            "green" to R.id.radio_colour_green,
            "purple" to R.id.radio_colour_purple,
            "warm" to R.id.radio_colour_warm
        )
        colourGroup.check(colourToId[SettingsStore.keyColour(this)] ?: R.id.radio_colour_grey)
        colourGroup.setOnCheckedChangeListener { _, checkedId ->
            val v = colourToId.entries.firstOrNull { it.value == checkedId }?.key ?: "grey"
            SettingsStore.prefs(this).edit().putString("key_colour", v).apply()
        }

        val shapeGroup = findViewById<RadioGroup>(R.id.radio_key_shape)
        val shapeToId = mapOf(
            "rounded" to R.id.radio_shape_rounded,
            "square" to R.id.radio_shape_square
        )
        shapeGroup.check(shapeToId[SettingsStore.keyShape(this)] ?: R.id.radio_shape_rounded)
        shapeGroup.setOnCheckedChangeListener { _, checkedId ->
            val v = shapeToId.entries.firstOrNull { it.value == checkedId }?.key ?: "rounded"
            SettingsStore.prefs(this).edit().putString("key_shape", v).apply()
        }

        val heightGroup = findViewById<RadioGroup>(R.id.radio_keyboard_height)
        val heightToId = mapOf(
            "short" to R.id.radio_height_short,
            "medium" to R.id.radio_height_medium,
            "tall" to R.id.radio_height_tall
        )
        heightGroup.check(heightToId[SettingsStore.keyboardHeight(this)] ?: R.id.radio_height_short)
        heightGroup.setOnCheckedChangeListener { _, checkedId ->
            val v = heightToId.entries.firstOrNull { it.value == checkedId }?.key ?: "short"
            SettingsStore.prefs(this).edit().putString("keyboard_height", v).apply()
        }

        // Number row on/off (default: on).
        val swNumberRow = findViewById<Switch>(R.id.switch_number_row)
        swNumberRow.isChecked = SettingsStore.showNumberRow(this)
        swNumberRow.setOnCheckedChangeListener { _, checked ->
            SettingsStore.prefs(this).edit().putBoolean("number_row", checked).apply()
        }

        // ---------- v2.5 — থিম প্রিসেট ----------
        // Picking a preset applies its dark/light + key colour at
        // once, and keeps the editor controls above in sync.
        val presetGroup = findViewById<RadioGroup>(R.id.radio_theme_preset)
        val presetToId = mapOf(
            "Gboard" to R.id.radio_preset_gboard,
            "Dark" to R.id.radio_preset_dark,
            "Blue" to R.id.radio_preset_blue,
            "Green" to R.id.radio_preset_green,
            "Purple" to R.id.radio_preset_purple,
            "Warm" to R.id.radio_preset_warm
        )
        presetGroup.check(presetToId[SettingsStore.themePreset(this)] ?: R.id.radio_preset_gboard)
        presetGroup.setOnCheckedChangeListener { _, checkedId ->
            val name = presetToId.entries.firstOrNull { it.value == checkedId }?.key ?: "Gboard"
            val preset = SettingsStore.THEME_PRESETS.firstOrNull { it.name == name }
                ?: SettingsStore.THEME_PRESETS.first()
            SettingsStore.saveThemePreset(this, preset.name)
            SettingsStore.prefs(this).edit()
                .putBoolean("dark_theme", preset.dark)
                .putString("key_colour", preset.keyColour)
                .apply()
            swTheme.isChecked = preset.dark
            colourGroup.check(colourToId[preset.keyColour] ?: R.id.radio_colour_grey)
            Toast.makeText(this, "থিম প্রিসেট: ${preset.name} ✓", Toast.LENGTH_SHORT).show()
        }

        // ---------- v2.5 — কি-র ফন্ট সাইজ ----------
        val fontGroup = findViewById<RadioGroup>(R.id.radio_key_font_size)
        val fontToId = mapOf(
            "small" to R.id.radio_font_small,
            "medium" to R.id.radio_font_medium,
            "large" to R.id.radio_font_large
        )
        fontGroup.check(fontToId[SettingsStore.keyFontSize(this)] ?: R.id.radio_font_medium)
        fontGroup.setOnCheckedChangeListener { _, checkedId ->
            val size = fontToId.entries.firstOrNull { it.value == checkedId }?.key ?: "medium"
            SettingsStore.saveKeyFontSize(this, size)
        }

        // ---------- 6. Toolbar order ----------
        refreshToolbarOrder()

        // ---------- 7. Quick phrases ----------
        refreshPhrases()
        val editPhrase = findViewById<EditText>(R.id.edit_new_phrase)
        findViewById<Button>(R.id.btn_add_phrase).setOnClickListener {
            val phrase = editPhrase.text.toString().trim()
            if (phrase.isEmpty()) return@setOnClickListener
            val list = SettingsStore.quickPhrases(this).toMutableList()
            if (phrase !in list) list.add(phrase)
            SettingsStore.saveQuickPhrases(this, list)
            editPhrase.text.clear()
            refreshPhrases()
        }

        // ---------- 8. Clipboard history ----------
        refreshClipboardInfo()
        findViewById<Button>(R.id.btn_clear_clipboard).setOnClickListener {
            SettingsStore.prefs(this).edit().remove("clipboard_history").apply()
            refreshClipboardInfo()
            Toast.makeText(this, "Clipboard history cleared", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshMicStatus()
        refreshKeyStatus()
        refreshToolbarOrder()
        refreshPhrases()
        refreshClipboardInfo()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MIC) {
            refreshMicStatus()
            if (grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            ) {
                Toast.makeText(
                    this, "মাইকের অনুমতি দেওয়া হয়েছে ✓ — এখন ভয়েস টাইপিং চলবে",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    this,
                    "মাইকের অনুমতি দেওয়া হয়নি — ভয়েস টাইপিং চলবে না",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun hasMicPermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    private fun requestMicPermission() {
        ActivityCompat.requestPermissions(
            this, arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC
        )
    }

    /**
     * v2.4 — the mic-permission row at the top of Settings: green
     * "অনুমতি দেওয়া হয়েছে ✓" when granted, red "অনুমতি দেওয়া
     * হয়নি" + a working [অনুমতি দিন] button when not.
     */
    private fun refreshMicStatus() {
        val status = findViewById<TextView>(R.id.text_mic_status)
        val button = findViewById<Button>(R.id.btn_mic_permission)
        if (hasMicPermission()) {
            status.text = "মাইক্রোফোন: অনুমতি দেওয়া হয়েছে ✓"
            status.setTextColor(Color.parseColor("#1E8E3E"))
            button.text = "অনুমতি দেওয়া আছে ✓"
            button.isEnabled = false
        } else {
            status.text = "মাইক্রোফোন: অনুমতি দেওয়া হয়নি"
            status.setTextColor(Color.parseColor("#D93025"))
            button.text = "অনুমতি দিন"
            button.isEnabled = true
        }
    }

    /**
     * v2.5.13 — কী কার্ডগুলো আবার বসানো: প্রতিটা কার্ডে নাম,
     * নম্বর, মাস্ক করা কী, ACTIVE ব্যাজ (শুধু active কী-তে)।
     * কার্ডে ক্লিক = সেই কী active; পেনসিল = এডিট; ট্র্যাশ =
     * কনফার্মের পর ডিলিট (active কী ডিলিট হলে প্রথম বাকি কী
     * active হয়)। কোনো কী না থাকলে "এখনো কোনো কী দেওয়া হয়নি"
     * লাইন দেখায়।
     */
    private fun refreshApiKeyList() {
        val container = findViewById<LinearLayout>(R.id.layout_api_keys)
        container.removeAllViews()
        val keys = SettingsStore.apiKeys(this)
        if (keys.isEmpty()) {
            val empty = TextView(this).apply {
                text = "এখনো কোনো কী দেওয়া হয়নি — \"+ নতুন key যোগ করুন\" চাপুন"
                setTextColor(Color.parseColor("#8A9BB0"))
                textSize = 15f
            }
            container.addView(empty)
            return
        }
        val inflater = LayoutInflater.from(this)
        keys.forEachIndexed { index, entry ->
            val card = inflater.inflate(R.layout.item_api_key, container, false)
            card.findViewById<TextView>(R.id.text_key_name).text = entry.name
            card.findViewById<TextView>(R.id.text_key_number).text = "${index + 1}"
            card.findViewById<TextView>(R.id.text_key_masked).text =
                SettingsStore.maskApiKey(entry.key)
            card.findViewById<TextView>(R.id.text_key_active).visibility =
                if (entry.active) View.VISIBLE else View.GONE
            // কার্ডে ক্লিক = এই কী-টা active করো।
            card.setOnClickListener {
                if (!entry.active) {
                    val updated = keys.mapIndexed { i, e -> e.copy(active = i == index) }
                    SettingsStore.saveApiKeys(this, updated)
                    refreshApiKeyList()
                    refreshKeyStatus()
                    Toast.makeText(this, "${entry.name} চালু করা হলো", Toast.LENGTH_SHORT).show()
                }
            }
            // পেনসিল = নাম ও কী এডিট।
            card.findViewById<ImageButton>(R.id.btn_edit_key).setOnClickListener {
                showKeyDialog(existing = index)
            }
            // ট্র্যাশ = কনফার্মের পর ডিলিট।
            card.findViewById<ImageButton>(R.id.btn_delete_key).setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("কী মুছে ফেলবেন?")
                    .setMessage("\"${entry.name}\" মুছে ফেলবেন? এই কী দিয়ে আর AI কাজ করবে না।")
                    .setPositiveButton("মুছে ফেলুন") { _, _ ->
                        val remaining = keys.filterIndexed { i, _ -> i != index }
                        SettingsStore.saveApiKeys(this, remaining)
                        refreshApiKeyList()
                        refreshKeyStatus()
                        Toast.makeText(this, "কী মুছে ফেলা হয়েছে", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("বাতিল", null)
                    .show()
            }
            container.addView(card)
            // কার্ডগুলোর মাঝে একটু ফাঁক।
            val params = card.layoutParams as LinearLayout.LayoutParams
            params.topMargin = if (index == 0) 0 else 12
            card.layoutParams = params
        }
    }

    /**
     * v2.5.13 — কী যোগ/এডিট ডায়ালগ: নাম (ডিফল্ট "API Key N")
     * ও কী লেখার জায়গা। নতুন কী-টাই active হয়। "AIza" বা
     * "AQ." দিয়ে শুরু না হলে সতর্কতা দেখিয়ে তবু সেভ হয়।
     */
    private fun showKeyDialog(existing: Int?) {
        val keys = SettingsStore.apiKeys(this)
        val entry = existing?.let { keys.getOrNull(it) }
        val nameInput = EditText(this).apply {
            hint = "নাম — যেমন: Primary API Key"
            setText(entry?.name ?: "API Key ${keys.size + 1}")
        }
        val keyInput = EditText(this).apply {
            hint = "Gemini API কী লিখুন"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(entry?.key ?: "")
        }
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 16)
            addView(nameInput)
            addView(keyInput)
        }
        AlertDialog.Builder(this)
            .setTitle(if (entry == null) "নতুন key যোগ করুন" else "কী এডিট করুন")
            .setView(layout)
            .setPositiveButton("সেভ করুন") { _, _ ->
                val name = nameInput.text.toString().trim().ifBlank {
                    "API Key ${keys.size + 1}"
                }
                val key = keyInput.text.toString().trim()
                if (key.isEmpty()) {
                    Toast.makeText(this, "API key খালি — আগে কী লিখুন", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val updated = keys.toMutableList()
                if (entry == null) {
                    // নতুন কী — বাকিগুলো inactive, এটাই active।
                    for (i in updated.indices) updated[i] = updated[i].copy(active = false)
                    updated.add(SettingsStore.ApiKeyEntry(name, key, true))
                } else {
                    updated[existing] = updated[existing].copy(name = name, key = key)
                }
                SettingsStore.saveApiKeys(this, updated)
                refreshApiKeyList()
                refreshKeyStatus()
                // v2.4 — say exactly WHAT was saved: the last 4
                // characters prove the key landed.
                Toast.makeText(
                    this, "Gemini API key saved ✓ — শেষ ৪ অক্ষর: ${key.takeLast(4)}",
                    Toast.LENGTH_LONG
                ).show()
                if (!SettingsStore.isGeminiKeyFormat(key)) {
                    Toast.makeText(
                        this,
                        "সতর্কতা: এটা Gemini API কী মনে হচ্ছে না — 'AIza' বা 'AQ.' দিয়ে শুরু হওয়া কী লাগবে",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton("বাতিল", null)
            .show()
    }

    /**
     * v2.4 — the status line is BIG (16sp, bold) and coloured, so
     * it cannot be missed: green "✓ সেভ হয়েছে — শেষ ৪ অক্ষর:
     * XXXX" when a key is saved, red "এখনো কোনো কী দেওয়া হয়নি"
     * when not set. A saved key that does not start with "AIza"
     * or "AQ." also shows a red warning line underneath, because
     * it is not a Gemini API key. v2.5.13 — active কী-টার
     * অবস্থা দেখায়।
     */
    private fun refreshKeyStatus() {
        val status = findViewById<TextView>(R.id.text_key_status)
        val warning = findViewById<TextView>(R.id.text_key_warning)
        val active = SettingsStore.apiKeys(this).firstOrNull { it.active }
        val key = active?.key ?: ""
        if (key.isNotBlank()) {
            status.text = "✓ সেভ হয়েছে — ${active?.name} — শেষ ৪ অক্ষর: ${key.takeLast(4)}"
            status.setTextColor(Color.parseColor("#22C55E"))
            if (!SettingsStore.isGeminiKeyFormat(key)) {
                warning.text =
                    "⚠ এটা Gemini API কী মনে হচ্ছে না — Google AI Studio থেকে 'AIza' বা 'AQ.' দিয়ে শুরু হওয়া কী নিন"
                warning.visibility = View.VISIBLE
            } else {
                warning.visibility = View.GONE
            }
        } else {
            status.text = "এখনো কোনো কী দেওয়া হয়নি"
            status.setTextColor(Color.parseColor("#FF6B6B"))
            warning.visibility = View.GONE
        }
    }

    private fun refreshClipboardInfo() {
        val count = SettingsStore.clipboardHistory(this).size
        findViewById<TextView>(R.id.text_clipboard_info).text =
            "শেষ ১০টা কপি করা লেখা কীবোর্ডে জমা থাকে। এখন জমা আছে: $count টা।"
    }

    /**
     * Toolbar editor: all 8 items, visible ones first in saved order,
     * then hidden ones. Each row has a Show checkbox and Up / Down
     * buttons (Up/Down only move visible items). Unchecking hides the
     * item from the keyboard; checking it again brings it back at the
     * end, and it can then be moved up.
     */
    private fun refreshToolbarOrder() {
        val container = findViewById<LinearLayout>(R.id.layout_toolbar_order)
        container.removeAllViews()
        val visible = SettingsStore.toolbarOrder(this).toMutableList()
        val displayOrder = visible + SettingsStore.TOOLBAR_ITEMS.filter { it !in visible }
        for (item in displayOrder) {
            val isVisible = item in visible
            val index = visible.indexOf(item)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 8, 0, 8)
            }
            val check = CheckBox(this).apply {
                isChecked = isVisible
                setOnCheckedChangeListener { _, checked ->
                    val current = SettingsStore.toolbarOrder(this@MainActivity).toMutableList()
                    if (checked && item !in current) {
                        current.add(item)
                    } else if (!checked) {
                        current.remove(item)
                    }
                    SettingsStore.saveToolbarOrder(this@MainActivity, current)
                    refreshToolbarOrder()
                }
            }
            val label = TextView(this).apply {
                text = toolbarLabels[item] ?: item
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnUp = Button(this).apply {
                text = "↑ Up"
                isEnabled = isVisible && index > 0
                setOnClickListener {
                    if (isVisible && index > 0) {
                        val mutable = SettingsStore.toolbarOrder(this@MainActivity).toMutableList()
                        val pos = mutable.indexOf(item)
                        if (pos > 0) {
                            val tmp = mutable[pos - 1]
                            mutable[pos - 1] = mutable[pos]
                            mutable[pos] = tmp
                            SettingsStore.saveToolbarOrder(this@MainActivity, mutable)
                            refreshToolbarOrder()
                        }
                    }
                }
            }
            val btnDown = Button(this).apply {
                text = "↓ Down"
                isEnabled = isVisible && index >= 0 && index < visible.size - 1
                setOnClickListener {
                    if (isVisible) {
                        val mutable = SettingsStore.toolbarOrder(this@MainActivity).toMutableList()
                        val pos = mutable.indexOf(item)
                        if (pos >= 0 && pos < mutable.size - 1) {
                            val tmp = mutable[pos + 1]
                            mutable[pos + 1] = mutable[pos]
                            mutable[pos] = tmp
                            SettingsStore.saveToolbarOrder(this@MainActivity, mutable)
                            refreshToolbarOrder()
                        }
                    }
                }
            }
            row.addView(check)
            row.addView(label)
            row.addView(btnUp)
            row.addView(btnDown)
            container.addView(row)
        }
    }

    private fun refreshPhrases() {
        val container = findViewById<LinearLayout>(R.id.layout_phrases)
        container.removeAllViews()
        val phrases = SettingsStore.quickPhrases(this)
        phrases.forEach { phrase ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, 8, 0, 8)
            }
            val label = TextView(this).apply {
                text = phrase
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnDelete = Button(this).apply {
                text = "Delete"
                setOnClickListener {
                    val list = SettingsStore.quickPhrases(this@MainActivity).toMutableList()
                    list.remove(phrase)
                    SettingsStore.saveQuickPhrases(this@MainActivity, list)
                    refreshPhrases()
                }
            }
            row.addView(label)
            row.addView(btnDelete)
            container.addView(row)
        }
    }
}
