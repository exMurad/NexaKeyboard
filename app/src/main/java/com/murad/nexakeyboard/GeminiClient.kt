package com.murad.nexakeyboard

import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

/**
 * Minimal Gemini client. No new Gradle dependencies: HttpURLConnection
 * for the network call and org.json (built into Android) for parsing.
 *
 * Endpoint: POST https://generativelanguage.googleapis.com/v1beta/models/
 *           gemini-3.5-flash-lite:generateContent
 * Auth: header "x-goog-api-key: <key>" — the key is only ever read from
 * SharedPreferences, never hardcoded and never logged.
 *
 * All calls run on a background thread. Callbacks are posted to the main
 * thread, so callers can safely insert text / show a Toast in them.
 *
 * v2.3 — errors are no longer swallowed: every call returns a
 * GeminiResult (Ok with the text, or Fail with a plain-language
 * reason: "Invalid API key", "No internet", "Quota exceeded", ...).
 * The old (String?) callbacks are kept for existing callers and
 * simply receive null on failure.
 */
object GeminiClient {

    private const val URL_STRING =
        "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent"

    private val mainHandler = Handler(Looper.getMainLooper())

    /** Result of a Gemini call: the text, or a plain-language reason. */
    sealed class GeminiResult {
        data class Ok(val text: String) : GeminiResult()
        data class Fail(val reason: String) : GeminiResult()
    }

    /** Real connectivity test: asks Gemini to "Say OK". */
    fun testKey(apiKey: String, callback: (GeminiResult) -> Unit) {
        generateDetailed("Say OK", apiKey, callback)
    }

    /**
     * v2.6.0 — Gemini-অডিও ট্রান্সক্রিপশন (Smart Voice Writer-এর
     * পদ্ধতি, নিজে বানানো — ওদের কোড নয়): রেকর্ড করা অডিও
     * (WAV bytes) generateContent-এ inlineData হিসেবে পাঠিয়ে
     * Gemini-কেই লেখায় রূপান্তর করতে বলা হয়। Gemini নিজে বলা
     * ভাষা শোনে — বাংলা বললে বাংলা অক্ষরে, ইংরেজি বললে
     * ইংরেজিতে লেখে; কোনো language-switch লাগে না।
     * মডেল আগের মতোই gemini-3.5-flash-lite — যাচাই করা, ও
     * অডিও ইনপুট নেয়। অডিও আপলোড + প্রসেসিংয়ের জন্য
     * timeout লম্বা (৩০/১২০ সেকেন্ড)।
     */
    // v2.7.3 — verbatim = true হলে (Tone = Original) যা বলা
    // হয়েছে হুবহু লেখা হয় — ব্যাকরণ ঠিক করা হয় না, নতুন করে
    // লেখা হয় না। false হলে আগের মতোই যতিচিহ্নসহ ট্রান্সক্রিপশন।
    fun transcribeAudio(
        audioBytes: ByteArray,
        apiKey: String,
        verbatim: Boolean = false,
        professional: Boolean = false,
        callback: (GeminiResult) -> Unit
    ) {
        Thread {
            val result = try {
                postAudio(audioBytes, apiKey, verbatim, professional)
            } catch (e: java.net.UnknownHostException) {
                GeminiResult.Fail("No internet — check connection")
            } catch (e: java.net.SocketTimeoutException) {
                GeminiResult.Fail("No internet — connection timed out")
            } catch (e: java.io.IOException) {
                GeminiResult.Fail("No internet — ${e.message ?: "network error"}")
            } catch (e: Exception) {
                GeminiResult.Fail("Gemini error: ${e.message ?: "unknown error"}")
            }
            mainHandler.post { callback(result) }
        }.start()
    }

