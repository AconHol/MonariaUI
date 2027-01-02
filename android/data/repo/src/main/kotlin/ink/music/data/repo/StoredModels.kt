package ink.music.data.repo

import ink.music.core.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val storageJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

@Serializable
data class StoredArtist(val id: Long, val name: String) {
    constructor(value: ArtistRef) : this(value.id, value.name)
    fun model() = ArtistRef(id, name)
}

@Serializable
data class StoredAlbum(val id: Long, val name: String, val cover: String?) {
    constructor(value: AlbumRef) : this(value.id, value.name, value.coverUrl)
    fun model() = AlbumRef(id, name, cover)
}

@Serializable
data class StoredTrack(
    val id: Long, val name: String, val artists: List<StoredArtist>, val album: StoredAlbum,
    val duration: Long, val fee: Fee, val quality: Quality, val playable: Boolean,
    val unavailable: Unavailable?, val trial: Boolean = false, val translation: String? = null, val ref: String? = null,
    val top: Quality? = null,
) {
    constructor(value: Track) : this(value.id, value.name, value.artists.map(::StoredArtist), StoredAlbum(value.album),
        value.durationMs, value.fee, value.maxQuality, value.playable, value.unavailable, value.trialOnly, value.translation, value.ref, value.songQuality)
    fun model() = Track(id, name, artists.map(StoredArtist::model), album.model(), duration,
        fee, quality, playable, unavailable, trial, translation, ref, top)
}

@Serializable
internal data class StoredPlaylist(
    val id: Long, val name: String, val cover: String?, val creator: String, val creatorAvatar: String?,
    val trackCount: Int, val playCount: Long, val description: String?, val kind: PlaylistKind,
    val mine: Boolean, val subscribed: Boolean,
) {
    constructor(value: PlaylistSummary) : this(value.id, value.name, value.coverUrl, value.creatorName,
        value.creatorAvatarUrl, value.trackCount, value.playCount, value.description, value.kind,
        value.isMine, value.isSubscribed)
    fun model() = PlaylistSummary(id, name, cover, creator, creatorAvatar, trackCount, playCount, description,
        kind, mine, subscribed)
}

@Serializable
internal data class StoredPlaylistDetail(val summary: StoredPlaylist, val tracks: List<StoredTrack>) {
    constructor(value: PlaylistDetail) : this(StoredPlaylist(value.summary), value.tracks.map(::StoredTrack))
    fun model() = PlaylistDetail(summary.model(), tracks.map(StoredTrack::model))
}

@Serializable
internal data class StoredAlbumDetail(
    val album: StoredAlbum, val artists: List<StoredArtist>, val time: Long?, val description: String?,
    val tracks: List<StoredTrack>,
) {
    constructor(value: AlbumDetail) : this(StoredAlbum(value.album), value.artists.map(::StoredArtist),
        value.publishTime, value.description, value.tracks.map(::StoredTrack))
    fun model() = AlbumDetail(album.model(), artists.map(StoredArtist::model), time, description, tracks.map(StoredTrack::model))
}

@Serializable
internal data class StoredArtistDetail(
    val artist: StoredArtist, val avatar: String?, val description: String?, val tracks: List<StoredTrack>, val albums: Int,
    val alias: List<String> = emptyList(), val musicCount: Int = 0, val mvCount: Int = 0, val fans: Long? = null,
    val albumBriefs: List<StoredAlbumBrief> = emptyList(), val intro: List<StoredIntroSection> = emptyList(),
    val followed: Boolean = false,
) {
    constructor(value: ArtistDetail) : this(StoredArtist(value.artist), value.avatarUrl, value.briefDesc,
        value.hotSongs.map(::StoredTrack), value.albumCount, value.alias, value.musicCount, value.mvCount, value.fans,
        value.albums.map(::StoredAlbumBrief), value.intro.map(::StoredIntroSection), value.followed)
    fun model() = ArtistDetail(artist.model(), avatar, description, tracks.map(StoredTrack::model), albums,
        alias, musicCount, mvCount, fans, albumBriefs.map(StoredAlbumBrief::model), intro.map(StoredIntroSection::model), followed)
}

@Serializable
internal data class StoredAlbumBrief(val album: StoredAlbum, val time: Long?, val trackCount: Int) {
    constructor(value: AlbumBrief) : this(StoredAlbum(value.album), value.publishTime, value.trackCount)
    fun model() = AlbumBrief(album.model(), time, trackCount)
}

@Serializable
internal data class StoredIntroSection(val title: String, val text: String) {
    constructor(value: IntroSection) : this(value.title, value.text)
    fun model() = IntroSection(title, text)
}

@Serializable
internal data class StoredWord(val start: Long, val duration: Long, val text: String) {
    constructor(value: LyricWord) : this(value.startMs, value.durationMs, value.text)
    fun model() = LyricWord(start, duration, text)
}

