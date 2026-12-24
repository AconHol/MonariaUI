package ink.music.data.repo

import ink.music.core.model.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Test

class VersionResolverTest {
    private val input = fixtureSong
    private val qq = input.copy(id = QQ_ID_BASE+7)
    private val kg = input.copy(id = KUGOU_ID_BASE+3)
    private val order = listOf("QQ","KUGOU","NETEASE","LOCAL")
    private val all = listOf(input,qq,kg)

    @Test fun originalThenPriorityAndNeverADisabledOrRejectedSource() = runBlocking {
        val tried = mutableListOf<String>()
        suspend fun test(keys: List<String>, blocked: Set<Pair<String,Long>> = emptySet()): SongVersion? =
            resolveRecording(input,keys,null,blocked,{ key -> all.filter { it.sourceKey == key } }) {
                tried += it.source
                "ok".takeIf { _ -> it.song == kg }
            }?.first
        assertEquals(kg,test(order)?.song)
        assertEquals(listOf("NETEASE","QQ","KUGOU"),tried)
        tried.clear()
        assertEquals(kg,test(order - "NETEASE",setOf("QQ" to qq.id))?.song)
        assertEquals(listOf("KUGOU"),tried)
        tried.clear()
        assertNull(test(emptyList()))
        assertTrue(tried.isEmpty())
    }

    @Test fun rememberedSelectionSurvivesSerializationAndIsDiscardedOnFailure() = runBlocking {
        val selected = StoredVersion(SongVersion("KUGOU",kg))
        val encoded = storageJson.encodeToString(mapOf(input.id to selected))
        val saved = storageJson.decodeFromString<Map<Long,StoredVersion>>(encoded).getValue(input.id).model()
        val tried = mutableListOf<String>()
        val match = resolveRecording(input,order,saved,emptySet(),{ key -> all.filter { it.sourceKey == key } }) {
            tried += it.source
            it.song.name.takeIf { _ -> it.song != kg }
        }
        assertEquals(listOf("KUGOU","NETEASE"),tried)
        assertEquals(input,match?.first?.song)
        assertFalse(encoded.contains("https://"))
    }

    @Test fun rejectPreviewMetadataAndAvoidShortFiles() = runBlocking {
        assertTrue(30_000L.isShortPreview(168_000L))
        assertTrue(90_000L.isShortPreview(168_000L))
        assertFalse(166_000L.isShortPreview(168_000L))
        assertFalse(0L.isShortPreview(168_000L))
        val result = resolveRecording(input,order,null,emptySet(), { key -> all.filter { it.sourceKey == key } }) {
            val duration = if (it.song == qq) 30_000L else 168_000L
            it.song.takeUnless { song -> song == input || duration.isShortPreview(input.durationMs) }
        }
        assertEquals(kg,result?.second)
    }

    @Test fun nonMatchingResultsAndDifferentEditionsAreNeverTried() = runBlocking {
        assertTrue(input.sameRecording(qq.copy(name=" ＬＡＫＥ ",durationMs=input.durationMs+3000)))
        assertFalse(input.sameRecording(qq.copy(durationMs=input.durationMs-3001)))
        assertFalse(input.sameRecording(qq.copy(artists=listOf(ArtistRef(9,"Someone")))))
        for (label in listOf("Live","DJ","伴奏","Cover","翻唱","Remix")) {
            assertFalse(input.sameRecording(qq.copy(album=qq.album.copy(name=label))))
            assertFalse(input.sameRecording(qq.copy(name="Lake ($label)")))
        }
        assertTrue(input.copy(name="Lake (Live)").sameRecording(qq.copy(name="Lake (live)")))
        val skipped = resolveRecording(input,listOf("QQ"),null,emptySet(),
            { listOf(qq.copy(translation="现场"),qq.copy(durationMs=5)) }) { error("mismatch") }
        assertNull(skipped)
    }

    private fun lx(id: String, vararg on: Platform) = LxScript(id,id,null,null,null,null,on.toSet(),LxStatus.Ready)
    private val plugin = lx("plugin").copy(type = SourceType.MUSICFREE,methods = setOf("search","getMediaSource"))
    private val scripts = listOf(lx("a",Platform.QQ),plugin,lx("b",Platform.NETEASE,Platform.QQ),lx("lost").copy(status = LxStatus.Failed("x")))

    @Test fun songsPlayFromTheDeviceThenPluginsThenLxUnlessArrangedOtherwise() {
        val old = storageJson.decodeFromString<StoredSettings>("{}").model()
        assertEquals(listOf("LOCAL"),old.playbackSources(emptyList(),null))
        assertEquals(listOf("LOCAL","plugin","b","a"),old.playbackSources(scripts,"b"))
        val config = old.copy(localPlaybackOrder = listOf("a","offline","LOCAL"))
        val restored = storageJson.decodeFromString<StoredSettings>(storageJson.encodeToString(StoredSettings(config))).model()
        assertEquals(config,restored)
        assertEquals("what is not here is passed over",listOf("a","LOCAL"),restored.playbackSources(scripts,"b"))
    }
}
