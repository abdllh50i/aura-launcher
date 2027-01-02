package com.abdllh.aura.voice

import com.abdllh.aura.R

/**
 * What the assistant is called: one of two, chosen in Settings, until the owner has tried both in the car and one stays. Long names, and hardly anything that people say in a car comes near them, which is what
 * the ear needs (docs/DEV.md, the assistant: twenty-seven names were measured). The system keeps its own name.
 */
enum class CallName(
    /** In the settings and in the report. */
    val key: String,
    /** As the app shows it. */
    val label: Int,
    /** The ear's number for it ([EarRules.said]). */
    internal val out: Int,
    /** How sure of it the ear must be, before the sigmoid: strict, normal, relaxed. Measured on voices the network never heard (docs/DEV.md). */
    internal val limits: FloatArray,
    /** What a recogniser writes when it is said, after [Command.normalize]: in Arabic it is no everyday word, and each of them spells it its own way. */
    private val written: Regex
) {
    SINDIBAD("sindibad", R.string.name_sindibad, 0, floatArrayOf(2.6f, 1.5f, .9f), Regex("(ال)?[سص][اي]?ن([دتط][اي]?)?ب[اي]?[دتط]|si[nm]?d?i?bad")),
    GRENDIZER("grendizer", R.string.name_grendizer, 1, floatArrayOf(2.4f, 1.5f, .6f), Regex("(ال)?[غجقكگڨخف]ر[ايو]?(ن?[دت][ايه]{0,3}[زسذ][اي]?ر|ن[دت]اي[زسذ])|gr[aei]+n?d[aeiy]+[sz]er"));

    internal fun wrote(word: String): Boolean = written.matches(word)

    companion object {
        /** Is that one of the names, as a recogniser has written it? */
        fun isOne(word: String): Boolean = values().any { it.wrote(word) }

        /** How many of [words]' first ones only call it: a name, in one word or in two ("سند باد"), once or again, each perhaps after "يا". Words as [Command.normalize] leaves them. */
        fun lead(words: List<String>): Int {
            var i = 0
            var end = 0
            while (i < words.size) {
                when {
                    words[i] == "يا" -> i++
                    isOne(words[i]) -> { i++; end = i }
                    i + 1 < words.size && words[i].length > 2 && words[i + 1].length > 2 && isOne(words[i] + words[i + 1]) -> { i += 2; end = i }
                    else -> return end
                }
            }
            return end
        }

        /** [words] without his calling it, before the request or after it ("برد يا سندباد"); a name that is what he asks for stays ("شغل اغنية سندباد"). All of them when there is nothing else. */
        fun uncalled(words: List<String>): List<String> {
            val w = words.drop(lead(words))
            return (if (w.size > 2 && w[w.size - 2] == "يا" && isOne(w.last())) w.dropLast(2) else w).ifEmpty { words }
        }

        /**
         * Is one of them in [words], or something a recogniser may have made of one? For saying that nobody called, and for nothing else: what recognisers mix up counts as the same letter, vowels do not
         * count, and one letter may be wrong or missing.
         */
        fun near(words: List<String>): Boolean {
            if (words.any { isOne(it) }) return true
            for (i in words.indices) {
                val b = StringBuilder()
                for (j in i until minOf(i + 3, words.size)) {
                    for (ch in words[j]) bone(ch)?.let { b.append(it) }
                    if (BONES.any { off(b, it) <= 1 }) return true
                }
            }
            return false
        }

        private val BONES = listOf("sndbd", "grndsr")

        private fun bone(ch: Char): Char? = when (ch) {
            'س', 'ص', 'ث', 'ش', 'ز', 'ذ', 'ظ', 's', 'z', 'c' -> 's'
            'ن', 'م', 'n', 'm' -> 'n'
            'د', 'ت', 'ط', 'ض', 'd', 't' -> 'd'
            'ب', 'پ', 'ف', 'b', 'p', 'f', 'v' -> 'b'
            'غ', 'ع', 'خ', 'ح', 'ج', 'ق', 'ك', 'گ', 'ڨ', 'g', 'j', 'k', 'q' -> 'g'
            'ر', 'r' -> 'r'
            'ل', 'l' -> 'l'
            else -> null
        }

        /** Letters to change, add or take away to make [b] of [a]; 9: far too many. */
        private fun off(a: CharSequence, b: String): Int {
            if (a.length !in b.length - 1..b.length + 1) return 9
            var row = IntArray(b.length + 1) { it }
            for (i in 1..a.length) {
                val next = IntArray(b.length + 1)
                next[0] = i
                for (j in 1..b.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                row = next
            }
            return row[b.length]
        }

        fun of(key: String?): CallName = values().firstOrNull { it.key == key } ?: SINDIBAD
    }
}
