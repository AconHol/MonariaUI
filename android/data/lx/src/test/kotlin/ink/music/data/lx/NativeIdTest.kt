package ink.music.data.lx

import ink.music.core.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** LX scripts are asked for a plugin's song by the id its platform knows it by. */
class NativeIdTest {
    private val plugin = LxScript("p", "Plugin", null, "1", null, null, emptySet(), LxStatus.Ready, type = SourceType.MUSICFREE)
    private fun song(ref: String?) = Track(MUSICFREE_ID_BASE + 5, "Lake", listOf(ArtistRef(1, "Two")), AlbumRef(9, "Field", null),
        168_000, Fee.FREE, Quality.STANDARD, true, null, ref = ref)

    @Test fun eachPlatformsId() {
        assertEquals(186016L, song("p:wy:186016").native(listOf(plugin))!!.id)
        assertEquals("tx" to "mid", song("p:tx:mid").native(listOf(plugin))!!.let { it.lxKey to it.ref })
        assertEquals("kg" to "HASH", song("p:kg:1").native(listOf(plugin), mapOf("hash" to "HASH"))!!.let { it.lxKey to it.ref })
        val own = song(null).copy(id = 42)
        assertSame(own, own.native(emptyList()))
    }

    @Test fun nothingIsGuessed() {
        assertNull(song("p:-:x").native(listOf(plugin)))
        assertNull(song("p:wy:abc").native(listOf(plugin)))
        assertNull(song("gone:wy:186016").native(listOf(plugin)))
        assertNull(song(null).native(listOf(plugin)))
    }
}
