package com.murad.nexakeyboard

/**
 * Small built-in suggestion lists for the first version.
 * A later version can grow these into a real dictionary.
 *
 * v2.7.12 (৫) — বানান-সংশোধন (fuzzy ম্যাচিং): আগে শুধু
 * prefix-মিল ছিল বলে ভুল বানানে ("Besy", "scs") কিছুই
 * আসত না। এখন prefix-মিল কম/শূন্য হলে edit-distance
 * ম্যাচও দেখায়: "Besy" → "Best", "scs" → "school"।
 * ট্যাপে চলতি শব্দের জায়গায় সাজেশন বসে (আগের
 * onSuggestionClicked আচরণ)। ডিকশনারি এক্সপ্যানশনের
 * প্রায়োরিটি (প্রথম স্লট) অক্ষত — সেটা ইঞ্জিনের বাইরে
 * updateSuggestions()-এ ঠিক হয়।
 */
object SuggestionEngine {

    private val banglaWords = listOf(
        "আমি", "আমরা", "তুমি", "তোমার", "আমার", "ভালো", "ভালোবাসা",
        "ধন্যবাদ", "আসসালামু আলাইকুম", "কেমন", "আছো", "আছি", "আজ",
        "কাল", "দোকান", "টাকা", "কাজ", "খবর", "বাড়ি", "মা", "বাবা",
        "সাকিন", "মুরাদ", "বাংলা", "বাংলাদেশ", "ঢাকা", "ওষুধ",
        "ফার্মেসি", "ছয়গাঁও", "আসবো", "যাবো", "করবো", "খাবো",
        "ঘুম", "সকাল", "রাত", "দুপুর", "বন্ধু", "পরিবার", "সুখী",
        "সুস্থ", "আল্লাহ", "ইনশাআল্লাহ", "ঠিক", "আছে", "নেই", "কী",
        "কেন", "কোথায়", "কখন", "কিভাবে", "অনেক", "একটু", "আরও",
        "নতুন", "পুরনো", "বড়", "ছোট"
    )

    private val englishWords = listOf(
        "hello", "thanks", "thank", "you", "good", "morning",
        "please", "ok", "okay", "yes", "no", "today", "tomorrow",
        "shop", "money", "work", "home", "family", "love", "happy",
        "night", "welcome", "sorry", "how", "are", "doing", "well",
        "fine", "great", "nice", "see", "later", "bye", "take",
        "care", "am", "is", "the", "and", "for", "with", "this",
        "that", "have", "will", "can", "from", "about", "what",
        "when", "where", "why", "much", "more", "new", "time",
        "day", "life",
        // v2.7.12 (৫) — fuzzy সংশোধনের জন্য সাধারণ শব্দের
        // তালিকা বড় করা হলো ("best", "school"-সহ)।
        "best", "school", "teacher", "student", "book", "read",
        "write", "speak", "listen", "watch", "play", "game",
        "food", "water", "rice", "tea", "coffee", "market",
        "price", "buy", "sell", "give", "get", "go", "come",
        "know", "think", "want", "need", "like", "help",
        "call", "phone", "message", "chat", "friend",
        "brother", "sister", "mother", "father", "child",
        "people", "person", "man", "woman", "boy", "girl",
        "name", "place", "thing", "way", "world", "country",
        "city", "village", "house", "room", "door", "table",
        "chair", "road", "car", "bus", "train", "ticket",
        "travel", "visit", "meet", "talk", "tell", "ask",
        "answer", "question", "problem", "idea", "plan",
        "start", "end", "open", "close", "yesterday", "week",
        "month", "year", "hour", "minute", "second", "early",
        "late", "fast", "slow", "easy", "hard", "big", "small",
        "long", "short", "high", "low", "hot", "cold", "warm",
        "cool", "rain", "sun", "moon", "star", "sky", "sea",
        "river", "tree", "flower", "bird", "dog", "cat",
        "fish", "milk", "bread", "fruit", "sugar", "salt",
        "health", "doctor", "medicine", "hospital", "pain",
        "fever", "cough", "sleep", "dream", "wake", "eat",
        "drink", "cook", "wash", "clean", "dirty", "wear",
        "dress", "shirt", "shoe", "hat", "bag", "key", "lock",
        "light", "dark", "color", "red", "blue", "green",
        "black", "white", "yellow", "sad", "angry", "tired",
        "busy", "free", "ready", "sure", "right", "wrong",
        "true", "false", "first", "last", "next", "other",
        "same", "different", "every", "each", "all", "some",
        "any", "many", "few", "little", "most", "less",
        "very", "just", "only", "also", "still", "again",
        "once", "twice", "never", "always", "often",
        "sometimes", "usually", "maybe", "perhaps", "goodbye",
        "afternoon", "evening", "weekend", "holiday",
        "birthday", "wedding", "party", "music", "song",
        "dance", "movie", "film", "photo", "picture",
        "video", "news", "story", "letter", "email",
        "number", "bank", "card", "bill", "pay", "cost",
        "cheap", "rich", "poor", "job", "business", "office",
        "company", "customer", "service", "product", "order",
        "deliver", "send", "receive", "bring", "carry",
        "hold", "keep", "leave", "stay", "live", "die",
        "born", "grow", "change", "learn", "teach", "study",
        "class", "lesson", "exam", "pass", "fail", "win",
        "lose", "try", "hope", "wish", "hate", "enjoy",
        "smile", "laugh", "cry", "shout", "quiet", "loud",
        "sound", "voice", "word", "language", "english",
        "bangla", "bengali", "india"
    )

