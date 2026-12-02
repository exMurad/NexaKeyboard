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

    /** v2.7.13 (৪) — Refine ভয়েসের প্রম্পট (দুটো পাথেই):
     *  কথা গুছিয়ে সুন্দর করে দেবে — পুনরাবৃত্তি/ফিলার সরাবে,
     *  ভাঙা ক্রম ঠিক করবে — কিন্তু যে ভাষায়/ঢঙে বলা হয়েছে
     *  সেই ভাষাই থাকবে (চলতি → চলতি, সাধু → সাধু); ফরমাল
     *  বানাবে না। Professional-এর প্রম্পট আলাদা (নিচে)। */
    /** v2.7.22 (1) — বাংলা ভয়েসে ভুল শোনা শব্দ ঠিক করা:
     *  শুধু "fix words that were misheard using the context"
     *  বললে মডেল শোনা শব্দটাই রেখে দিত — বাংলা বলায় ছ/স,
     *  ব/ম, খ/ফ/ঙ, জ/য, ট/ত, ড়/র গুলিয়ে যায় (শুনছি→শুনসি,
     *  লিখছি→লিঙসী, বিল→মিল, মাসসহ→মাশরুম, তারিখ→তারিফু)।
     *  অবাস্তব (non-word) শব্দ আর প্রসঙ্গে না-মানানো আসল
     *  শব্দ — দুটোই ধরা। Original/verbatim প্রম্পটে এটা নেই
     *  (হুবহু থাকতে হবে)। */
    private const val BENGALI_MISHEARD_GUIDANCE =
        "Bengali speech is often misheard in predictable ways, so " +
        "correct it carefully: sounds that are easily confused are " +
        "ছ/স, ব/ম, খ/ফ/ঙ, জ/য, ট/ত, ড়/র — for example 'শুনছি' may " +
        "be heard as 'শুনসি', 'লিখছি' as 'লিঙসী', 'বিল' as 'মিল', " +
        "'মাসসহ' as 'মাশরুম', 'তারিখ' as 'তারিফু'. If a heard word " +
        "is not a real Bengali word (for example 'শুনসি', 'লিঙসী', " +
        "'তারিফু'), replace it with the nearest plausible real " +
        "Bengali word that fits the sentence. If the heard word IS a " +
        "real word but makes no sense in the sentence's context, " +
        "prefer the word that fits the context — for example " +
        "'মাশরুম' in a sentence about dates or months is " +
        "implausible, so 'মাসসহ' is the right word; 'মিল' where a " +
        "bill is meant should be 'বিল'. "

    private fun refineVoicePrompt(raw: String): String =
        "You are cleaning up a voice-typing transcript into clear, " +
        "natural written text. First fix the transcript: remove repeated " +
        "words and phrases, but only accidental repeats — if the speaker " +
        "said the same word twice by mistake (a stumble, for example " +
        "'বাজারে বাজারে যেতে চাই'), keep it only once ('বাজারে যেতে " +
        "চাই'). Never remove legitimate Bengali reduplication, which " +
        "must stay exactly as spoken (for example 'বারবার', 'বার বার', " +
        "'ধীরে ধীরে', 'আস্তে আস্তে', 'একটু একটু', 'অল্প অল্প'). Drop " +
        "filler words like 'um' and 'uh' and " +
        "repeated self-corrections, and reorder broken fragments into " +
        "natural, well-ordered sentences. Fix words that were misheard, " +
        "using the context to choose the right word. " + BENGALI_MISHEARD_GUIDANCE +
        "Then add correct " +
        "punctuation: end each sentence with a full stop ('।' for Bengali " +
        "text, '.' for English text), and add commas, question marks and " +
        "exclamation marks wherever they fit. IMPORTANT: if a sentence is " +
        "a question (for example in Bengali 'কেমন আছেন', 'কি খবর', " +
        "'কবে আসবে', or in English a sentence starting with what/where/" +
        "when/why/how), end it with a question mark '?', NOT with a full " +
        "stop '।' or '.'. Only ordinary statements end with '।' (Bengali) " +
        "or '.' (English). IMPORTANT: keep the speaker's own register — if " +
        "they spoke in colloquial everyday language, keep it colloquial; " +
        "if they spoke formally, keep it formal. Do NOT make the text " +
        "formal. Keep the meaning exactly and keep the same language as " +
        "the transcript (use Bengali punctuation for Bengali text). If the " +
        "transcript is Bengali written in Latin (Roman) letters, rewrite " +
        "those Bengali words in Bengali script — but genuine English words " +
        "must stay in Latin letters (for example 'I love you' must stay " +
        "'I love you', never 'আই লাভ ইউ'). Write every word in the script " +
        "of the language it was spoken in: Bengali words in Bengali " +
        "script, English words in Latin letters. " + "Never write Bengali words in Devanagari (Hindi) script — Bengali speech must always be written in Bengali script, never in Devanagari. " + "Return ONLY the refined " +
        "text, with no explanation and no quotes around it.\n\n" +
        "Transcript:\n$raw"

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
        // v2.7.13 (৪) — Professional: ফরমাল রিরাইটই মূল কাজ
        // (শুরুতেই নির্দেশ — আগের প্রম্পট Refine-এর হুবহু কপি +
        // শেষে এক লাইন 'formal' ছিল বলে মডেল প্রায় কিছুই বদলাত না)।
        val prompt = "You are rewriting a voice-typing transcript in a " +
            "professional, formal tone. This is the main task: no matter " +
            "how casual or colloquial the speaker was, the output MUST be " +
            "formal and polite written language — rewrite every sentence " +
            "formally, even short casual ones; do not return the input " +
            "unchanged. Even if a sentence already looks formal or correct, " +
            "you MUST still rewrite it with different words and a different " +
            "sentence structure — never return the input unchanged. First " +
            "clean the transcript: remove repeated words and phrases, but " +
            "only accidental repeats — if the speaker said the same word " +
            "twice by mistake (a stumble, for example 'বাজারে বাজারে যেতে " +
            "চাই'), keep it only once. Never remove legitimate Bengali " +
            "reduplication, which must stay exactly as spoken (for example " +
            "'বারবার', 'বার বার', 'ধীরে ধীরে', 'আস্তে আস্তে'). Drop " +
            "filler words like 'um' and 'uh' and repeated " +
            "self-corrections, reorder broken fragments into natural " +
            "sentences, and fix words that were misheard using the context. " + BENGALI_MISHEARD_GUIDANCE +
            "Then write it in a professional, formal tone, keeping the " +
            "meaning exactly and the same language (Bengali stays Bengali, " +
            "English stays English). Add correct punctuation: end each " +
            "sentence with a full stop ('।' for Bengali text, '.' for " +
            "English text), and add commas, question marks and exclamation " +
            "marks wherever they fit. A question (for example in Bengali " +
            "'কেমন আছেন', 'কি খবর', 'কবে আসবে', or in English a sentence " +
            "starting with what/where/when/why/how) ends with '?', NOT with " +
            "a full stop. If the transcript is Bengali written in Latin " +
            "(Roman) letters, rewrite those Bengali words in Bengali script " +
            "— but genuine English words must stay in Latin letters (for " +
            "example 'I love you' must stay 'I love you', never 'আই লাভ ইউ'). " +
            "Write every word in the script of the language it was spoken " +
            "in: Bengali words in Bengali script, English words in Latin " +
            "letters. " + "Never write Bengali words in Devanagari (Hindi) script — Bengali speech must always be written in Bengali script, never in Devanagari. " + "Return ONLY the rewritten text, with no explanation " +
            "and no quotes around it.\n\n" +
            "Transcript:\n$raw"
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
            // v2.7.13 (৪) — Original: হুবহু শব্দ, শুধু দাঁড়ি-কমা বসবে।
            "Transcribe the speech in this audio exactly as spoken, " +
                "word for word. Do not correct grammar, do not change, " +
                "drop or reorder any word. ONLY add punctuation: end " +
                "sentences with '।' (Bengali) or '.' (English), end " +
                "questions with '?', and add commas where they fit " +
                "naturally. Write every word in the script of the language " +
                "it was spoken in: Bengali words in Bengali script, " +
                "English words in Latin letters (for example 'I love you' " +
                "stays 'I love you'). Roman-letter Bengali words should " +
                "be written in Bengali script. " + "Never write Bengali words in Devanagari (Hindi) script — Bengali speech must always be written in Bengali script, never in Devanagari. " + "Return ONLY the " +
                "transcription, with no explanation and no quotes " +
                "around it."
        } else if (professional) {
            // v2.7.13 (৪) — Professional: ফরমাল রিরাইটই মূল কাজ
            // (শুরুতেই নির্দেশ — আগের 'Transcribe exactly' শুরু
            // + শেষে এক লাইন 'formal' ছিল বলে মডেল বদলাত না)।
            "Listen to the speech in this audio and rewrite it in a " +
                "professional, formal tone — this is the main task: no " +
                "matter how casual or colloquial the speaker was, the " +
                "output MUST be formal and polite written language; do " +
                "not return the transcription unchanged; even short casual " +
                "sentences must become formal and polite. Even if a " +
                "sentence already sounds formal or correct, rewrite it " +
                "anyway with different words and a different sentence " +
                "structure — never return the transcription unchanged. " +
                "First clean up " +
                "the speech: remove repeated words and phrases, but only " +
                "accidental repeats — a word said twice by mistake (a " +
                "stumble, for example 'বাজারে বাজারে যেতে চাই') stays " +
                "only once; legitimate Bengali reduplication ('বারবার', " +
                "'বার বার', 'ধীরে ধীরে', 'আস্তে আস্তে') must stay " +
                "exactly as spoken. Remove filler " +
                "words, fix broken word order into natural sentences. Fix " +
                "words that were misheard using the context. " + BENGALI_MISHEARD_GUIDANCE +
                "Keep " +
                "the meaning and the language exactly the same (Bengali " +
                "stays Bengali, English stays English). Write every word " +
                "in the script of the language it was spoken in: Bengali " +
                "words in Bengali script, English words in Latin letters " +
                "(for example 'I love you' stays 'I love you'). Bengali " +
                "words spoken in Roman letters should be written in Bengali " +
                "script. " + "Never write Bengali words in Devanagari (Hindi) script — Bengali speech must always be written in Bengali script, never in Devanagari. " + "Add proper punctuation: a question ends with '?', " +
                "a statement ends with '।' (Bengali) or '.' (English), and " +
                "add commas where they fit naturally. Return ONLY the " +
                "rewritten text, with no explanation and no quotes " +
                "around it."
        } else {
            // v2.7.13 (৪) — Refine: গুছিয়ে সুন্দর করবে, ভাষা/ঢঙ
            // একই থাকবে (চলতি → চলতি, সাধু → সাধু); ফরমাল নয়।
            "Transcribe the speech in this audio, then clean it up into " +
                "clear, natural written text: remove repeated words and " +
                "phrases, but only accidental repeats — a word said twice " +
                "by mistake (a stumble, for example 'বাজারে বাজারে যেতে " +
                "চাই') stays only once; legitimate Bengali reduplication " +
                "('বারবার', 'বার বার', 'ধীরে ধীরে', 'আস্তে আস্তে', " +
                "'একটু একটু', 'অল্প অল্প') must stay exactly as spoken. " +
                "Remove filler words, fix broken word order into " +
                "natural sentences, fix words that were misheard using the " +
                "context. " + BENGALI_MISHEARD_GUIDANCE +
                "Keep the speaker's own register — if they spoke " +
                "in colloquial everyday language, keep it colloquial; if " +
                "they spoke formally, keep it formal. Do NOT make the text " +
                "formal. Keep the meaning exactly. Write every word in the " +
                "script of the language it was spoken in: Bengali words in " +
                "Bengali script, English words in Latin letters (for " +
                "example 'I love you' stays 'I love you'). Bengali words " +
                "spoken in Roman letters should be written in Bengali " +
                "script. " + "Never write Bengali words in Devanagari (Hindi) script — Bengali speech must always be written in Bengali script, never in Devanagari. " + "Add proper punctuation: a question ends with '?', " +
                "a statement ends with '।' (Bengali) or '.' (English), and " +
                "add commas where they fit naturally. Return ONLY the " +
                "transcription, with no explanation and no quotes around it."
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
