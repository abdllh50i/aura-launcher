package com.abdllh.aura.voice

import com.abdllh.aura.R
import com.abdllh.aura.util.TextMatch

/**
 * What the owner asked for, from what the speech recogniser heard (Gulf Arabic, or English). Simple rules over the
 * normalised words, the most specific first: a call, questions (what is playing, how long to go, the date), the car's
 * air, the sound and the screen, then places, apps, then the music. A key matches a word or a word's beginning; the
 * recogniser's spellings ("بانزين" for "بنزين") are keys of their own (one letter off was tried, and read "الماجد" as
 * "المسجد"). One sentence may ask for several things ([parseAll]).
 */
internal sealed class Command {
    object Next : Command()
    object Previous : Command()
    object Pause : Command()
    object Play : Command()
    /** Up or down by [by] of the unit's volume steps ("ارفع الصوت": 3; "خمس درجات": 5). */
    data class VolumeStep(val up: Boolean, val by: Int = 3) : Command()
    data class VolumeSet(val level: Int) : Command()
    object VolumeMax : Command()
    object Mute : Command()
    object Unmute : Command()
    object OpenMusic : Command()
    object BluetoothMusic : Command()
    object OpenMaps : Command()
    data class Navigate(val home: Boolean) : Command()
    object HomeScreen : Command()
    object Time : Command()
    object Cancel : Command()
    // 1.13
    /** "وش الأغنية؟": the song and the singer. */
    object NowPlaying : Command()
    /** "كم باقي وأوصل؟": what is left of the route. */
    object Eta : Command()
    object Date : Command()
    /** The screen brighter or dimmer by [by] percent, or set to [level] percent. */
    data class Brightness(val up: Boolean, val by: Int = 20, val level: Int? = null) : Command()
    object ScreenOff : Command()
    /** "وين أقرب محطة بنزين": the nearest place of a kind. */
    data class Nearby(val place: Place) : Command()
    /** "ودني المطار": a place by name, on the map. */
    data class SearchPlace(val query: String) : Command()
    /** "وقف الملاحة": the trip ends. */
    object StopTrip : Command()
    /** "افتح يوتيوب": an app by its name. */
    data class OpenApp(val name: String) : Command()
    /** "شغّل عبادي الجوهر": a song by name (YouTube Music). */
    data class PlaySong(val query: String) : Command()
    object Thanks : Command()
    object Who : Command()
    // 2.0.0-beta.23
    /** [ask] of the car's air conditioning, its button pressed [times] times. */
    data class Air(val ask: AirAsk, val times: Int = 1) : Command()
    /** "اتصل على أبوي": somebody in the phone's names, or a number said. */
    data class Call(val who: String) : Command()
    /** "متى الصلاة؟": the next prayer, or [which] of them was named. */
    data class PrayerTime(val which: Salah?) : Command()
    /** "كم سرعتي؟" */
    object Speed : Command()
    /** "كم باقي بنزين؟" */
    object Fuel : Command()
    /** "فيه باب مفتوح؟" */
    object Doors : Command()
    /** "الوضع الليلي": dark, light, or (null) by the sun again. */
    data class DayNight(val dark: Boolean?) : Command()
    /** One of AMRI's own screens by its name. */
    data class Open(val what: Panel) : Command()
    /** "بعد", "كمان", "زود": the last step once more; [up]: the way, when it was said. */
    data class Again(val up: Boolean?) : Command()
    /** "وش تقدر تسوي؟" */
    object Help : Command()
    /** What the car takes no orders for from here: the windows, the lamps, the wipers. */
    object NotYet : Command()

    /** What can be asked of the air conditioning: its own buttons ([com.abdllh.aura.system.CarAir]). [ASK]: its temperature, which the car keeps to itself. */
    enum class AirAsk { ON, OFF, WARMER, COLDER, FAN_UP, FAN_DOWN, COOL, INSIDE, FRONT, WAY, ASK }

    enum class Panel { SETTINGS, APPS, PHONE }

    /** In the day's order, as [com.abdllh.aura.system.PrayerTimes] has them. */
    enum class Salah(vararg val keys: String) {
        FAJR("الفجر", "فجر", "fajr"), DHUHR("الظهر", "ظهر", "الجمعه", "dhuhr"), ASR("العصر", "عصر", "asr"), MAGHRIB("المغرب", "مغرب", "maghrib"), ISHA("العشاء", "العشا", "عشاء", "isha")
    }

    /** Kinds of places the nearby search knows: the words that name them, what is searched for, and the answer's word. */
    enum class Place(val label: Int, val ar: String, val en: String, vararg val keys: String) {
        FUEL(R.string.place_fuel, "محطة بنزين", "petrol station", "بنزين", "البنزين", "بانزين", "البانزين", "محطه", "المحطه", "محطات", "وقود", "الوقود", "petrol", "gas station", "fuel"),
        PHARMACY(R.string.place_pharmacy, "صيدلية", "pharmacy", "صيدليه", "الصيدليه", "صيدليات", "pharmacy", "drugstore"),
        RESTAURANT(R.string.place_restaurant, "مطعم", "restaurant", "مطعم", "المطعم", "مطاعم", "restaurant"),
        CAFE(R.string.place_cafe, "كوفي", "cafe", "كوفي", "الكوفي", "قهوه", "القهوه", "مقهى", "المقهى", "كافيه", "cafe", "coffee"),
        HOSPITAL(R.string.place_hospital, "مستشفى", "hospital", "مستشفى", "المستشفى", "مستشفيات", "طوارئ", "الطوارئ", "hospital", "emergency"),
        MOSQUE(R.string.place_mosque, "مسجد", "mosque", "مسجد", "المسجد", "جامع", "الجامع", "مصلى", "mosque"),
        ATM(R.string.place_atm, "صراف", "ATM", "صراف", "الصراف", "بنك", "البنك", "atm", "bank"),
        SUPERMARKET(R.string.place_supermarket, "سوبرماركت", "supermarket", "سوبرماركت", "السوبرماركت", "سوبر ماركت", "بقاله", "البقاله", "تموينات", "supermarket", "grocery"),
        HOTEL(R.string.place_hotel, "فندق", "hotel", "فندق", "الفندق", "فنادق", "hotel"),
        CARWASH(R.string.place_carwash, "مغسلة سيارات", "car wash", "مغسله", "المغسله", "غسيل سيارات", "car wash"),
        GARAGE(R.string.place_garage, "ورشة سيارات", "car repair", "ورشه", "الورشه", "ميكانيكي", "بنشر", "البنشر", "garage", "mechanic");
    }