    /**
     * Levenshtein দূরত্ব; maxDist-এর বেশি হলে null (সারির
     * সর্বনিম্ন মান maxDist ছাড়ালেই তাড়াতাড়ি থেমে যায় —
     * প্রতিটা কি-স্ট্রোকে চলে বলে সস্তা রাখা জরুরি)।
     */
    private fun editDistance(a: String, b: String, maxDist: Int): Int? {
        val n = a.length
        val m = b.length
        if (kotlin.math.abs(n - m) > maxDist) return null
        var prev = IntArray(m + 1) { it }
        var curr = IntArray(m + 1)
        for (i in 1..n) {
            curr[0] = i
            var rowMin = curr[0]
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
                if (curr[j] < rowMin) rowMin = curr[j]
            }
            if (rowMin > maxDist) return null
            val tmp = prev
            prev = curr
            curr = tmp
        }
        val d = prev[m]
        return if (d <= maxDist) d else null
    }

    private fun commonPrefixLength(a: String, b: String): Int {
        var i = 0
        while (i < a.length && i < b.length && a[i] == b[i]) i++
        return i
    }

    /** টাইপ করা শব্দের প্রথম অক্ষর ক্যাপিটাল হলে সাজেশনের প্রথম অক্ষরও ক্যাপিটাল (Gboard-ধাঁচে: "Besy" → "Best")। */
    private fun matchCase(suggestion: String, typed: String): String {
        if (typed.isEmpty() || suggestion.isEmpty()) return suggestion
        return if (typed[0].isUpperCase()) suggestion.replaceFirstChar { it.uppercaseChar() } else suggestion
    }

    /** পাশাপাশি দুই অক্ষর উল্টে গেলে (যেমন "wrod" → "word") — একটা ভুল হিসেবে ধরা হয়। */
    private fun isAdjacentTransposition(typed: String, cand: String): Boolean {
        if (typed.length != cand.length) return false
        for (i in 0 until typed.length - 1) {
            val swapped = typed.substring(0, i) + typed[i + 1] + typed[i] + typed.substring(i + 2)
            if (swapped == cand) return true
        }
        return false
    }

    fun suggest(word: String, bangla: Boolean): List<String> {
        if (word.isEmpty()) return emptyList()
        val pool = if (bangla) banglaWords else englishWords
        val lower = word.lowercase()
        // ১. prefix-মিল (এখন case-insensitive — বাক্যের শুরুতে
        // ক্যাপিটাল লিখলেও মিলবে: "Bes" → "best")।
        val prefix = pool.filter { it.lowercase().startsWith(lower) && it.lowercase() != lower }
        // ২. fuzzy — prefix-মিল ৩টার কম হলেই খুঁজবে (নইলে
        // প্রতিটা কি-স্ট্রোকে পুরো তালিকা স্ক্যানের খরচ বাড়ত)।
        // টাইপ করা শব্দ ৩ অক্ষরের কম হলে fuzzy নয় (খুব নয়েজি)।
        // প্রথম অক্ষর মিলতেই হবে (নইলে ভুল সাজেশন আসে)।
        // টাইপ করা শব্দটাই ঠিক শব্দ হলে fuzzy নয় (নইলে
        // "hello" লিখলেও "help" দেখাত); prefix-কমপ্লিশন
        // ("good" → "goodbye") তখনও থাকে।
        val exactWord = pool.any { it.lowercase() == lower }
        val fuzzy = if (prefix.size < 3 && lower.length >= 3 && !exactWord) {
            val maxDist = if (lower.length <= 4) 1 else 2
            pool.asSequence()
                .filter { it.lowercase() != lower && !prefix.contains(it) }
                .filter { it.isNotEmpty() && it[0].lowercaseChar() == lower[0] }
                .mapNotNull { cand ->
                    val candLower = cand.lowercase()
                    // (ক) পুরো শব্দের দূরত্ব: "Besy" → "Best" (১);
                    // পাশাপাশি দুই অক্ষর উল্টানোও ১ ধরা হয়
                    // ("wrod" → "word")।
                    // (খ) prefix-দূরত্ব: টাইপ করা শব্দের সমান
                    // লম্বা prefix-এর সাথে ১ ভুল — "scs" →
                    // "school" ("sch"-এর সাথে দূরত্ব ১)।
                    val full = editDistance(lower, candLower, maxDist)
                    val transposed = if (full == null && isAdjacentTransposition(lower, candLower)) 1 else null
                    val fullD = listOfNotNull(full, transposed).minOrNull()
                    val pre = if (candLower.length > lower.length) {
                        editDistance(lower, candLower.take(lower.length), 1)
                    } else {
                        null
                    }
                    val d = listOfNotNull(fullD, pre).minOrNull() ?: return@mapNotNull null
                    // kind ০ = পুরো শব্দের মিল, ১ = শুধু prefix-মিল
                    // (একই দূরত্বে পুরো শব্দের মিল আগে আসে)।
                    val kind = if (fullD != null && fullD <= (pre ?: Int.MAX_VALUE)) 0 else 1
                    Triple(cand, d, kind)
                }
                .sortedWith(
                    compareBy(
                        { it.second },
                        { it.third },
                        { -commonPrefixLength(lower, it.first.lowercase()) }
                    )
                )
                .map { it.first }
                .take(3 - prefix.size)
                .toList()
        } else {
            emptyList()
        }
        return (prefix + fuzzy).take(3).map { matchCase(it, word) }
    }
}
