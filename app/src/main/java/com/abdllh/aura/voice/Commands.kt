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
    object ScreenOn : Command()
    /** "وين أقرب محطة بنزين": the nearest place of a kind; [go]: "ودني أقرب محطة", and there at once. */
    data class Nearby(val place: Place, val go: Boolean = false) : Command()
    /** "ودني المطار": a place by name; [near]: "ودني أقرب ...", "... القريب", the nearest of that name and no list to choose from. */
    data class SearchPlace(val query: String, val near: Boolean = false) : Command()
    /** "وقف الملاحة": the trip ends. */
    object StopTrip : Command()
    /** "افتح يوتيوب": an app by its name. */
    data class OpenApp(val name: String) : Command()
    /** "شغّل عبادي الجوهر": a song by name (YouTube Music). */
    data class PlaySong(val query: String) : Command()
    object Thanks : Command()
    object Who : Command()
    /** "السلام عليكم", and nothing else: a greeting, and what is said to it. */
    data class Hello(val how: Greeting) : Command()
    // 2.0.0-beta.23
    /**
     * [ask] of the car's air conditioning: its button, pressed [times] times. [to]: what it is to come to, where the car says what it stands at ([com.abdllh.aura.system.CarClimate]): degrees
     * ([AirAsk.SET]), a level of the fan ([AirAsk.FAN_SET]), where the air goes ([AirAsk.WAY]: 0 the face, 1 face and feet, 2 the feet), and of what is switched 1 on and 0 off. Null: only the button.
     */
    data class Air(val ask: AirAsk, val times: Int = 1, val to: Float? = null) : Command()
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
    /** "بعد", "كمان", "زود": the last step once more; [up]: the way, when it was said. [to]: "خله على 22", that same thing set to a number. */
    data class Again(val up: Boolean?, val to: Float? = null) : Command()
    /** "وش تقدر تسوي؟" */
    object Help : Command()
    /** What the car takes no orders for from here: the windows, the lamps, the wipers. */
    object NotYet : Command()

    /** What can be asked of the air conditioning: its own buttons ([com.abdllh.aura.system.CarAir]), a temperature and a level of its fan. [ASK]: what it stands at. */
    enum class AirAsk { ON, OFF, WARMER, COLDER, FAN_UP, FAN_DOWN, COOL, INSIDE, FRONT, WAY, SET, FAN_SET, ASK }

    enum class Panel { SETTINGS, APPS, PHONE }

    enum class Greeting(val answer: Int, vararg val words: String) {
        PEACE(R.string.amri_hello_peace, "السلام", "عليكم", "ورحمه", "الله", "وبركاته"),
        MORNING(R.string.amri_hello_morning, "صباح", "الخير", "النور", "يا", "good", "morning"),
        EVENING(R.string.amri_hello_evening, "مساء", "مسا", "الخير", "النور", "يا", "good", "evening"),
        HOW(R.string.amri_hello_how, "كيف", "حالك", "الحال", "كيفك", "شلونك", "اخبارك", "شخبارك", "وش", "علومك", "انت", "how", "are", "you"),
        HI(R.string.amri_hello_hi, "هلا", "والله", "هلابك", "مرحبا", "اهلا", "وسهلا", "حياك", "هاي", "يا", "hi", "hello", "hey")
    }

    /** In the day's order, as [com.abdllh.aura.system.PrayerTimes] has them. */
    enum class Salah(vararg val keys: String) {
        FAJR("الفجر", "فجر", "fajr"), DHUHR("الظهر", "ظهر", "الجمعه", "dhuhr"), ASR("العصر", "عصر", "asr"), MAGHRIB("المغرب", "مغرب", "maghrib"), ISHA("العشاء", "العشا", "عشاء", "isha")
    }

    /** Kinds of places the nearby search knows: the words that name them, what is searched for, and the answer's word. */
    enum class Place(val label: Int, val ar: String, val en: String, vararg val keys: String) {
        FUEL(R.string.place_fuel, "محطة بنزين", "petrol station", "بنزين", "البنزين", "بانزين", "البانزين", "محطه", "المحطه", "محطات", "وقود", "الوقود", "petrol", "gas station", "fuel"),
        PHARMACY(R.string.place_pharmacy, "صيدلية", "pharmacy", "صيدليه", "الصيدليه", "صيدليات", "pharmacy", "drugstore"),
        RESTAURANT(R.string.place_restaurant, "مطعم", "restaurant", "مطعم", "المطعم", "مطاعم", "جوعان", "جوعانه", "جوعانين", "restaurant"),
        CAFE(R.string.place_cafe, "كوفي", "cafe", "كوفي", "الكوفي", "قهوه", "القهوه", "مقهى", "المقهى", "كافيه", "cafe", "coffee"),
        HOSPITAL(R.string.place_hospital, "مستشفى", "hospital", "مستشفى", "المستشفى", "مستشفيات", "طوارئ", "الطوارئ", "hospital", "emergency"),
        MOSQUE(R.string.place_mosque, "مسجد", "mosque", "مسجد", "المسجد", "جامع", "الجامع", "مصلى", "mosque"),
        ATM(R.string.place_atm, "صراف", "ATM", "صراف", "الصراف", "بنك", "البنك", "atm", "bank"),
        SUPERMARKET(R.string.place_supermarket, "سوبرماركت", "supermarket", "سوبرماركت", "السوبرماركت", "سوبر ماركت", "بقاله", "البقاله", "تموينات", "supermarket", "grocery"),
        HOTEL(R.string.place_hotel, "فندق", "hotel", "فندق", "الفندق", "فنادق", "hotel"),
        CARWASH(R.string.place_carwash, "مغسلة سيارات", "car wash", "مغسله", "المغسله", "غسيل سيارات", "car wash"),
        GARAGE(R.string.place_garage, "ورشة سيارات", "car repair", "ورشه", "الورشه", "ميكانيكي", "بنشر", "البنشر", "مبنشر", "مبنشره", "garage", "mechanic");
    }

    /** What people talk of among themselves: on a name the ear was not sure of, none of these is done. */
    val talkedOf: Boolean get() = this is Call || this is SearchPlace || this is Nearby || this is PlaySong || this is OpenApp || this is Open || this is Hello || (this is Again && to != null) || this === Thanks || this === Help || this === NotYet || this === Cancel

    /** Nothing could follow it that made it another request ("شغّل" may go on with a song's name, "ودني" with a place): it is done as soon as its words stand still ([Amri]), before the recogniser says it has heard the end. */
    val closed: Boolean get() = when (this) {
        Play, OpenMusic, OpenMaps, Cancel, NotYet, is SearchPlace, is OpenApp, is PlaySong, is Call, is Open, is Hello -> false
        is Again -> to == null
        is Air -> ask != AirAsk.ASK && ask != AirAsk.SET && ask != AirAsk.FAN_SET // ("على ثنين" may go on: "وعشرين")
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
            "اتصل", "دق", "غير", "اكتم", "حط", "شيل", "خل", "انهي", "الغ").map { normalize(it) }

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

        /** What a recogniser writes in two words and is one, "ودي لي" for "ودني", and the other way round, "لأقرب", "لمحطة". */
        private fun tidy(words: List<String>): List<String> {
            val out = ArrayList<String>(words.size)
            for ((i, wd) in words.withIndex()) {
                val last = out.lastOrNull()
                if (last == "ودي" && (wd == "لي" || wd == "لنا")) out[out.size - 1] = "ودني"
                else out.add(if (i > 0 && wd.length > 2 && wd[0] == 'ل' && wd.substring(1).let { it in NEAREST_WORDS || it in KINDS || it in PLACE_HEADS }) wd.substring(1) else wd)
            }
            return out
        }

        private val KINDS by lazy { Place.values().flatMap { p -> p.keys.map { normalize(it) } }.toSet() }

        /** What a place's name begins with ("ودني لبيت أبوي"). */
        private val PLACE_HEADS = setOf("بيت", "مطار", "شارع", "حي", "جامعه", "مدرسه", "مول", "سوق", "طريق", "دوار", "محل", "شقه", "استراحه", "برج")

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
            "كلم", "دق", "اتصل", "كبر", "صغر", "هدي", "قوي", "نهي", "لغي")

        /** What he said without the name before it, as it was written; empty while there is only the name. */
        fun withoutName(heard: String): String = heard.trim().split(' ').let { w -> w.drop(CallName.lead(w.map { normalize(it) })) }.joinToString(" ")

        fun parse(text: String): Command? {
            val t = plainly(tidy(CallName.uncalled(normalize(text).split(' ')))).joinToString(" ")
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
            heardOf(words)?.let { return it }
            val greeted = words.filter { CallName.lead(listOf(it)) == 0 } // ("هلا سندباد")
            Greeting.values().firstOrNull { g -> greeted.all { it in g.words } && greeted.any { it != "يا" && it != "الله" && it != "انت" && it != "وش" && it != "you" } }?.let { return Hello(it) }
            // "الغ الكتم" takes the mute away (and does not cancel)
            if (has("الكتم") && has("فك", "الغ", "الغاء", "شيل", "وقف", "رجع")) return Unmute
            // the trip, not this request: "وقف الملاحة", "الغ الرحلة"
            if ((has("الملاحه", "ملاحه", "الرحله", "رحله", "رحلتي", "الاتجاهات", "المشوار", "مشوار", "التوجيه", "المسار", "navigation", "directions", "trip", "route") || word("الطريق")) &&
                (stop || word("الغ", "الغي", "الغيها", "الغاء", "لغي", "انه", "انهي", "انهيها", "انهاء", "نهي", "انتهي", "خلص", "خلصنا", "خلاص", "كنسل", "كنسلي", "اقفل", "قفل", "cancel", "end", "finish"))) return StopTrip
            if (t == "وصلنا" || t == "خلاص وصلنا" || t == "وصلنا خلاص") return StopTrip
            if (word("خلاص", "الغاء", "الغ", "cancel", "انسى", "انساها") || t == "لا" || t == "بس" || t.contains("ولا شي") || t.contains("لا شي") ||
                t.contains("مابي شي") || t.contains("ما ابي شي") || t.contains("لا شكرا") || t.contains("never mind")) return Cancel
            if (t in THANKED) return Thanks
            if (words.size <= 4 && (word("شكرا", "مشكور", "تسلم", "thanks") || t.contains("يعطيك العافيه") || t.contains("thank you"))) return Thanks
            if (words.size <= 4 && (word("اسمك", "يسمونك") || (word("انت") && word("مين", "من", "منو", "منهو"))) || t.contains("who are you") || t.contains("your name")) return Who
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
            if (ask && has("الاغنيه", "اغنيه", "هالاغنيه", "يغني", "يغنيها", "المغني", "المطرب", "الفنان", "شغال", "song", "singer", "sings", "playing") || has("من يغني", "من المغني", "من الفنان", "من المطرب")) return NowPlaying
            if (much && has("نوصل", "اوصل", "بنوصل", "بوصل", "الوصول")) return Eta
            if (has("كم باقي", "كم بقي", "كم باقي على", "متى اوصل", "متى نوصل", "متى بنوصل", "متى بوصل", "وقت الوصول", "كم المسافه", "كم يبعد", "كم تبعد",
                    "how far", "how long", "eta", "when will", "arrive")) return Eta
            if (has("التاريخ", "تاريخ", "date") || t.contains("وش اليوم") || t.contains("اليوم كم") || t.contains("اي يوم") || t.contains("what day")) return Date

            // (its seats are no air)
            if (words.any { it in SEATS } && has("شغل", "طف", "سكر", "وقف", "تدفي", "تبريد", "التدفي", "التبريد", "سخن", "دف", "برد", "heat", "cool")) return NotYet
            if (words.size <= 3 && (t.contains("ما اسمع") || t.contains("ما نسمع") || word("مااسمع", "مانسمع"))) return VolumeStep(true)
            air(t, words, ::has, ::word, up, down, stop)?.let { return it }

            // the screen
            if (has("الوضع", "وضع", "mode") || (has("الشاشه", "خله", "خلها", "خليها") && has("ليلي", "نهاري", "غامق", "فاتح"))) {
                if (has("ليل", "الليل", "ليلي", "الليلي", "غامق", "الغامق", "داكن", "الداكن", "مظلم", "dark", "night")) return DayNight(true)
                if (has("نهار", "النهار", "نهاري", "النهاري", "فاتح", "الفاتح", "light", "day")) return DayNight(false)
                if (has("تلقائي", "التلقائي", "اوتو", "auto")) return DayNight(null)
            }
            if (has("الشاشه", "screen") && has("طف", "سكر", "اقفل", "off")) return ScreenOff
            if (has("الشاشه", "screen") && has("شغل", "افتح", "فتح", "ولع", "on") && words.size <= 3) return ScreenOn
            val glaring = has("الشاشه", "screen") && word("ساطعه", "ساطع", "عاليه", "قويه", "مزعجه", "bright")
            if (has("الاضاءه", "اضاءه", "الاضائه", "اضائه", "الاضاه", "السطوع", "سطوع", "brightness", "brighter", "dimmer", "dim") ||
                (has("الشاشه", "screen") && (up || down || glaring || has("نور", "خافت", "ضعيفه", "باهت")))) {
                val n = number(words)
                return when {
                    has("للاخر", "للاخير", "على الاخر", "اعلى شي", "full", "max") -> Brightness(true, level = 100)
                    has("نص", "half") -> Brightness(true, level = 50)
                    n != null -> Brightness(true, level = n.coerceIn(0, 100))
                    down || glaring || has("dimmer", "dim", "غامق", "اغمق") -> Brightness(false)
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
            // ("أبي أروح البيت", "رجعني البيت", "أبي البيت")
            val back = word("اروح", "بروح", "ارجع", "برجع", "نرجع", "رجعني", "رجعنا", "ارجعني")
            if (has("البيت", "بيتي", "المنزل", "home") && !has("home screen") && (go || back || (words.size > 1 && words.filter { it !in LEADING }.size == 1))) return Navigate(true)
            if (has("الدوام", "الشغل", "العمل", "work") && (go || back)) return Navigate(false)
            val dest = if (!go) null else after(words, "ودني", "وادني", "وادمي", "ودمي", "وديني", "ودنا", "ودينا", "خذني", "خذنا", "وصلني", "وصلنا", "روح", "نروح", "رح", "take", "go", "navigate",
                drop = setOf("على", "الى", "الي", "لين", "عند", "me", "to", "the", "يا", "لي"))
            // (a university is no mosque: "جامعة" starts like "جامع")
            // "ودني محطة الدريس الأقرب", "وين أقرب بنده": which one is said already, and what is left is the name
            val near = word(*NEAREST)
            val sought = (dest ?: if (near) after(words, "اقرب", "nearest", "closest", drop = NEAR_FILLERS) else null)?.let { d ->
                if (!near) d else d.split(' ').filter { it !in NEAREST_WORDS }.dropLastWhile { it in NEAR_FILLERS }.dropWhile { it in NEAR_FILLERS }.joinToString(" ").ifEmpty { null }
            }
            Place.values().firstOrNull { p -> has(*p.keys) && !(p == Place.MOSQUE && word("جامعه", "الجامعه") && !has("مسجد", "المسجد")) }?.let { p ->
                // "ودني مستشفى الموسى" names a place, which is not the nearest of its kind: that goes on below as a place
                val kind = p.keys.flatMap { normalize(it).split(' ') } + KIND_FILLERS
                val named = sought != null && !has("قريب من", "قريبه من") && sought.split(' ').any { d -> d !in NEAR_FILLERS && kind.none { d.startsWith(it) } }
                // "وين أقرب محطة"; also the kind alone ("صيدلية؟"), or with "أبي" / "ودني"
                if (!named && (go || words.size <= 3 || has("اقرب", "قريب", "وين", "دور", "ابي", "ابغى", "ابغي", "فيه", "find", "nearest", "nearby", "where", "need"))) return Nearby(p, go)
            }
            if (sought != null && !mapsWord(sought)) return SearchPlace(sought, near)
            // ("ماب" only as a whole word: "مابي" is "I don't want")
            val maps = has("الملاحه", "ملاحه", "الخريطه", "خريطه", "الخرايط", "الخرائط", "خرائط", "navigation", "maps", "gps") ||
                word("الماب", "ماب", "map")
            if (maps) return if (stop) null else OpenMaps // "طف الخريطة": not a request it knows, and not "open the map"
            if (t in WHERE) return OpenMaps
            if (has("الرئيسيه", "الشاشه الرئيسيه", "home screen") || t == "رجوع" || t == "ارجع") return HomeScreen
            if (word("الكلمات", "كلمات", "lyrics") && words.size <= 3) return OpenMusic // (they are on its screen)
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
            if ((stop || up || down || has("قفل", "اقفل")) && words.any { carWord(it) }) return NotYet

            // music: stopping first ("طف الموسيقى" stops it, it does not open it)
            if (stop) return Pause
            if (has("بلوتوث", "البلوتوث", "bluetooth")) return BluetoothMusic
            if (has("الموسيقى", "موسيقى", "الموسيقي", "موسيقي", "الاغاني", "اغاني", "ميوزك", "music") && !has("الاغنيه", "اغنيه")) return OpenMusic
            if (has("غير") && words.drop(1).any { it !in SONG_WORDS }) return null // "غيّر لغة الشاشة": not the song
            if (has("غير", "غيرها", "التاليه", "التالي", "الجايه", "الجاي", "اللي بعد", "الي بعد", "بعدها", "طوفها", "next", "skip")) return Next
            if (has("اللي قبل", "الي قبل", "قبلها", "السابقه", "السابق", "اللي فاتت", "رجعها", "previous", "back") || (has("رجع") && has("الاغنيه", "اغنيه")) ||
                (words.size <= 4 && (word("عيدها", "كررها", "اعدها") || (word("عيد", "كرر", "اعد") && has("الاغنيه", "اغنيه", "المقطع"))))) return Previous // (it starts again)
            val on = words.indexOfFirst { it in CARRY_ON || it.removePrefix("و") in CARRY_ON }
            if (has("شغل", "play") || word("حط", "حطي", "حطلي", "حطيلي") || (on >= 0 && words.drop(on + 1).all { it in SONG_WORDS || it in FILLERS })) {
                return played(after(words, "شغل", "شغلي", "شغللي", "حط", "حطي", "play", drop = FILLERS))
            }
            return null
        }

        /** What "play [q]" means. */
        private fun played(q: String?): Command = when {
            q == null -> Play
            carWord(q) -> NotYet // "شغل الماسحات": not a song, and nothing the unit can do
            q in RADIO -> OpenApp("الراديو")
            APPS.any { TextMatch.score(it, q) >= 0.9 } -> OpenApp(q) // "شغل يوتيوب", "شغل الراديو"
            else -> PlaySong(q)
        }

        /** "سمعني عبادي", "أبي أسمع عبادي". ("اسمع" alone is how one begins to talk.) */
        private fun heardOf(words: List<String>): Command? {
            val i = words.indexOfFirst { it in LET_HEAR || it in HEAR }
            if (i !in 0..3 || !words.take(i).all { it in LEADING || it in WANT }) return null
            if (words[i] in HEAR && words.take(i).none { it in WANT }) return null
            return played(words.drop(i + 1).dropWhile { it in FILLERS }.dropLastWhile { it in FILLERS }.joinToString(" ").ifEmpty { null })
        }

        private val LET_HEAR = setOf("سمعني", "سمعنا", "سمعيني")
        private val HEAR = setOf("اسمع", "نسمع")
        private val WANT = setOf("ابي", "ابغي", "ودي", "نبي", "نبغي", "ودنا", "حاب")
        private val RADIO = setOf("الاف ام", "اف ام", "الافم", "fm")
        private val THANKED = setOf("الله يعافيك", "ما قصرت", "ماقصرت", "كفو", "كفو عليك", "احسنت", "الله يسلمك")
        private val WHERE = setOf("وين انا", "انا وين", "وين حنا", "وين احنا", "وين انا فيه", "وين حنا فيه", "وين احنا فيه", "وين موقعي", "موقعي", "where am i")
        private val SEATS = setOf("المقعد", "مقعد", "المقاعد", "مقاعد", "المرتبه", "مرتبه", "المراتب", "مراتب", "الكرسي", "كرسي", "الكراسي", "seat", "seats")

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
         * The car's air, or null when the words are about something else. "المكيف" up and down is its strength, the fan, unless degrees are named; "على" a small number is a level of the fan, a big one the
         * temperature.
         */
        private fun air(t: String, words: List<String>, has: (Array<out String>) -> Boolean, word: (Array<out String>) -> Boolean, up: Boolean, down: Boolean, stop: Boolean): Command? {
            fun h(vararg k: String) = has(k)
            fun w(vararg k: String) = word(k)
            if (h("انوار", "الانوار", "نور", "النور", "لمبات", "اللمبات", "كشاف", "الكشاف")) return null // (the fog's lamps are no fog on the glass)
            val unit = h("المكيف", "مكيف", "التكييف", "تكييف", "التكيف", "الكنديشن", "كنديشن", "البراد", "air con", "aircon", "climate") || w("ac", "a/c")
            val fan = h("المروحه", "مروحه", "المراوح", "fan")
            val blow = w("الهوا", "هوا", "الهواء", "هواء", "الهوي") // (whole words: "هواوي", "هواتف")
            val heat = h("الحراره", "حراره", "temperature") && !h("المحرك", "المكينه", "المويه", "الماي", "الزيت", "برا", "بره", "الجو", "outside", "engine")
            val off = stop || h("اقفل", "قفل", "off")
            /** Of what is switched: which way was said, if one was. */
            fun which(on: Boolean): Float? = if (off) 0f else if (on) 1f else null

            if ((unit || fan) && w("اوتو", "تلقائي", "التلقائي", "اوتوماتيك", "auto")) return NotYet
            if (!unit && !fan && !blow && h("اغنيه", "الاغنيه", "اغاني", "الاغاني", "song")) return null // "شغل أغنية بردان"
            if (h("بخار", "البخار", "ضباب", "الضباب", "غباش", "الغباش", "مغبش", "مضبب", "defrost", "defog", "demist") || ((blow || unit) && h("الزجاج", "القزاز", "الجام"))) return Air(AirAsk.FRONT, to = which(true))
            if (blow || unit) {
                // ("سكر الهوا الخارجي" is the same as "شغل الهوا الداخلي")
                if (h("خارجي", "الخارجي", "outside")) return Air(AirAsk.INSIDE, to = if (off) 1f else 0f)
                if (h("داخلي", "الداخلي", "تدوير", "دور", "inside", "recirculat")) return Air(AirAsk.INSIDE, to = which(true))
            }
            if ((blow || unit || fan) && h("اتجاه", "وجه", "الوجه", "رجول", "الرجول", "رجل", "قدم", "القدم", "feet", "face", "direction")) {
                val face = h("وجه", "الوجه", "face")
                val feet = h("رجول", "الرجول", "رجل", "قدم", "القدم", "feet")
                return Air(AirAsk.WAY, to = if (face && feet) 1f else if (face) 0f else if (feet) 2f else null)
            }
            if (h("التبريد", "تبريد", "الكمبروسر", "كمبروسر", "الكمبرسر", "الكمبريسر", "compressor", "cooling"))
                return if (up) Air(AirAsk.COLDER, FEW) else if (down) Air(AirAsk.WARMER, FEW) else Air(AirAsk.COOL, to = which(h("شغل", "افتح", "فتح", "ولع", "on", "start")))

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
            // ("على اثنين وعشرين ونص"; "22.5" comes as two numbers)
            val set = n?.takeIf { it in MOST + 1..HOTTEST }?.let { d -> if (h("نص", "ونص", "نصف", "ونصف") || words.zipWithNext().any { (a, b) -> b == "5" && a.endsWith("$d") }) d + .5f else d.toFloat() }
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
                if (fan && n != null) return if (n == 0) Air(AirAsk.OFF) else Air(AirAsk.FAN_SET, to = n.coerceAtMost(MOST).toFloat())
            }
            if (heat || (unit && (degrees || set != null))) {
                if (set != null) return Air(AirAsk.SET, to = set)
                if (!up && !down) return Air(AirAsk.ASK)
                return Air(if (up) AirAsk.WARMER else AirAsk.COLDER, steps)
            }
            if (unit) {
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
                if (n != null && n in 1..MOST) return Air(AirAsk.FAN_SET, to = n.toFloat()) // "خل المكيف على ثلاثة"
                if (h("شغل", "افتح", "فتح", "ولع", "on", "start")) return Air(AirAsk.ON)
                return if (words.size <= 3) Air(AirAsk.ASK) else null
            }
            // how he feels, and the verbs: "حرّان", "الجو بارد", "برّد السيارة"
            if (w("حران", "حرانه", "حرانين", "محتر", "محتره", "محترين") || (words.size <= 4 && (w("حر", "الحر", "حاره", "hot") || t == "حار" || (w("حار") && h("الجو", "المكان", "السياره", "هنا"))))) return Air(AirAsk.COLDER, steps.coerceAtLeast(FEW))
            if (w("بردان", "بردانه", "بردانين", "متجمد", "متجمده", "متجمدين", "صقيع") || (words.size <= 4 && (w("بارد", "بارده", "cold", "freezing") || t.contains("الجو برد") || t.contains("برد مره") || t.contains("فيه برد")))) return Air(AirAsk.WARMER, steps.coerceAtLeast(FEW))
            if (cool) return Air(AirAsk.COLDER, steps)
            if (warm) return Air(AirAsk.WARMER, steps)
            return null
        }

        /** Steps when none are named, when "a lot" is, and all there are. */
        private const val FEW = 2
        private const val MUCH = 4
        private const val MOST = 8
        /** More is no temperature one asks a car for. */
        private const val HOTTEST = 40

        /** "بعد", "كمان شوي", "زود": nothing but more of what was. */
        private fun again(words: List<String>, up: Boolean, down: Boolean): Command? {
            setIt(words)?.let { return it }
            if (words.size > 3) return null
            if (words.all { it in MORE } && words.any { it !in LITTLE }) return Again(null)
            if ((up || down) && words.all { w -> w in MORE || STEP.any { w == it || w == it + "ه" || w == it + "ها" } }) return Again(up)
            return null
        }

        /** "خله على 22", "نزلها لعشرين", "على 21 ونص": no word of what, and it is what was spoken of. */
        private fun setIt(words: List<String>): Command? {
            if (words.size !in 2..7 || (words[0] !in IT && words[0] != "علي")) return null
            val rest = words.filter { it !in IT && it !in IT_FILLERS }
            val half = rest.any { it in HALF }
            val said = rest.filter { it !in HALF }
            if (said.isEmpty() || said.any { number(listOf(it)) == null }) return null
            val n = number(said) ?: return null
            return Again(null, if (half || (said.size == 2 && said[1] == "5" && said[0] == "$n")) n + .5f else n.toFloat())
        }

        private val IT = listOf("خل", "خلي", "حط", "نزل", "ارفع", "رفع", "زود", "قصر", "وطي", "سو").flatMap { listOf(it + "ه", it + "ها") }.toSet()
        private val IT_FILLERS = setOf("علي", "الي", "لين", "لي", "درجه", "درجات", "شوي", "يا")
        private val HALF = setOf("نص", "ونص", "نصف", "ونصف")

        private val LITTLE = setOf("شوي", "شويه", "ايه", "اي")
        private val MORE = LITTLE + setOf("بعد", "كمان", "اكثر", "زياده", "ثاني", "ثانيه", "مره", "again", "more", "once")
        private val STEP = listOf("ارفع", "نزل", "قصر", "وطي", "خفف", "زود", "زيد", "قوي", "علي", "عل", "هد", "هدي", "قلل", "up", "down")

        private val CALL = setOf("اتصل", "اتصلي", "دق", "دقي", "كلم", "كلملي", "كلمي", "call", "dial", "phone")
        private val CALL_FILLERS = setOf("على", "علي", "ب", "في", "لي", "رقم", "برقم", "جوال", "يا", "to", "the", "me")

        /** What one asks a car for that this one does not let the unit do. */
        private val CAR = listOf("السياره", "المحرك", "المكينه", "الباب", "الابواب", "الشباك", "شباك", "الشبابيك", "النوافذ", "القزاز", "الزجاج", "فتحه السقف", "السقف", "البانوراما", "الدفايه", "الدفايات", "الماسحات", "المساحات", "الانوار", "النور", "الفلاشر",
            "الفلشر", "الليتات", "ليتات", "الليت", "الليتين", "اللمبات", "الكشافات", "القفل", "الشنطه", "المراتب", "المرايا", "windows", "window", "sunroof", "wipers", "lights").map { normalize(it) }

        private fun carWord(s: String) = s in CAR || CAR.any { s.startsWith("$it ") }

        /** Apps one "plays" ("شغل يوتيوب"). */
        private val APPS = listOf("يوتيوب", "youtube", "الراديو", "راديو", "radio", "انغامي", "anghami", "سبوتيفاي", "spotify", "شاهد", "نتفلكس", "netflix", "الكاميرا", "كاميرا", "camera")

        private val NEAREST = arrayOf("اقرب", "الاقرب", "قريب", "قريبه", "القريب", "القريبه", "nearest", "closest", "nearby")
        private val NEAREST_WORDS = NEAREST.toSet()

        /** Words round "the nearest ..." that are no part of its name. */
        private val NEAR_FILLERS = setOf("لي", "لنا", "مني", "منا", "من", "هنا", "هني", "عندي", "عندنا", "حولي", "حولنا", "الحين", "واحد", "وحده", "على", "علي", "طريقي", "طريقنا", "الطريق", "to", "me", "us", "the", "here", "a", "an", "around")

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
