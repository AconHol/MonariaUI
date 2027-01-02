package ink.music.core.model

import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.DeflaterOutputStream
import org.junit.Assert.*
import org.junit.Test

/** One small song, "风 吹过 / Wind blows", in each of the formats. */
class LyricFormatsTest {
    private fun Lyrics.words(i: Int = 0) = lines[i].words?.map { Triple(it.startMs, it.durationMs, it.text) }
    private val song = listOf(Triple(1000L, 500L, "Wind "), Triple(1500L, 700L, "blows"))

    @Test fun plainLrcKeepsItsTimesTagsAndCredits() {
        val l = parseLyrics("\uFEFF[ti:Wind]\n[00:00.00]作词：Fixture\n[00:05.5][00:01.00]Wind blows\n[00:03:200]Again")
        assertEquals(listOf(1000L, 3200L, 5500L), l.lines.map { it.startMs })
        assertEquals(listOf("Wind blows", "Again", "Wind blows"), l.lines.map { it.text })
        assertEquals(2200L, l.lines[0].durationMs)
        assertNull(l.words())
        assertEquals(listOf("作词：Fixture"), l.credits)
        assertNull(l.translation)
        // a positive offset brings the lyrics forward
        assertEquals(700L, parseLyrics("[offset:300]\n[00:01.00]Wind").lines.single().startMs)
        assertEquals(1234L, parseLyrics("[0:1.234567]Wind").lines.single().startMs)
        assertTrue(parseLyrics("Wind blows\nAgain").lines.isEmpty())
        assertTrue(parseLyrics("").lines.isEmpty())
    }

    @Test fun wordTimesInAngleAndSquareBrackets() {
        assertEquals(song, parseLyrics("[00:01.00] <00:01.00> Wind <00:01.50> blows <00:02.20>").words())
        assertEquals(song, parseLyrics("[00:01.00]Wind [00:01.50]blows[00:02.20]").words())
        // the line comes up before its first word
        val late = parseLyrics("[00:00.40]<00:01.00>Wind <00:01.50>blows[00:02.20]")
        assertEquals(400L, late.lines.single().startMs)
        assertEquals(song, late.words())
        // the same with two brackets at the front; two times and no others are one line sung twice
        assertEquals(song, parseLyrics("[00:00.40][00:01.00]Wind [00:01.50]blows[00:02.20]").words())
        assertEquals(1, parseLyrics("[00:00.40][00:01.00]Wind [00:01.50]blows[00:02.20]").lines.size)
        val twice = parseLyrics("[00:01.00][00:31.00]Wind [00:01.50]blows[00:02.20]")
        assertEquals(listOf(1000L, 31000L), twice.lines.map { it.startMs })
        assertEquals(song, twice.words(0)); assertNull(twice.words(1)); assertEquals("Wind blows", twice.lines[1].text)
        // a time that goes back belongs to no word
        assertEquals(listOf("Wind ", "blows on"), parseLyrics("[00:01.00]Wind [00:01.50]blows[00:01.20] on[00:02.20]").lines.single().words!!.map { it.text })
        // only an end: the line has no words, but a length
        val whole = parseLyrics("[00:01.00]Wind blows[00:02.20]\n[00:09.00]Again")
        assertNull(whole.words()); assertEquals(1200L, whole.lines[0].durationMs)
        // the last word lasts to the next line at most
        assertEquals(600L, parseLyrics("[00:01.00]Wind <00:01.50>blows\n[00:02.10]Again").lines[0].words!!.last().durationMs)
        assertEquals(2000L, parseLyrics("[00:01.00]Wind <00:01.50>blows\n[00:42.10]Again").lines[0].words!!.last().durationMs)
    }

    @Test fun translationsAtTheSameTimeOrRightBelow() {
        val same = parseLyrics("[00:01.00]Wind blows\n[00:01.00]风吹过\n[00:02.20]\n[00:02.20]Again\n[00:02.20]再一次")
        assertEquals(listOf("Wind blows", "Again"), same.lines.map { it.text })
        assertEquals(listOf("风吹过", "再一次"), same.translation!!.map { it.text })
        assertEquals(1200L, same.lines[0].durationMs)
        val below = parseLyrics("[00:01.00]Wind <00:01.50>blows<00:02.20>\n风吹过\n[00:03.00]Again\n再一次")
        assertEquals(song, below.words())
        assertEquals(listOf(1000L, 3000L), below.translation!!.map { it.startMs })
        // two voices at once, once in a song, are not a translation
        val rows = (1..9).joinToString("\n") { "[00:0$it.00]Line $it" } + "\n[00:05.00]Echo"
        val duet = parseLyrics(rows)
        assertNull(duet.translation); assertEquals(10, duet.lines.size)
        // a given one goes first
        assertEquals("译", parseLyrics("[00:01.00]Wind", "[00:01.20]译").translation!!.single().text)
    }

