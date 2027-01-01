package com.abdllh.aura.voice

import com.abdllh.aura.voice.Command.Air
import com.abdllh.aura.voice.Command.AirAsk.*
import com.abdllh.aura.voice.Command.Again
import com.abdllh.aura.voice.Command.Brightness
import com.abdllh.aura.voice.Command.Call
import com.abdllh.aura.voice.Command.DayNight
import com.abdllh.aura.voice.Command.Navigate
import com.abdllh.aura.voice.Command.Nearby
import com.abdllh.aura.voice.Command.Open
import com.abdllh.aura.voice.Command.OpenApp
import com.abdllh.aura.voice.Command.Panel
import com.abdllh.aura.voice.Command.Place
import com.abdllh.aura.voice.Command.PlaySong
import com.abdllh.aura.voice.Command.PrayerTime
import com.abdllh.aura.voice.Command.Salah
import com.abdllh.aura.voice.Command.SearchPlace
import com.abdllh.aura.voice.Command.VolumeSet
import com.abdllh.aura.voice.Command.VolumeStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the sentences are taken for. They are written as the recogniser writes them, mostly without the marks. */
class CommandTest {
    private fun all(vararg said: Pair<String, Command?>) {
        val wrong = said.mapNotNull { (s, want) -> Command.parse(s).let { got -> if (got == want) null else "$s: $got, not $want" } }
        assertEquals(wrong.joinToString("\n"), 0, wrong.size)
    }

    private fun each(want: Command?, vararg said: String) = all(*said.map { it to want }.toTypedArray())

    @Test fun theAirOnAndOff() {
        each(Air(ON), "شغل المكيف", "شغّل المكيف", "شغل التكييف", "افتح المكيف", "شغل لي المكيف", "شغل المكيف على البارد", "سندباد شغل المكيف", "turn on the ac", "شغل المروحة")
        each(Air(OFF), "طف المكيف", "طفي المكيف", "سكر المكيف", "وقف المكيف", "اقفل المكيف", "طف التكييف", "طفي المروحة", "turn off the ac")
    }

    @Test fun warmerAndColder() {
        each(Air(COLDER, 2), "برّد المكيف", "سندباد بر", "بر المكيف", "زوّد البرودة", "زيد البرودة", "برّد علينا", "أبرد")
        each(Air(COLDER, 1), "برّد المكيف شوي")
        each(Air(WARMER, 2), "دفّي المكيف", "خفف البرودة")
        each(Air(COLDER, 2), "برد", "برّد السيارة", "بردها", "نزل الحرارة", "خفض الحرارة", "قلل الحرارة", "وطي الحرارة", "انا حران", "الجو حر", "حر", "نزل درجة الحرارة درجتين", "المكيف حار", "قصر الحرارة")
        each(Air(WARMER, 2), "دفي", "دفي السيارة", "دفيها", "ارفع الحرارة", "زود الحرارة", "زيد الحرارة", "انا بردان", "الجو بارد", "سخن السيارة", "ارفع الحرارة درجتين", "المكيف بارد مرة")
        each(Air(COLDER, 1), "برد شوي", "نزل الحرارة درجة", "نزل الحرارة شوي")
        each(Air(WARMER, 1), "دفي شوي", "ارفع الحرارة درجة وحدة")
        all("نزل الحرارة ثلاث درجات" to Air(COLDER, 3), "ارفع الحرارة 4" to Air(WARMER, 4), "نزل الحرارة للاخير" to Air(COLDER, 8), "حر مرة اليوم" to Air(COLDER, 4))
    }

    /** The car never says what it stands at: nothing can be set to a number. */
    @Test fun aTemperatureByItsNumber() {
        each(Air(ASK), "خل الحرارة على عشرين", "حط المكيف على 22", "حط المكيف على اثنين وعشرين", "نزل المكيف على ١٨", "كم درجة المكيف", "المكيف", "خل المروحة على ثلاثة", "كم الحرارة")
    }

