package com.murad.nexakeyboard

/**
 * One key on a layout.
 *
 * label/output = what the key shows and types normally.
 * shiftLabel/shiftOutput = what Shift gives.
 * isConsonant = the normal output is a Bengali consonant.
 * isPreBase = the output is ি / ে / ৈ, a sign that is stored before
 * its consonant in Unicode order. The service holds it and commits
 * it after the consonant, because Unicode stores the consonant first.
 */
data class KeyDef(
    val label: String,
    val output: String,
    val shiftLabel: String? = null,
    val shiftOutput: String? = null,
    val isConsonant: Boolean = false,
    val shiftIsConsonant: Boolean = false,
    val isPreBase: Boolean = false,
    val shiftIsPreBase: Boolean = false,
    /** Small secondary symbol, Gboard's long-press alternate
     *  (e.g. q -> 1, ক -> া). v2.5.18 — কি-র উপরে আর দেখায় না
     *  (হাইড); long-press-এ পপআপে বড় করে দেখায়, সিলেক্ট করলে
     *  টাইপ হয়. Tapping the key types the main letter. */
    val alt: String? = null
)

private fun c(label: String, out: String, shiftOut: String) =
    KeyDef(label, out, shiftOut, shiftOut, isConsonant = true, shiftIsConsonant = true)

private fun s(
    label: String,
    out: String,
    shiftOut: String,
    preBase: Boolean = false,
    shiftPreBase: Boolean = false
) = KeyDef(label, out, shiftOut, shiftOut, isPreBase = preBase, shiftIsPreBase = shiftPreBase)

object EnglishLayout {
    val numberRow = listOf(
        s("1", "1", "!"),
        s("2", "2", "@"),
        s("3", "3", "#"),
        s("4", "4", "$"),
        s("5", "5", "%"),
        s("6", "6", "^"),
        s("7", "7", "&"),
        s("8", "8", "*"),
        s("9", "9", "("),
        s("0", "0", ")")
    )

    // Gboard-like long-press alternates (v2.5.18 — hidden on the key, shown in the long-press popup).
    // v2.7.18 (৯) — A–Z সারির হিডেন চিহ্ন কোড থেকে
    // একদম মুছে ফেলা হলো (শুধু হাইড নয় — সুইচ অন
    // করলেও আর ফিরবে না)। শুধু Q–P-র ছোট সংখ্যা
    // (ল্যাটিন ১–০) রইল। মোছা চিহ্নগুলো ডট long-press
    // পপআপ আর চিহ্নের পেজে পাওয়া যায়।
    private val alts = mapOf(
        'q' to "1", 'w' to "2", 'e' to "3", 'r' to "4", 't' to "5",
        'y' to "6", 'u' to "7", 'i' to "8", 'o' to "9", 'p' to "0"
    )

    private fun letter(ch: String) =
        KeyDef(ch, ch, ch.uppercase(), ch.uppercase(), alt = alts[ch[0]])

    val row1 = "qwertyuiop".map { letter(it.toString()) }
    val row2 = "asdfghjkl".map { letter(it.toString()) }
    val row3 = "zxcvbnm".map { letter(it.toString()) }
}

/**
 * Direct Bengali layout, exactly like Gboard's Bengali keyboard
 * (Murad's reference screenshot): the alphabet in order. Tapping a
 * key types that Bengali letter directly. `alt` is the small
 * secondary symbol in the key corner (long-press types it).
 *
 * Shift layer: vowel signs + hasanta/conjuncts + numerals + punctuation.
 *   Shift row 1: া ি ী ু ূ ৃ ে ৈ ো ৌ  (vowel signs)
 *   Shift row 2: ্ র্ ্য ্র ্‌ল ঁ ং ঃ ৎ ।
 *   Shift row 3: ক্ষ জ্ঞ ত্র শ্র দ্র দ্ধ ন্ত স্ত ন্দ ঙ্ক (common conjuncts)
 *   Shift row 4: ১ ২ ৩ ৪ ৫ ৬ ৭ ৮ ৯ ০  (numerals)
 *   Shift row 5: ? ! , . - ৳ % ( )  (punctuation)
 */
object GboardBanglaLayout {
    // Direct key: label = output = the Bengali character itself.
    private fun b(ch: String, alt: String? = null, consonant: Boolean = false) =
        KeyDef(ch, ch, alt = alt, isConsonant = consonant)

    // Vowel sign key: ি / ে / ৈ are pre-base (see service logic).
    private fun sign(ch: String, preBase: Boolean = false) =
        KeyDef(ch, ch, isPreBase = preBase)