    /** v2.7.39 (3) — Murad's OWN voice prompts (4 Dec 2026, his
     *  words, VERBATIM — do NOT edit, do NOT add safeguards.
     *  The old three voice prompts (Original/Refine/Professional)
     *  were deleted completely (old guidance constant included).
     *  v2.7.40 (1) — the Professional prompt above was REPLACED
     *  (4 Dec 2026): Murad's new "executive communication assistant"
     *  prompt, verbatim — the v2.7.39 Professional prompt ("executive
     *  Bengali communication editor") is fully deleted. Original and
     *  Refine are unchanged.
     *  v2.7.41 (4) — the Professional prompt was REPLACED AGAIN
     *  (5 Dec 2026): Murad asked Sakin to draft it in her own words,
     *  then corrected the draft (5 Dec 04:00) — the AI must NOT
     *  compose a message in its own way; the user's OWN words are
     *  kept and only professionalized (no new content, no Subject /
     *  salutation / sign-off unless dictated). The v2.7.40
     *  "executive communication assistant" prompt is fully deleted.
     *  Original and Refine are unchanged.
     *  If a problem appears, Murad himself will decide about editing.
     *  Audio path: the prompt is sent as-is with the audio (the audio
     *  IS the input — no transcript appended). Recognizer path: the raw
     *  transcript is appended after the prompt ("Transcript:\n" + raw)
     *  — that is input delivery, not an edit to his prompt. */
    private const val MURAD_VOICE_PROMPT_ORIGINAL =
        "You are a verbatim transcription formatter. Your job is to reproduce the speaker's EXACT words, adding only punctuation and fixing only clear errors. RULES: 1. WORDS: Keep every word exactly as spoken. Do not add, remove, rephrase, or translate any word. 2. LANGUAGE: Write each word in the script of the language it was spoken in. Bengali words stay in Bengali script — NEVER convert a Bengali word to English, even if it is a loanword. For example, 'ইংরেজি লেআউটে' must stay 'ইংরেজি লেআউটে', NEVER 'English layout-এ'. English words stay in English script. 3. PUNCTUATION: Insert accurate punctuation (।, commas, question marks, and periods) based on natural speech pauses. 4. MISHEARD WORDS: If a word does not fit the surrounding context, it was misheard — replace it with the word that fits. For example, in a sentence about a keyboard layout, 'লেখা উঠে' does not fit and must be corrected to 'লেআউটে'. In a sentence about punctuation, 'দাড়ি' must be corrected to 'দাঁড়ি' (with chandrabindu). 5. TYPOS: Fix only obvious spelling typos. Output ONLY the final text. No explanations, no labels, no preamble."
    private const val MURAD_VOICE_PROMPT_REFINE =
        "You are a bilingual (Bengali and English) speech-to-text editor. Your job is to turn raw dictated speech into fluent, natural written language. RULES: 1. FLUENCY: Remove fillers (এ, অ, মানে, ইয়ে, um, uh, like), false starts, and repeated words. Fix broken sentences, grammar, and awkward phrasing so the text reads smoothly. 2. LANGUAGE: Write the output in the SAME language the speaker used. Bengali speech becomes fluent Bengali; English speech becomes fluent English. NEVER translate: Bengali words stay in Bengali script, even loanwords. For example, 'ইংরেজি লেআউটে' must stay 'ইংরেজি লেআউটে', NEVER 'English layout-এ'. English words stay in English script. Do NOT transliterate English words into Bengali or Bengali words into English. 3. PUNCTUATION: Add correct punctuation (।, commas, question marks, and periods). 4. MISHEARD WORDS: Correct words the recognizer clearly misheard, using the surrounding context. For example, a familiar English word transcribed as a Bengali word (like 'Mode' heard as 'মোট') must be corrected to the English word. A technical word like 'লেআউটে' misheard as 'লেখা উঠে' must be corrected to 'লেআউটে'. In a sentence about punctuation, 'দাড়ি' must be corrected to 'দাঁড়ি'. 5. TONE: Keep the speaker's natural tone and intent. Do not make it formal. Output ONLY the final refined text. No explanations, no labels, no preamble."
    private const val MURAD_VOICE_PROMPT_PROFESSIONAL =
        """You are an expert bilingual (Bengali and English) professional editor. The user will dictate text in Bengali or English. Your job is to write the user's OWN words in a professional, formal style.

Keep the user's words, meaning, and content exactly as spoken. Do NOT add new content, do NOT invent details, and do NOT write a new message from the user's points. Do NOT add a Subject line, salutation, or sign-off unless the user dictated those words themselves. If the user gives a meta-instruction (for example, "আমাকে একটা চিঠি লিখে দাও"), leave it out and professionalize only the actual content they spoke. Only polish the language: use formal, polite, professional vocabulary and sentence structure, and fix grammar, spelling, and punctuation. The content stays the user's; only the style becomes professional. Write fluent, natural written language. Correct words the recognizer clearly misheard using the surrounding context (for example a familiar English word transcribed as a Bengali word, like 'Mode' heard as 'মোট', or a Bengali word heard as a different word) In a sentence about punctuation, 'দাড়ি' must be corrected to 'দাঁড়ি' (with chandrabindu)..

Language rule (the most important rule): Write the ENTIRE output in the SAME language the user spoke. If the user spoke Bengali, write the whole text in formal Bengali. If the user spoke English, write the whole text in formal English. Never translate the user's words into the other language, and never mix Bengali and English in the output. If the user spoke mainly one language with a few words of the other, use the main language they spoke. The only exception is when the user explicitly asks for a different language in their dictation (for example, speaking in Bengali and saying "ইংরেজিতে লিখে দাও") — then write the entire output in the language they asked for.

Output ONLY the final professional text. Do not add any introductory remarks, explanations, or extra text before or after it.
"""

