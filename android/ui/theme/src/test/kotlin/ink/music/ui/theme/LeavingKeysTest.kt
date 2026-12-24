package ink.music.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class LeavingKeysTest {
    private fun first(bases: List<Any>) = leavingKeys(null, emptyList(), bases)

    @Test fun copiesAreNumberedInOrder() {
        assertEquals(listOf("A", "B", Pair("A", 2)), first(listOf("A", "B", "A")))
    }

    @Test fun takingTheFirstCopyOutLeavesTheOtherItsKey() {
        val before = listOf("A", "B", "A"); val keys = first(before)
        val after = leavingKeys(before, keys, listOf("B", "A"))
        assertEquals(listOf("B", Pair("A", 2)), after)
        // so the key that is gone is the first copy's
        assertEquals(listOf("A"), keys.filter { it !in after })
    }

    @Test fun takingTheLastCopyOut() {
        val before = listOf("A", "B", "A"); val keys = first(before)
        assertEquals(listOf("A", "B"), leavingKeys(before, keys, listOf("A", "B")))
    }

    @Test fun unchangedListKeepsItsKeys() {
        val before = listOf(1L, 2L, 3L); val keys = first(before)
        assertEquals(keys, leavingKeys(before, keys, listOf(1L, 2L, 3L)))
    }

    @Test fun anythingElseNumbersAfresh() {
        val before = listOf("A", "B", "A"); val keys = first(before)
        // reordered: not a removal
        assertEquals(listOf("B", "A", Pair("A", 2)), leavingKeys(before, keys, listOf("B", "A", "A")))
        // something new: not a removal
        assertEquals(listOf("C", "A"), leavingKeys(before, keys, listOf("C", "A")))
    }

    @Test fun emptiedList() {
        val before = listOf("A"); assertEquals(emptyList<Any>(), leavingKeys(before, first(before), emptyList()))
    }
}