    @Test fun lxYrcQrcKrcAndLyricify() {
        assertEquals(song, parseLyrics("[00:01.000]<0,500>Wind <500,700>blows").words())
        val yrc = parseLyrics("""{"t":0,"c":[{"tx":"作词: "},{"tx":"Fix\"ture"}]}""" + "\n[1000,1200](1000,500,0)Wind (1500,700,0)blows")
        assertEquals(song, yrc.words()); assertEquals(listOf("作词: Fix\"ture"), yrc.credits)
        val qrc = "[ti:Wind]\n[offset:0]\n[1000,1200]Wind (1000,500)blows(1500,700)\n[3000,900](Wind (3000,400)again)(3400,500)"
        assertEquals(song, parseLyrics(qrc).words())
        assertEquals("(Wind again)", parseLyrics(qrc).lines[1].text)
        assertEquals(song, parseLyrics("<?xml version=\"1.0\"?>\n<QrcInfos><LyricInfo LyricCount=\"1\">\n<Lyric_1 LyricType=\"1\" LyricContent=\"$qrc\n[5000,100]&quot;R&amp;B&quot;(5000,100)\"/>\n</LyricInfo></QrcInfos>").words())
        assertEquals("\"R&B\"", parseLyrics("<QrcInfos><Lyric_1 LyricContent=\"[5000,100]&quot;R&amp;B&quot;(5000,100)\"/></QrcInfos>").lines.single().text)
        val lang = Base64.getEncoder().encodeToString("""{"content":[{"type":0,"lyricContent":[["feng"],["x"]]},{"type":1,"lyricContent":[["风吹过"],["再"]]}]}""".toByteArray())
        val krc = parseLyrics("[language:$lang]\n[1000,1200]<0,500,0>Wind <500,700,0>blows\n[3000,900]<0,900,0>Again")
        assertEquals(song, krc.words()); assertEquals(listOf("风吹过", "再"), krc.translation!!.map { it.text })
        val lys = parseLyrics("[ti:Wind]\n[4]Wind (1000,500)blows(1500,700)\n[7](ooh)(1600,300)\n[5]Again(3000,900)")
        assertEquals("Wind blows (ooh)", lys.lines[0].text)
        assertEquals(listOf("Wind ", "blows", " (ooh)"), lys.lines[0].words!!.map { it.text })
        assertEquals(listOf(1000L, 3000L), lys.lines.map { it.startMs })
        val byLine = parseLyrics("[type:LyricifyLines]\n[1000,2200]Wind blows\n[3000,3900]Again")
        assertEquals(1200L, byLine.lines[0].durationMs); assertNull(byLine.words())
    }

    @Test fun ttml() {
        val head = """<?xml version="1.0"?><tt xmlns="http://www.w3.org/ns/ttml" xmlns:ttm="http://www.w3.org/ns/ttml#metadata" xmlns:itunes="http://music.apple.com/lyric-ttml-internal">"""
        val l = parseLyrics(head + """<head><metadata><iTunesMetadata><translations><translation xml:lang="zh-Hans"><text for="L2">再一次</text></translation></translations>
            <songwriters><songwriter>Fixture</songwriter><songwriter>Other</songwriter></songwriters></iTunesMetadata></metadata></head><body><div>
            <p begin="00:01.000" end="2.2s" itunes:key="L1" ttm:agent="v1"><span begin="1.0" end="1.5">Wind</span> <span begin="00:01.500" end="0:00:02.200">blows</span><span ttm:role="x-bg"><span begin="1.6" end="1.9">(ooh)</span></span><span ttm:role="x-translation" xml:lang="zh">风吹过</span><span ttm:role="x-roman">x</span></p>
            <p begin="3000ms" end="3900ms" itunes:key="L2">Again</p></div></body></tt>""")
        assertEquals(listOf("Wind ", "blows", " (ooh)"), l.lines[0].words!!.map { it.text })
        assertEquals(song, l.words()!!.take(2))
        assertEquals("Again", l.lines[1].text); assertEquals(900L, l.lines[1].durationMs); assertNull(l.words(1))
        assertEquals(listOf("风吹过", "再一次"), l.translation!!.map { it.text })
        assertEquals(listOf("词曲：Fixture / Other"), l.credits)
        assertTrue(parseLyrics("<!DOCTYPE x [<!ENTITY a SYSTEM \"file:///etc/passwd\">]><tt><body><p begin=\"1s\">&a;</p></body></tt>").lines.isEmpty())
        assertTrue(parseLyrics("<tt><body><p begin=\"1s\">").lines.isEmpty())
    }

