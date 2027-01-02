package ink.music.data.repo

import ink.music.core.model.*
import org.junit.Assert.*
import org.junit.Test

class LocalCollectionTest {
    @Test fun copiesAreIndependentAcrossPersistenceAndRemoval() {
        val song = Track(QQ_ID_BASE + 7,"A", emptyList(),AlbumRef(3,"B",null),10,Fee.FREE,Quality.STANDARD,true,null,ref="fixture")
        val list = LocalCollection().create("One",listOf(song,song)).create("Two",listOf(song))
        val restored = requireNotNull(decodeStored<LocalCollection>(storageJson.encodeToString(list)))
        val after = restored.update(FAVORITES - 1) { null }
        assertEquals(listOf(FAVORITES,FAVORITES - 2), after.rows.map { it.summary.id })
        assertEquals(song,after.rows.last().model().tracks.single())
        assertEquals(1,list.rows[1].summary.trackCount)
    }

    @Test fun manySongsAreAddedAtOnceAndOnlyTheNewOnesCount() {
        fun song(id: Long) = Track(id, "$id", emptyList(), AlbumRef(3, "B", null), 10, Fee.FREE, Quality.STANDARD, true, null)
        val list = FAVORITES - 1
        val before = LocalCollection().create("One", listOf(song(1), song(2)))
        val (after, new) = before.add(list, listOf(song(4), song(2), song(QQ_ID_BASE + 3), song(4)))
        assertEquals(2, new)
        assertEquals(listOf(1L, 2L, 4L, QQ_ID_BASE + 3), after.rows.last().model().tracks.map(Track::id))
        assertEquals(4, after.rows.last().summary.trackCount)
        assertEquals(0, after.add(list, listOf(song(1), song(4))).second)
    }
}
