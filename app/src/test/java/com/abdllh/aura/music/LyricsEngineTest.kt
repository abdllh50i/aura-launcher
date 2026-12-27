package com.abdllh.aura.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM tests for AMRI 2.0-beta.6's Apple Music lyrics engine ([LyricsEngine], [Words], [Lyrics.parseLrc]).
 */
class LyricsEngineTest {

    @Test fun lyricsPlusMergesSyllablesAndPreservesHeldNotes() {
        val json = """
            {
              "metadata": { "source": "Apple Music" },
              "lyrics": [
                {
                  "time": 10000,
                  "duration": 3800,
                  "text": "I'm gonna fly",
                  "syllabus": [
                    { "time": 10000, "duration": 400, "text": "I'm " },
                    { "time": 10400, "duration": 200, "text": "gon" },
                    { "time": 10600, "duration": 1800, "text": "na " },
                    { "time": 12400, "duration": 1400, "text": "fly" },
                    { "time": 13500, "duration": 300, "text": "(oh)", "isBackground": true }
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = LyricsEngine.parseLyricsPlus(json)
        assertNotNull(parsed)
        assertTrue(parsed!!.wordSynced)
        assertEquals(Lyrics.SOURCE_APPLE, parsed.source)

        val lines = LyricsEngine.toLines(parsed)
        assertEquals(1, lines.size)
        val line = lines[0]
        assertEquals("I'm gonna fly", line.text)
        assertNotNull(line.words)
        assertEquals(4, line.words!!.size) // 3 words + end sentinel
        assertEquals(10000L, line.words!![0])
        assertEquals(10400L, line.words!![1])
        assertEquals(12400L, line.words!![2])
        assertEquals(13800L, line.words!![3])

        // "gonna" keeps its 2 sub-word syllables ("gon" 200ms + held "na" 1800ms)
        val syls = line.syllables?.get(1)
        assertNotNull(syls)
        assertEquals(2, syls!!.size)
        assertEquals("gon", syls[0].text)
        assertEquals("na", syls[1].text)

        // Halfway through the held syllable "na" (11500ms): word 1 ("gonna") is still sweeping, word 2 ("fly") is at 0.0!
        val light = WordLight(line.words!!, line.ends, line.syllables)
        val pGonna = light.lit(1, 11500.0)
        assertTrue("Expected gonna around 0.8 (got $pGonna)", pGonna in 0.72f..0.88f)
        assertEquals(0f, light.lit(2, 11500.0), 0.0001f)
        assertTrue(light.held(1))
    }

    @Test fun lyricsPlusKeepsArabicWordsIntactForCursiveShaping() {
        val json = """
            {
              "metadata": { "source": "Apple Music" },
              "lyrics": [
                {
                  "time": 5000,
                  "duration": 3000,
                  "text": "يا حبيبي",
                  "syllabus": [
                    { "time": 5000, "duration": 900, "text": "يا " },
                    { "time": 5900, "duration": 600, "text": "حبي" },
                    { "time": 6500, "duration": 1500, "text": "بي" }
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = LyricsEngine.parseLyricsPlus(json)!!
        val lines = LyricsEngine.toLines(parsed)
        assertEquals("يا حبيبي", lines[0].text)
        assertEquals(2, Words.count(lines[0].text))
        assertEquals(3, lines[0].words!!.size)
        assertNotNull(lines[0].syllables!![1])
        assertEquals(2, lines[0].syllables!![1]!!.size)
        assertTrue(LyricsEngine.dominantRtl(lines))
    }

    @Test fun betterLyricsTtmlParsesSyllablesAndSkipsBackgroundVocals() {
        val ttml = """
            <tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata">
              <body><div>
                <p begin="00:12.000" end="00:16.500">
                  <span begin="00:12.000" end="00:12.400">Chan</span><span begin="00:12.400" end="00:14.200">de</span><span begin="00:14.200" end="00:15.400">lier</span>
                  <span begin="00:15.500" end="00:16.500">tonight</span>
                  <span ttm:role="x-bg"><span begin="00:15.000" end="00:16.000">(ooh)</span></span>
                </p>
              </div></body>
            </tt>
        """.trimIndent()

        val parsed = LyricsEngine.parseTtml(ttml)
        assertNotNull(parsed)
        assertTrue(parsed!!.wordSynced)
        val lines = LyricsEngine.toLines(parsed)
        assertEquals(1, lines.size)
        assertEquals("Chandelier tonight", lines[0].text)
        assertEquals(12000L, lines[0].words!![0])
        assertEquals(15500L, lines[0].words!![1])
        assertEquals(16500L, lines[0].words!![2])
        assertEquals(3, lines[0].syllables!![0]!!.size)
        // "Chandelier" is held (3.4 s) and "tonight" has not started at 13300ms
        val light = WordLight(lines[0].words!!, lines[0].ends, lines[0].syllables)
        assertTrue(light.held(0))
        assertEquals(0f, light.lit(1, 13300.0), 0.0001f)
    }

    @Test fun lineOnlyLrcHasNoFakeWordTimingsAndEnhancedLrcWorks() {
        val lrc = """
            [00:10.00]Hello world
            [00:14.50]Second line here
        """.trimIndent()
        val lines = LyricsEngine.parseLrc(lrc)
        assertEquals(2, lines.size)
        assertNull(lines[0].words)
        assertNull(lines[1].words)
        assertNull(Words.times(lines, 0))

        val enhanced = "[00:20.00]<00:20.00>Hold <00:21.50><00:22.00>on <00:23.00>"
        val eLines = LyricsEngine.parseLrc(enhanced)
        assertEquals(1, eLines.size)
        assertEquals("Hold on", eLines[0].text)
        assertEquals(20000L, eLines[0].words!![0])
        assertEquals(22000L, eLines[0].words!![1])
        assertEquals(23000L, eLines[0].words!![2])
        assertEquals(21500L, eLines[0].ends!![0])
    }

    @Test fun phoneLyricsSupportsLegacyAndRichWordFormats() {
        val legacy = """
            {"type":"lyrics","id":"abc","title":"Song","synced":true,"lines":[
              {"time":1.5,"text":"First line"},
              {"time":5.0,"text":"Second line"}
            ]}
        """.trimIndent()
        val rLegacy = LyricsEngine.parsePhoneLyricsJson(legacy, 180)
        assertNotNull(rLegacy)
        assertTrue(rLegacy!!.synced)
        assertEquals(0f, rLegacy.wordsCovered, 0.001f)
        assertEquals(1500L, rLegacy.lines[0].ms)

        val rich = """
            {"type":"lyrics","id":"abc","title":"Song","synced":true,"lines":[
              {"time":1.5,"end":4.0,"text":"Hold on","words":[
                {"t":1.5,"e":3.2,"w":"Hold","s":[[1.5,3.2,"Hold"]]},
                {"t":3.2,"e":4.0,"w":"on"}
              ]}
            ]}
        """.trimIndent()
        val rRich = LyricsEngine.parsePhoneLyricsJson(rich, 180)
        assertNotNull(rRich)
        assertEquals(1f, rRich!!.wordsCovered, 0.001f)
        assertEquals(1500L, rRich.lines[0].words!![0])
        assertEquals(3200L, rRich.lines[0].words!![1])
        assertEquals(4000L, rRich.lines[0].words!![2])
    }

    @Test fun displayRowsInsertIntroAndBreakInterludesWithoutMutatingSource() {
        val src = listOf(
            Lyrics.Line(8000L, "First verse", endMs = 11000L),
            Lyrics.Line(22000L, "After solo", endMs = 26000L)
        )
        val rows = LyricsEngine.buildDisplayRows(src, synced = true)
        assertEquals(4, rows.size)
        assertTrue(rows[0].isInterlude)
        assertEquals(-1, rows[0].sourceIndex)
        assertEquals(0L, rows[0].ms)
        assertEquals(8000L, rows[0].endMs)

        assertFalse(rows[1].isInterlude)
        assertEquals(0, rows[1].sourceIndex)

        assertTrue(rows[2].isInterlude)
        assertEquals(-1, rows[2].sourceIndex)
        assertEquals(22000L, rows[2].endMs)

        assertFalse(rows[3].isInterlude)
        assertEquals(1, rows[3].sourceIndex)
    }

    @Test fun metadataCleaningAndArabicNormalization() {
        assertEquals("Chandelier", LyricsEngine.cleanTitle("Chandelier (Official Music Video) [4K]"))
        assertEquals("الأماكن", LyricsEngine.cleanTitle("الأماكن (حصرياً) | فيديو كليب"))
        assertEquals("Mohammed Abdu", LyricsEngine.cleanArtist("Mohammed Abdu - Topic"))
        val (t, a) = LyricsEngine.splitArtistTitle("Sia - Chandelier (Official Video)", "SiaVEVO")
        assertEquals("Chandelier", t)
        assertEquals("Sia", a)
        assertEquals(LyricsEngine.normText("إبراهيمُ الأماكنَ ة ى"), LyricsEngine.normText("ابراهيم الاماكن ه ي"))
    }

    @Test fun appleMusicPriorityRankingAndPlainTypeNoneHandling() {
        // Strict best-to-worst priority: Apple Word > Apple Line > Secondary Word > LRCLIB Line > Plain
        assertTrue(LyricsEngine.sourceRank(Lyrics.SOURCE_APPLE, true, true) > LyricsEngine.sourceRank(Lyrics.SOURCE_APPLE, true, false))
        assertTrue(LyricsEngine.sourceRank(Lyrics.SOURCE_APPLE, true, false) > LyricsEngine.sourceRank(Lyrics.SOURCE_LYRICSPLUS, true, true))
        assertTrue(LyricsEngine.sourceRank(Lyrics.SOURCE_LYRICSPLUS, true, true) > LyricsEngine.sourceRank(Lyrics.SOURCE_LRCLIB, true, false))
        assertTrue(LyricsEngine.sourceRank(Lyrics.SOURCE_LRCLIB, true, false) > LyricsEngine.sourceRank(Lyrics.SOURCE_APPLE, false, false))
        assertTrue(LyricsEngine.sourceRank(Lyrics.SOURCE_APPLE, false, false) > LyricsEngine.sourceRank(Lyrics.SOURCE_LRCLIB, false, false))

        // LyricsPlus type="None" (all timestamps 0) must parse as UNTIMED plain lyrics, not 0:00 synced!
        val plainJson = """
            {
              "type": "None",
              "metadata": { "source": "lrc.red" },
              "lyrics": [
                { "time": 0, "duration": 0, "text": "الاماكن كلها مشتاقة لك" },
                { "time": 0, "duration": 0, "text": "والعيون اللي انرسم فيها خيالك" }
              ]
            }
        """.trimIndent()
        val parsedPlain = LyricsEngine.parseLyricsPlus(plainJson, preferAppleLabel = true)
        assertNotNull(parsedPlain)
        assertFalse("type=None must not be marked synced", parsedPlain!!.synced)
        assertFalse(parsedPlain.wordSynced)
        assertEquals(Lyrics.SOURCE_APPLE, parsedPlain.source)
        assertEquals(2, parsedPlain.lines.size)

        // PhoneLink preserves Apple Music source tag from Naghm
        val applePhone = """{"type":"lyrics","id":"x","title":"Song","synced":true,"source":"Apple Music","lines":[{"time":2.0,"text":"Hello"}]}"""
        val rApple = LyricsEngine.parsePhoneLyricsJson(applePhone, 200)!!
        assertEquals(Lyrics.SOURCE_APPLE, rApple.source)
    }

    @Test fun arabicDetectionAndGoogleTranslateJsonParsing() {
        assertTrue(LyricsEngine.isMostlyArabic("الأماكن كلها مشتاقة لك"))
        assertFalse(LyricsEngine.isMostlyArabic("I'm gonna swing from the chandelier"))
        assertFalse(LyricsEngine.isMostlyArabic("12345 !!!"))

        val gtJson = """[[["سأتأرجح من الثريا\n","I'm gonna swing from the chandelier\n",null,null,3],["من الثريا","From the chandelier",null,null,3]],null,"en"]"""
        val parsed = LyricsEngine.parseGoogleTranslateJson(gtJson)
        assertEquals("سأتأرجح من الثريا\nمن الثريا", parsed)
    }

    /** beta 19: his site's songs come before anybody's, so another song of the same title must not pass for this one. */
    @Test fun aPublishedSongIsSureByItsArtistAndLengthToo() {
        fun of(artist: String, sec: Double) = """{"video_id": "vid-made-up-1", "artist": "$artist", "duration": $sec, "word_coverage": 0.9, "updated_at": 7,
            "enhanced_lrc": "[00:01.00] <00:01.00> one <00:01.50> two"}"""
        fun sure(by: String, sec: Double, artist: String, length: Int) = LyricsEngine.parseCloudCatalogJson(of(by, sec), artist, length)?.sure
        assertEquals(true, sure("Some Singer", 200.4, "some singer", 200))
        assertEquals(true, sure("Some Singer", 200.4, "Some Singer, Another One", 202))
        assertEquals(true, sure("Some Singer", 200.4, "Some Singer", 0))
        assertEquals("his name in the other alphabet, the same length", true, sure("Some Singer", 200.4, "مغني ما", 201))
        assertEquals("another singer's song of that title", false, sure("Some Singer", 200.4, "Nobody Else", 200))
        assertEquals("nothing to tell them apart by", false, sure("Some Singer", 200.4, "مغني ما", 0))
        assertEquals("a longer recording", false, sure("Some Singer", 208.0, "Some Singer", 200))
        assertEquals("no artist said", false, sure("Some Singer", 200.4, "", 200))
        assertNull("far too long to be it", sure("Some Singer", 230.0, "Some Singer", 200))
    }

    @Test fun githubCloudCatalogHashingParsingAndPriority() {
        // Must match Python cloud_sync.title_hash() and Swift MusicAPI.cloudTitleHash() byte-for-byte
        assertEquals("9d13ca1860267399", LyricsEngine.cloudTitleHash("Tawal Gheyabah"))
        assertEquals("154ac73ac64cb558", LyricsEngine.cloudTitleHash("Ashan Al Eshrah (6)"))
        assertEquals("95015bb9687f4121", LyricsEngine.cloudTitleHash("حبّي لك و حُب الكويت"))
        assertEquals("9fb3fa2cf203e400", LyricsEngine.cloudTitleHash("وين ؟"))

        // Ranking: Apple Word (100) > Naghm Cloud Word (95) > Apple Line (90) > Secondary Word (80) > LRCLIB Line (70)
        assertTrue(LyricsEngine.sourceRank(Lyrics.SOURCE_APPLE, true, true) > LyricsEngine.sourceRank(Lyrics.SOURCE_CLOUD, true, true))
        assertTrue(LyricsEngine.sourceRank(Lyrics.SOURCE_CLOUD, true, true) > LyricsEngine.sourceRank(Lyrics.SOURCE_APPLE, true, false))
        assertTrue(LyricsEngine.sourceRank(Lyrics.SOURCE_CLOUD, true, true) > LyricsEngine.sourceRank(Lyrics.SOURCE_LYRICSPLUS, true, true))

        // Parse by-title array picking best matching artist/duration and preserving held word durations + pauses
        val cloudJson = """
            [
              {
                "v": 1,
                "video_id": "other123456",
                "title": "وين ؟",
                "artist": "فنان آخر",
                "duration": 180.0,
                "word_coverage": 0.8,
                "enhanced_lrc": "[00:05.00]<00:05.00>نص <00:06.00>آخر <00:07.00>"
              },
              {
                "v": 1,
                "video_id": "bader123456",
                "title": "وين ؟",
                "artist": "بدر العزي",
                "duration": 224.0,
                "word_coverage": 0.972,
                "enhanced_lrc": "[00:13.10]<00:13.10>يجي <00:13.42>الليل <00:14.06>ويجيني <00:15.35> <00:15.87>مع <00:15.95>الليل <00:16.91>الحنين <00:18.35>"
              }
            ]
        """.trimIndent()
        val parsed = LyricsEngine.parseCloudCatalogJson(cloudJson, artist = "Bader Al-Ezzi", durationSec = 223)
        assertNotNull(parsed)
        assertTrue(parsed!!.synced)
        assertTrue(parsed.wordSynced)
        assertEquals(Lyrics.SOURCE_CLOUD, parsed.source)
        assertEquals(1, parsed.lines.size)
        val line = parsed.lines[0]
        assertEquals(6, line.words.size)
        // Held word "ويجيني" spans 14060..15350 (1.29s) before pause to "مع" at 15870
        assertEquals(14060L, line.words[2].startMs)
        assertEquals(15350L, line.words[2].endMs)
        assertEquals(15870L, line.words[3].startMs)
        // Final held word "الحنين" stretches 16910..18350 (1.44s)
        assertEquals(16910L, line.words[5].startMs)
        assertEquals(18350L, line.words[5].endMs)
    }

    @Test fun phoneLyricsPreservesOffsetClampingAndTranslations() {
        val withPos = """
            {
              "type": "lyrics",
              "id": "vid1",
              "title": "Song",
              "synced": true,
              "source": "Naghm Cloud",
              "offset": 1.75,
              "lines": [
                {"time": 10.0, "text": "Hello world"},
                {"time": 14.0, "text": "Second line"}
              ],
              "translations": {
                "0": "مرحبا بالعالم",
                "1": "السطر الثاني"
              }
            }
        """.trimIndent()
        val parsed = LyricsEngine.parsePhoneLyricsJson(withPos, 200)
        assertNotNull(parsed)
        assertEquals(Lyrics.SOURCE_CLOUD, parsed!!.source)
        assertEquals(1750L, parsed.offsetMs)

        val tr = LyricsEngine.parsePhoneTranslationsJson(withPos)
        assertNotNull(tr)
        assertEquals(2, tr!!.size)
        assertEquals("مرحبا بالعالم", tr[0])
        assertEquals("السطر الثاني", tr[1])

        // Extreme offsets are safely clamped to [-15000ms, +15000ms]
        val extremeNeg = """{"type":"lyrics","id":"v2","synced":true,"offset":-42.5,"lines":[{"time":5.0,"text":"Hi"}]}"""
        assertEquals(-15_000L, LyricsEngine.parsePhoneLyricsJson(extremeNeg, 100)!!.offsetMs)
        val extremePos = """{"type":"lyrics","id":"v3","synced":true,"offset":30.0,"lines":[{"time":5.0,"text":"Hi"}]}"""
        assertEquals(15_000L, LyricsEngine.parsePhoneLyricsJson(extremePos, 100)!!.offsetMs)
        assertNull(LyricsEngine.parsePhoneTranslationsJson(extremePos))
    }
}
