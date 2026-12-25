package ink.music.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/** The fonts as they are packed into the app (src/main/assets/fonts), unpacked the way the app does it. */
class FontStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val assets = File("src/main/assets/fonts")
    private val opened = java.util.Collections.synchronizedList(mutableListOf<String>())
    private fun store(dir: File) = FontStore(dir) { opened += it; File(assets, it).inputStream() }
    private val index = File(assets, "index.txt").readLines().map { it.split(' ') }
    private fun file(dir: File, line: List<String>) = File(dir, line[0].substringBeforeLast('.') + "-" + line[2] + "." + line[0].substringAfterLast('.'))
    private fun digest(f: File) = MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }.take(16)
    /** The mark is written after the fonts are on the disk, by a thread of its own. */
    private fun settled(dir: File) { val end = System.nanoTime() + 20_000_000_000; while (!File(dir, FontStore.MARK).exists() && System.nanoTime() < end) Thread.sleep(5) }

    @Test fun everyFontComesOutAsItWasPacked() {
        val dir = tmp.newFolder()
        val store = store(dir)
        assertFalse(store.ready())
        assertTrue(store.prepare())
        for (line in index) { assertEquals(line[0], line[1].toLong(), file(dir, line).length()); assertEquals(line[0], line[2], digest(file(dir, line))) }
        assertEquals(file(dir, index.first { it[0] == BundledFonts.SERIF }), store.file(BundledFonts.SERIF))
        settled(dir)
        assertEquals(index.map { file(dir, it).name }.toSet() + FontStore.MARK, dir.list()!!.toSet())

        // the next start reads the list and nothing else
        opened.clear()
        assertTrue(store(dir).ready())
        assertEquals(listOf("index.txt"), opened)
    }

    @Test fun startsOverAfterAnInterruption() {
        val dir = tmp.newFolder()
        assertTrue(store(dir).prepare()); settled(dir)
        // power lost before the fonts were safely on the disk: right length, wrong content, no mark
        val serif = file(dir, index.first { it[0] == BundledFonts.SERIF })
        val bytes = serif.length()
        serif.writeBytes(ByteArray(bytes.toInt()))
        File(dir, FontStore.MARK).delete()
        val again = store(dir)
        assertFalse(again.ready())
        assertTrue(again.prepare())
        assertEquals(index.first { it[0] == BundledFonts.SERIF }[2], digest(serif))
        settled(dir)

        // an update with one other font: that one is unpacked, the old one goes, the rest stays
        val thai = file(dir, index.first { it[0] == "noto_serif_thai.ttf" })
        assertTrue(thai.renameTo(File(dir, "noto_serif_thai-0000000000000000.ttf")))
        opened.clear()
        assertTrue(store(dir).prepare())
        assertEquals(listOf("index.txt", "noto_serif_thai.ttf.0.xz"), opened)
        settled(dir)
        assertEquals(index.map { file(dir, it).name }.toSet() + FontStore.MARK, dir.list()!!.toSet())
    }

    @Test fun aFailureLeavesNothingBehindAndIsNotRetriedForEveryLine() {
        val dir = tmp.newFolder()
        val reasons = mutableListOf<Throwable>()
        val store = FontStore(dir) { opened += it; if (it.startsWith("noto_serif_thai")) throw FileNotFoundException(it); File(assets, it).inputStream() }
        assertFalse(store.prepare { reasons += it })
        assertEquals("noto_serif_thai.ttf.0.xz", (reasons.single() as FileNotFoundException).message)
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        opened.clear()
        assertNull(store.file(BundledFonts.SERIF))
        assertEquals(emptyList<String>(), opened)

        // no folder can be made here
        val blocked = FontStore(File(tmp.newFile(), "fonts")) { File(assets, it).inputStream() }
        assertFalse(blocked.prepare { assertNotNull(it.message) })
        // the next start tries again
        assertTrue(store(dir).prepare())
    }
}
