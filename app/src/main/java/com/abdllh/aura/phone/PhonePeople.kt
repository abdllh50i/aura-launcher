package com.abdllh.aura.phone

import java.text.CollationKey
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/** A name and one number of theirs: somebody with two numbers is there twice. */
internal class Person(@JvmField val name: String, @JvmField val number: String) {
    /** The number as it is dialled at home: what typed digits are looked for in. */
    @JvmField val home: String = PhoneDigits.home(PhoneDigits.clean(number))
    @JvmField val tail: String = PhoneDigits.tail(number)
}

/** One entry of the phone's call log. It has no time: the car's Bluetooth service is not told one. */
internal class LogCall(@JvmField val type: Int, @JvmField val name: String, @JvmField val number: String) {
    companion object {
        const val RECEIVED = 0
        const val DIALLED = 1
        const val MISSED = 2
    }
}

/** A line of a call list: [times] calls of one number, one after the other. [name] is "" for a number nobody is known by. */
internal class CallLine(@JvmField val name: String, @JvmField val number: String, @JvmField val times: Int)

/**
 * The people of the phone in the order a phone has them, with the letters of the index and what the digits on the keypad leave. No Android in it (PhonePeopleTest).
 */
internal class People private constructor(
    @JvmField val all: List<Person>,
    /** The letters there are names under, in the list's order, and the place each begins at. */
    @JvmField val letters: String,
    @JvmField val starts: IntArray
) {
    private val byTail = HashMap<String, Person>(all.size * 2).apply { for (p in all) if (p.tail.isNotEmpty() && !containsKey(p.tail)) put(p.tail, p) }

    /** Whose number this is, however it is written. */
    fun who(number: String): Person? = byTail[PhoneDigits.tail(number)]

    /** Those whose number has [typed] in it: first the numbers that begin with it, each part in the list's order. */
    fun narrow(typed: String): List<Person> {
        if (typed.isEmpty()) return all
        val first = ArrayList<Person>()
        val then = ArrayList<Person>()
        for (p in all) if (PhoneDigits.has(p.home, typed)) (if (PhoneDigits.starts(p.home, typed)) first else then).add(p)
        first.addAll(then)
        return first
    }

    /** A call list as it is shown: calls that follow each other from one number are one line. A name of ours is better than the log's, which is from the day of the call. */
    fun lines(calls: List<LogCall>): List<CallLine> {
        val out = ArrayList<CallLine>()
        var i = 0
        while (i < calls.size) {
            val c = calls[i]
            val tail = PhoneDigits.tail(c.number)
            var n = i + 1
            while (n < calls.size && PhoneDigits.tail(calls[n].number) == tail) n++
            out.add(CallLine(nameOf(c), c.number, n - i))
            i = n
        }
        return out
    }

    /** The people called and calling most, at most [n], counted over every list there is; of two as often, the one heard of later. */
    fun most(lists: List<List<LogCall>>, n: Int = MOST): List<Person> {
        class Seen(val person: Person, var times: Int, var place: Int)
        val seen = LinkedHashMap<String, Seen>()
        for (l in lists) for ((i, c) in l.withIndex()) {
            val tail = PhoneDigits.tail(c.number)
            if (tail.isEmpty()) continue
            val s = seen[tail]
            if (s != null) { s.times++; s.place = minOf(s.place, i); continue }
            val name = nameOf(c)
            if (name.isNotEmpty()) seen[tail] = Seen(who(c.number) ?: Person(name, c.number), 1, i)
        }
        return seen.values.sortedWith(compareByDescending<Seen> { it.times }.thenBy { it.place }).take(n).map { it.person }
    }

    private fun nameOf(c: LogCall): String = nameOf(c.name, c.number)

    /** The name of [number]: ours, else the one it was [told] with. "" for one with no name: the service puts the number, or a word for it, in its place. */
    fun nameOf(told: String, number: String): String {
        who(number)?.let { if (it.name.isNotEmpty()) return it.name }
        val name = told.trim()
        return if (name.any { it.isLetter() } && PhoneDigits.clean(name).length < 7) name else ""
    }

    companion object {
        const val MOST = 5
        val NONE = People(emptyList(), "", IntArray(0))

        /** [arabic]: the UI's language, whose letters come first. Not on the main thread: a phone has a thousand names. */
        fun of(rows: List<Pair<String, String>>, arabic: Boolean): People {
            val collator = Collator.getInstance(if (arabic) Locale("ar") else Locale.ENGLISH)
            class Row(val person: Person, val letter: Char, val rank: Int, val key: CollationKey)
            val once = HashSet<String>()
            val sorted = ArrayList<Row>(rows.size)
            for ((name, number) in rows) {
                val clean = PhoneDigits.clean(number)
                if (clean.isEmpty()) continue
                val shown = Names.tidy(name)
                val p = Person(shown, clean)
                if (!once.add(p.tail + "|" + Names.sortText(shown))) continue
                val letter = Names.letter(shown)
                sorted.add(Row(p, letter, Names.rank(letter, arabic), collator.getCollationKey(Names.sortText(shown).ifEmpty { clean })))
            }
            sorted.sortWith(Comparator { a, b ->
                if (a.rank != b.rank) a.rank - b.rank
                else {
                    val k = a.key.compareTo(b.key)
                    if (k != 0) k else a.person.number.compareTo(b.person.number)
                }
            })
            val letters = StringBuilder()
            val starts = ArrayList<Int>()
            for ((i, r) in sorted.withIndex()) if (letters.isEmpty() || letters[letters.length - 1] != r.letter) {
                letters.append(r.letter)
                starts.add(i)
            }
            return People(sorted.map { it.person }, letters.toString(), starts.toIntArray())
        }
    }
}

