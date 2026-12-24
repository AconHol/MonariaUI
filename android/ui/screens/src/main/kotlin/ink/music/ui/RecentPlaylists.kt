package ink.music.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import ink.music.core.model.PlaylistKind
import ink.music.core.model.PlaylistSummary

/**
 * When each playlist was last opened, kept on this device only (settings: 歌单排序 = 最近打开). A UI preference, so it
 * lives with the UI, not in the account.
 */
object RecentPlaylists {
    private const val FILE = "recent_playlists"
    /** Bumped on every open, so lists that sort by it recompose. */
    var version by mutableIntStateOf(0); private set
    fun touch(ctx: Context, id: Long) {
        if (id <= 0) return
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putLong(id.toString(), System.currentTimeMillis()).apply()
        version++
    }
    /** Liked songs first, then the most recently opened, then the rest in their original order. */
    fun order(ctx: Context, list: List<PlaylistSummary>): List<PlaylistSummary> {
        val prefs = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val (liked, rest) = list.partition { it.kind == PlaylistKind.LIKED }
        return liked + rest.withIndex().sortedWith(compareByDescending<IndexedValue<PlaylistSummary>> { prefs.getLong(it.value.id.toString(), 0L) }.thenBy { it.index }).map { it.value }
    }
}