    @Test fun assKaraoke() {
        val l = parseLyrics("""
            [Script Info]
            Title: Wind
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:01.00,0:00:02.20,CN,,0,0,0,,风吹过
            Dialogue: 0,0:00:01.00,0:00:02.20,EN,,0,0,0,,{\an8\k50}Wind {\kf70\1c&HFFFFFF&}blows
            Dialogue: 0,0:00:01.00,0:00:02.20,EN,,0,0,0,fx,{\pos(1,2)}Wind
            Dialogue: 0,0:00:03.00,0:00:03.90,EN,,0,0,0,,Again,\Nand again""".trimIndent())
        assertEquals(song, l.words())
        assertEquals("风吹过", l.translation!!.single().text)
        assertEquals("Again, and again", l.lines[1].text)
    }

    @Test fun lyricsfile() {
        val l = parseLyrics("""
            version: '1.0'
            metadata:
              title: 'It''s: Wind'${"  "}
              instrumental: false
            lines:
            - text: Wind blows
              start_ms: 900
              end_ms: 2200
              words:
              - text: 'Wind '
                start_ms: 1000
              - text: "blo\u0077s"
                start_ms: 1500
                end_ms: 2200
            - text: >-
                It's
                again
              start_ms: 3000
            plain: |
              Wind blows
              lines: none
        """.trimIndent())
        assertEquals(900L, l.lines[0].startMs); assertEquals(song, l.words())
        assertEquals("It's again", l.lines[1].text); assertNull(l.words(1))
        val indented = parseLyrics("version: \"1.0\"\nmetadata:\n  title: x\nlines:\n  - text: Wind\n    start_ms: 1000\n    words: []\n")
        assertEquals("Wind", indented.lines.single().text)
        assertTrue(parseLyrics("version: '1.0'\nmetadata:\n  title: x\n  instrumental: true\nlines: []\n").isPureMusic)
    }

    /** No-break spaces between all words left a long line no place to break but inside a word. */
    @Test fun everyFormatCanBreakBetweenItsWords() {
        val n = '\u00A0'
        val texts = mapOf(
            "lrc" to "[00:01.00]Wind${n}blows",
            "enhanced" to "[00:01.00]<00:01.00>Wind$n<00:01.50>blows<00:02.20>",
            "spl" to "[00:01.00]Wind$n[00:01.50]blows[00:02.20]",
            "lx" to "[00:01.000]<0,500>Wind$n<500,700>blows",
            "yrc" to "[1000,1200](1000,500,0)Wind$n(1500,700,0)blows",
            "qrc" to "[1000,1200]Wind$n(1000,500)blows(1500,700)",
            "krc" to "[1000,1200]<0,500,0>Wind$n<500,700,0>blows",
            "lys" to "[4]Wind$n(1000,500)blows(1500,700)",
            "ttml" to "<tt><body><p begin=\"1s\" end=\"2.2s\"><span begin=\"1s\" end=\"1.5s\">Wind&#160;</span><span begin=\"1.5s\" end=\"2.2s\">blows</span></p></body></tt>",
            "ass" to "[Script Info]\n[Events]\nDialogue: 0,0:00:01.00,0:00:02.20,EN,,0,0,0,,{\\k50}Wind$n{\\k70}blows",
            "lyricsfile" to "version: '1.0'\nlines:\n- text: Wind${n}blows\n  start_ms: 1000\n  end_ms: 2200\n  words:\n  - text: 'Wind$n'\n    start_ms: 1000\n  - text: blows\n    start_ms: 1500\n    end_ms: 2200",
        )
        for ((kind, text) in texts) {
            val l = parseLyrics(text)
            assertEquals(kind, "Wind blows", l.lines.single().text)
            if (kind != "lrc") assertEquals(kind, song, l.words())
        }
        assertEquals("Wind blows", parseLyrics("[00:01.00]风", "[00:01.00]Wind${n}blows").translation!!.single().text)
        // the space a mark is set off with, as in French, still holds
        assertEquals("Quoi$n? «${n}Le vent$n»", "Quoi$n? «${n}Le${n}vent$n»".breakable())
    }

