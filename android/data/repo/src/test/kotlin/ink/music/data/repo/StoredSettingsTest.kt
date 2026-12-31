package ink.music.data.repo

import ink.music.core.model.PlaylistOrder
import ink.music.core.model.QQ_ID_BASE
import ink.music.core.model.SongSort
import ink.music.core.model.LyricSource
import ink.music.core.model.enabledLyricSources
import ink.music.core.model.AppLanguage
import ink.music.core.model.AppSettings
import ink.music.core.model.DesktopLyricStyle
import ink.music.core.model.DisplayPrefs
import ink.music.core.model.Transition
import ink.music.core.model.switchTheme
import ink.music.core.model.display
import ink.music.core.model.EinkMode
import ink.music.core.model.IconStyle
import ink.music.core.model.ThemeId
import org.junit.Assert.assertEquals
import org.junit.Test

class StoredSettingsTest {
    @Test fun localSearchAndChartSelectionsAreIndependent() {
        val original = AppSettings(searchSources = listOf("QQ", "plugin"), toplistSources = listOf("NETEASE","KUGOU"))
        val encoded = storageJson.encodeToString(StoredSettings(original))
        assertEquals(original, storageJson.decodeFromString<StoredSettings>(encoded).model())
        assertEquals(emptyList<String>(), storageJson.decodeFromString<StoredSettings>("{}").model().searchSources)
    }

    @Test fun lyricOrderPreservesDisabledRows() {
        val old = storageJson.decodeFromString<StoredSettings>("{}")
        assertEquals(LyricSource.entries, old.model().enabledLyricSources)
        val order = LyricSource.entries.reversed()
        val new = old.copy(lyricOrder = order, disabledLyricSources = setOf(LyricSource.LX))
        val saved = storageJson.decodeFromString<StoredSettings>(storageJson.encodeToString(new))
        assertEquals(order - LyricSource.LX, saved.model().enabledLyricSources)
        assertEquals(order, StoredSettings(saved.model()).lyricOrder)
    }

    @Test fun playerScreenOptionsDefaultOffAndRoundTripIndependently() {
        val old = storageJson.decodeFromString<StoredSettings>("{}").model()
        assertEquals(false, old.keepScreenOn)
        assertEquals(false, old.keepScreenOnPaused)
        for (on in listOf(false, true)) for (paused in listOf(false, true)) {
            val settings = AppSettings(keepScreenOn = on, keepScreenOnPaused = paused)
            val saved = storageJson.encodeToString(StoredSettings(settings))
            assertEquals(settings, storageJson.decodeFromString<StoredSettings>(saved).model())
        }
    }

    @Test fun theOrderOfEachPlaylistIsKept() {
        assertEquals(emptyMap<Long, SongSort>(), storageJson.decodeFromString<StoredSettings>("{}").model().songSorts)
        val value = AppSettings(songSorts = mapOf(-101L to SongSort.TITLE, 11L to SongSort.ARTIST), playlistOrder = PlaylistOrder.NAME)
        assertEquals(value, storageJson.decodeFromString<StoredSettings>(storageJson.encodeToString(StoredSettings(value))).model())
    }

    @Test fun oldSettingsKeepTheirValuesAndGetDefaultsForNewFields() {
        val stored = storageJson.decodeFromString<StoredSettings>(
            """{"theme":"D","coverTint":false,"cacheLimitMb":512}""",
        )
        assertEquals(IconStyle.THEME, stored.model().iconStyle)
        assertEquals(
            AppSettings(theme = ThemeId.D, coverTint = false, cacheLimitMb = 512, trueScreen = false),
            stored.model(),
        )
    }