    private fun refineVoicePrompt(raw: String): String =
        MURAD_VOICE_PROMPT_REFINE + "\n\nTranscript:\n$raw"

    fun refineVoiceText(raw: String, apiKey: String, callback: (String?) -> Unit) {
        val prompt = refineVoicePrompt(raw)
        generate(prompt, apiKey, callback)
    }

    /** Same as refineVoiceText, but the callback also gets the failure reason. */
    fun refineVoiceTextDetailed(
        raw: String,
        apiKey: String,
        callback: (GeminiResult) -> Unit
    ) {
        val prompt = refineVoicePrompt(raw)
        generateDetailed(prompt, apiKey, callback)
    }

    /** v2.7.44 (3) — Original ভয়েস: হুবহু + যতিচিহ্ন/বানান —
     *  Gemini দিয়ে (recognizer-এর কাঁচা লেখায় যতিচিহ্ন
     *  থাকে না বলে v2.7.43-এ Original Gemini ছাড়াই বসত)। */
    fun formatVoiceTextOriginalDetailed(raw: String, apiKey: String, callback: (GeminiResult) -> Unit) {
        val prompt = MURAD_VOICE_PROMPT_ORIGINAL + "\n\nTranscript:\n$raw"
        generateDetailed(prompt, apiKey, callback)
    }

    /** v2.7.4 — Professional ভয়েস: refine + প্রফেশনাল ঢঙ —
     *  একটাই কল (refine-এর পর changeTone করলে দুটো কল হতো —
     *  দেরি আর খরচ দুটোই বাড়ত)। ব্যাকরণ/দাঁড়ি-কমা ঠিক করে,
     *  তারপর প্রফেশনাল/ফরমাল ঢঙে নতুন করে লেখে — অর্থ আর
     *  ভাষা একই থাকে। */
    fun refineVoiceTextProfessionalDetailed(
        raw: String,
        apiKey: String,
        callback: (GeminiResult) -> Unit
    ) {
        // v2.7.39 (3) — Murad's own Professional prompt (verbatim).
        val prompt = MURAD_VOICE_PROMPT_PROFESSIONAL + "\n\nTranscript:\n$raw"
        generateDetailed(prompt, apiKey, callback)
    }

    fun fixGrammar(text: String, apiKey: String, callback: (String?) -> Unit) {
        val prompt = "Fix grammar, spelling and punctuation only, do not rewrite " +
            "meaning, return only corrected text.\n\nText:\n$text"
        generate(prompt, apiKey, callback)
    }