    @Test fun instrumentalPieces() {
        assertTrue(parseLyrics("纯音乐，请欣赏").isPureMusic)
        assertTrue(parseLyrics("[00:00.00]作曲：Fixture\n[00:01.00]纯音乐，请欣赏").isPureMusic)
        val titled = parseLyrics("[0,900]<0,900,0>Fixture - Wind\n[1000,900]<0,900,0>纯音乐，请欣赏")
        assertTrue(titled.isPureMusic); assertTrue(titled.lines.isEmpty())
        assertFalse(parseLyrics("[00:01.00]Instrumental heart").isPureMusic)
    }

    @Test fun filesOfOtherEncodingsAndKrc() {
        assertEquals("[00:01.00]风", lyricText("[00:01.00]风".toByteArray()))
        assertEquals("[00:01.00]风", lyricText("\uFEFF[00:01.00]风".toByteArray()))
        assertEquals("[00:01.00]风", lyricText("[00:01.00]风".toByteArray(charset("GB18030"))))
        assertEquals("[00:01.00]风", lyricText("[00:01.00]风".toByteArray(Charsets.UTF_16)))
        val packed = ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write("[1000,1200]<0,500,0>风".toByteArray()) } }.toByteArray()
        val mask = intArrayOf(64, 71, 97, 119, 94, 50, 116, 71, 81, 54, 49, 45, 206, 210, 110, 105)
        val krc = "krc1".toByteArray() + ByteArray(packed.size) { (packed[it].toInt() xor mask[it % 16]).toByte() }
        assertEquals("[1000,1200]<0,500,0>风", lyricText(krc))
    }

    @Test fun writtenLyricsAreReadBack() {
        val lines = listOf(LyricLine(1_000, 1_000, "One two", listOf(LyricWord(1_000, 400, "One "), LyricWord(1_400, 600, "two"))),
            LyricLine(3_000, 900, "第二行", listOf(LyricWord(3_000, 300, "第二"), LyricWord(3_300, 600, "行"))), LyricLine(5_000, 0, "Plain", null))
        val lyrics = Lyrics(lines, listOf(LyricLine(1_000, 0, "一 二", null), LyricLine(5_000, 0, "平", null)), listOf("作词 : 甲", "OP: 某"), false)
        val byWord = LyricFormats.build(LyricFormats.read(LyricFormats.write(lyrics, true)))
        assertEquals(lines.map { it.text }, byWord.lines.map { it.text }); assertEquals(lines.map { it.words }, byWord.lines.map { it.words })
        assertEquals(listOf("一 二", "平"), byWord.translation!!.map { it.text }); assertEquals(listOf("作词 : 甲"), byWord.credits)
        assertEquals("[00:00.00]作词 : 甲\n[00:01.00]One two\n[00:01.00]一 二\n[00:03.00]第二行\n[00:05.00]Plain\n[00:05.00]平\n", LyricFormats.write(lyrics, false))
        assertEquals("a\nb", LyricFormats.write(Lyrics(listOf(LyricLine(0, 9_000, "a\nb", null)), null, emptyList(), false), true))
        assertEquals("", LyricFormats.write(lyrics.copy(isPureMusic = true), true))
        // with the song's own offset in the times (what would be before the start is at the start)
        assertEquals("[00:00.00]作词 : 甲\n[00:00.00]One two\n[00:00.00]一 二\n[00:01.50]第二行\n[00:03.50]Plain\n[00:03.50]平\n", LyricFormats.write(LyricFormats.moved(lyrics, -1_500), false))
        assertEquals(lyrics.lines.map { l -> l.words?.map { it.startMs + 700 } }, LyricFormats.moved(lyrics, 700).lines.map { l -> l.words?.map { it.startMs } })
    }
}