    @Test fun borderlessEffectDefaultsToClassicAndErosionPersists() {
        val old = storageJson.decodeFromString<StoredSettings>("""{"coverDustBorderless":true,"coverDust":false}""")
        assertEquals(true, old.model().coverDustBorderless)
        assertEquals(false, old.model().coverDustErosion)
        val erosion = old.model().copy(coverDustErosion = true, coverDust = true)
        assertEquals(erosion, storageJson.decodeFromString<StoredSettings>(storageJson.encodeToString(StoredSettings(erosion))).model())
    }

    @Test fun fullEffectsAreOffUntilTurnedOn() {
        assertEquals(false, storageJson.decodeFromString<StoredSettings>("{}").model().fullEffects)
        val on = AppSettings(fullEffects = true)
        assertEquals(true, storageJson.decodeFromString<StoredSettings>(storageJson.encodeToString(StoredSettings(on))).model().fullEffects)
    }

    @Test fun sidePanelWidths() {
        val old = storageJson.decodeFromString<StoredSettings>("{}").model()
        assertEquals(1f, old.sidePanelTablet, 0f); assertEquals(1f, old.sidePanelLandscape, 0f)
        val set = storageJson.decodeFromString<StoredSettings>(storageJson.encodeToString(StoredSettings(AppSettings(sidePanelTablet = 1.35f, sidePanelLandscape = 9f)))).model()
        assertEquals(1.35f, set.sidePanelTablet, 0f); assertEquals(1.5f, set.sidePanelLandscape, 0f)
    }

    @Test fun upNextShowsByDefaultAndPersists() {
        assertEquals(true, storageJson.decodeFromString<StoredSettings>("{}").model().showUpNext)
        val off = AppSettings().copy(showUpNext = false)
        assertEquals(false, storageJson.decodeFromString<StoredSettings>(storageJson.encodeToString(StoredSettings(off))).model().showUpNext)
    }

    @Test fun borderlessLookDefaultsToFineAndPersists() {
        // (0.25.0's 边缘轮廓, coverEdgeWave, is gone: a stored value is ignored)
        val old = storageJson.decodeFromString<StoredSettings>("""{"coverDustBorderless":true,"coverEdgeWave":true}""").model()
        assertEquals(listOf(1f, 1f, true, 1f, false, 0, false, false),
            listOf(old.coverEdgeSoft, old.coverGrain, old.coverScaleSmall, old.coverEdgeFlow, old.coverEdgeInk, old.coverChange, old.coverSand3d, old.inkGlowOverlay))
        val mine = old.copy(coverEdgeSoft = 1.5f, coverGrain = 2.5f, coverScaleSmall = false, coverEdgeFlow = 0f, coverEdgeInk = true,
            coverChange = 2, coverSand3d = true, inkGlowOverlay = true)
        assertEquals(mine, storageJson.decodeFromString<StoredSettings>(storageJson.encodeToString(StoredSettings(mine))).model())
        val wild = storageJson.decodeFromString<StoredSettings>("""{"coverEdgeSoft":9,"coverGrain":0,"coverChange":7,"coverShedInside":false,"coverEdgeFlow":-3}""").model()
        assertEquals(2f, wild.coverEdgeSoft); assertEquals(1f, wild.coverGrain); assertEquals(2, wild.coverChange); assertEquals(0f, wild.coverEdgeFlow)
    }

    @Test fun explicitLanguageAndEinkModesRoundTrip() {
        for (language in AppLanguage.entries) {
            for (eink in EinkMode.entries) {
                val settings = AppSettings(language = language, eink = eink)
                val json = storageJson.encodeToString(StoredSettings(settings))
                assertEquals(settings, storageJson.decodeFromString<StoredSettings>(json).model())
            }
        }
    }

    @Test fun sleepCountdownDisplayDefaultsOffAndRoundTrips() {
        val old = storageJson.decodeFromString<StoredSettings>("""{"sleepWaitSong":true}""")
        assertEquals(false, old.showSleepCountdownEverywhere)
        val enabled = old.copy(showSleepCountdownEverywhere = true)
        val reloaded = storageJson.decodeFromString<StoredSettings>(storageJson.encodeToString(enabled))
        assertEquals(enabled, reloaded)
        assertEquals(true, reloaded.model().sleepWaitSong)
    }