@Serializable
internal data class StoredLine(val start: Long, val duration: Long, val text: String, val words: List<StoredWord>?) {
    constructor(value: LyricLine) : this(value.startMs, value.durationMs, value.text, value.words?.map(::StoredWord))
    // (what was kept before 0.28.5 may still have the no-break spaces)
    fun model() = LyricLine(start, duration, text, words?.map(StoredWord::model)).breakable()
}

@Serializable
internal data class StoredLyrics(
    val lines: List<StoredLine>, val translation: List<StoredLine>?, val credits: List<String>, val pure: Boolean, val channel: String? = null,
    /** Whose they are, to find the song by them. */
    val song: StoredTrack? = null,
) {
    constructor(value: Lyrics) : this(value.lines.map(::StoredLine), value.translation?.map(::StoredLine),
        value.credits, value.isPureMusic)
    fun model() = Lyrics(lines.map(StoredLine::model), translation?.map(StoredLine::model), credits, pure)
}

@Serializable
internal data class StoredSeededRecs(val title: String, val seed: StoredTrack?, val tracks: List<StoredTrack>) {
    constructor(value: SeededRecs) : this(value.title, value.seed?.let(::StoredTrack), value.tracks.map(::StoredTrack))
    fun model() = SeededRecs(title, seed?.model(), tracks.map(StoredTrack::model))
}

@Serializable
internal data class StoredComment(
    val id: Long, val userName: String, val avatarUrl: String?, val text: String, val timeMs: Long,
    val likedCount: Int, val liked: Boolean, val replyTo: String?, val replyCount: Int = 0, val replyToUser: String? = null,
) {
    constructor(value: Comment) : this(value.id, value.userName, value.avatarUrl, value.text, value.timeMs,
        value.likedCount, value.liked, value.replyTo, value.replyCount, value.replyToUser)
    fun model() = Comment(id, userName, avatarUrl, text, timeMs, likedCount, liked, replyTo, replyCount, replyToUser)
}

@Serializable
internal data class StoredCommentPage(val items: List<StoredComment>, val next: String?)

@Serializable
internal data class StoredHotSearch(val word: String, val label: String?, val score: Long) {
    constructor(value: HotSearch) : this(value.word, value.label, value.score)
    fun model() = HotSearch(word, label, score)
}