/** What a name is filed under, called by, and shown as in a circle. */
internal object Names {
    /** The index's Arabic letters: every form of alef is one letter, and so on. */
    const val ARABIC = "ابتثجحخدذرزسشصضطظعغفقكلمنهوي"
    const val OTHER = '#'

    /** Without what a name has in it that is not seen: direction marks, and spaces around it. */
    fun tidy(name: String): String {
        val b = StringBuilder(name.length)
        for (ch in name) if (Character.getType(ch) != Character.FORMAT.toInt() || ch == JOINER) b.append(ch)
        return b.toString().trim()
    }

    /** The letter of the index a name is under. A heart or a dot in front of it does not count; a digit does, and is [OTHER]. */
    fun letter(name: String): Char {
        val c = firstLetter(name) ?: return OTHER
        if (!Character.isLetter(c)) return OTHER
        if (c > 0xFFFF) return OTHER
        val a = fold(c.toChar())
        if (a in ARABIC) return a
        val latin = Normalizer.normalize(c.toChar().toString(), Normalizer.Form.NFD)[0].uppercaseChar()
        return if (latin in 'A'..'Z') latin else LATIN_MORE[latin] ?: OTHER
    }

    /**
     * What stands in the circle: the first letter of what is the name in it, so that not half of a book is an alef: ف for أبو فهد, س for د. سامي, ب for البيت. "" when there is no letter.
     */
    fun initial(name: String): String {
        val words = name.split(' ').filter { w -> w.any { it.isLetterOrDigit() } }
        var word = words.firstOrNull { stands(it) } ?: words.firstOrNull() ?: return ""
        if (word.length > 4 && word.startsWith("ال")) word = word.substring(2)
        val c = firstLetter(word) ?: return ""
        return if (Character.isLetter(c)) String(Character.toChars(Character.toUpperCase(c))) else ""
    }

    private fun firstLetter(name: String): Int? {
        var i = 0
        while (i < name.length) {
            val c = name.codePointAt(i)
            if (Character.isLetterOrDigit(c)) return c
            i += Character.charCount(c)
        }
        return null
    }

    /** Where the letter stands among all letters: the UI's own alphabet, the other one, and what is neither. */
    fun rank(letter: Char, arabic: Boolean): Int {
        val a = ARABIC.indexOf(letter)
        return when {
            a >= 0 -> a + if (arabic) 0 else 100
            letter in 'A'..'Z' -> (letter - 'A') + if (arabic) 100 else 0
            else -> 1000
        }
    }

    /** The name as it is sorted: from its first letter on, and one form of the letters that are written two ways. */
    fun sortText(name: String): String {
        val b = StringBuilder(name.length)
        var on = false
        for (ch in name) {
            if (!on && !Character.isLetterOrDigit(ch) && !Character.isSurrogate(ch)) continue
            on = true
            val t = Character.getType(ch)
            if (ch == 'ـ' || t == Character.NON_SPACING_MARK.toInt()) continue
            b.append(fold(ch))
        }
        return b.toString().trim()
    }

    /**
     * The name in the room under a circle: its first word, and the second one too after a word that is not a name by itself (أبو فهد, أم عبدالله, عبد الرحمن).
     */
    fun short(name: String): String {
        val words = name.split(' ').filter { it.isNotEmpty() }
        if (words.size < 2) return name
        var n = 1
        while (n < words.size - 1 && !stands(words[n - 1])) n++
        return words.take(if (stands(words[n - 1])) n else n + 1).joinToString(" ")
    }

    private fun stands(word: String): Boolean = word.trimEnd('.', '/', '،').map { fold(it) }.joinToString("").lowercase(Locale.ROOT) !in PARTS

    /** A colour of [n] that is always the same one for a name. */
    fun colour(name: String, n: Int): Int {
        val h = sortText(name).lowercase(Locale.ROOT).hashCode()
        return ((h xor (h ushr 13)) and 0x7FFFFFFF) % n
    }

    private fun fold(c: Char): Char = FOLD[c] ?: c

    private const val JOINER = '\u200D'

    // (the last ones are Persian's and Urdu's, under the Arabic letter they are drawn from)
    private val FOLD = mapOf(
        'أ' to 'ا', 'إ' to 'ا', 'آ' to 'ا', 'ٱ' to 'ا', 'ء' to 'ا', 'ؤ' to 'و', 'ئ' to 'ي', 'ى' to 'ي', 'ة' to 'ه',
        'پ' to 'ب', 'چ' to 'ج', 'ژ' to 'ز', 'ڤ' to 'ف', 'گ' to 'ك', 'ک' to 'ك', 'ی' to 'ي', 'ے' to 'ي', 'ہ' to 'ه', 'ھ' to 'ه', 'ٹ' to 'ت', 'ڈ' to 'د', 'ڑ' to 'ر', 'ں' to 'ن'
    )
    private val LATIN_MORE = mapOf('Ø' to 'O', 'Æ' to 'A', 'Œ' to 'O', 'Ł' to 'L', 'Đ' to 'D', 'Þ' to 'T', 'ß' to 'S')

    // (as [fold] leaves them)
    private val PARTS = setOf(
        "ابو", "ام", "ابن", "بن", "بنت", "عبد", "ال", "اخ", "اخت", "اخوي", "اختي", "خال", "خالي", "خالتي", "عم", "عمي", "عمتي", "دكتور", "الدكتور", "الدكتوره", "د", "م", "ا", "الشيخ", "شيخ", "استاذ", "الاستاذ", "المهندس", "مهندس",
        "abu", "um", "umm", "bin", "bint", "ibn", "al", "el", "abdul", "abd", "dr", "mr", "mrs", "ms", "eng", "the"
    )
}