    @Test fun theFan() {
        each(Air(FAN_UP, 2), "زود المروحة", "ارفع المروحة", "زيد المروحة", "قوي المروحة", "علي المروحة", "علّي المروحة", "قوي المكيف", "زود المكيف", "قوي الهوا", "زود الهواء", "المكيف ضعيف", "ارفع المكيف")
        each(Air(FAN_DOWN, 2), "قصر المروحة", "نزل المروحة", "خفف المروحة", "وطي المروحة", "قصر المكيف", "خفف المكيف", "هدي المكيف", "خفف الهوا", "قلل المروحة", "المكيف قوي", "المروحة عالية", "نزل المكيف")
        each(Air(FAN_UP, 8), "شغل المكيف على الاخير", "المكيف على الاخر", "المروحة على الأخير")
        each(Air(FAN_UP, 1), "زود المروحة شوي", "زود المكيف شوي")
    }

    @Test fun whereTheAirGoes() {
        each(Air(INSIDE), "هوا داخلي", "شغل الهوا الداخلي", "الهواء الداخلي", "سكر الهوا الخارجي", "دور الهوا")
        each(Air(FRONT), "شيل البخار", "امسح البخار", "بخار الزجاج", "شغل بخار الزجاج", "الزجاج مغبش", "حط الهوا على الزجاج", "شيل الضباب")
        each(Air(WAY), "غير اتجاه الهوا", "اتجاه الهوا", "الهوا على وجهي", "الهوا على رجولي")
        each(Air(COOL), "شغل التبريد", "طف الكمبروسر")
    }

    /** What only sounds like the air, and was asked of something else. */
    @Test fun notTheAir() {
        all("شغل أغنية بردان" to PlaySong("بردان"), "شغل أغنية الليل بارد" to PlaySong("الليل بارد"), "شغل الانوار" to Command.NotYet, "افتح هواوي" to OpenApp("هواوي"),
            "كم درجة الحرارة برا" to null, "الحرارة عالية برا" to null, "المروحة تطلع صوت" to null, "ارفع رجولك" to null)
    }

    @Test fun theSound() {
        each(VolumeStep(true), "ارفع الصوت", "علي الصوت", "علّي الصوت", "زود الصوت", "ارفع الصوت شوي", "كبر الصوت", "قوي الصوت", "الصوت واطي", "الصوت ضعيف")
        each(VolumeStep(false), "قصر الصوت", "قصّر الصوت", "نزل الصوت", "وطي الصوت", "خفف الصوت", "قصر الصوت شوي", "خفض الصوت", "هدي الصوت", "الصوت عالي مرة", "الصوت قوي")
        all("خل الصوت على عشرين" to VolumeSet(20), "ارفع الصوت خمس درجات" to VolumeStep(true, 5), "قصر الصوت درجتين" to VolumeStep(false, 2), "ارفع الصوت للأخير" to Command.VolumeMax)
        each(Command.Mute, "اكتم الصوت", "اكتم", "سكر الصوت", "طف الصوت")
    }

    @Test fun theMusic() {
        each(Command.Next, "الأغنية التالية", "التالي", "التالية", "غير الأغنية", "غيرها", "اللي بعدها", "الأغنية اللي بعدها", "الجاية", "طوفها", "غير هالاغنية")
        each(Command.Previous, "الأغنية السابقة", "السابقة", "السابق", "اللي قبلها", "الأغنية اللي قبلها", "رجعها", "رجع الأغنية")
        each(Command.Pause, "وقف الأغنية", "وقف", "وقفها", "طف الأغنية", "طفها", "وقف الموسيقى", "اسكت")
        each(Command.Play, "شغل الأغنية", "شغل", "كمل", "كمل الأغنية", "شغلها")
        each(Command.NowPlaying, "وش الأغنية", "وش اسم الأغنية", "مين يغني", "وش هالأغنية", "مين المغني")
        all("شغل أغنية سكر محلي" to PlaySong("سكر محلي"), "شغل لي أغنية حلوة" to Command.Play, "شغل أغاني محمد" to PlaySong("محمد"), "شغل أغنية يا ليل وينك" to PlaySong("ليل وينك"), "شغل يوتيوب" to OpenApp("يوتيوب"), "غير لغة الشاشة" to null, "غير الخلفية" to null)
    }

