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
}
