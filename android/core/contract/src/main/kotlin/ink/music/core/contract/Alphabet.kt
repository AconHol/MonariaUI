package ink.music.core.contract

import java.text.Collator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One A–Z order for Chinese and Latin names together: 爱情 (ai qing) stands behind "Adele" and in front of "Airport".
 * Numbers come first and count as numbers ("Vol. 2" before "Vol. 10"); case, accents and punctuation do not count.
 */
object Alphabet {
    /** The pinyin of a Chinese character. Without it (before Android 10) only its first letter is used. */
    @Volatile var latin: ((String) -> String)? = null
        set(value) { field = value; keys.clear(); sounds.clear() }

    private val keys = ConcurrentHashMap<String, String>()
    /** By character: the system takes far longer to look one up. */
    private val sounds = ConcurrentHashMap<Char, String>()
    private val numbers = Regex("[0-9]+")

    /** To be compared as it is. Two names with the same sound keep apart. */
    fun key(text: String): String = keys[text] ?: make(text).also { if (keys.size > 20_000) keys.clear(); keys[text] = it }

    /** Works out the keys of [names] away from the screen: many at once take a moment. */
    suspend fun learn(names: List<String>) = withContext(Dispatchers.Default) { names.forEach(::key) }

    private fun make(text: String): String {
        val read = if (text.none(::han)) text else buildString {
            for (c in text) if (!han(c)) append(c) else append(' ').append(sounds.getOrPut(c) { runCatching { latin?.invoke(c.toString()) }.getOrNull() ?: initials(c.toString()) }).append(' ')
        }
        val plain = StringBuilder()
        for (c in java.text.Normalizer.normalize(read, java.text.Normalizer.Form.NFKD).lowercase(Locale.ROOT)) when {
            c.isLetterOrDigit() -> plain.append(c)
            Character.getType(c) == Character.NON_SPACING_MARK.toInt() || c == '\'' || c == '’' -> {}
            plain.isNotEmpty() && plain.last() != ' ' -> plain.append(' ')
        }
        val counted = numbers.replace(plain.trim()) { it.value.trimStart('0').padStart(10, '0') }
        // (a name of nothing but signs goes last)
        return counted.ifEmpty { "\uFFFF" } + '\u0000' + text
    }

    private fun han(c: Char) = c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' || c == '〇'

    /** The first character of each letter in the order of pinyin; none starts with I, U or V. */
    private const val FIRST = "阿八嚓咑妸发旮哈丌咔垃妈拏噢妑七呥仨他屲夕丫帀"
    private const val LETTERS = "abcdefghjklmnopqrstwxyz"
    private val collator by lazy { Collator.getInstance(Locale.CHINA) }
    /** [text] with the first letter of its pinyin for each Chinese character. [order]: by pinyin, as Android has it. */
    fun initials(text: String, order: Comparator<Any> = collator) = buildString {
        for (c in text) if (!han(c)) append(c) else synchronized(order) {
            append(' ').append(LETTERS[FIRST.indexOfLast { order.compare(it.toString(), c.toString()) <= 0 }.coerceAtLeast(0)]).append(' ')
        }
    }
}

/** Sorted by [name], see [Alphabet]. */
inline fun <T> Iterable<T>.sortedByName(crossinline name: (T) -> String): List<T> = sortedBy { Alphabet.key(name(it)) }