    /** What people talk of among themselves: on a name the ear was not sure of, none of these is done. */
    val talkedOf: Boolean get() = this is Call || this is SearchPlace || this is Nearby || this is PlaySong || this is OpenApp || this is Open || this === Thanks || this === Help || this === NotYet || this === Cancel

    /** Nothing could follow it that made it another request ("شغّل" may go on with a song's name, "ودني" with a place): it is done as soon as its words stand still ([Amri]), before the recogniser says it has heard the end. */
    val closed: Boolean get() = when (this) {
        Play, OpenMusic, OpenMaps, Cancel, NotYet, is SearchPlace, is OpenApp, is PlaySong, is Call, is Open -> false
        is Air -> ask != AirAsk.ASK
        else -> true
    }

    companion object {
        /** The first of [heard] (the recogniser's guesses, best first) that is a command. */
        fun parse(heard: List<String>): Command? = heard.firstNotNullOfOrNull { parse(it) }

        /** What [heard] asks for, in its order: "نزّل الحرارة وشغّل أغنية" is two. Empty: nothing it knows. */
        fun parseAll(heard: List<String>): List<Command> {
            for (h in heard) {
                several(h)?.let { return it }
                parse(h)?.let { return listOf(it) }
            }
            return emptyList()
        }

        /**
         * The sentence cut where another request begins: at an "and" that a request's verb follows ("وشغّل", "ونزّل"), at "then", or at an "and" with one of the things that go up and down, which takes
         * the verb before it ("نزّل الحرارة والصوت"). Only when every part is a request by itself: "شغّل الليل وينك" stays one song.
         */
        private fun several(text: String): List<Command>? {
            val words = normalize(text).split(' ')
            if (words.size < 2) return null
            val parts = ArrayList<MutableList<String>>()
            parts.add(ArrayList())
            for ((i, wd) in words.withIndex()) {
                val bare = if (wd.length > 3 && wd[0] == 'و') wd.substring(1) else null
                when {
                    i > 0 && wd in THEN -> parts.add(ArrayList())
                    i > 0 && bare != null && verb(bare) -> parts.add(arrayListOf(bare))
                    i > 0 && wd == "and" -> parts.add(ArrayList())
                    i > 0 && bare != null && THINGS.any { bare == it } -> parts.add(arrayListOf(parts.last().firstOrNull() ?: return null, bare))
                    else -> parts.last().add(wd)
                }
            }
            val asked = parts.filter { it.isNotEmpty() }.map { parse(it.joinToString(" ")) ?: return null }
            if (asked.size !in 2..4 || asked.any { it == Cancel || it is Again }) return null
            // (a name may have an "and" in it: after one of those only what names its thing itself is another request)
            for (i in 1 until asked.size) if (asked[i - 1].let { it is PlaySong || it is SearchPlace || it is Call || it is OpenApp } && !asked[i].let { it is Air || it is VolumeStep || it is VolumeSet || it == VolumeMax || it is Brightness || it is Navigate || it is DayNight }) return null
            return asked
        }

        private val THEN = setOf("ثم", "وبعدين", "بعدين", "وبعدها", "then")

        /** What a second request begins with, after its "and". */
        private val VERBS = listOf("ارفع", "نزل", "قصر", "وطي", "خفف", "زود", "زيد", "قوي", "علي", "برد", "دفي", "سخن", "شغل", "طف", "طفي", "سكر", "وقف", "افتح", "وديني", "ودني", "خذني",
            "اتصل", "دق", "غير", "اكتم", "حط", "شيل").map { normalize(it) }

        private fun verb(word: String): Boolean = VERBS.any { word == it || (word.startsWith(it) && word.length <= it.length + 2) }

        private val THINGS = listOf("الصوت", "الحراره", "المروحه", "الاضاءه", "المكيف").map { normalize(it) }

        /** Nothing but the name: called again, and the request is still to come. */
        fun onlyName(heard: List<String>): Boolean = heard.isNotEmpty() && normalize(heard[0]).split(' ').let { w -> CallName.lead(w).let { n -> n > 0 && w.drop(n).all { it == "يا" } } }

        /** Is the name in one of [heard], or what a recogniser made of it? */
        fun called(heard: List<String>): Boolean = heard.any { CallName.near(normalize(it).split(' ')) }

        /** More words than a request needs, and the name is not among them. */
        fun talk(soFar: String): Boolean = soFar.trim().split(' ').size >= 5 && !called(listOf(soFar))

        /**
         * Is [heard] nothing for the assistant? Asked where the ear was not sure of the name ([EarRules.SURELY]) and the recogniser had the same sound: when it has no name in it either, only a short and plain
         * request counts, and only when that is how it begins ("زيد الصوت شوي", not "عندنا شغل"). People talk of calls, trips, songs, coffee and doors, and thank each other; nothing begins on that.
         */
        fun strange(heard: List<String>): Boolean = !called(heard) && (heard.isEmpty() || talk(heard[0]) || late(heard[0], 1) || parseAll(heard).let { c -> c.isEmpty() || c.any { it.talkedOf } })

        /** And where the ear was sure of the name, but it is not in [heard]: does it only look like a request somewhere in the middle of talk? (Two odd words before it may be what became of the name.) */
        fun passing(heard: List<String>): Boolean = heard.isNotEmpty() && !called(heard) && late(heard[0], 3)

        /**
         * Who asks for something begins with it; in talk the word that looks like a request stands anywhere. Is all that [text] asks for still there without its first [n] words (those that only lead up
         * to a request not counted)? Measured on eleven thousand sentences from Saudi television (docs/DEV.md).
         */
        private fun late(text: String, n: Int): Boolean {
            if (several(text) != null) return false
            val w = CallName.uncalled(normalize(text).split(' ')).dropWhile { it in LEADING }
            val c = parse(w.joinToString(" ")) ?: return false
            if (c is Nearby && w[0].startsWith("اقرب")) return false // ("وين أقرب محطة بنزين" names what it asks for twice)
            fun from(i: Int) = parse(w.drop(i).joinToString(" ")) == c
            var at = 0
            var others = 0
            while (at < w.size && others < n) {
                if (n > 1 && verb(w[at]) && from(at)) return false // "ودني المطار": here it begins, though the place alone would ask for the same
                if (w[at++] !in LEADING) others++
            }
            return at < w.size && from(at)
        }

        private val LEADING = setOf("لو", "سمحت", "سمحتي", "ممكن", "ان", "ابي", "ابغي", "ابيك", "ابغاك", "ودي", "تكفي", "طيب", "يلا", "يا", "بس", "من", "فضلك", "الله", "يعافيك", "وش", "ايش", "شو", "كم", "متي", "وين",
            "please", "can", "could", "you", "what", "how", "when", "where")

        /** "ممكن تشغل ...", "ابيك تنزل ...": asked politely it is the same request, "شغل ...", "نزل ..." ([words] as [normalize] leaves them). Only before the verbs that are requests here. */
        private fun plainly(words: List<String>): List<String> {
            for (i in 1 until words.size) {
                if (words[i - 1] !in POLITE || !words[i].startsWith("ت")) continue
                val verb = when (val v = words[i].drop(1)) { "تصل" -> "اتصل"; "اخذني", "اخذنا" -> v.drop(1); else -> v }
                // (what else stands before it stays: a name that was written down oddly)
                if (ASKED.any { verb == it || (verb.startsWith(it) && verb.length <= it.length + 2) }) return words.take(i).dropLastWhile { it in POLITE } + verb + words.drop(i + 1)
            }
            return words
        }

        private val POLITE = setOf("ممكن", "ان", "ابيك", "ابغاك", "تقدر", "تكفي", "يا", "ليت", "ياليت", "ليتك", "لو", "سمحت", "سمحتي", "طيب", "ودي", "من", "فضلك")
        private val ASKED = setOf("شغل", "وقف", "طفي", "طف", "سكر", "قفل", "رفع", "نزل", "زيد", "زود", "قصر", "خفض", "خفف", "قلل", "علي", "وطي", "كتم", "برد", "دفي", "سخن", "فتح", "غير", "رجع", "كمل", "حط", "ودي", "وصل", "خذني", "خذنا",
            "كلم", "دق", "اتصل", "كبر", "صغر", "هدي", "قوي")

        /** What he said without the name before it, as it was written; empty while there is only the name. */
        fun withoutName(heard: String): String = heard.trim().split(' ').let { w -> w.drop(CallName.lead(w.map { normalize(it) })) }.joinToString(" ")

        fun parse(text: String): Command? {
            val t = plainly(CallName.uncalled(normalize(text).split(' '))).joinToString(" ")
            if (t.isBlank()) return null
            val words = t.split(' ')
            // each word also without a joined "و" (and), and "لل" (to the) read as "ال": "للبيت" is "البيت"
            val w = words.flatMap { wd ->
                listOfNotNull(wd, wd.removePrefix("و").takeIf { it != wd && it.length > 1 },
                    if (wd.startsWith("لل") && wd.length > 3) "ال" + wd.substring(2) else null)
            }
            // the keys are written as they are spelled; the text is normalised (ى → ي...), so they are too
            fun has(vararg k: String) = k.any { raw ->
                val key = normalize(raw)
                if (' ' in key) t.contains(key) else w.any { it == key || it.startsWith(key) }
            }
            fun word(vararg k: String) = k.any { raw -> val key = normalize(raw); w.any { it == key } }
            val stop = has("طف", "طفي", "طفها", "وقف", "وقفها", "اوقف", "سكر", "اسكت", "pause", "stop") || t == "واقف" // ("وقّف" said alone, as some write it)
            // ("على" is written like "علّي" once normalised: only the verb counts. "قوّي الصوت" asks for more of it, "الصوت قوي" has had enough.)
            val raise = text.split(' ', '\n').any { it != "على" && normalize(it).let { n -> n == "علي" || n == "عل" || n == "عليه" } }
            val strong = words.indexOfFirst { it == "قوي" || it == "قويه" || it == "قو" }
            val makeStrong = strong == 0 || (strong > 0 && words.getOrNull(strong + 1)?.startsWith("ال") == true)
            val up = has("ارفع", "رفع", "زود", "زيد", "كبر", "up", "raise", "increase") || raise || makeStrong
            val down = has("نزل", "وطي", "قلل", "اخفض", "خفض", "نقص", "صغر", "خفف", "قصر", "هدي", "down", "lower", "reduce") || word("وط", "هد")

            // "شغّل أغنية ...": all that follows is its name, whatever it has in it
            songNamed(words)?.let { return PlaySong(it) }
            // "الغ الكتم" takes the mute away (and does not cancel)
            if (has("الكتم") && has("فك", "الغ", "الغاء", "شيل", "وقف", "رجع")) return Unmute
            // the trip, not this request: "وقف الملاحة", "الغ الرحلة"
            if (has("الملاحه", "ملاحه", "الرحله", "الاتجاهات", "navigation", "directions", "trip") &&
                (stop || word("الغ", "الغي", "الغاء", "cancel", "end"))) return StopTrip
            if (word("خلاص", "الغاء", "الغ", "cancel", "انسى", "انساها") || t == "لا" || t.contains("ولا شي") || t.contains("لا شي") ||
                t.contains("مابي شي") || t.contains("ما ابي شي") || t.contains("لا شكرا") || t.contains("never mind")) return Cancel
            if (words.size <= 4 && (word("شكرا", "مشكور", "تسلم", "thanks") || t.contains("يعطيك العافيه") || t.contains("thank you"))) return Thanks
            if (t.contains("مين انت") || t.contains("وش اسمك") || t.contains("ايش اسمك") || t.contains("who are you") || t.contains("your name")) return Who
            if (t.contains("تقدر تسوي") || t.contains("تقدر عليه") || t.contains("وش تعرف") || t.contains("تعرف تسوي") || word("ساعدني", "مساعده", "help") || t.contains("what can you")) return Help
            again(words, up, down)?.let { return it }

            // somebody to call ("كلم" and "دق" only with somebody after them; "اتصل" alone is the Phone screen)
            if (words.any { it in CALL }) {
                // (one "على" goes: "اتصل على علي")
                val who = words.drop(words.indexOfFirst { it in CALL } + 1).let { rest -> if (rest.size > 1 && rest[0] in CALL_FILLERS) rest.drop(1) else rest }
                    .let { rest -> if (rest.size > 1 && rest[0] in setOf("رقم", "جوال")) rest.drop(1) else rest }.filter { it != "يا" }
                return if (who.isEmpty()) Open(Panel.PHONE) else Call(who.joinToString(" "))
            }

            // questions
            val ask = word("وش", "ايش", "اش", "شو", "شنو", "مين", "what", "who", "which") || has("وش اسم", "ايش اسم", "اسم الاغنيه")
            val much = word("كم", "متى", "وش", "how", "when", "what")
            val salah = Salah.values().firstOrNull { word(*it.keys) }
            if ((has("الصلاه", "صلاه", "الاذان", "اذان", "ياذن", "يوذن", "prayer") && (much || words.size <= 3)) || (much && salah != null)) return PrayerTime(salah)
            if (has("سرعتي", "السرعه", "سرعه", "speed") && (much || words.size <= 2)) return Speed
            if (has("البنزين", "بنزين", "البانزين", "بانزين", "التانكي", "التنك", "fuel", "petrol") && (word("كم", "how") || t.contains("باقي")) && !has("محطه", "المحطه", "اقرب")) return Fuel
            if (has("الباب", "باب", "الابواب", "ابواب", "الشنطه", "door") && has("مفتوح", "مسكر", "مقفل", "مقفول", "open", "closed")) return Doors
            if (ask && has("الاغنيه", "اغنيه", "هالاغنيه", "يغني", "يغنيها", "المغني", "المطرب", "الفنان", "شغال", "song", "singer", "sings", "playing")) return NowPlaying
            if (much && has("نوصل", "اوصل", "بنوصل", "بوصل", "الوصول")) return Eta
            if (has("كم باقي", "كم بقي", "كم باقي على", "متى اوصل", "متى نوصل", "متى بنوصل", "متى بوصل", "وقت الوصول", "كم المسافه",
                    "how far", "how long", "eta", "when will", "arrive")) return Eta
            if (has("التاريخ", "تاريخ", "date") || t.contains("وش اليوم") || t.contains("اليوم كم") || t.contains("اي يوم") || t.contains("what day")) return Date

            air(t, words, ::has, ::word, up, down, stop)?.let { return it }

            // the screen
            if (has("الوضع", "وضع", "mode") || (has("الشاشه", "خله", "خلها", "خليها") && has("ليلي", "نهاري", "غامق", "فاتح"))) {
                if (has("ليل", "الليل", "ليلي", "الليلي", "غامق", "الغامق", "داكن", "الداكن", "مظلم", "dark", "night")) return DayNight(true)
                if (has("نهار", "النهار", "نهاري", "النهاري", "فاتح", "الفاتح", "light", "day")) return DayNight(false)
                if (has("تلقائي", "التلقائي", "اوتو", "auto")) return DayNight(null)
            }
            if (has("الشاشه", "screen") && has("طف", "سكر", "اقفل", "off")) return ScreenOff
            if (has("الاضاءه", "اضاءه", "الاضائه", "اضائه", "الاضاه", "السطوع", "سطوع", "brightness", "brighter", "dimmer", "dim") ||
                (has("الشاشه", "screen") && (up || down))) {
                val n = number(words)
                return when {
                    has("للاخر", "للاخير", "على الاخر", "اعلى شي", "full", "max") -> Brightness(true, level = 100)
                    has("نص", "half") -> Brightness(true, level = 50)
                    n != null -> Brightness(true, level = n.coerceIn(0, 100))
                    down || has("dimmer", "dim", "غامق", "اغمق") -> Brightness(false)
                    else -> Brightness(true) // "ارفع الإضاءة", "brighter", "الإضاءة ضعيفة"
                }
            }

            // the sound
            if (has("صوت", "الصوت", "volume")) {
                val n = number(words)
                return when {
                    has("للاخر", "للاخير", "الاخير", "اخر شي", "اعلى شي", "على الاخر", "فل", "full", "max") -> VolumeMax
                    has("اكتم", "كتم", "mute") -> Mute
                    (has("طف", "سكر", "اقفل", "وقف") && n == null) -> Mute
                    has("رجع الصوت", "شغل الصوت", "unmute") -> Unmute
                    // "ارفع الصوت خمس درجات": by that many, not to it
                    has("درجه", "درجات", "درجتين") && (up || down) -> VolumeStep(!down, if (has("درجتين")) 2 else (n ?: 1).coerceIn(1, 20))
                    n != null -> VolumeSet(n)
                    down -> VolumeStep(false)
                    up -> VolumeStep(true)
                    // "الصوت عالي" (too loud), "الصوت واطي" / "ما اسمع" (too low)
                    has("عالي", "مرتفع", "loud") || strong > 0 -> VolumeStep(false)
                    has("واطي", "ضعيف", "منخفض", "ما اسمع", "low") -> VolumeStep(true)
                    else -> null
                }
            }
            if (word("اكتم", "كتم", "mute")) return Mute

            // places and screens
            val go = has("ودن", "وادني", "وادمي", "ودمي", "وديني", "ودينا", "خذني", "خذنا", "وصلني", "وصلنا", "روح", "نروح", "رح", "طريق", "go", "take", "navigate")
            if (has("البيت", "بيتي", "المنزل", "home") && go && !has("home screen")) return Navigate(true)
            if (has("الدوام", "الشغل", "العمل", "work") && go) return Navigate(false)
            val dest = if (!go) null else after(words, "ودني", "وادني", "وادمي", "ودمي", "وديني", "ودنا", "ودينا", "خذني", "خذنا", "وصلني", "وصلنا", "روح", "نروح", "رح", "take", "go", "navigate",
                drop = setOf("على", "الى", "الي", "لين", "عند", "me", "to", "the", "يا", "لي"))
            // (a university is no mosque: "جامعة" starts like "جامع")
            Place.values().firstOrNull { p -> has(*p.keys) && !(p == Place.MOSQUE && word("جامعه", "الجامعه") && !has("مسجد", "المسجد")) }?.let { p ->
                // "ودني مستشفى الموسى" names a place, which is not the nearest of its kind: that goes on below as a place
                val kind = p.keys.flatMap { normalize(it).split(' ') } + KIND_FILLERS
                val named = dest != null && !has("اقرب", "قريب", "nearest", "nearby") && dest.split(' ').any { d -> kind.none { d.startsWith(it) } }
                // "وين أقرب محطة"; also the kind alone ("صيدلية؟"), or with "أبي" / "ودني"
                if (!named && (go || words.size <= 3 || has("اقرب", "قريب", "وين", "دور", "ابي", "ابغى", "ابغي", "فيه", "find", "nearest", "nearby", "where", "need"))) return Nearby(p)
            }
            if (dest != null && !mapsWord(dest)) return SearchPlace(dest)
            // ("ماب" only as a whole word: "مابي" is "I don't want")
            val maps = has("الملاحه", "ملاحه", "الخريطه", "خريطه", "الخرايط", "الخرائط", "خرائط", "navigation", "maps", "gps") ||
                word("الماب", "ماب", "map")
            if (maps) return if (stop) null else OpenMaps // "طف الخريطة": not a request it knows, and not "open the map"
            if (has("الرئيسيه", "الشاشه الرئيسيه", "home screen")) return HomeScreen
            if (words.size <= 2) ownScreen(words.last())?.let { return it } // "الإعدادات", "وريني التطبيقات"
            if (has("كم الساعه", "الساعه كم", "كم الوقت", "الوقت", "what time")) return Time

            // an app by name: "افتح يوتيوب" (the music and Bluetooth screens are the requests below)
            if (has("افتح", "افتحي", "فتح", "open", "launch")) {
                val name = after(words, "افتح", "افتحي", "فتح", "open", "launch", drop = setOf("لي", "تطبيق", "برنامج", "app", "the"))
                if (name != null && carWord(name)) return NotYet // "افتح الشباك": nothing the unit can do
                if (name != null) ownScreen(name)?.let { return it }
                if (name != null && !musicWord(name) && !has("بلوتوث", "البلوتوث", "bluetooth")) return OpenApp(name)
            }

            // ("طف الأنوار", "سكر الشباك", "نزل القزاز")
            if ((stop || up || down) && words.any { carWord(it) }) return NotYet

            // music: stopping first ("طف الموسيقى" stops it, it does not open it)
            if (stop) return Pause
            if (has("بلوتوث", "البلوتوث", "bluetooth")) return BluetoothMusic
            if (has("الموسيقى", "موسيقى", "الموسيقي", "موسيقي", "الاغاني", "اغاني", "ميوزك", "music") && !has("الاغنيه", "اغنيه")) return OpenMusic
            if (has("غير") && words.drop(1).any { it !in SONG_WORDS }) return null // "غيّر لغة الشاشة": not the song
            if (has("غير", "غيرها", "التاليه", "التالي", "الجايه", "الجاي", "اللي بعد", "الي بعد", "بعدها", "طوفها", "next", "skip")) return Next
            if (has("اللي قبل", "الي قبل", "قبلها", "السابقه", "السابق", "اللي فاتت", "رجعها", "previous", "back") || (has("رجع") && has("الاغنيه", "اغنيه"))) return Previous
            val on = words.indexOfFirst { it in CARRY_ON || it.removePrefix("و") in CARRY_ON }
            if (has("شغل", "play") || word("حط", "حطي", "حطلي", "حطيلي") || (on >= 0 && words.drop(on + 1).all { it in SONG_WORDS || it in FILLERS })) {
                val q = after(words, "شغل", "شغلي", "شغللي", "حط", "حطي", "play", drop = FILLERS)
                return when {
                    q == null -> Play
                    carWord(q) -> NotYet // "شغل الماسحات": not a song, and nothing the unit can do
                    APPS.any { TextMatch.score(it, q) >= 0.9 } -> OpenApp(q) // "شغل يوتيوب", "شغل الراديو"
                    else -> PlaySong(q)
                }
            }
            return null
        }

        private fun songNamed(words: List<String>): String? {
            val i = words.indexOfFirst { it in setOf("اغنيه", "الاغنيه", "اغاني", "الاغاني", "song") }
            if (i < 1 || !words.subList(0, i).all { it in setOf("شغل", "شغلي", "شغللي", "حط", "حطي", "ابي", "ابغي", "لي", "لنا", "play", "the", "a") }) return null
            val rest = words.drop(i + 1).dropWhile { it in setOf("اسمها", "يا", "by") }
            return rest.joinToString(" ").takeIf { it.isNotEmpty() && rest.any { w -> w !in FILLERS } }
        }

        private val CARRY_ON = setOf("كمل", "كملي", "كملها", "كمله", "resume")

        private val SONG_WORDS = setOf("التشغيل", "تشغيل", "الموسيقي", "وين", "وقفت", "الاغنيه", "اغنيه", "هالاغنيه", "الاغاني", "هذي", "هذه", "ذي", "لي", "المقطع", "مقطع", "اللي", "الي", "بعدها", "شوي", "يا", "عمري")

        private fun ownScreen(name: String): Command? = when (name) {
            "الاعدادات", "اعدادات", "الاعداد", "settings" -> Open(Panel.SETTINGS)
            "التطبيقات", "تطبيقات", "البرامج", "apps" -> Open(Panel.APPS)
            "الجوال", "الهاتف", "التلفون", "الاتصال", "الاتصالات", "الاسماء", "جهات الاتصال", "phone", "contacts" -> Open(Panel.PHONE)
            else -> null
        }

        /** Words around a song's name that are not the name ("شغل لي أغنية ...", "شغل لنا شي حلو"). */
        private val FILLERS = setOf("لي", "لنا", "اغنيه", "الاغنيه", "اغنيات", "شي", "شيء", "حلو", "حلوه", "نسمعه", "نسمع", "اي",
            "يا", "song", "the", "some", "something", "music", "me", "us", "a")

        /**
         * The car's air, or null when the words are about something else. The car takes presses of its buttons and never says what it stands at: a temperature by its number cannot be set ([AirAsk.ASK]
         * says so). "المكيف" up and down is its strength, the fan, unless degrees are named.
         */
        private fun air(t: String, words: List<String>, has: (Array<out String>) -> Boolean, word: (Array<out String>) -> Boolean, up: Boolean, down: Boolean, stop: Boolean): Command? {
            fun h(vararg k: String) = has(k)
            fun w(vararg k: String) = word(k)
            if (h("انوار", "الانوار", "نور", "النور", "لمبات", "اللمبات", "كشاف", "الكشاف")) return null // (the fog's lamps are no fog on the glass)
            val unit = h("المكيف", "مكيف", "التكييف", "تكييف", "التكيف", "الكنديشن", "كنديشن", "air con", "aircon", "climate") || w("ac", "a/c")
            val fan = h("المروحه", "مروحه", "المراوح", "fan")
            val blow = w("الهوا", "هوا", "الهواء", "هواء", "الهوي") // (whole words: "هواوي", "هواتف")
            val heat = h("الحراره", "حراره", "temperature") && !h("المحرك", "المكينه", "المويه", "الماي", "الزيت", "برا", "بره", "الجو", "outside", "engine")

            if (!unit && !fan && !blow && h("اغنيه", "الاغنيه", "اغاني", "الاغاني", "song")) return null // "شغل أغنية بردان"
            if (h("بخار", "البخار", "ضباب", "الضباب", "غباش", "الغباش", "مغبش", "مضبب", "defrost", "defog", "demist") || ((blow || unit) && h("الزجاج", "القزاز", "الجام"))) return Air(AirAsk.FRONT)
            if ((blow || unit) && h("داخلي", "الداخلي", "خارجي", "الخارجي", "تدوير", "دور", "inside", "outside", "recirculat")) return Air(AirAsk.INSIDE)
            if ((blow || unit || fan) && h("اتجاه", "وجه", "الوجه", "رجول", "الرجول", "رجل", "قدم", "القدم", "feet", "face", "direction")) return Air(AirAsk.WAY)
            if (h("التبريد", "تبريد", "الكمبروسر", "كمبروسر", "الكمبرسر", "الكمبريسر", "compressor", "cooling")) return if (up) Air(AirAsk.COLDER, FEW) else Air(AirAsk.COOL)

            val n = number(words)
            val most = h("للاخر", "للاخير", "على الاخر", "على الاخير", "اخر شي", "اعلى شي", "اقل شي", "ادنى شي", "فل", "full", "max")
            val degrees = h("درجه", "درجات", "درجتين", "خطوه", "خطوات", "خطوتين", "مرتين", "مرات", "degree")
            // (a small number is how many steps, a big one the temperature itself)
            val steps = when {
                most -> MOST
                h("درجتين", "خطوتين", "مرتين") -> 2
                n != null && n in 1..MOST -> n
                h("درجه", "خطوه") -> 1
                h("شوي", "شويه", "حبه", "little", "bit") -> 1
                h("كثير", "واجد", "مره", "بزياده", "lot") -> MUCH
                else -> FEW
            }
            val set = n != null && n > MOST
            // (the recognisers lose the end of "برّد" said alone: "بر", "برا")
            val cool = w("برد", "ابرد", "بردي", "بردها", "بردنا", "بردلي", "بردوا", "cooler", "colder") || (words[0] == "بر" && (words.size == 1 || unit)) || t == "برا" || t.contains("cool down")
            val warm = w("دف", "دفي", "ادفى", "دفيها", "دفينا", "دفيني", "دفوا", "سخن", "سخنها", "سخني", "warmer") || t.contains("warm up")
            if (h("البروده", "بروده", "coolness")) return Air(if (down) AirAsk.WARMER else AirAsk.COLDER, steps)
            val tooMuch = w("قوي", "قويه", "عالي", "عاليه", "مزعج", "مزعجه", "strong", "loud")
            val tooLittle = w("ضعيف", "ضعيفه", "خفيف", "خفيفه", "واطي", "واطيه", "weak")
            if (fan || blow) {
                if (stop && fan) return Air(AirAsk.OFF)
                if (up) return Air(AirAsk.FAN_UP, steps)
                if (down || tooMuch) return Air(AirAsk.FAN_DOWN, steps)
                if (most || tooLittle) return Air(AirAsk.FAN_UP, steps)
                if (fan && h("شغل", "افتح", "on")) return Air(AirAsk.ON)
                if (fan && n != null) return Air(AirAsk.ASK)
            }
            if (heat || (unit && (degrees || set))) {
                if (set || (!up && !down)) return Air(AirAsk.ASK)
                return Air(if (up) AirAsk.WARMER else AirAsk.COLDER, steps)
            }
            if (unit && !set) {
                if (cool) return Air(AirAsk.COLDER, steps)
                if (warm) return Air(AirAsk.WARMER, steps)
            }
            if (unit) {
                if (up) return Air(AirAsk.FAN_UP, steps)
                if (down || tooMuch) return Air(AirAsk.FAN_DOWN, steps)
                if (stop || h("اقفل", "قفل", "off")) return Air(AirAsk.OFF)
                if (most || tooLittle) return Air(AirAsk.FAN_UP, steps)
                if (w("بارد", "بارده", "cold") && !h("شغل", "افتح")) return Air(AirAsk.WARMER, FEW)
                if (w("حار", "حاره", "hot") && !h("شغل", "افتح")) return Air(AirAsk.COLDER, FEW)
                if (h("شغل", "افتح", "فتح", "ولع", "on", "start")) return Air(AirAsk.ON)
                return if (words.size <= 3) Air(AirAsk.ASK) else null
            }
            // how he feels, and the verbs: "حرّان", "الجو بارد", "برّد السيارة"
            if (w("حران", "حرانه", "حرانين", "محتر", "محتره", "محترين") || (words.size <= 4 && w("حر", "الحر", "حاره", "hot"))) return Air(AirAsk.COLDER, steps.coerceAtLeast(FEW))
            if (w("بردان", "بردانه", "بردانين", "متجمد", "متجمده", "متجمدين", "صقيع") || (words.size <= 4 && (w("بارد", "بارده", "cold", "freezing") || t.contains("الجو برد") || t.contains("برد مره") || t.contains("فيه برد")))) return Air(AirAsk.WARMER, steps.coerceAtLeast(FEW))
            if (cool) return Air(AirAsk.COLDER, steps)
            if (warm) return Air(AirAsk.WARMER, steps)
            return null
        }

        /** Steps when none are named, when "a lot" is, and all there are. */
        private const val FEW = 2
        private const val MUCH = 4
        private const val MOST = 8

        /** "بعد", "كمان شوي", "زود": nothing but more of what was. */
        private fun again(words: List<String>, up: Boolean, down: Boolean): Command? {
            if (words.size > 3) return null
            if (words.all { it in MORE } && words.any { it !in LITTLE }) return Again(null)
            if ((up || down) && words.all { w -> w in MORE || STEP.any { w == it || w == it + "ه" || w == it + "ها" } }) return Again(up)
            return null
        }

        private val LITTLE = setOf("شوي", "شويه", "ايه", "اي")
        private val MORE = LITTLE + setOf("بعد", "كمان", "اكثر", "زياده", "ثاني", "ثانيه", "مره", "again", "more", "once")
        private val STEP = listOf("ارفع", "نزل", "قصر", "وطي", "خفف", "زود", "زيد", "قوي", "علي", "عل", "هد", "هدي", "قلل", "up", "down")

        private val CALL = setOf("اتصل", "اتصلي", "دق", "دقي", "كلم", "كلملي", "كلمي", "call", "dial", "phone")
        private val CALL_FILLERS = setOf("على", "علي", "ب", "في", "لي", "رقم", "برقم", "جوال", "يا", "to", "the", "me")

        /** What one asks a car for that this one does not let the unit do. */
        private val CAR = listOf("السياره", "المحرك", "المكينه", "الباب", "الابواب", "الشباك", "شباك", "الشبابيك", "النوافذ", "القزاز", "الزجاج", "فتحه السقف", "السقف", "البانوراما", "الدفايه", "الدفايات", "الماسحات", "المساحات", "الانوار", "النور", "الفلاشر",
            "الفلشر", "الكشافات", "القفل", "الشنطه", "المراتب", "المرايا", "windows", "window", "sunroof", "wipers", "lights").map { normalize(it) }

        private fun carWord(s: String) = s in CAR || CAR.any { s.startsWith("$it ") }

        /** Apps one "plays" ("شغل يوتيوب"). */
        private val APPS = listOf("يوتيوب", "youtube", "الراديو", "راديو", "radio", "انغامي", "anghami", "سبوتيفاي", "spotify", "شاهد", "نتفلكس", "netflix")

        /** Words beside a kind that name no place: "محطة بنزين", "مغسلة سيارات", "a hospital". */
        private val KIND_FILLERS = listOf("سيار", "السيار", "اي", "a", "an", "car", "gas", "station")

        private fun mapsWord(s: String) = s.split(' ').any { it in setOf("الخريطه", "الملاحه", "الماب", "map", "maps") }

        private fun musicWord(s: String) = s.split(' ').any {
            it in setOf("الموسيقى", "موسيقى", "الموسيقي", "الاغاني", "اغاني", "ميوزك", "music", "الاغنيه")
        }

        /**
         * The words after the first of [verbs] (a word that is one, or starts with one: "شغللي"), without [drop]ped
         * ones at their start or end; null when nothing is left.
         */
        private fun after(words: List<String>, vararg verbs: String, drop: Set<String>): String? {
            val keys = verbs.map { normalize(it) }
            val i = words.indexOfFirst { wd -> keys.any { k -> wd == k || (wd.startsWith(k) && wd.length <= k.length + 2) } }
            if (i < 0) return null
            val rest = words.drop(i + 1).toMutableList()
            val dropped = drop.map { normalize(it) }.toSet()
            while (rest.isNotEmpty() && rest.first() in dropped) rest.removeAt(0)
            while (rest.isNotEmpty() && rest.last() in dropped) rest.removeAt(rest.size - 1)
            return rest.joinToString(" ").trim().takeIf { it.isNotEmpty() }
        }

        /** Without diacritics and tatweel, one alef, ه for ة, ي for ى, western digits, lower case, single spaces. */
        fun normalize(s: String): String {
            val sb = StringBuilder(s.length)
            for (ch in s.lowercase()) {
                when (ch) {
                    in 'ً'..'ْ', 'ـ', 'ٰ' -> {}
                    'أ', 'إ', 'آ', 'ٱ' -> sb.append('ا')
                    'ى' -> sb.append('ي')
                    'ة' -> sb.append('ه')
                    'ؤ' -> sb.append('و')
                    'ئ' -> sb.append('ي')
                    in '٠'..'٩' -> sb.append('0' + (ch - '٠'))
                    in '۰'..'۹' -> sb.append('0' + (ch - '۰'))
                    '،', ',', '.', '!', '?', '؟', '-', '_', '«', '»', '"', '\'' -> sb.append(' ')
                    else -> sb.append(ch)
                }
            }
            return sb.toString().trim().replace(Regex("\\s+"), " ")
        }

        private val UNITS = mapOf(
            "صفر" to 0, "واحد" to 1, "وحده" to 1, "اثنين" to 2, "ثنين" to 2, "اثنان" to 2, "ثلاث" to 3, "ثلاثه" to 3, "ثلاثة" to 3,
            "اربع" to 4, "اربعه" to 4, "خمس" to 5, "خمسه" to 5, "ست" to 6, "سته" to 6, "سبع" to 7, "سبعه" to 7,
            "ثمان" to 8, "ثماني" to 8, "ثمانيه" to 8, "ثمنيه" to 8, "تسع" to 9, "تسعه" to 9, "عشر" to 10, "عشره" to 10
        )
        private val TEENS = mapOf(
            "احدعش" to 11, "احدعشر" to 11, "اثنعش" to 12, "اثنعشر" to 12, "ثنعش" to 12, "ثلاطعش" to 13, "ثلطعش" to 13,
            "اربعطعش" to 14, "اربعتعش" to 14, "خمسطعش" to 15, "خمستعش" to 15, "ستعش" to 16, "سطعش" to 16, "سبعطعش" to 17,
            "سبعتعش" to 17, "ثمنطعش" to 18, "ثمانطعش" to 18, "تسعطعش" to 19, "تسعتعش" to 19
        )
        private val TENS = mapOf(
            "عشرين" to 20, "عشرون" to 20, "ثلاثين" to 30, "ثلاثون" to 30, "اربعين" to 40, "اربعون" to 40,
            "خمسين" to 50, "خمسون" to 50, "ستين" to 60, "سبعين" to 70, "ثمانين" to 80, "تسعين" to 90, "مية" to 100, "ميه" to 100, "مائه" to 100
        )

        /** The first number said, in digits or in words ("خمسه وعشرين", "خمسطعش", "خمسه عشر", "للعشرين"). */
        fun number(words: List<String>): Int? {
            for (wd in words) Regex("\\d+").find(wd)?.value?.toIntOrNull()?.let { return it }
            // the word itself, or without a joined "و" (and), "ل" / "لل" (to), "ال" (the)
            fun base(x: String): String? = sequenceOf(x, x.removePrefix("و"), x.removePrefix("لل"), x.removePrefix("ل"), x.removePrefix("ال"))
                .firstOrNull { it in UNITS || it in TEENS || it in TENS }
            for (i in words.indices) {
                val wd = base(words[i]) ?: continue
                TEENS[wd]?.let { return it }
                TENS[wd]?.let { return it }
                val u = UNITS[wd] ?: continue
                val next = words.getOrNull(i + 1)?.let { base(it) }
                if (u < 10 && (next == "عشر" || next == "عشره")) return u + 10 // خمسه عشر
                if (u < 10) TENS[next]?.let { return it + u }                 // خمسه وعشرين
                return u
            }
            return null
        }
    }
}
