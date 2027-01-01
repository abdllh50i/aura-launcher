package com.abdllh.aura.voice

import com.abdllh.aura.phone.People
import com.abdllh.aura.phone.Person
import com.abdllh.aura.util.TextMatch

/** Whom "اتصل على …" means, out of the phone's names: one of them, a few to choose from, or nobody. No Android in it (CalleeTest). */
internal object Callee {
    /** What one person is called in several ways: "أبوي" is filed under "الوالد" by many. */
    private val SAME = listOf(
        setOf("ابوي", "ابويا", "ابي", "الوالد", "والدي", "بابا", "يبه", "dad", "father", "baba"),
        setOf("امي", "ماما", "الوالده", "والدتي", "يمه", "mom", "mum", "mother", "mama"),
        setOf("زوجتي", "المدام", "مرتي", "حرمتي", "wife")
    )

    /** In the order they fit, each name once with its first number; only those that fit as well as the best. Empty: nobody. A number that was said is somebody too. */
    fun find(said: String, people: People): List<Person> {
        val q = Command.normalize(said)
        val digits = q.filter { it.isDigit() }
        if (digits.length >= 3 && q.none { it.isLetter() }) return listOf(Person("", digits))
        val asked = listOfNotNull(q, q.takeIf { it.startsWith("ب") && it.length > 3 }?.drop(1)) + SAME.filter { q in it }.flatten()
        val best = HashMap<String, Pair<Int, Person>>()
        for (p in people.all) {
            if (p.name.isEmpty()) continue
            val n = Command.normalize(p.name)
            val fit = asked.withIndex().maxOf { (i, a) -> fits(a, n).let { if (it == 0) 0 else it - if (i == 0) 0 else 1 } }
            if (fit > 0 && best[n].let { it == null || it.first < fit }) best[n] = fit to p
        }
        val top = best.values.maxOfOrNull { it.first } ?: return emptyList()
        return best.values.filter { it.first >= top - 1 }.sortedWith(compareByDescending<Pair<Int, Person>> { it.first }.thenBy { it.second.name.length }).map { it.second }
    }

    /** 0: not at all. The whole name; its first words; its words in any place; the same name in the other alphabet. */
    private fun fits(a: String, n: String): Int {
        if (a == n) return 100
        val x = a.split(' ')
        val y = n.split(' ').filter { it.any { c -> c.isLetterOrDigit() } }
        if (y.isEmpty()) return 0
        if (x == y) return 100
        if (x.size <= y.size && x.indices.all { same(x[it], y[it]) }) return 80
        if (x.size <= y.size && x.all { w -> y.any { same(w, it) } }) return 60
        val latin = { s: String -> s.any { it in 'a'..'z' } }
        if (latin(a) != latin(n) && x.size <= y.size && x.all { w -> y.any { TextMatch.score(w, it) >= 0.88 } }) return if (x.size == y.size) 50 else 40
        return 0
    }

    /** "احمد" and "لاحمد", "عبدالله" and "عبد الله" are for the caller to say right; the article is not. */
    private fun same(a: String, b: String) = a == b || a.removePrefix("ال") == b.removePrefix("ال") && a.length > 3 && b.length > 3
}