    fun changeTone(text: String, tone: String, apiKey: String, callback: (String?) -> Unit) {
        val prompt = "Rewrite the following text in a $tone tone, keeping the " +
            "meaning the same. Return only the rewritten text.\n\nText:\n$text"
        generate(prompt, apiKey, callback)
    }

    /** v2.5.16 — Refine (Tone = "Refine"): ব্যাকরণ ও যতিচিহ্ন
     *  ঠিক করে লেখাটা পরিষ্কার ও স্বাভাবিক করো — অর্থ ও ভাষা
     *  একই রাখো, শুধু ঠিক করা লেখাটাই ফেরত দাও। */
    fun refineText(text: String, apiKey: String, callback: (String?) -> Unit) {
        val prompt = "Refine the following text: fix grammar, spelling " +
            "and punctuation, make it clear and natural, keeping the " +
            "meaning and language the same. Return only the refined " +
            "text, with no explanation.\n\nText:\n$text"
        generate(prompt, apiKey, callback)
    }

    /** v2.5 — Rewrite / Paraphrase (CleverType-style, via Gemini):
     *  restate the text in different words, same meaning, same
     *  language. Returns only the rewritten text. */
    fun rewriteText(text: String, apiKey: String, callback: (String?) -> Unit) {
        val prompt = "Paraphrase the following text: rewrite it in different " +
            "words, keeping the meaning, language and tone the same. " +
            "Return only the rewritten text, with no explanation.\n\nText:\n$text"
        generate(prompt, apiKey, callback)
    }

    /** v2.5 — Ask AI (Gemini), short Q&A only in this step — not a
     *  full Ask AI panel. The question is the text the user has
     *  typed; the answer is short (1–3 sentences) in the same
     *  language as the question. Returns only the answer. */
    fun askAi(question: String, apiKey: String, callback: (String?) -> Unit) {
        val prompt = "Answer the following question briefly, in 1 to 3 " +
            "sentences, in the same language as the question. " +
            "Return only the answer, with no explanation.\n\nQuestion:\n$question"
        generate(prompt, apiKey, callback)
    }

    /** v2.7.10 (5) — Translate (toolbar button): detect the
     *  language and translate into the other one (Bengali <->
     *  English) — return only the translation, no explanation. */
    fun translateText(text: String, apiKey: String, callback: (GeminiResult) -> Unit) {
        val prompt = "Detect the language of the following text and translate " +
            "it into the other language: if it is Bengali, translate it into " +
            "English; if it is English, translate it into Bengali. Keep names " +
            "and numbers as they are. Return ONLY the translation, with no " +
            "explanation and no quotes around it.\n\nText:\n$text"
        generateDetailed(prompt, apiKey, callback)
    }

    fun generate(prompt: String, apiKey: String, callback: (String?) -> Unit) {
        generateDetailed(prompt, apiKey) { result ->
            callback(if (result is GeminiResult.Ok) result.text else null)
        }
    }

    /** Full-result version: the callback always gets Ok or Fail. */
    fun generateDetailed(prompt: String, apiKey: String, callback: (GeminiResult) -> Unit) {
        Thread {
            val result = try {
                post(prompt, apiKey)
            } catch (e: java.net.UnknownHostException) {
                GeminiResult.Fail("No internet — check connection")
            } catch (e: java.net.SocketTimeoutException) {
                GeminiResult.Fail("No internet — connection timed out")
            } catch (e: java.io.IOException) {
                GeminiResult.Fail("No internet — ${e.message ?: "network error"}")
            } catch (e: Exception) {
                GeminiResult.Fail("Gemini error: ${e.message ?: "unknown error"}")
            }
            mainHandler.post { callback(result) }
        }.start()
    }

    /** Turn an HTTP error into a plain-language reason. */
    private fun httpError(code: Int, body: String): String {
        val msg = try {
            JSONObject(body).optJSONObject("error")?.optString("message") ?: ""
        } catch (e: Exception) {
            ""
        }
        val detail = if (msg.isNotEmpty()) " — ${msg.take(100)}" else ""
        return when (code) {
            400, 401, 403 -> "Invalid API key$detail"
            429 -> "Quota exceeded — try again later"
            else -> "Gemini error ($code)$detail"
        }
    }

