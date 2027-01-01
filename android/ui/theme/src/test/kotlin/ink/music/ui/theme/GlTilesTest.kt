package ink.music.ui.theme

import androidx.compose.ui.unit.IntRect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** An effect's picture cut into parts round what is left out of it ([Tiles]): everything once, nothing twice. */
class GlTilesTest {
    private fun check(box: IntRect, hole: IntRect?, k: Int) {
        val t = Tiles(box, hole, k)
        val name = "$box less $hole by $k"
        // the points shown: each once, but for the hole
        val seen = Array(box.height + k) { IntArray(box.width + k) }
        for (tile in t.all) {
            assertEquals("$name: whole pixels from the box's corner", 0, Math.floorMod(tile.on.left - box.left, k) + Math.floorMod(tile.on.top - box.top, k))
            for (y in 0 until t.px(tile.on.height) * k) for (x in 0 until t.px(tile.on.width) * k)
                seen[tile.on.top - box.top + y][tile.on.left - box.left + x]++
        }
        for (y in 0 until box.height) for (x in 0 until box.width) {
            val out = t.hole?.contains(androidx.compose.ui.unit.IntOffset(box.left + x, box.top + y)) == true
            assertEquals("$name at $x, $y", if (out) 0 else 1, seen[y][x])
        }
        t.hole?.let { h -> assertTrue("$name: no more left out than asked", hole != null && h.left >= hole.left && h.top >= hole.top && h.right <= hole.right && h.bottom <= hole.bottom) }
        // the buffer: each part in its own place, with the pixels round it, and inside it
        val used = Array(t.h) { BooleanArray(t.w) }
        for (tile in t.all) for (y in -t.edge until t.px(tile.on.height) + t.edge) for (x in -t.edge until t.px(tile.on.width) + t.edge) {
            assertTrue("$name: room", tile.at.y + y in 0 until t.h && tile.at.x + x in 0 until t.w)
            assertTrue("$name: apart", !used[tile.at.y + y][tile.at.x + x]); used[tile.at.y + y][tile.at.x + x] = true
        }
    }

    @Test fun everythingOnce() {
        for (k in 1..2) {
            check(IntRect(0, 0, 90, 180), null, k)
            check(IntRect(0, 0, 90, 180), IntRect(11, 13, 71, 150), k)
            check(IntRect(-17, -23, 140, 151), IntRect(9, 9, 111, 111), k)
            check(IntRect(-17, -23, 100, 151), IntRect(9, 9, 100, 111), k)      // nothing to the right
            check(IntRect(0, 0, 100, 100), IntRect(0, 0, 100, 60), k)           // only below
            check(IntRect(3, 5, 1080 / 8, 2400 / 8), IntRect(20, 21, 120, 280), k)
        }
    }

    @Test fun nothingLeft() = assertTrue(Tiles(IntRect(0, 0, 50, 50), IntRect(-5, 0, 50, 60), 1).all.isEmpty())

    @Test fun aSmallHoleIsNotWorthIt() = assertNull(Tiles(IntRect(0, 0, 100, 100), IntRect(40, 40, 60, 60), 1).hole)

    @Test fun roomIsSaved() {
        // a cover's edge and its corona: 1020 px, 140 round it, 170 of it moving
        val box = IntRect(-140, -140, 1160, 1160); val t = Tiles(box, IntRect(170, 170, 850, 850), 1)
        val drawn = t.all.sumOf { it.on.width * it.on.height }
        assertTrue("${t.w} x ${t.h}", t.w * t.h < drawn * 1.12 && t.w * t.h < box.width * box.height * 4 / 5)
    }
}
