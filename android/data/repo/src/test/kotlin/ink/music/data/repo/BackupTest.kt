package ink.music.data.repo

import ink.music.core.model.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class BackupTest {
    private val song = StoredTrack(fixtureSong)
    private val options = BackupOptions(AppSettings(searchSources = listOf("one","two"),localPlaybackOrder = listOf("LOCAL","one")))
    private val lists = LocalCollection().create("Imported", listOf(fixtureSong))
        .update(FAVORITES) { localList(FAVORITES,it.summary.name,listOf(fixtureSong)) }
    private val backup = LocalArchive(1,"Reader",lists,listOf(BackupRecent(10,song)),mapOf(song.id to StoredVersion("one",song)),
        options,listOf(buildJsonObject { put("title","Test"); put("origin","https://example.org/test.js") }),null)
    private val plugin = LxScript("one","Fixture",null,null,null,null,emptySet(),LxStatus.Ready,type = SourceType.MUSICFREE,
        methods = setOf("search"))

    @Test fun roundTripIncludesVersionsLikesAndMetadata() {
        val payload = storageJson.encodeToString(backup.checkFormat())
        assertEquals(backup,storageJson.decodeFromString<LocalArchive>(payload).checkFormat())
        assertFalse("body" in payload)
        val withBody = backup.copy(sources = listOf(buildJsonObject { put("body","/* fixture */") }))
        assertEquals(withBody,storageJson.decodeFromString<LocalArchive>(storageJson.encodeToString(withBody)))
    }

    /** What the full app wrote: catalogs, ways of playing and origins this one does not have. */
    @Test fun aBackupOfTheFullAppIsReadForWhatItHasHere() {
        val written = storageJson.encodeToString(backup)
            .replace(""""options":{"catalog":"NETEASE","sourceId":null""",""""options":{"catalog":"QQ","sourceId":null""")
            .replace(""""mode":"ACCOUNT_FIRST"""",""""mode":"ACCOUNT_ONLY"""")
            .replace(""""library":{""",""""library":{"origins":{"-101":{"provider":"NETEASE","externalId":"7","region":""}},""")
        assertTrue(""""catalog":"QQ"""" in written && "ACCOUNT_ONLY" in written && "origins" in written)
        val read = storageJson.decodeFromString<LocalArchive>(written).checkFormat()
        assertEquals(lists,read.library)
        val settings = read.options.apply(StoredSettings(),true,listOf(plugin))
        assertEquals("the plugin that is here, for none was named","one",settings.localSourceId)
        assertEquals(listOf("LOCAL","one"),settings.localPlaybackOrder)
    }

    /** And the other way round: that one wants a catalog it knows, named together with its plugin or not at all. */
    @Test fun whatIsWrittenHereTheFullAppAccepts() {
        val none = storageJson.encodeToJsonElement(BackupOptions(AppSettings())).jsonObject
        assertEquals(JsonPrimitive("NETEASE"),none["catalog"]); assertEquals(JsonNull,none["sourceId"])
        val some = storageJson.encodeToJsonElement(BackupOptions(AppSettings(localSourceId = "one"))).jsonObject
        assertEquals(JsonPrimitive("MUSICFREE"),some["catalog"]); assertEquals(JsonPrimitive("one"),some["sourceId"])
        assertEquals(setOf("catalog","sourceId","home","mode","search","charts","playback"),none.keys)
        assertEquals(setOf("rows","next"),storageJson.encodeToJsonElement(lists).jsonObject.keys)
    }

    @Test fun theListeningRecordComesAlongAndOldBackupsHaveNone() {
        val heard = ListeningArchive(listOf(song), plays = listOf("1000 ${song.id} -1 FINISHED 0 480 60000 1 0 60000 0"), ways = listOf(ArchivedWay(output = OutputKind.WIRED)))
        val whole = backup.copy(listening = heard)
        assertEquals(whole,storageJson.decodeFromString<LocalArchive>(storageJson.encodeToString(whole.checkFormat())).checkFormat())
        assertNull(storageJson.decodeFromString<LocalArchive>(storageJson.encodeToString(backup)).listening)
        assertTrue(runCatching { whole.copy(listening = heard.copy(plays = listOf("1000"))).checkFormat() }.isFailure)
        // and the page's own restore takes this file too
        assertEquals(heard,storageJson.decodeFromString<ListeningFile>(storageJson.encodeToString(whole)).listening)
    }

    @Test fun mergeRemapsCollidingIdsPreservesEditsAndIsIdempotent() {
        val old = LocalCollection().create("Other",emptyList())
        val merged = old.combineBackup(lists)
        assertEquals(merged,merged.combineBackup(lists))
        assertEquals(listOf("Other","Imported"),merged.rows.drop(1).map { it.summary.name })
        assertEquals(listOf(song),merged.rows.first().tracks)
        assertEquals(listOf(song),merged.rows.last().tracks)
        val mine = merged.update(-102) { localList(-102,"Imported",listOf(fixtureSong.copy(id = 43))) }
        assertEquals("nothing of one's own is lost",listOf(43L,42L),mine.combineBackup(lists).rows.last().tracks.map { it.id })
    }

    @Test fun rejectsUnknownVersionOrMissingFavorites() {
        for (bad in listOf(backup.copy(format = 42),backup.copy(library = lists.copy(rows = lists.rows.drop(1))),
            backup.copy(options = options.copy(sourceId = "one"))))
            assertTrue(runCatching { bad.checkFormat() }.isFailure)
    }

    @Test fun theCatalogInUseStaysUnlessAReplacementNamesOneThatIsHere() {
        val before = StoredSettings(localSourceId = "one",keepScreenOn = true)
        val named = options.copy(catalog = "MUSICFREE",sourceId = "two")
        val both = listOf(plugin,plugin.copy(id = "two"))
        assertEquals("two",named.apply(before,true,both).localSourceId)
        assertEquals("one",named.apply(before,false,both).localSourceId)
        assertEquals("not installed","one",named.apply(before,true,listOf(plugin)).localSourceId)
        assertNull(named.apply(before,true,emptyList()).localSourceId)
        assertTrue("only what a backup has is replaced",named.apply(before,true,both).keepScreenOn)
    }
}