    @Test fun placesAndTrips() {
        each(Navigate(true), "ودني البيت", "وديني البيت", "خذني البيت", "روح البيت", "ودنا البيت", "ودني للبيت")
        each(Navigate(false), "ودني الدوام", "وديني الدوام", "خذني الدوام", "ودني الشغل")
        each(Nearby(Place.FUEL), "أقرب محطة", "أقرب محطة بنزين", "وين أقرب محطة", "ودني أقرب محطة", "ابي محطة بنزين")
        each(Command.StopTrip, "وقف الملاحة", "ألغ الرحلة", "سكر الملاحة", "طف الملاحة", "وقف الرحلة")
        each(Command.OpenMaps, "افتح الخريطة", "الخريطة", "وريني الخريطة", "افتح الخرايط")
        each(Command.Eta, "كم باقي ونوصل", "متى نوصل", "كم الساعة نوصل", "كم باقي")
        all("ودني المطار" to SearchPlace("المطار"), "سندباد وادمي المطار" to SearchPlace("المطار") /* as the recogniser wrote it once */, "وديني كورنيش الدمام" to SearchPlace("كورنيش الدمام"), "خذني شارع التحلية" to SearchPlace("شارع التحليه"))
    }

    @Test fun theScreen() {
        each(Command.ScreenOff, "طف الشاشة", "سكر الشاشة", "طفي الشاشة")
        each(Command.HomeScreen, "الشاشة الرئيسية", "الرئيسية", "ارجع للرئيسية")
        each(DayNight(true), "الوضع الليلي", "شغل الوضع الليلي", "حط الوضع الغامق", "خل الشاشة ليلي", "dark mode")
        each(DayNight(false), "الوضع النهاري", "خلها فاتح")
        all("الوضع التلقائي" to DayNight(null), "نزل الإضاءة" to Brightness(false), "ارفع الإضاءة" to Brightness(true), "الإضاءة على خمسين" to Brightness(true, level = 50))
        each(Open(Panel.SETTINGS), "الإعدادات", "افتح الإعدادات")
        each(Open(Panel.APPS), "التطبيقات", "افتح التطبيقات", "وريني التطبيقات")
        each(Open(Panel.PHONE), "افتح الجوال", "الاتصال", "اتصل")
    }

    @Test fun callingSomebody() {
        all("اتصل على أبوي" to Call("ابوي"), "اتصل على أخوي فهد" to Call("اخوي فهد"), "دق على سعد" to Call("سعد"), "كلم أحمد" to Call("احمد"), "اتصل على علي" to Call("علي"), "اتصل بمحمد" to Call("بمحمد"),
            "call ahmed" to Call("ahmed"), "اتصل برقم 0500000000" to Call("0500000000"))
    }

    @Test fun whatItIsAsked() {
        each(Command.Time, "كم الساعة", "الساعة كم", "كم الوقت")
        each(PrayerTime(null), "متى الصلاة", "كم باقي على الصلاة", "متى الأذان", "متى يأذن")
        all("متى صلاة المغرب" to PrayerTime(Salah.MAGHRIB), "متى يأذن العصر" to PrayerTime(Salah.ASR), "متى الفجر" to PrayerTime(Salah.FAJR), "كم باقي على العشاء" to PrayerTime(Salah.ISHA))
        each(Command.Speed, "كم السرعة", "كم سرعتي")
        each(Command.Fuel, "كم باقي بنزين", "كم البنزين", "باقي بنزين")
        each(Command.Doors, "فيه باب مفتوح", "الشنطة مفتوحة", "الباب مسكر")
        each(Command.Help, "وش تقدر تسوي", "ساعدني", "ايش تعرف تسوي")
        each(Command.Who, "وش اسمك", "مين انت")
        each(Command.Date, "كم تاريخ اليوم", "وش اليوم", "كم التاريخ")
        each(Command.Cancel, "خلاص", "لا خلاص", "ولا شي", "لا شي", "انسى", "لا")
    }

