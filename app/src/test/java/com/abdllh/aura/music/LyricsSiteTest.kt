package com.abdllh.aura.music

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The owner's analysis site on the car's screen (beta 19): a word is lit as long as it is sung, and as its letters are; and whose times show when Naghm's are others. Made-up words. */
class LyricsSiteTest {
    /** What Naghm sends of a song: a word's end only where a pause follows it. */
    private fun naghm(source: String, vararg lines: String) =
        LyricsEngine.parsePhoneLyricsJson("""{"type":"lyrics","id":"v","synced":true,"source":"$source","lines":[${lines.joinToString(",")}]}""", 200)!!

    private val long = """{"time":10.0,"text":"yaa leeeel yaa","words":[{"t":10.0,"w":"yaa"},{"t":10.4,"w":"leeeel"},{"t":17.0,"w":"yaa","e":18.25}]}"""

    private fun light(r: Lyrics.Result, i: Int = 0) = r.lines[i].let { WordLight(Words.times(r.lines, i)!!, it.ends, it.syllables, it.steps) }

    @Test fun aLongWordIsLitUntilTheNextIsSung() {
        for (source in listOf("Naghm Cloud", "Apple Music")) {
            val w = light(naghm(source, long))
            assertEquals(listOf(10_400L, 17_000L, 18_250L), (0..2).map { w.to(it) })
            assertTrue(w.held(1))
            assertEquals(.5f, w.lit(1, 13_700.0), 1e-4f)
        }
        // elsewhere nobody says that it is sung all that time: it is let go of as before
        val r = naghm("LRCLIB", long)
        assertArrayEquals(longArrayOf(-1L, -1L, 18_250L), r.lines[0].ends)
        assertEquals(13_900L, light(r).to(1))
    }

    @Test fun aPauseIsKeptAndALastWordEndsWithItsLine() {
        val pause = """{"time":1.0,"end":4.0,"text":"a b","words":[{"t":1.0,"w":"a","e":1.6},{"t":2.5,"w":"b"}]}"""
        assertEquals(listOf(1_600L, 4_000L), light(naghm("Naghm Cloud", pause)).let { listOf(it.to(0), it.to(1)) })
        // a word as short as can be has a moment, and not the whole pause after it
        val brief = "{\"time\":1.0,\"text\":\"a b\",\"words\":[{\"t\":1.0,\"w\":\"a\",\"e\":1.0},{\"t\":2.5,\"w\":\"b\",\"e\":3.0}]}"
        assertEquals(1_080L, light(naghm("Naghm Cloud", brief)).to(0))
        // and where nobody gave its line an end either, it has a moment, before the next line
        val open = pause.replace("\"end\":4.0,", "")
        val r = naghm("Naghm Cloud", open, """{"time":3.0,"text":"c","words":[{"t":3.0,"w":"c","e":3.5}]}""")
        assertTrue(light(r).to(1) in 2_600L..3_000L)
    }

    // --- the site's word on a song ---

    private val lines = """[[1000,4500,"one looong three",[[1000,1400],[1400,4000,1500,1900,2600,3200,3800],[4000,4500]]],[5000,6000,"four five",[[5000,5300],[5600,6000]]]]"""
    private val elrc = "[00:01.00]<00:01.00>one <00:01.40>looong <00:04.00>three <00:04.50>\\n[00:05.00]<00:05.00>four <00:05.30> <00:05.60>five <00:06.00>"
    /** As the site publishes a song: all of it, beside what Naghm reads. */
    private fun whole(vid: String = "vid-1", at: Long = 100, l: String = lines) =
        LyricsEngine.parseSite("""{"v":1,"video_id":"$vid","duration":200.4,"updated_at":$at,"enhanced_lrc":"$elrc","lines":$l}""")!!
    /** One published before the letters were. */
    private val before = """{"v":1,"video_id":"vid-1","duration":200.4,"updated_at":100,"enhanced_lrc":"$elrc"}"""

