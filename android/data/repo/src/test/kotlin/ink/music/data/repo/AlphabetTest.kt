package ink.music.data.repo

import android.icu.text.Transliterator
import ink.music.core.contract.Alphabet
import ink.music.core.contract.sortedByName
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlphabetTest {
    @After fun reset() { Alphabet.latin = null }

    private fun pinyin() { val icu = Transliterator.getInstance("Han-Latin; Latin-ASCII"); Alphabet.latin = { icu.transliterate(it) } }

    @Test fun chineseAndLatinNamesAreInOneOrder() {
        pinyin()
        val order = listOf("7 Years", "99 次我爱他", "101", "Adele", "爱情转移", "《爱如潮水》", "Airport", "安静", "Another Day", "Élan", "Faded", "feng", "风", "夜曲", "Yellow", "Yesterday", "Zoo", "最初的梦想", "……")
        assertEquals(order, order.shuffled(java.util.Random(4)).sortedByName { it })
        assertEquals(order, order.reversed().sortedByName { it })
        // names of the same sound keep together, and a count is a number
        assertEquals(listOf("张杰", "张洁", "张杰", "张洁").sorted(), listOf("张洁", "张杰", "张洁", "张杰").sortedByName { it })
        assertEquals(listOf("第2集", "第10集", "Vol. 2", "Vol. 10"), listOf("Vol. 10", "第10集", "Vol. 2", "第2集").sortedByName { it })
    }

    /** Before Android 10 only the first letters are known: they have to be right for the characters in use. */
    @Test fun withoutPinyinTheFirstLettersDo() {
        val icu = Transliterator.getInstance("Han-Latin; Latin-ASCII")
        val order = android.icu.text.Collator.getInstance(java.util.Locale.CHINA)
        // the 3755 common characters of GB 2312
        val common = (0xB0..0xD7).flatMap { a -> (0xA1..0xFE).map { b -> String(byteArrayOf(a.toByte(), b.toByte()), charset("GB2312")) } }.filter { it.single() in '\u4E00'..'\u9FFF' }
        assertEquals(3755, common.size)
        val wrong = common.filter { Alphabet.initials(it, order).trim() != icu.transliterate(it).take(1).lowercase() }
        // (a few have several readings, and the two choose differently)
        assertTrue("${wrong.size}: $wrong", wrong.size < 40)
        assertEquals(listOf("安静", "Adele", "不再犹豫", "Beyond", "Zoo"), listOf("Zoo", "Beyond", "不再犹豫", "Adele", "安静").sortedBy { Alphabet.initials(it, order).trim().lowercase() })
    }

    @Test fun manyNamesAreQuick() {
        pinyin()
        // (2000 characters in all)
        val names = (0 until 5000).map { n -> (0..7).map { '\u5000' + (n * 8 + it) % 2000 }.joinToString("") + " Live $n" }
        Alphabet.key("一")
        val start = System.nanoTime(); names.sortedByName { it }; val first = System.nanoTime(); names.sortedByName { it }; val again = System.nanoTime()
        println("5000 names: ${(first - start) / 1_000_000} ms, again ${(again - first) / 1_000_000} ms")
        assertTrue((again - first) / 1_000_000 < 200 && (first - start) / 1_000_000 < 1500)
    }
}