    @Test fun whatTheCarDoesNotLetItDo() =
        each(Command.NotYet, "افتح الشباك", "نزل الشباك", "سكر الشباك", "افتح فتحة السقف", "شغل الماسحات", "شغل الأنوار", "طف الأنوار", "افتح الباب", "طف السيارة", "نزل القزاز")

    @Test fun onceMore() {
        each(Again(null), "كمان", "بعد", "بعد شوي", "مرة ثانية", "أكثر", "كمان شوي")
        each(Again(true), "زود", "ارفع شوي", "زوده", "علي", "زود كمان")
        each(Again(false), "نزل", "قصر شوي", "خفف", "نزله بعد")
    }

    @Test fun severalInOneSentence() {
        fun several(said: String, vararg want: Command) = assertEquals(said, want.toList(), Command.parseAll(listOf(said)))
        several("نزل الحرارة وشغل أغنية", Air(COLDER, 2), Command.Play)
        several("قصر الصوت ونزل الحرارة", VolumeStep(false), Air(COLDER, 2))
        several("سندباد بر وارفع الصوت", Air(COLDER, 2), VolumeStep(true, 3))
        several("برّد المكيف وشغل أغنية الليل", Air(COLDER, 2), PlaySong("الليل"))
        several("برد السيارة وودني البيت", Air(COLDER, 2), Navigate(true))
        several("نزل الحرارة والصوت", Air(COLDER, 2), VolumeStep(false))
        several("شغل المكيف ونزل الحرارة درجتين وشغل أغنية الليل", Air(ON), Air(COLDER, 2), PlaySong("الليل"))
        several("شغل أغنية الليل وقصر الصوت", PlaySong("الليل"), VolumeStep(false))
        several("غرندايزر طف المكيف وافتح الشباك", Air(OFF), Command.NotYet)
        several("ودني المطار وبعدين برد السيارة", SearchPlace("المطار"), Air(COLDER, 2))
        // an "and" that belongs to a name
        several("شغل أغنية ليل وينك", PlaySong("ليل وينك"))
        several("شغل أغنية وينك وسكر الباب", PlaySong("وينك وسكر الباب"))
        several("ودني كوفي ورد وهيل", SearchPlace("كوفي ورد وهيل"))
        several("كم باقي ونوصل", Command.Eta)
        several("وديني البيت", Navigate(true))
        // the first guess that is a request
        assertEquals(listOf(Air(COLDER, 2)), Command.parseAll(listOf("نزلت حراره", "نزل الحرارة")).ifEmpty { listOf(Air(COLDER, 2)) })
        assertEquals(emptyList<Command>(), Command.parseAll(listOf("وش أخبار الدوري")))
    }

    @Test fun onlyTheName() {
        for (n in listOf("سندباد", "السندباد", "سند باد", "غرندايزر", "غراندايزر", "غرانديزر", "جرندايزر", "قرندايزر", "جرين دايزر", "غراند ايزر", "قراندايز", "فريندايزر", "سندباط", "Grendizer", "Sindbad")) {
            assertTrue(n, Command.onlyName(listOf(n)))
            assertTrue(n, Command.onlyName(listOf("يا $n", "يا $n ايه")))
            assertTrue(n, Command.onlyName(listOf("$n يا $n")))
            assertFalse(n, Command.onlyName(listOf("$n برد")))
        }
        assertFalse(Command.onlyName(emptyList()))
        assertFalse(Command.onlyName(listOf("")))
        assertFalse(Command.onlyName(listOf("برد")))
    }

    @Test fun theNameIsNotShown() {
        assertEquals("ودني المطار", Command.withoutName("سندباد ودني المطار"))
        assertEquals("ودني المطار", Command.withoutName("غراندايزر، ودني المطار"))
        assertEquals("برّد", Command.withoutName("يا غرندايزر برّد"))
        assertEquals("برّد", Command.withoutName("سند باد برّد"))
        assertEquals("", Command.withoutName("سندباد"))
        assertEquals("متى صلاة العصر", Command.withoutName("متى صلاة العصر"))
        assertEquals("يا سلام", Command.withoutName("يا سلام"))
    }