@Serializable
internal data class StoredSettings(
    val theme: ThemeId = ThemeId.A, val coverTint: Boolean = true, val backlight: Boolean = false,
    val partialRefresh: Boolean = true, val transition: Transition = Transition.INK, val autoFullRefreshEvery: Int = 0,
    val streamQuality: Quality = Quality.EXHIGH, val downloadQuality: Quality = Quality.LOSSLESS,
    val cacheWhilePlaying: Boolean = true, val cacheLimitMb: Int = 2048, val pauseOnUnplug: Boolean = true,
    val wordByWordLyrics: Boolean = true, val showTranslation: Boolean = true, val lockscreenLyrics: Boolean = false,
    val downloadOnWifiOnly: Boolean = true, val fontScale: Float = 1f,
    val language: AppLanguage = AppLanguage.SYSTEM, val eink: EinkMode = EinkMode.AUTO,
    val trueScreen: Boolean = false, val inkOnImages: Boolean = false, val iconStyle: IconStyle = IconStyle.THEME,
    val einkFlash: Boolean = true, val ditherEffects: Boolean = true, val imageReveal: Boolean = true,
    val playlistOrder: PlaylistOrder = PlaylistOrder.DEFAULT, val inkMorph: Boolean = true,
    val edgeDissolve: Boolean = true, val motionBlur: Boolean = false, val deviceSim: Boolean = false,
    val desktopLyrics: Boolean = false,
    val persistentNotification: Boolean = false, val sleepDetection: Boolean = false,
    // v14
    val lcdColor: Boolean = false, val desktopLyricStyle: StoredDesktopLyricStyle = StoredDesktopLyricStyle(),
    /** Keyed by ThemeId name; kept as strings so an unknown key is skipped instead of failing the whole settings. */
    val themeDisplay: Map<String, StoredDisplayPrefs> = emptyMap(),
    val sleepWaitSong: Boolean = false,
    val uiDpi: Int = 0,
    val inkGlow: Boolean = false, val motionInk: Boolean = false, val coverDust: Boolean = false,
    val inkGlowLevel: Float = 1f, val motionInkLevel: Float = 1f, val coverDustLevel: Float = 1f,
    val inkSpread: Float = 1f,
    val showSleepCountdownEverywhere: Boolean = false,
    val coverDustBorderless: Boolean = false, val legacyScreen: Boolean = false, val fullEffects: Boolean = false,
    val coverPress: CoverPress = CoverPress.SAVE, val desktopLyricsLocked: Boolean = false, val listeningRecord: Boolean = true, val playWithOthers: Boolean = false, val usbExclusive: Boolean = false, val speakerRate: Boolean = true,
    val coverDustErosion: Boolean = false,
    val coverEdgeSoft: Float = 1f, val coverGrain: Float = 1f,
    val coverScaleSmall: Boolean = true,
    val coverEdgeFlow: Float = 1f,
    val coverEdgeInk: Boolean = false,
    val coverChange: Int = 0, val coverSand3d: Boolean = false, val inkGlowOverlay: Boolean = false,
    val showUpNext: Boolean = true,
    val localMinSec: Int = 30,
    val localSort: LocalSort = LocalSort.TITLE, val gainMode: GainMode = GainMode.OFF,
    val localSourceId: String? = null,
    val localHomeSections: Map<String,List<String>> = emptyMap(),
    val keepScreenOn: Boolean = false,
    val keepScreenOnPaused: Boolean = false,
    /** 空列表跟随曲库，否则为 MusicFree 脚本 UUID。 */
    val searchSources: List<String> = emptyList(),
    val localPlaybackOrder: List<String>? = null,
    val toplistSources: List<String> = emptyList(),
    val lxOrder: List<String> = emptyList(),
    val lyricOrder: List<LyricSource> = LyricSource.entries,
    val disabledLyricSources: Set<LyricSource> = emptySet(),
    val downloadPlace: DownloadPlace = DownloadPlace.APP, val downloadLyrics: LyricTag = LyricTag.LINE,
    val songSorts: Map<Long, SongSort> = emptyMap(),
    val sidePanelTablet: Float = 1f, val sidePanelLandscape: Float = 1f,
) {
    constructor(value: AppSettings) : this(value.theme, value.coverTint, value.backlight, value.partialRefresh,
        value.transition, value.autoFullRefreshEvery, value.streamQuality, value.downloadQuality, value.cacheWhilePlaying,
        value.cacheLimitMb, value.pauseOnUnplug, value.wordByWordLyrics, value.showTranslation, value.lockscreenLyrics,
        value.downloadOnWifiOnly, value.fontScale, value.language, value.eink, value.trueScreen, value.inkOnImages,
        value.iconStyle, value.einkFlash, value.ditherEffects, value.imageReveal, value.playlistOrder, value.inkMorph,
        value.edgeDissolve, value.motionBlur, value.deviceSim, value.desktopLyrics,
        value.persistentNotification, value.sleepDetection, value.lcdColor, StoredDesktopLyricStyle(value.desktopLyricStyle),
        value.themeDisplay.entries.associate { (k, v) -> k.name to StoredDisplayPrefs(v) }, value.sleepWaitSong, value.uiDpi, value.inkGlow, value.motionInk, value.coverDust,
        value.inkGlowLevel, value.motionInkLevel, value.coverDustLevel, value.inkSpread,
        coverDustBorderless = value.coverDustBorderless, legacyScreen = value.legacyScreen, fullEffects = value.fullEffects,
        coverPress = value.coverPress, desktopLyricsLocked = value.desktopLyricsLocked, listeningRecord = value.listeningRecord, playWithOthers = value.playWithOthers, usbExclusive = value.usbExclusive, speakerRate = value.speakerRate, coverDustErosion = value.coverDustErosion,
        coverEdgeSoft = value.coverEdgeSoft, coverGrain = value.coverGrain,
        coverScaleSmall = value.coverScaleSmall, coverEdgeFlow = value.coverEdgeFlow, coverEdgeInk = value.coverEdgeInk,
        coverChange = value.coverChange, coverSand3d = value.coverSand3d, inkGlowOverlay = value.inkGlowOverlay, showUpNext = value.showUpNext,
        localPlaybackOrder = value.localPlaybackOrder,
        downloadPlace = value.downloadPlace, downloadLyrics = value.downloadLyrics, songSorts = value.songSorts,
        sidePanelTablet = value.sidePanelTablet, sidePanelLandscape = value.sidePanelLandscape,
        searchSources = value.searchSources, toplistSources = value.toplistSources,
        lxOrder = value.lxOrder, lyricOrder = value.lyricOrder, disabledLyricSources = value.disabledLyricSources,
        keepScreenOn = value.keepScreenOn, keepScreenOnPaused = value.keepScreenOnPaused,
        localSort = value.localSort, gainMode = value.gainMode,
        localMinSec = value.localMinSec, localSourceId = value.localSourceId, localHomeSections = value.localHomeSections)
    fun model() = AppSettings(theme, coverTint, backlight, partialRefresh, transition, autoFullRefreshEvery,
        streamQuality, downloadQuality, cacheWhilePlaying, cacheLimitMb, pauseOnUnplug, wordByWordLyrics, showTranslation,
        lockscreenLyrics, downloadOnWifiOnly, fontScale, language, eink, trueScreen, inkOnImages, iconStyle,
        einkFlash, ditherEffects, imageReveal, playlistOrder, inkMorph, edgeDissolve, motionBlur, deviceSim, desktopLyrics,
        persistentNotification, sleepDetection, lcdColor, desktopLyricStyle.model(),
        themeDisplay.mapNotNull { (k, v) -> ThemeId.entries.firstOrNull { it.name == k }?.let { it to v.model() } }.toMap(), sleepWaitSong, uiDpi, inkGlow, motionInk, coverDust,
        inkGlowLevel.coerceIn(.25f, 2f), motionInkLevel.coerceIn(.25f, 2f), coverDustLevel.coerceIn(.25f, 2f), inkSpread.coerceIn(0f, 2f),
        coverDustBorderless = coverDustBorderless, legacyScreen = legacyScreen, fullEffects = fullEffects,
        coverPress = coverPress, desktopLyricsLocked = desktopLyricsLocked, listeningRecord = listeningRecord, playWithOthers = playWithOthers, usbExclusive = usbExclusive, speakerRate = speakerRate, coverDustErosion = coverDustErosion,
        coverEdgeSoft = coverEdgeSoft.coerceIn(.5f, 2f), coverGrain = coverGrain.coerceIn(1f, 2.5f),
        coverScaleSmall = coverScaleSmall, coverEdgeFlow = coverEdgeFlow.coerceIn(0f, 2f), coverEdgeInk = coverEdgeInk,
        coverChange = coverChange.coerceIn(0, 2), coverSand3d = coverSand3d, inkGlowOverlay = inkGlowOverlay, showUpNext = showUpNext,
        localMinSec = localMinSec.coerceAtLeast(0),
        localSort = localSort, gainMode = gainMode,
        localPlaybackOrder = localPlaybackOrder?.distinct(),
        downloadPlace = downloadPlace, downloadLyrics = downloadLyrics, songSorts = songSorts,
        sidePanelTablet = sidePanelTablet.coerceIn(.8f, 1.5f), sidePanelLandscape = sidePanelLandscape.coerceIn(.8f, 1.5f),
        searchSources = searchSources.distinct(), toplistSources = toplistSources.distinct(),
        lxOrder = lxOrder.distinct(), lyricOrder = (lyricOrder + LyricSource.entries).distinct(), disabledLyricSources = disabledLyricSources,
        keepScreenOn = keepScreenOn, keepScreenOnPaused = keepScreenOnPaused,
        localHomeSections = localHomeSections, localSourceId = localSourceId)
}

