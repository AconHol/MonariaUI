package ink.music.playback

import ink.music.core.model.*
import ink.music.data.repo.StoredTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The queues played before: each account its own, a list once, its place kept, the oldest let go. */
class PastQueuesTest {
    @get:Rule val folder = TemporaryFolder()
    private fun track(id: Long) = Track(id, "track $id", emptyList(), AlbumRef(0, "", null), 180_000, Fee.FREE, Quality.STANDARD, true, null)
    private fun context(id: Long?, title: String = "list $id", type: QueueContext.Type = QueueContext.Type.PLAYLIST) = QueueContext(type, id, title)
    private fun queue(id: Long, index: Int = 0, at: Long = 0) =
        SavedQueue((1L..5L).map { StoredTrack(track(id * 100 + it)) }, index, at, SavedContext(context(id)), RepeatMode.ALL)

    @Test fun aListComesBackWhereItWasLeft() {
        PastQueues(folder.root).put(7, "a", queue(1, index = 3, at = 42_000), atMs = 10)
        // (read afresh, as after a restart)
        val past = PastQueues(folder.root); val entry = past.list(7).single()
        assertEquals(PastQueue(entry.id, context(1), 5, track(104), 10), entry.model())
        assertEquals(queue(1, index = 3, at = 42_000), past.songs(7, entry))
        assertEquals("another account has its own", emptyList<PastEntry>(), past.list(8))
    }

    @Test fun aListIsThereOnceAndTheOldestGo() {
        val past = PastQueues(folder.root, limit = 3)
        for (i in 1L..4L) past.put(7, "k$i", queue(i), atMs = i)
        assertEquals(listOf("k4", "k3", "k2"), past.list(7).map { it.key })
        assertEquals(listOf("k3", "k4", "k2"), past.put(7, "k3", queue(3, index = 2), atMs = 9).map { it.key })
        assertEquals(303L, past.list(7).first().track.id)
        assertEquals(listOf("k4", "k2"), past.drop(7) { it.key == "k3" }.map { it.key })
        val files = folder.root.resolve("7").listFiles()!!.map { it.name }
        assertEquals("no songs left behind: $files", 3, files.size)
    }

    @Test fun aBrokenFileIsNoHistory() {
        val past = PastQueues(folder.root)
        val entry = past.put(7, "a", queue(1), atMs = 1).single()
        folder.root.resolve("7/${entry.id}.json.gz").writeText("no")
        assertNull(past.songs(7, entry))
        folder.root.resolve("7/list.json.gz").writeText("no")
        assertEquals(emptyList<PastEntry>(), past.list(7))
    }

    @Test fun whichListsAreTheSame() {
        fun key(c: QueueContext, vararg ids: Long) = queueKey(c) { ids.toList() }
        assertEquals("by its id, whatever is in it now", key(context(1), 1, 2), key(context(1, "renamed"), 3))
        assertTrue(key(context(1), 1, 2) != key(context(1, type = QueueContext.Type.ALBUM), 1, 2))
        val found = context(null, "搜索结果", QueueContext.Type.SEARCH)
        assertTrue("two searches are two lists", key(found, 1, 2) != key(found, 1, 3))
        assertNull("one song found is no list", key(found, 1))
        assertEquals(key(context(null, "最近播放", QueueContext.Type.RECENT), 1, 2), key(context(null, "最近播放", QueueContext.Type.RECENT), 2, 1))
        for (t in listOf(QueueContext.Type.FM, QueueContext.Type.HEART)) assertNull(key(context(1, type = t), 1, 2))
    }
}
