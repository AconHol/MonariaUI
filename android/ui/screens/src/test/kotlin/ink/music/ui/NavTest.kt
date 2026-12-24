package ink.music.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/** The back stack keeps one copy of a page (the player with its lyrics counting as one). */
class NavTest {
    private val pl = Route.Playlist(1, "歌单")
    private val c1 = Route.Comments(10, "第一首")
    private val c2 = Route.Comments(11, "第二首")

    @Test fun playerFromCommentsIsNotStackedTwice() {
        val nav = Nav(listOf(Route.Home, pl))
        nav.go(Route.Player); nav.go(c1)
        // the song changes; the mini bar under the comments opens the player, then its comments
        nav.go(Route.Player); nav.go(c2)
        assertEquals(listOf(Route.Home, pl, c1, Route.Player, c2), nav.stack)
        nav.back(); assertEquals(Route.Player, nav.top)
        nav.back(); assertEquals(c1, nav.top)
        nav.back(); assertEquals(pl, nav.top)     // straight to the page before the player
    }

    @Test fun lyricsCountAsThePlayer() {
        val nav = Nav(listOf(Route.Home))
        nav.go(Route.Player); nav.go(Route.Lyrics); nav.go(c1); nav.go(Route.Player)
        assertEquals(listOf(Route.Home, c1, Route.Player), nav.stack)
    }

    @Test fun onWideScreensBackFromLyricsLeavesThePlayerAtOnce() {
        val nav = Nav(listOf(Route.Home, pl)).apply { playerWithLyrics = true }
        nav.go(Route.Player); nav.go(Route.Lyrics)
        nav.back(); assertEquals(listOf(Route.Home, pl), nav.stack)
        // the C terminal's 1 key still only moves the focus from lyrics to the player
        nav.go(Route.Player); nav.go(Route.Lyrics); nav.toPlayer()
        assertEquals(listOf(Route.Home, pl, Route.Player), nav.stack)
    }

    @Test fun backFromLyricsShowsThePlayer() {
        val nav = Nav(listOf(Route.Home, pl))
        nav.go(Route.Player); nav.go(Route.Lyrics)
        assertEquals(listOf(Route.Home, pl, Route.Player, Route.Lyrics), nav.stack)
        nav.back(); assertEquals(Route.Player, nav.top)
        nav.back(); assertEquals(pl, nav.top)
        // lyrics opened from elsewhere still have the player under them
        nav.go(Route.Lyrics); assertEquals(listOf(Route.Home, pl, Route.Player, Route.Lyrics), nav.stack)
        // the player asked for while lyrics show: back to it, not a second copy
        nav.go(Route.Player); assertEquals(listOf(Route.Home, pl, Route.Player), nav.stack)
    }

    /** C's title bar takes a page's name from the route: it has to be the one the menu row and the page itself show. */
    @Test fun choosingAVersionIsCalledThat() = assertEquals("换一个版本", Route.Versions(1).title)

    @Test fun samePageAgainMovesUp() {
        val nav = Nav(listOf(Route.Home))
        nav.go(Route.Player); nav.go(c1); nav.go(Route.Player); nav.go(c1)
        assertEquals(listOf(Route.Home, Route.Player, c1), nav.stack)
        nav.back(); nav.back(); assertEquals(listOf(Route.Home), nav.stack)
    }
}