@Serializable
internal data class StoredDisplayPrefs(
    val coverTint: Boolean = true, val backlight: Boolean = false, val partialRefresh: Boolean = true,
    val transition: Transition = Transition.INK, val trueScreen: Boolean = false, val inkOnImages: Boolean = false,
    val iconStyle: IconStyle = IconStyle.THEME, val einkFlash: Boolean = true, val ditherEffects: Boolean = true,
    val imageReveal: Boolean = true, val inkMorph: Boolean = true, val edgeDissolve: Boolean = true,
    val motionBlur: Boolean = false, val deviceSim: Boolean = false, val lcdColor: Boolean = false,
) {
    constructor(v: DisplayPrefs) : this(v.coverTint, v.backlight, v.partialRefresh, v.transition, v.trueScreen, v.inkOnImages,
        v.iconStyle, v.einkFlash, v.ditherEffects, v.imageReveal, v.inkMorph, v.edgeDissolve, v.motionBlur, v.deviceSim, v.lcdColor)
    fun model() = DisplayPrefs(coverTint, backlight, partialRefresh, transition, trueScreen, inkOnImages, iconStyle,
        einkFlash, ditherEffects, imageReveal, inkMorph, edgeDissolve, motionBlur, deviceSim, lcdColor)
}

@Serializable
internal data class StoredDesktopLyricStyle(
    val frame: Boolean = true, val background: Boolean = true, val opacity: Float = 1f, val scale: Float = 1f,
    val autoWidth: Boolean = true, val followTheme: Boolean = true, val translation: Boolean = true,
) {
    constructor(v: DesktopLyricStyle) : this(v.frame, v.background, v.opacity, v.scale, v.autoWidth, v.followTheme, v.translation)
    fun model() = DesktopLyricStyle(frame, background, opacity.takeIf { it.isFinite() }?.coerceIn(.2f, 1f) ?: 1f,
        scale.takeIf { it.isFinite() }?.coerceIn(.7f, 1.8f) ?: 1f, autoWidth, followTheme, translation)
}