    @Test fun trueScreenRoundTrips() {
        for (enabled in listOf(false, true)) {
            val settings = AppSettings(trueScreen = enabled)
            val json = storageJson.encodeToString(StoredSettings(settings))
            assertEquals(settings, storageJson.decodeFromString<StoredSettings>(json).model())
        }
    }

    @Test fun iconStyleRoundTrips() {
        for (iconStyle in IconStyle.entries) {
            val settings = AppSettings(iconStyle = iconStyle)
            val json = storageJson.encodeToString(StoredSettings(settings))
            assertEquals(settings, storageJson.decodeFromString<StoredSettings>(json).model())
        }
    }

    @Test fun v13SettingsRoundTripIndependently() {
        for (settings in listOf(AppSettings(persistentNotification = true), AppSettings(sleepDetection = true))) {
            val json = storageJson.encodeToString(StoredSettings(settings))
            assertEquals(settings, storageJson.decodeFromString<StoredSettings>(json).model())
        }
    }

    @Test fun v7EffectsRoundTripIndependently() {
        for (settings in listOf(AppSettings(einkFlash = false), AppSettings(ditherEffects = false), AppSettings(imageReveal = false))) {
            val json = storageJson.encodeToString(StoredSettings(settings))
            assertEquals(settings, storageJson.decodeFromString<StoredSettings>(json).model())
        }
    }

    @Test fun v14SettingsRoundTrip() {
        val settings = AppSettings(
            lcdColor = true,
            desktopLyricStyle = DesktopLyricStyle(frame = false, background = false, opacity = .5f, scale = 1.4f, autoWidth = false, followTheme = false),
            themeDisplay = mapOf(
                ThemeId.C to DisplayPrefs(trueScreen = true, lcdColor = true, iconStyle = IconStyle.LINE),
                ThemeId.D to DisplayPrefs(coverTint = false, backlight = true, transition = Transition.ANIM, motionBlur = true),
            ),
        )
        val json = storageJson.encodeToString(StoredSettings(settings))
        assertEquals(settings, storageJson.decodeFromString<StoredSettings>(json).model())
    }

    @Test fun v14OldPayloadGetsDefaults() {
        val model = storageJson.decodeFromString<StoredSettings>("""{"theme":"C","sleepDetection":true}""").model()
        assertEquals(AppSettings(theme = ThemeId.C, sleepDetection = true), model)
    }

    @Test fun v14ClampsAndSkipsUnknownThemes() {
        val model = storageJson.decodeFromString<StoredSettings>(
            """{"desktopLyricStyle":{"opacity":0.01,"scale":9},"themeDisplay":{"Z":{"trueScreen":true},"A":{"inkMorph":false}}}""",
        ).model()
        assertEquals(.2f, model.desktopLyricStyle.opacity)
        assertEquals(1.8f, model.desktopLyricStyle.scale)
        assertEquals(mapOf(ThemeId.A to DisplayPrefs(inkMorph = false)), model.themeDisplay)
    }

    @Test fun switchingThemesKeepsEachThemesDisplay() {
        val a = AppSettings(theme = ThemeId.A, trueScreen = true, inkMorph = false)
        val c = a.switchTheme(ThemeId.C)
        assertEquals(DisplayPrefs(), c.display())
        val c2 = c.copy(trueScreen = true, lcdColor = true)
        val back = c2.switchTheme(ThemeId.A)
        assertEquals(ThemeId.A, back.theme)
        assertEquals(true, back.trueScreen); assertEquals(false, back.inkMorph); assertEquals(false, back.lcdColor)
        val again = back.switchTheme(ThemeId.C)
        assertEquals(true, again.lcdColor); assertEquals(true, again.trueScreen)
    }

}