    @Test fun calledBeforeOrAfter() {
        for (n in listOf("سندباد", "سند باد", "غرندايزر", "قراندايزر", "Grendizer")) {
            each(Air(COLDER, 2), "$n برد", "يا $n برد المكيف", "$n، بر")
            each(Navigate(true), "$n وديني البيت")
            each(PlaySong("الليل"), "$n شغل أغنية الليل")
            each(Call("ابوي"), "$n اتصل على ابوي")
            each(SearchPlace("المطار"), "يا $n ودني المطار")
        }
        each(Air(COLDER, 2), "برد يا سندباد", "فريندايزر برا", "سندباد بر")
        each(Command.Pause, "غرندايزر وقف", "غريندايزر واقف")
        each(PlaySong("الليل"), "شغل أغنية الليل يا غرندايزر")
        // ...but what is asked for may have that name
        each(PlaySong("سندباد"), "شغل أغنية سندباد", "سندباد شغل أغنية سندباد")
        each(PlaySong("غرندايزر"), "شغل أغنية غرندايزر")
    }

    @Test fun everydayWordsAreNoName() {
        val taken = ("سند سداد استعداد بغداد صندوق سندويش شباب دباب حداد سباق السبت صوت بعد بيت سبب سيد صيد بلد غرفه قريب غرامه كرسي قرار جزر كرتون ديزل ديزر ليزر فريزر قرن جراند قراند قرين سنه سنتين سنبوك سنابات سنبله " +
            "صنبور عمري").split(" ").filter { CallName.isOne(it) }
        assertEquals(emptyList<String>(), taken)
        // two words that only together look like one
        assertEquals(0, CallName.lead(listOf("سند", "البيت")))
        assertEquals(0, CallName.lead(listOf("قريب", "من", "هنا")))
    }

    /** The recogniser's second opinion: was there a name in it at all? */
    @Test fun nobodyCalled() {
        for (t in listOf("سندباد", "يا سندباد برد", "سنابات قصر الصوت", "سن باد", "سمباد وينك", "سند باد", "غرندايزر", "غريندايزر واقف", "فريندايزر", "قرن دايزر شغل", "غرانديزر", "كران دا يزر", "طيب يا غرندايزر ودني البيت", "grendizer next", "Sinbad"))
            assertTrue(t, Command.called(listOf("ما فيه شي", t)))
        val talk = listOf(
            "ما ادري والله وش اقول لك عن الموضوع", "لازم نروح السوق قبل لا يسكر المحل", "قال لي بكره بعد الظهر ان شاء الله", "the door was open and nobody came home", "انا من زمان ما شفته ولا كلمته",
            "والله يا خوي الشغل هناك مره متعب", "اشتريت سياره جديده من المعرض امس", "يقول ان المدير ما وافق على الاجازه"
        )
        for (t in talk) { assertFalse(t, Command.called(listOf(t))); assertTrue(t, Command.talk(t)); assertTrue(t, Command.strange(listOf(t))) }
        // too early to tell, and his own call
        for (t in listOf("ما ادري والله", "سندباد ما ادري والله وش اقول لك")) assertFalse(t, Command.talk(t))
        // without the name a plain request is one, and nobody is called and nowhere is driven to
        for (t in listOf("برد", "زيد الصوت شوي", "التالي", "ودني البيت")) assertFalse(t, Command.strange(listOf(t)))
        for (t in listOf("اتصل على ابوي", "ودني المطار", "شغل اغنية هادئه", "طيب", "", "قلت له يشغل المكيف لين يبرد المكان")) assertTrue(t, Command.strange(listOf(t)))
        for (t in listOf("سندباد اتصل على ابوي", "غريندايزر ودني المطار", "سنابات شغل اغنية هادئه", "سندباد وش ذا الكلام اللي ما له داعي")) assertFalse(t, Command.strange(listOf(t)))
    }

