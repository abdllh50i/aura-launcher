package com.abdllh.aura.phone

/**
 * Phone numbers as text: what two ways of writing one number share, how one is shown, and where the digits typed on the keypad stand in it. No Android in it (PhoneDigitsTest).
 *
 * A Saudi number is shown the way it is dialled at home, 055 123 4567, also where the phone keeps it as +966 55 123 4567: one shape down the whole list, and what is typed is what is seen. What is
 * dialled is the number as the phone has it.
 */
internal object PhoneDigits {
    /** What can be dialled: digits (Arabic ones made Western), `*`, `#`, and a `+` in front. */
    fun clean(raw: String): String {
        val out = StringBuilder(raw.length)
        for (ch in raw) {
            val d = Character.digit(ch, 10)
            when {
                d >= 0 -> out.append('0' + d)
                ch == '*' || ch == '#' -> out.append(ch)
                ch == '+' && out.isEmpty() -> out.append(ch)
            }
        }
        return out.toString()
    }

    /** What stays the same however a number is written, with the country in front or without: its last nine digits. A short one is all of itself. */
    fun tail(raw: String): String {
        val d = clean(raw).filter { it in '0'..'9' }
        return if (d.length >= 9) d.substring(d.length - 9) else clean(raw)
    }

    /**
     * As it is dialled inside the country, of a [clean] number: +966 55, 00966 55 and 966 55 are 055. Any other stays as it is. [typing]: the beginning of a number, which has no length to go by yet.
     */
    fun home(clean: String, typing: Boolean = false): String {
        val rest = when {
            clean.startsWith("+966") -> clean.substring(4)
            clean.startsWith("00966") -> clean.substring(5)
            clean.startsWith("966") && clean.length == 12 -> clean.substring(3)
            else -> return clean
        }
        return when {
            rest.isEmpty() -> clean
            // (saved with the 0 left in, which no network takes but a reader does)
            rest[0] == '0' -> rest
            (rest[0] == '5' || rest[0] == '1') && (typing || rest.length == 9) -> "0$rest"
            // (these two have no 0 at home either)
            rest.startsWith("9200") || rest.startsWith("800") -> rest
            else -> clean
        }
    }

    /** With the country in front and no sign, for who types it that way; "" where there is no such form. */
    private fun abroad(home: String): String = when {
        home.startsWith("+") -> home.substring(1)
        home.length == 10 && (home.startsWith("05") || home.startsWith("01")) -> "966" + home.substring(1)
        else -> ""
    }

    /** Whether the number whose [home] form this is has the [typed] digits in it, however the two are written. */
    fun has(home: String, typed: String): Boolean {
        if (typed.isEmpty() || home.contains(typed) || home.contains(home(typed, true))) return true
        val bare = typed.removePrefix("+").removePrefix("00")
        return if (bare.isEmpty()) abroad(home).isNotEmpty() else abroad(home).contains(bare)
    }

    /** ... and at its front, which is what is meant more often than not. */
    fun starts(home: String, typed: String): Boolean {
        if (home.startsWith(typed) || home.startsWith(home(typed, true))) return true
        val bare = typed.removePrefix("+").removePrefix("00")
        return bare.length >= 2 && abroad(home).startsWith(bare)
    }

    /**
     * A number in groups, as it is read out: 055 123 4567, 9200 12345. [foreign] may know how other countries group theirs (Android does); without it such a number stays in one piece.
     */
    fun show(raw: String, foreign: (String) -> String? = { null }): String {
        val n = home(clean(raw))
        return if (n.startsWith("+")) foreign(n)?.takeIf { clean(it) == n } ?: n else typed(n)
    }

    /** What has been typed so far, in the same groups, and left as it was typed: +966 is not turned into a 0 under the finger. */
    fun typed(n: String): String {
        val groups = when {
            n.startsWith("+966") -> ABROAD
            n.startsWith("00966") -> ABROAD_00
            n.startsWith("05") || n.startsWith("01") -> HOME
            n.startsWith("9200") -> SERVICE
            n.startsWith("800") && n.length > 5 -> HOME
            else -> return n
        }
        if (n.length > groups.sum()) return n // (not such a number after all)
        val out = StringBuilder(n.length + 3)
        var at = 0
        for (g in groups) {
            if (at >= n.length) break
            if (at > 0) out.append(' ')
            val to = minOf(n.length, at + g)
            out.append(n, at, to)
            at = to
        }
        return out.toString()
    }

    /** Where the [typed] digits stand in a [shown] number, the spaces between them included; null where they do not show (they are in its long form only). */
    fun mark(shown: String, typed: String): IntRange? {
        if (typed.isEmpty()) return null
        val places = shown.indices.filter { shown[it] != ' ' && shown[it] != '-' && shown[it] != '(' && shown[it] != ')' }
        val flat = String(CharArray(places.size) { shown[places[it]] })
        var from = flat.indexOf(typed)
        var len = typed.length
        if (from < 0) {
            val h = home(typed, true)
            from = flat.indexOf(h)
            len = h.length
        }
        return if (from < 0) null else places[from]..places[from + len - 1]
    }

    private val HOME = intArrayOf(3, 3, 4)
    private val SERVICE = intArrayOf(4, 5)
    private val ABROAD = intArrayOf(4, 2, 3, 4)
    private val ABROAD_00 = intArrayOf(5, 2, 3, 4)
}