    // Bangla number row (was shared from the deleted Bijoy layout):
    // Bengali digits, Shift gives punctuation.
    val numberRow = listOf(
        s("১", "১", "!"),
        s("২", "২", "@"),
        s("৩", "৩", "#"),
        s("৪", "৪", "$"),
        s("৫", "৫", "%"),
        s("৬", "৬", "^"),
        s("৭", "৭", "ঁ"),
        s("৮", "৮", "*"),
        s("৯", "৯", "("),
        s("০", "০", ")")
    )

    val row1 = listOf(
        b("অ", "া"), b("আ", "া"), b("ই", "ি"), b("ঈ", "ী"), b("উ", "ু"),
        b("ঊ", "ূ"), b("এ", "ে"), b("ঐ", "ৈ"), b("ও", "ো"), b("ঔ", "ৌ")
    )

    val row2 = listOf(
        b("ক", "া", true), b("খ", "ি", true), b("গ", "ু", true),
        b("ঘ", "ূ", true), b("ঙ", "ং", true), b("চ", "ে", true),
        b("ছ", "ৈ", true), b("জ", "্", true), b("ঝ", "ঁ", true),
        b("ঞ", "্ঞ", true)
    )

    val row3 = listOf(
        b("ট", "া", true), b("ঠ", "ি", true), b("ড", "ু", true),
        b("ঢ", "ূ", true), b("ণ", "ণ", true), b("ত", "ে", true),
        b("থ", "ৈ", true), b("দ", "ো", true), b("ধ", "ৌ", true),
        b("ন", "ং", true)
    )

    val row4 = listOf(
        b("প", "া", true), b("ফ", "ি", true), b("ব", "ু", true),
        b("ভ", "ূ", true), b("ম", "ে", true), b("য", "ৈ", true),
        b("র", "্র", true), b("ল", "্ল", true), b("শ", "্", true),
        b("ষ", "ঃ", true)
    )

    val row5 = listOf(
        b("স", "া", true), b("হ", "ি", true), b("ড়", "ু", true),
        b("ঢ়", "ূ", true), b("য়", "ে", true), b("ৎ", "ৎ"),
        b("ং", "ং"), b("ক্ষ"), b("ঃ", "ঃ")
    )

    // Shift layer — each key's output is the character itself.
    val shiftRow1 = listOf(
        sign("া"), sign("ি", true), sign("ী"), sign("ু"), sign("ূ"),
        sign("ৃ"), sign("ে", true), sign("ৈ", true), sign("ো"), sign("ৌ")
    )

    val shiftRow2 = listOf(
        sign("্"), sign("র্"), sign("্য"), sign("্র"), sign("্ল"),
        sign("ঁ"), sign("ং"), sign("ঃ"), sign("ৎ"), sign("।")
    )

    val shiftRow3 = listOf(
        b("ক্ষ"), b("জ্ঞ"), b("ত্র"), b("শ্র"), b("দ্র"),
        b("দ্ধ"), b("ন্ত"), b("স্ত"), b("ন্দ"), b("ঙ্ক")
    )

    val shiftRow4 = listOf(
        b("১"), b("২"), b("৩"), b("৪"), b("৫"),
        b("৬"), b("৭"), b("৮"), b("৯"), b("০")
    )

    val shiftRow5 = listOf(
        b("?"), b("!"), b(","), b("."), b("-"),
        b("৳"), b("%"), b("(")
    )
}

object SymbolsLayout {
    private fun sym(ch: String) = KeyDef(ch, ch)

    val row1 = "1234567890".map { sym(it.toString()) }
    val row2 = "@#৳$€%&*-+".map { sym(it.toString()) }
    val row3 = "()!\"':;/?".map { sym(it.toString()) }
    val row4 = listOf(",", "=", "_", "<", ">", "[", "]", "{", "}").map { sym(it) }
}

object EmojiList {
    val emojis = listOf(
        "😀", "😁", "😂", "🤣", "😊", "😍", "😘", "😎",
        "😢", "😭", "😡", "😴", "🤔", "🙏", "👍", "👎",
        "👏", "🙌", "💪", "❤️", "💔", "🔥", "🎉", "🎊",
        "✨", "⭐", "🌙", "☀️", "🌧️", "🍎", "🍌", "🍚",
        "🍵", "☕", "🍗", "🐟", "🚗", "🏏", "⚽", "🏆",
        "📱", "💊", "🏪", "🕌", "🇧🇩", "🌸", "🎵", "📖"
    )
}