    /** Asked politely it is the same request. */
    @Test fun politely() {
        for ((polite, plain) in listOf(
            "ممكن تشغل لي اغنية فيروز" to "شغل لي اغنية فيروز", "لو سمحت ممكن تقصر الصوت" to "قصر الصوت", "ابيك تنزل الحراره درجتين" to "نزل الحراره درجتين", "تقدر توديني المطار" to "وديني المطار",
            "يا ليت تبرد شوي" to "برد شوي", "ممكن تتصل على ابوي" to "اتصل على ابوي", "ابغاك تفتح يوتيوب" to "افتح يوتيوب", "ممكن توقف الاغنيه" to "وقف الاغنيه", "سندباد ممكن تطفي المكيف" to "طفي المكيف", "ممكن تاخذني البيت" to "خذني البيت",
            "سندباد ممكن ان تشغلوا لي اغنيه هادئه" to "شغلوا لي اغنيه هادئه", "ممكن تبرد سوا" to "برد سوا",
            "برند زيزر لو سمحت ممكن تقصر الصوت" to "قصر الصوت"
        )) { assertTrue(plain, Command.parse(plain) != null); assertEquals(polite, Command.parse(plain), Command.parse(polite)) }
        // no verb of a request behind it: as it was
        for (t in listOf("ممكن تجي بكره", "تقدر تروح عنه", "ممكن تاكل شي")) assertNull(t, Command.parse(t))
    }

    /** A request stands at the beginning; in talk the same words stand anywhere. */
    @Test fun requestOrTalk() {
        // the ear was not sure, and the name is not in it: what begins with a request is one
        for (t in listOf("برد", "برد المكيف", "نزل الحراره درجتين", "زيد الصوت شوي", "ارفع صوت الاغنيه", "وقف الاغنيه", "غير الاغنيه", "كمل", "كمل الاغنيه", "شغلها", "طف المكيف", "لو سمحت قصر الصوت", "ممكن تبرد شوي", "كم الساعه", "وش الوقت", "متى الصلاه", "كم باقي ونوصل", "نزل الحراره وارفع الصوت"))
            assertFalse(t, Command.strange(listOf(t)))
        // and these are said to somebody else
        for (t in listOf("عندنا شغل", "هذا شغل", "امس كان الجو حر", "لا قهوه سوداء", "يجيب لك الشاي والقهوه", "مغسله من يومين", "تسلم يا خوي", "شكرا", "افتحي الباب", "خلاص لازم امشي", "ضيعت الوقت", "يا زين القهوه", "مساعده المحتاجين"))
            assertTrue(t, Command.strange(listOf(t)))
        // the ear was sure, the recogniser lost the name: his own requests go on
        for (t in listOf("ودني المطار", "شغل اغنيه هاديه", "اتصل على ابوي", "وين اقرب محطه بنزين", "ابي اروح السوق", "وقف الاغنيه ونزل الحراره", "افتح يوتيوب", "ودني البيت", "برد"))
            assertFalse(t, Command.passing(listOf(t)))
        // also behind two odd words, which is what may have become of his name
        for (t in listOf("برند زيزر لو سمحت ممكن تقصر الصوت", "ورق دفتر ودني المطار")) { assertFalse(t, Command.passing(listOf(t))); assertTrue(t, Command.strange(listOf(t))) }
        // talk does not, and with the name in it it is no matter where the request stands
        for (t in listOf("والله اليوم ما عندي شغل", "قلنا نطلع بدري نروح السوق", "هو قال لي انسى الموضوع خلاص")) assertTrue(t, Command.parse(t) != null && Command.passing(listOf(t)))
        for (t in listOf("سندباد والله اليوم ما عندي شغل", "يا غرندايزر انا تعبان ودني البيت")) assertFalse(t, Command.passing(listOf(t)))
        // no music where somebody breaks something, puts it down or goes on with a story
        for (t in listOf("حطمه", "حطيه هنا", "كمل قصه الجيران", "كمل السالفه")) assertNull(t, Command.parse(t))
        for (t in listOf("كمل", "كملها", "كمل الاغنيه", "كمل التشغيل", "طيب كمل")) assertEquals(t, Command.Play, Command.parse(t))
        assertEquals(Command.PlaySong("فيروز"), Command.parse("حط فيروز"))
        assertEquals(Command.PlaySong("فيروز"), Command.parse("حطلي فيروز"))
    }
}