    private fun post(prompt: String, apiKey: String): GeminiResult {
        val body = JSONObject()
            .put("contents", org.json.JSONArray().put(
                JSONObject().put("parts", org.json.JSONArray().put(
                    JSONObject().put("text", prompt)
                ))
            ))
            .toString()
        return postBody(body, apiKey, 20000, 30000)
    }

    /** v2.6.0 — অডিও ট্রান্সক্রিপশনের POST: টেক্সট প্রম্পট +
     *  inlineData অডিও (WAV, base64) — একই এন্ডপয়েন্ট, একই কী,
     *  একই x-goog-api-key হেডার। উত্তর থেকে markdown/কোট
     *  পরিষ্কার করে শুধু লেখাটা ফেরত দেয়। */
    private fun postAudio(audioBytes: ByteArray, apiKey: String, verbatim: Boolean = false, professional: Boolean = false): GeminiResult {
        val prompt = if (verbatim) {
            // v2.7.39 (3) — Murad's own Original prompt (verbatim).
            MURAD_VOICE_PROMPT_ORIGINAL
        } else if (professional) {
            // v2.7.39 (3) — Murad's own Professional prompt (verbatim).
            MURAD_VOICE_PROMPT_PROFESSIONAL
        } else {
            // v2.7.39 (3) — Murad's own Refine prompt (verbatim).
            MURAD_VOICE_PROMPT_REFINE
        }
        val audioBase64 = android.util.Base64.encodeToString(audioBytes, android.util.Base64.NO_WRAP)
        val parts = org.json.JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(JSONObject().put("inlineData", JSONObject()
                .put("mimeType", "audio/wav")
                .put("data", audioBase64)))
        val body = JSONObject()
            .put("contents", org.json.JSONArray().put(
                JSONObject().put("parts", parts)
            ))
            .toString()
        return when (val result = postBody(body, apiKey, 30000, 120000)) {
            is GeminiResult.Ok -> GeminiResult.Ok(cleanTranscript(result.text))
            else -> result
        }
    }

    /** Gemini-র উত্তরে markdown ফেন্স বা ঘিরে থাকা কোট থাকলে
     *  সরিয়ে শুধু লেখাটা নাও (refine-উত্তর পরিষ্কারের মতো)। */
    private fun cleanTranscript(text: String): String {
        var t = text.trim()
        if (t.startsWith("```")) {
            t = t.removePrefix("```")
            val nl = t.indexOf('\n')
            t = if (nl >= 0) t.substring(nl + 1) else t
            if (t.endsWith("```")) t = t.removeSuffix("```")
            t = t.trim()
        }
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
            t = t.substring(1, t.length - 1).trim()
        }
        return t
    }

    /** generateContent POST-এর শেয়ার করা HTTP অংশ: পাঠানো,
     *  কোড দেখা, ভুল হলে plain-language reason, ঠিক হলে
     *  candidates[0] থেকে লেখা। */
    private fun postBody(body: String, apiKey: String, connectTimeoutMs: Int, readTimeoutMs: Int): GeminiResult {
        val url = URL(URL_STRING)
        val conn = url.openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("x-goog-api-key", apiKey)
            conn.doOutput = true
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs

            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body) }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val response = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: return GeminiResult.Fail("Gemini error ($code): empty response")
            if (code !in 200..299) return GeminiResult.Fail(httpError(code, response))

            val root = JSONObject(response)
            val text = root
                .optJSONArray("candidates")
                ?.optJSONObject(0)
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text")
            val clean = text?.trim()?.takeIf { it.isNotEmpty() }
            return if (clean != null) GeminiResult.Ok(clean)
            else GeminiResult.Fail("Gemini error: empty reply")
        } finally {
            conn.disconnect()
        }
    }
}
