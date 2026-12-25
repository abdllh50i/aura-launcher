package com.abdllh.aura.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.abdllh.aura.phone.LogCall
import com.abdllh.aura.phone.PhoneBook
import com.abdllh.aura.phone.PhoneDigits

/**
 * Debug builds: a phone for the Phone screen with no phone and no car. Names and calls are invented, and go the way the car's service would send them, so what is looked at is the whole of
 * phone/PhoneBook.kt and not only the panel:
 *   am broadcast -n com.abdllh.aura/.debug.PhoneProbe --es state ready
 * ready: the service keeps 140 names, and there are calls. first: it keeps none, they come from the phone one after the other. nothing: the phone does not allow it. none: no phone is linked.
 * empty: names, and no calls. silent: the service says nothing any more. [--ez dials false]: a call given to the phone does not come about. [--ei many 2000]: as many names, all told at once.
 * report: what the Screen check would say of it, into the log.
 */
class PhoneProbe : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val state = i.getStringExtra("state") ?: "ready"
        if (state == "report") { Log.i("AuraPhoneProbe", PhoneBook.report().toString()); return }
        PhoneBook.standIn(Fake(c.applicationContext, state, i.getBooleanExtra("dials", true), i.getIntExtra("many", 0)))
        Log.i("AuraPhoneProbe", state)
    }

    private class Fake(private val c: Context, private val state: String, private val dials: Boolean, private val many: Int) : PhoneBook.Source {
        private val main = Handler(Looper.getMainLooper())
        private var refreshed = false
        override val there = true

        override fun link(): PhoneBook.Link = PhoneBook.Link(state != "none", if (state == "none") null else "00:00:00:00:00:01")

        override fun store(c: Context, mac: String): List<Pair<String, String>> = if (many == 0 && (state == "ready" || state == "empty")) people() else emptyList()

        override fun names(fresh: Boolean): Boolean {
            if (state == "silent") return true
            if (many > 0) {
                val some = people()
                // (on this thread, one after the other, as a binder's tells them)
                for (n in 0 until many) some[n % some.size].let { PhoneBook.onContact(if (n < some.size) it.first else it.first + " " + n / some.size, "0550" + n.toString().padStart(6, '0')) }
                done(1)
                return true
            }
            val all = if (state == "nothing" && !fresh) emptyList() else people() + if (fresh) listOf("آخر اسم انضاف" to "0550009999") else emptyList()
            for ((n, p) in all.withIndex()) main.postDelayed({ PhoneBook.onContact(p.first, p.second) }, 900L + n * 25L)
            main.postDelayed({ done(1) }, 1200L + all.size * 25L)
            return true
        }

        override fun calls(): Boolean {
            if (state != "silent") {
                if (state == "ready" || state == "first") for (l in log()) PhoneBook.onCall(l.type, l.name, l.number)
                done(3)
            }
            return true
        }

        private fun done(what: Int) = c.sendBroadcast(Intent("com.bt.ACTION_BT_PIM_SYNC_FINISH").putExtra("extra_pim_sync_result", what))

        override fun dial(c: Context, number: String): Boolean {
            val name = people().firstOrNull { PhoneDigits.tail(it.second) == PhoneDigits.tail(number) }?.first
            if (dials) main.postDelayed({
                c.sendBroadcast(Intent("com.abdllh.aura.debug.CALL").putExtra("state", "dial").putExtra("number", number).putExtra("name", name))
            }, 900L)
            return dials
        }

        override fun tone(key: Char) { Log.i("AuraPhoneProbe", "tone $key") }
    }

    private companion object {
        val FIRST = ("محمد أحمد عبدالله سعد فهد خالد ناصر تركي بندر ماجد سلطان يوسف إبراهيم علي عمر حسن طلال زياد راكان هشام " +
            "نورة سارة هند ريم لطيفة منى أمل شهد دانة غادة وليد جابر حمد ضاري صالح").split(' ')
        val WHERE = listOf("العمل", "الجامعة", "الورشة")
        val MORE = listOf("أمي", "أبوي", "أبو فهد", "أم خالد", "❤️ البيت", "د. سامي عيادة الأسنان", "صيدلية الحي", "مطعم الركن الهادي", "محل العطور الشرقية الفاخرة فرع المدينة", "مغسلة الحي",
            "قهوة الصباح", "كهربائي", "سباك العمارة", "مكتب العقار", "خدمة العملاء")
        val LATIN = listOf("Adam Office", "Ben Gym", "Carla Studio", "David Taxi", "Emma Work", "Frank Repairs", "George Hotel", "Hana School", "Ivan Courier", "Julia Bank", "Kevin Desk", "Lina Clinic",
            "Mark Tools", "Nora Books", "Omar Garage", "Paul Parking", "Rita Bakery", "Sam Support", "Tina Travel", "Zoe Flowers")
        val HEADS = listOf("055", "050", "+96653", "054", "056", "+96658", "059")

        fun people(): List<Pair<String, String>> {
            val names = MORE + FIRST.flatMap { f -> WHERE.map { "$f $it" } } + LATIN
            return names.mapIndexed { i, n ->
                n to when (n) {
                    "خدمة العملاء" -> "920000123"
                    "مكتب العقار" -> "0110001234"
                    "George Hotel" -> "+971500001234"
                    else -> HEADS[i % HEADS.size] + "000" + ((i * 37) % 10000).toString().padStart(4, '0')
                }
            }
        }

        fun log(): List<LogCall> {
            val p = people()
            fun of(type: Int, vararg who: Any) = who.map { w -> if (w is Int) LogCall(type, "", p[w].second) else LogCall(type, w as String, w) }
            return of(LogCall.RECEIVED, 2, 0, 0, 1, 20, "0550009001", 3, 41, 2, 77, 0, 12, 131) +
                of(LogCall.DIALLED, 0, 2, 2, 6, 1, 0, 0, 3, 7, 20, 14, 9) +
                of(LogCall.MISSED, 3, 3, 3, "0550009001", 2, 55, "", 1, "0550009002", 90)
        }
    }
}
