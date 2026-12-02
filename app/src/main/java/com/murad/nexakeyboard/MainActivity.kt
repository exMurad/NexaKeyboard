package com.murad.nexakeyboard

import android.Manifest
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * NexaKeyboard Settings (v2.7).
 *
 * v2.7.0 redesign (Hazari-style): every section sits in a
 * rounded-corner card with its title outside, above the card.
 * Choice options are single-row segmented controls (setupSegmented)
 * instead of vertical RadioGroups — the selected option gets a
 * highlighted pill background. Switches sit at the right end of
 * their row. Functionality is unchanged — same prefs, same names,
 * only the layout changed.
 *
 * Sections (top to bottom): microphone permission, Gemini API key
 * (save / update / clear / REAL test that calls Gemini), enable /
 * pick keyboard, Tone chooser (Original / Refine only), per-language
 * autocorrect (Settings › Typing › Auto-correction › By language),
 * theme editor (theme presets + key font size),
 * toolbar order (reorderable/hideable, incl. Ask AI + Rewrite),
 * Quick Phrases (add/delete), clipboard history (clear).
 *
 * The full API key is never displayed — only the masked form on
 * each key card (first 6 + last 4 characters), so the user can see
 * WHICH key is saved. A key that does not start with "AIza" (old
 * Standard key) or "AQ." (new Auth key, from 2026) is NOT a Gemini
 * API key, so saving one shows a warning Toast (but still saves
 * it). v2.5.14 — save/test/delete feedback is Toast-only; there is
 * no persistent status line in Settings.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val REQUEST_MIC = 1001
        // v2.7.21 (3) — incoming call cancels voice.
        private const val REQUEST_PHONE_STATE = 1002
    }

    /**
     * v2.7.0 — Hazari-style segmented control: one row of options
     * on a slate track (bg_segment_track); the selected option gets
     * the darker pill (bg_segment_selected) + white bold text,
     * the rest stay grey. Tapping an option saves it via onSelect
     * and re-renders the row with the new selection.
     */
    private fun setupSegmented(
        container: LinearLayout,
        options: List<Pair<String, String>>,
        current: String,
        onSelect: (String) -> Unit
    ) {
        container.removeAllViews()
        for ((value, label) in options) {
            val tv = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 15f
                setPadding(0, 20, 0, 20)
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(4, 4, 4, 4) }
                setOnClickListener {
                    onSelect(value)
                    setupSegmented(container, options, value, onSelect)
                }
            }
            if (value == current) {
                tv.setBackgroundResource(R.drawable.bg_segment_selected)
                tv.setTextColor(Color.WHITE)
                tv.setTypeface(null, Typeface.BOLD)
            } else {
                tv.setTextColor(Color.parseColor("#94A3B8"))
            }
            container.addView(tv)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // v2.5.4-diag — install the crash handler before super.onCreate,
        // so crashes while AppCompat starts are caught too and can
        // show CrashActivity.
        CrashHandler.install(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // ---------- 0. Microphone permission (v2.4) ----------
        // Voice typing needs RECORD_AUDIO at RUNTIME — declaring it in
        // the manifest alone is not enough, and no code ever asked for
        // it, so the mic failed the instant it was tapped. Ask on
        // launch (with an explanation first) and show the
        // state in a visible row the user can come back to.
        refreshMicStatus()
        findViewById<Button>(R.id.btn_mic_permission).setOnClickListener {
            requestMicPermission()
        }
        if (!hasMicPermission()) {
            Toast.makeText(
                this, "Microphone permission is needed for voice typing",
                Toast.LENGTH_LONG
            ).show()
            requestMicPermission()
        }

        // ---------- 0b. Phone state permission (v2.7.21 (3)) ----------
        // Incoming call cancels voice typing — the service listens
        // for the call state, which needs READ_PHONE_STATE. Same
        // pattern as the mic: ask on launch (with an explanation)
        // and keep a row the user can come back to.
        refreshPhoneStatus()
        findViewById<Button>(R.id.btn_phone_permission).setOnClickListener {
            requestPhoneStatePermission()
        }
        if (!hasPhoneStatePermission()) {
            Toast.makeText(
                this, "Phone permission is needed so an incoming call cancels voice typing",
                Toast.LENGTH_LONG
            ).show()
            requestPhoneStatePermission()
        }

        // ---------- 1. Enable / pick ----------
        findViewById<Button>(R.id.btn_enable).setOnClickListener {
            startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        findViewById<Button>(R.id.btn_pick).setOnClickListener {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showInputMethodPicker()
        }

        // ---------- 0b. Header X (close) button — v2.5.13 ----------
        findViewById<ImageButton>(R.id.btn_close_settings).setOnClickListener {
            finish()
        }

        // ---------- 2. Gemini API key — v2.5.13 new design
        // (Murad's picture): multiple keys, masked key on a card,
        // tap to change active, pencil to edit, trash to delete,
        // "+ Add new key" button, "Test" + AI Studio link below.
        // The full key is never shown on screen.
        refreshApiKeyList()

        findViewById<Button>(R.id.btn_add_key).setOnClickListener {
            showKeyDialog(existing = null)
        }
        findViewById<Button>(R.id.btn_get_key).setOnClickListener {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com"))
            )
        }
        // v2.3 — Test now REALLY calls Gemini ("Say OK") and shows the
        // result. The button is disabled while the call runs, so the
        // user is never left with no result. v2.5.13 — the active key
        // is the one tested. v2.5.14 — the result is only a Toast
        // popup ("Test succeeded" / "Test failed — reason"), no
        // persistent status line below.
        val btnTest = findViewById<Button>(R.id.btn_test_key)
        btnTest.setOnClickListener {
            val key = SettingsStore.activeGeminiKey(this)
            if (key.isBlank()) {
                Toast.makeText(this, "No API key saved yet", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            btnTest.isEnabled = false
            GeminiClient.testKey(key) { result ->
                btnTest.isEnabled = true
                when (result) {
                    is GeminiClient.GeminiResult.Ok -> {
                        Toast.makeText(
                            this, "Test succeeded",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    is GeminiClient.GeminiResult.Fail -> {
                        Toast.makeText(
                            this, "Test failed — ${result.reason}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }

        // ---------- 3. Tone (v2.5.16 — only 2; v2.7.4 — now 3: Original, Refine, Professional) ----------
        // v2.7.0 — segmented row instead of a vertical RadioGroup.
        setupSegmented(
            findViewById(R.id.segment_tone),
            listOf("Original" to "Original", "Refine" to "Refine", "Professional" to "Professional"),
            SettingsStore.tone(this)
        ) { tone ->
            SettingsStore.prefs(this).edit().putString("tone", tone).apply()
        }

        // ---------- 6. Autocorrect per language ----------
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

        // ---------- 8. Suggestions learning (v2.7.13 (১)) ----------
        // কীবোর্ড মুরাদের লেখা থেকে শিখবে (ডিফল্ট: অন) — বন্ধ
        // থাকলে নতুন কিছু শিখবে না, আগে শেখা ডেটাও সাজেশনে
        // আসবে না; "Clear learned words" শেখা পুরো মুছে ফেলে।
        val swLearn = findViewById<Switch>(R.id.switch_learn_suggestions)
        swLearn.isChecked = SettingsStore.isLearnEnabled(this)
        swLearn.setOnCheckedChangeListener { _, checked ->
            SettingsStore.setLearnEnabled(this, checked)
        }
        findViewById<Button>(R.id.btn_clear_learned).setOnClickListener {
            SettingsStore.clearLearnedWords(this)
            Toast.makeText(this, "Learned words cleared", Toast.LENGTH_SHORT).show()
        }

        // v2.5.15 — "Bangla layout" radio removed entirely: the Bijoy
        // layout was deleted, only the Gboard direct layout remains.

        // ---------- 7. Theme editor ----------
        val swTheme = findViewById<Switch>(R.id.switch_theme)
        swTheme.isChecked = SettingsStore.isDarkTheme(this)
        swTheme.setOnCheckedChangeListener { _, checked ->
            SettingsStore.prefs(this).edit().putBoolean("dark_theme", checked).apply()
        }

        // v2.5.16 — key colour only 2: White and Dark.
        // v2.7.0 — segmented row; re-rendered when a theme preset
        // changes the colour (see the preset block below).
        val segColour = findViewById<LinearLayout>(R.id.segment_key_colour)
        val renderColour: () -> Unit = {
            setupSegmented(
                segColour,
                listOf("white" to "White", "dark" to "Dark"),
                SettingsStore.keyColour(this)
            ) { v ->
                SettingsStore.prefs(this).edit().putString("key_colour", v).apply()
            }
        }
        renderColour()

        // v2.7.0 — key shape as a segmented row (Rounded | Square).
        setupSegmented(
            findViewById(R.id.segment_key_shape),
            listOf("rounded" to "Rounded", "square" to "Square"),
            SettingsStore.keyShape(this)
        ) { v ->
            SettingsStore.prefs(this).edit().putString("key_shape", v).apply()
        }

        // v2.7.0 — keyboard height as a segmented row.
        setupSegmented(
            findViewById(R.id.segment_keyboard_height),
            listOf("short" to "Short", "medium" to "Medium", "tall" to "Tall"),
            SettingsStore.keyboardHeight(this)
        ) { v ->
            SettingsStore.prefs(this).edit().putString("keyboard_height", v).apply()
        }

        // Number row on/off (default: on).
        val swNumberRow = findViewById<Switch>(R.id.switch_number_row)
        swNumberRow.isChecked = SettingsStore.showNumberRow(this)
        swNumberRow.setOnCheckedChangeListener { _, checked ->
            SettingsStore.prefs(this).edit().putBoolean("number_row", checked).apply()
        }

        // v2.7.17 — কি-র উপরে ছোট বিকল্প চিহ্ন (long-press-এর
        // অক্ষর/চিহ্ন) দেখাবে কি না (ডিফল্ট: বন্ধ — আগের মতোই লুকানো)।
        val swShowKeyAlts = findViewById<Switch>(R.id.switch_show_key_alts)
        swShowKeyAlts.isChecked = SettingsStore.showKeyAlts(this)
        swShowKeyAlts.setOnCheckedChangeListener { _, checked ->
            SettingsStore.setShowKeyAlts(this, checked)
        }

        // ---------- 5. Theme presets ----------
        // Picking a preset applies its dark/light + key colour at
        // once, and keeps the editor controls above in sync.
        // v2.5.16 — theme presets only 2: White and Dark.
        // v2.7.0 — segmented row instead of a horizontal RadioGroup.
        setupSegmented(
            findViewById(R.id.segment_theme_preset),
            listOf("White" to "White", "Dark" to "Dark"),
            SettingsStore.themePreset(this)
        ) { name ->
            val preset = SettingsStore.THEME_PRESETS.firstOrNull { it.name == name }
                ?: SettingsStore.THEME_PRESETS.first()
            SettingsStore.saveThemePreset(this, preset.name)
            SettingsStore.prefs(this).edit()
                .putBoolean("dark_theme", preset.dark)
                .putString("key_colour", preset.keyColour)
                .apply()
            swTheme.isChecked = preset.dark
            renderColour()
            Toast.makeText(this, "Theme preset: ${preset.name} ✓", Toast.LENGTH_SHORT).show()
        }

        // ---------- 4. Key font size ----------
        // v2.7.0 — segmented row (Small | Medium | Large).
        setupSegmented(
            findViewById(R.id.segment_key_font_size),
            listOf("small" to "Small", "medium" to "Medium", "large" to "Large"),
            SettingsStore.keyFontSize(this)
        ) { size ->
            SettingsStore.saveKeyFontSize(this, size)
        }

        // ---------- 8. Dictionary — v2.7.10 (২)-এ টুলবারে নেওয়া হয়েছে:
        // সেটিংসের সেকশন তোলা (মুরাদের সংশোধন — ডিকশনারি টুলবারে
        // চেয়েছিলেন, সেটিংসে নয়); ডেটা (dictionary_entries) অক্ষত।

        // ---------- Toolbar order — v2.7.3-এ ডিলিট: টুলবার
        // এখন কীবোর্ডের মেনুবার (ফিচার প্যানেল) থেকেই ড্র্যাগ করে
        // রিঅ্যারেঞ্জ/হাইড করা যায় — সেটিংসে আলাদা সেকশন আর
        // দরকার নেই। (toolbarOrder ডেটা অক্ষত — মেনুবারই ব্যবহার করে।)

        // v2.5.15 — "Quick Phrases" section removed entirely
        // (at Murad's request). The keyboard's phrases mode and the
        // saved phrases are unchanged — only the Settings management
        // section is gone.

        // ---------- Clipboard history — v2.7.7-এ তুলে দেওয়া
        // হয়েছে: 'Clear clipboard history' এখন কীবোর্ডের
        // ভেতরের ক্লিপবোর্ড প্যানেলের হেডারেই থাকে (সেখানে
        // পিন করা আইটেম রেখে শুধু হিস্ট্রি মোছে + Undo আছে);
        // সেটিংসে এটা আর দরকার নেই। ----------

        // ---------- v2.5.15 — version line (at the very bottom):
        // the runtime PackageManager versionName is set, so no stale
        // hardcoded number ever stays. ----------
        refreshVersionLine()
    }

    override fun onResume() {
        super.onResume()
        refreshMicStatus()
        refreshPhoneStatus()
        refreshApiKeyList()
    }

    // refreshDictionaryList — v2.7.10 (২)-এ তোলা: ডিকশনারি এখন
    // কীবোর্ডের ভেতরের টুলবার প্যানেলে (addDictionaryRows) দেখা/
    // যোগ/মোছা যায়; SettingsStore.dictionaryEntries ডেটা অক্ষত।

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
                    this, "Microphone permission granted ✓ — voice typing will work now",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    this,
                    "Microphone permission not granted — voice typing won't work",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
        if (requestCode == REQUEST_PHONE_STATE) {
            refreshPhoneStatus()
            if (grantResults.isNotEmpty() &&
                grantResults[0] == PackageManager.PERMISSION_GRANTED
            ) {
                Toast.makeText(
                    this, "Phone permission granted ✓ — incoming calls will cancel voice typing",
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(
                    this,
                    "Phone permission not granted — incoming calls won't cancel voice typing",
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

    // v2.7.21 (3) — phone state permission (incoming call cancels
    // voice): same pattern as the mic permission.
    private fun hasPhoneStatePermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this, Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED

    private fun requestPhoneStatePermission() {
        ActivityCompat.requestPermissions(
            this, arrayOf(Manifest.permission.READ_PHONE_STATE), REQUEST_PHONE_STATE
        )
    }

    private fun refreshPhoneStatus() {
        val row = findViewById<LinearLayout>(R.id.phone_permission_row)
        row.visibility = if (hasPhoneStatePermission()) View.GONE else View.VISIBLE
    }

    /**
     * v2.5.19 — when permission is granted the whole mic-permission
     * row disappears (GONE) — nothing shows; otherwise only one
     * full-width button "Allow microphone permission" (tap calls
     * requestMicPermission). onResume/onRequestPermissionsResult
     * call this already, so the row hides the moment permission
     * is granted and the user comes back.
     */
    private fun refreshMicStatus() {
        val row = findViewById<LinearLayout>(R.id.mic_permission_row)
        row.visibility = if (hasMicPermission()) View.GONE else View.VISIBLE
    }

    /**
     * v2.5.15 — version line (at the very bottom of Settings):
     * the runtime versionName is set, so a hardcoded old number
     * never stays.
     */
    @Suppress("DEPRECATION")
    private fun refreshVersionLine() {
        try {
            val info = packageManager.getPackageInfo(packageName, 0)
            findViewById<TextView>(R.id.text_version).text =
                "Gboard-style Bangla + English keyboard — version v${info.versionName}"
        } catch (e: Exception) {
            // fallback: the XML text stays.
        }
    }

    /**
     * v2.5.13 — rebuild the key cards: each card has a name,
     * number, masked key, ACTIVE badge (only on the active key).
     * Tap a card = make that key active; pencil = edit; trash =
     * delete after confirm (deleting the active key makes the
     * first remaining key active). With no keys, a
     * "No key added yet" line shows.
     */
    private fun refreshApiKeyList() {
        val container = findViewById<LinearLayout>(R.id.layout_api_keys)
        container.removeAllViews()
        val keys = SettingsStore.apiKeys(this)
        if (keys.isEmpty()) {
            val empty = TextView(this).apply {
                text = "No key added yet — tap \"+ Add new key\""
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
            // Tap a card = make this key active.
            card.setOnClickListener {
                if (!entry.active) {
                    val updated = keys.mapIndexed { i, e -> e.copy(active = i == index) }
                    SettingsStore.saveApiKeys(this, updated)
                    refreshApiKeyList()
                    Toast.makeText(this, "${entry.name} activated", Toast.LENGTH_SHORT).show()
                }
            }
            // Pencil = edit name and key.
            card.findViewById<ImageButton>(R.id.btn_edit_key).setOnClickListener {
                showKeyDialog(existing = index)
            }
            // Trash = delete after confirm.
            card.findViewById<ImageButton>(R.id.btn_delete_key).setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle("Delete key?")
                    .setMessage("Delete \"${entry.name}\"? AI will no longer work with this key.")
                    .setPositiveButton("Delete") { _, _ ->
                        val remaining = keys.filterIndexed { i, _ -> i != index }
                        SettingsStore.saveApiKeys(this, remaining)
                        refreshApiKeyList()
                        Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
            container.addView(card)
            // A little gap between cards.
            val params = card.layoutParams as LinearLayout.LayoutParams
            params.topMargin = if (index == 0) 0 else 12
            card.layoutParams = params
        }
    }

    /**
     * v2.5.13 — add/edit key dialog: name (default "API Key N")
     * and key field. The new key becomes active. A key not
     * starting with "AIza" or "AQ." still saves, with a warning.
     */
    private fun showKeyDialog(existing: Int?) {
        val keys = SettingsStore.apiKeys(this)
        val entry = existing?.let { keys.getOrNull(it) }
        val nameInput = EditText(this).apply {
            hint = "Name — e.g. Primary API Key"
            setText(entry?.name ?: "API Key ${keys.size + 1}")
        }
        val keyInput = EditText(this).apply {
            hint = "Enter Gemini API key"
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
            .setTitle(if (entry == null) "Add new key" else "Edit key")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val name = nameInput.text.toString().trim().ifBlank {
                    "API Key ${keys.size + 1}"
                }
                val key = keyInput.text.toString().trim()
                if (key.isEmpty()) {
                    Toast.makeText(this, "API key is empty — enter a key first", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val updated = keys.toMutableList()
                if (entry == null) {
                    // New key — the rest go inactive, this one is active.
                    for (i in updated.indices) updated[i] = updated[i].copy(active = false)
                    updated.add(SettingsStore.ApiKeyEntry(name, key, true))
                } else {
                    updated[existing] = updated[existing].copy(name = name, key = key)
                }
                SettingsStore.saveApiKeys(this, updated)
                refreshApiKeyList()
                // v2.5.14 — feedback is Toast-only, no persistent
                // status line.
                Toast.makeText(
                    this, "Saved",
                    Toast.LENGTH_SHORT
                ).show()
                if (!SettingsStore.isGeminiKeyFormat(key)) {
                    Toast.makeText(
                        this,
                        "Warning: this doesn't look like a Gemini API key — it must start with 'AIza' or 'AQ.'",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