    @Test fun aSongWithItsLettersAndOneWithoutAreOneTiming() {
        val a = whole()
        val b = LyricsEngine.parseSite(before)!!
        assertEquals(listOf("vid-1", 100L, 200, true), listOf(a.vid, a.site.at, a.durationSec, a.site.letters))
        assertEquals(listOf("vid-1", 100L, 200, false), listOf(b.vid, b.site.at, b.durationSec, b.site.letters))
        for (s in listOf(a, b)) {
            assertEquals(listOf("one looong three", "four five"), s.lines.map { it.text })
            assertArrayEquals(longArrayOf(1000, 1400, 4000, 4500), s.lines[0].words)
            assertArrayEquals(longArrayOf(1400, 4000, 4500), s.lines[0].ends)
            assertArrayEquals(longArrayOf(5300, 6000), s.lines[1].ends)
        }
        assertTrue(LyricsEngine.agree(a.lines, b.lines))
        assertArrayEquals(longArrayOf(1500, 1900, 2600, 3200, 3800), a.lines[0].steps!![1])
        assertNull(a.lines[1].steps)
        assertNull(LyricsEngine.parseSite("""{"ok":true}"""))
        assertNull(LyricsEngine.parseSite("no answer"))
        // a line whose words are not told is there without them
        val c = whole(l = """[[1000,2000,"one two",[]],[3000,4000,"three",[[3000,4000]]]]""")
        assertNull(c.lines[0].words)
        assertEquals(2000L, c.lines[0].endMs)
        // letters that cannot be read leave what Naghm reads
        for (l in listOf("[]", "[[1000,2000,\"one two\",[]]]", "null", "7"))
            assertEquals(l, listOf("one looong three", "four five") to false, whole(l = l).let { s -> s.lines.map { it.text } to s.site.letters })
    }

    /** By its title it is the same song, letters and all. */
    @Test fun aSongFoundByItsTitleHasItsLetters() {
        val t = LyricsEngine.parseCloudCatalogJson("""[{"video_id":"vid-1","artist":"Some Singer","duration":200.4,"updated_at":100,"word_coverage":0.9,"enhanced_lrc":"$elrc","lines":$lines}]""", "Some Singer", 200)!!
        assertTrue(t.sure && t.song.site.letters && t.song.vid == "vid-1" && t.song.site.at == 100L)
        assertTrue(Lyrics.sameLight(whole().lines, t.song.lines))
    }

    /** The numbers are the site's own function's for this very word (static/lyrics.js, `curve`). */
    @Test fun theLettersMoveTheLightAsOnTheSite() {
        val a = whole()
        val w = WordLight(Words.times(a.lines, 0)!!, a.lines[0].ends, a.lines[0].syllables, a.lines[0].steps)
        for ((ms, y) in listOf(1450 to .0958f, 1500 to .1667f, 1700 to .2682f, 2000 to .3617f, 2600 to .5f, 3000 to .6102f, 3500 to .7396f, 3900 to .9063f))
            assertEquals("$ms", y, w.lit(1, ms.toDouble()), 1.5e-4f)
        assertEquals(.5f, w.lit(0, 1200.0), 1e-4f)
        // a word is held as the site says, also where it runs a little into the next one, and the light does not
        val over = whole(l = "[[1000,4500,\"one two\",[[1000,2060],[2020,3000]]]]").let { WordLight(Words.times(it.lines, 0)!!, it.lines[0].ends, null, null) }
        assertTrue(over.held(0) && over.to(0) == 2_020L)
        // all of its letters or none: with two too near to each other, or to the word's ends, it is lit at an even speed
        for (k in listOf("1500,1505,2600", "1410,2600", "2600,3990")) {
            val s = whole(l = """[[1000,4500,"one looong three",[[1000,1400],[1400,4000,$k],[4000,4500]]]]""")
            assertEquals(k, .5f, WordLight(Words.times(s.lines, 0)!!, s.lines[0].ends, null, s.lines[0].steps).lit(1, 2700.0), 1e-4f)
        }
    }

    // --- in place of what Naghm sent ---

    private fun moved(by: Long, l: String = lines) = Regex("""(?<=[\[,])\d+(?=[,\]])""").replace(l) { (it.value.toLong() + by).toString() }
    private fun asNaghm(s: LyricsEngine.SiteSong, source: String = Lyrics.SOURCE_CLOUD) = Lyrics.Result(true, s.lines, durationSec = 201, source = source)

    @Test fun theSitesTimesShowInPlaceOfOlderOnes() {
        val s = whole(at = 300)
        val old = asNaghm(whole(l = moved(700)))
        val r = LyricsEngine.over(old, s, "vid-1")!!
        assertSame(s.lines, r.lines)
        assertEquals(listOf(Lyrics.SOURCE_CLOUD, 201, -700L, false), listOf(r.source, r.durationSec, r.site!!.later, r.site!!.asNaghms))
        // the very same ones: Naghm's number for the song is good for them
        assertTrue(LyricsEngine.over(asNaghm(whole(l = moved(-10))), s, "vid-1")!!.site!!.asNaghms)
        // before Naghm said its own there is nothing to compare them with
        assertNull(LyricsEngine.over(null, s, "vid-1")!!.site!!.later)
        // other words altogether
        val others = naghm("Naghm Cloud", """{"time":1.0,"text":"something else","words":[{"t":1.0,"w":"something"},{"t":2.0,"w":"else","e":3.0}]}""")
        assertEquals(Lyrics.Site.OTHER, LyricsEngine.over(others, s, "vid-1")!!.site!!.later)
        assertSame(old, LyricsEngine.over(old, null, "vid-1"))
    }

    @Test fun anotherVideosTimesOnlyWhereNaghmHasThemToo() {
        val s = whole(vid = "vid-2", at = 300)
        assertNull(LyricsEngine.over(null, s, "vid-1"))
        val same = naghm("LRCLIB", """{"time":1.0,"text":"one looong three"}""", """{"time":5.0,"text":"four five"}""")
        assertNotNull(LyricsEngine.over(same, s, "vid-1")!!.site)
        val old = asNaghm(whole(l = moved(700)))
        assertNotNull(LyricsEngine.over(old, s, "vid-1")!!.site)
        // the same words, timed by somebody else on another recording
        val apple = asNaghm(whole(l = moved(700)), Lyrics.SOURCE_APPLE)
        assertSame(apple, LyricsEngine.over(apple, s, "vid-1"))
    }

    @Test fun whatIsKeptGivesWayToWhatIsNewer() {
        val kept = LyricsEngine.parseSite(before)!!
        val withLetters = LyricsEngine.newer(whole(), kept)!!
        assertTrue(withLetters.site.letters && withLetters.site.moved == null)
        assertNull(LyricsEngine.newer(whole(), withLetters))
        assertNull(LyricsEngine.newer(kept, withLetters))
        val next = LyricsEngine.newer(whole(at = 200, l = moved(400)), withLetters)!!
        assertEquals(listOf(200L, 100L, 400L), listOf(next.site.at, next.site.from, next.site.moved))
        // GitHub may still hand out the one before
        assertNull(LyricsEngine.newer(kept, next))
        assertNull(LyricsEngine.newer(whole(), next))
        assertNotNull(LyricsEngine.newer(kept, null))
        // kept by beta 18, without a date
        val undated = LyricsEngine.SiteSong("", kept.lines, 200, Lyrics.Site(0L))
        assertEquals(400L, LyricsEngine.newer(whole(at = 200, l = moved(400)), undated)!!.site.later)
    }

    @Test fun aCorrectionGoesWithTheTimesItWasMadeOn() {
        val s = Lyrics.Site(300, later = -40, from = 200, moved = 500)
        assertEquals(listOf(0L, -40L, 500L, Lyrics.Site.OTHER), listOf(s.since(300), s.since(0), s.since(200), s.since(100)))
        assertNull(Lyrics.Site(300).since(0))
        fun after(k: SyncOrigin.Kind, ms: Long, by: Long) = SyncOrigin.onOtherTimes(SyncOrigin.Origin(k, ms, 1, 5L, SyncOrigin.BTD_FOLLOW), by).let { it.kind to it.offsetMs }
        assertEquals(SyncOrigin.Kind.AUTO to 550L, after(SyncOrigin.Kind.AUTO, 550, -100))
        assertEquals(SyncOrigin.Kind.NONE to 0L, after(SyncOrigin.Kind.AUTO, 550, -500))
        assertEquals(SyncOrigin.Kind.NONE to 0L, after(SyncOrigin.Kind.GUESS, 550, 500))
        // his own stays with the words he set it by: what sounded right still does
        assertEquals(SyncOrigin.Kind.MANUAL to 1_050L, after(SyncOrigin.Kind.MANUAL, 550, 500))
        assertEquals(SyncOrigin.Kind.PHONE to -250L, after(SyncOrigin.Kind.PHONE, 250, -500))
        // the site has put right what he had put right by hand
        assertEquals(SyncOrigin.Kind.NONE to 0L, after(SyncOrigin.Kind.MANUAL, -8_000, 7_950))
        assertEquals(SyncOrigin.Kind.NONE to 0L, after(SyncOrigin.Kind.MANUAL, 550, Lyrics.Site.OTHER))
        assertTrue(SyncOrigin.isTap(-250) && !SyncOrigin.isTap(500))
    }

    @Test fun aTranslationStaysUnderItsLine() {
        val from = whole().lines
        val to = whole(l = """[[200,900,"new",[[200,900]]],""" + lines.drop(1)).lines
        val tr = mapOf(0 to "A", 1 to "B")
        assertEquals(mapOf(1 to "A", 2 to "B"), LyricsEngine.under(tr, from, to))
        assertSame(tr, LyricsEngine.under(tr, from, from))
        assertNull(LyricsEngine.under(tr, from, to.take(2)))
        assertNull(LyricsEngine.under(null, from, to))
    }

    @Test fun theSameTimesAreTheSame() {
        val a = whole()
        val b = LyricsEngine.parseSite(before)!!
        assertTrue(Lyrics.sameTiming(a.lines, whole(l = moved(5)).lines))
        assertFalse(Lyrics.sameTiming(a.lines, whole(l = moved(40)).lines))
        assertTrue(Lyrics.sameLight(a.lines, whole().lines))
        assertFalse(Lyrics.sameLight(a.lines, b.lines)) // (the letters)
    }
}
