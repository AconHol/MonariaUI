package ink.music

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableString
import android.text.Spanned
import android.text.style.TypefaceSpan
import android.view.View
import android.widget.RemoteViews
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import ink.music.core.contract.coverOf
import ink.music.core.contract.DiscoverRepository
import ink.music.core.contract.LyricsRepository
import ink.music.core.contract.PlaybackController
import ink.music.core.contract.SettingsRepository
import ink.music.core.contract.offsetOf
import ink.music.core.model.LyricChoice
import ink.music.core.model.Lyrics
import ink.music.core.model.Outcome
import ink.music.core.model.PlaybackState
import ink.music.core.model.PlaylistKind
import ink.music.core.model.PlaylistSummary
import ink.music.core.model.ThemeId
import ink.music.core.model.sized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WidgetDeps {
    fun playback(): PlaybackController
    fun settings(): SettingsRepository
    fun lyrics(): LyricsRepository
    fun discover(): DiscoverRepository
}

/**
 * Home-screen widgets, drawn in the current display mode's colours (paper and ink on A, the gray LCD on C, the segment
 * panel with its orange accent on D):
 * - 迷你 (3×1): cover, title, play, next
 * - 播放条 (4×1): cover, title and artist, previous / play / next
 * - 歌词卡片 (4×2): big cover, title, artist, the line being sung, controls
 * - 封面 (2×2): the cover with a play key, title under it
 * - 歌词播放器 (4×3): the line being sung between the one before and the one after, progress, controls
 * - 推荐歌单 (4×2): the catalog's recommended playlists, or its charts; tap one to open it
 * Keys go straight to the player (no app window); the cover opens the player, the title the app.
 */
abstract class InkWidget(internal val layout: Int) : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        Widgets.start(context)
        Widgets.pushNow(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val deps = Widgets.deps(context) ?: return
        when (intent.action) {
            Widgets.PLAY -> deps.playback().toggle()
            Widgets.NEXT -> deps.playback().next()
            Widgets.PREV -> deps.playback().previous()
            else -> return
        }
        Widgets.start(context)
    }

    /** The last widget of this kind went away: stop following playback when no widget of any kind is left. */
    override fun onDisabled(context: Context) { Widgets.stopIfUnused(context) }

    /** Resized: the panel is drawn to the widget's size, so draw it again. */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) { Widgets.pushNow(context) }
}

class MiniWidget : InkWidget(R.layout.widget_mini)
class BarWidget : InkWidget(R.layout.widget_bar)
class CardWidget : InkWidget(R.layout.widget_card)
class SquareWidget : InkWidget(R.layout.widget_square)
class LyricWidget : InkWidget(R.layout.widget_lyrics)

/** 推荐歌单: loads its playlists when placed, every few hours, on its ↻ key, and when the app starts. */
class RecWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val done = goAsync()
        Widgets.refreshRec(context, force = true) { done.finish() }
    }
    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == Widgets.REFRESH) { val done = goAsync(); Widgets.refreshRec(context, force = true) { done.finish() } }
    }
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) { Widgets.redrawRec(context) }
}

object Widgets {
    const val PLAY = "ink.music.widget.PLAY"
    const val NEXT = "ink.music.widget.NEXT"
    const val PREV = "ink.music.widget.PREV"
    const val REFRESH = "ink.music.widget.REFRESH"
    /** Extras of the intent that opens the app on a page (MainActivity.openFrom). */
    const val OPEN_PLAYLIST = "ink.music.open.playlist"
    const val OPEN_TITLE = "ink.music.open.title"
    const val OPEN_PLAYER = "ink.music.open.player"

    private val kinds = listOf(MiniWidget::class.java to R.layout.widget_mini, BarWidget::class.java to R.layout.widget_bar,
        CardWidget::class.java to R.layout.widget_card, SquareWidget::class.java to R.layout.widget_square,
        LyricWidget::class.java to R.layout.widget_lyrics)

    /** The three lines around the one being sung (before, now, after); now is null without lyrics. */
    private data class Lines(val before: String?, val now: String?, val after: String?)
    private class Snap(val title: String, val artist: String, val playing: Boolean, val cover: Bitmap?, val lines: Lines, val theme: ThemeId,
                       val hasTrack: Boolean, val progress: Int)
    private class Colors(val bg: Int, val fg: Int, val mu: Int, val edge: Boolean, val key: Int)

    private var started = false
    private val jobs = mutableListOf<kotlinx.coroutines.Job>()
    private var last: Snap? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var coverUrl: String? = null
    private var coverBitmap: Bitmap? = null
    private var lastProgressAt = 0L

    internal fun deps(ctx: Context): WidgetDeps? = runCatching { EntryPointAccessors.fromApplication(ctx.applicationContext, WidgetDeps::class.java) }.getOrNull()

    private fun colors(t: ThemeId) = when (t) {
        ThemeId.A -> Colors(0xFFECEBE6.toInt(), 0xFF191919.toInt(), 0xFF6E6D68.toInt(), true, 0xFF191919.toInt())
        ThemeId.C -> Colors(0xFFC4C7BF.toInt(), 0xFF1E2125.toInt(), 0xB81E2125.toInt(), true, 0xFF1E2125.toInt())
        ThemeId.D -> Colors(0xFFC3C7B8.toInt(), 0xFF171A10.toInt(), 0xB3171A10.toInt(), false, 0xFFC2521D.toInt())
    }

    private fun placed(ctx: Context): Boolean {
        val m = AppWidgetManager.getInstance(ctx) ?: return false
        return kinds.any { (c, _) -> m.getAppWidgetIds(ComponentName(ctx, c)).isNotEmpty() }
    }

    /** Follows playback (and the theme) for as long as the process lives, when at least one widget is placed. */
    fun start(ctx: Context) {
        val app = ctx.applicationContext
        // the playlists widget refreshes when the app comes up (at most every hour, see refreshRec)
        refreshRec(app) {}
        if (started) return
        if (!placed(app)) return      // no widget on the home screen: nothing to follow (onUpdate starts it when one is added)
        val deps = deps(app) ?: return
        started = true
        var lyrics: Lyrics? = null
        var lyricsFor: Pair<Long?, LyricChoice?>? = null
        jobs += scope.launch {
            combine(deps.playback().state, deps.settings().settings, deps.settings().covers.pictures, deps.lyrics().tunings) { st, s, c, _ -> Triple(st, s.theme, c) }.collect { (st, theme, own) ->
                if (!placed(app)) return@collect
                val t = st.current
                val wanted = t?.id to deps.lyrics().tunings.value[t?.id]?.choice
                if (wanted != lyricsFor) {
                    lyricsFor = wanted
                    lyrics = t?.let { runCatching { deps.lyrics().cachedLyrics(it.id)?.value }.getOrNull() }
                    // not cached yet (a song the app has not shown): the lyric widgets fetch it
                    if (lyrics == null && t != null) launch {
                        val r = runCatching { deps.lyrics().lyrics(t) }.getOrNull()
                        if (r is Outcome.Success && lyricsFor == wanted) { lyrics = r.value; snapNow(app, deps, lyrics) }
                    }
                }
                val cover = t?.let(own::coverOf)?.let { loadCover(app, it) }
                push(app, Snap(t?.name ?: "Monaria", t?.artistText ?: "", st.isPlaying, cover, linesAt(lyrics, st, deps), theme, t != null, progressOf(st)))
            }
        }
        // the lines and the progress: checked every second while music plays, pushed when the line changes (and the
        // progress every few seconds), so the widget host is not woken every second for nothing
        jobs += scope.launch {
            while (isActive) {
                delay(1000)
                val st = deps.playback().state.value
                val l = last ?: continue
                if (!st.isPlaying || lyricsFor?.first != st.current?.id) continue
                val lines = linesAt(lyrics, st, deps)
                // only the lines and the progress change: sent as a partial update (the panel and the cover stay
                // where they are, instead of crossing to the launcher again every few seconds)
                if ((lines != l.lines || SystemClock.elapsedRealtime() - lastProgressAt > 4000) && placed(app))
                    pushLines(app, Snap(l.title, l.artist, l.playing, l.cover, lines, l.theme, l.hasTrack, progressOf(st)))
            }
        }
    }

    private fun snapNow(app: Context, deps: WidgetDeps, ly: Lyrics?) {
        val l = last ?: return
        val st = deps.playback().state.value
        push(app, Snap(l.title, l.artist, l.playing, l.cover, linesAt(ly, st, deps), l.theme, l.hasTrack, progressOf(st)))
    }

    fun stopIfUnused(ctx: Context) {
        if (placed(ctx.applicationContext)) return
        jobs.forEach { it.cancel() }; jobs.clear(); started = false; last = null
        coverUrl = null; coverBitmap = null
    }

    private fun positionOf(st: PlaybackState) =
        if (st.isPlaying) st.positionMs + ((SystemClock.elapsedRealtime() - st.positionAtElapsedMs) * st.speed).toLong() else st.positionMs

    private fun progressOf(st: PlaybackState): Int = if (st.durationMs <= 0) 0 else (positionOf(st) * 1000 / st.durationMs).toInt().coerceIn(0, 1000)

    private fun linesAt(ly: Lyrics?, st: PlaybackState, deps: WidgetDeps): Lines {
        val lines = ly?.lines?.filter { it.text.isNotBlank() }?.takeIf { it.isNotEmpty() } ?: return Lines(null, null, null)
        val pos = positionOf(st) - deps.lyrics().offsetOf(st.current?.id)
        if (pos < lines[0].startMs) return Lines(null, "●  ○  ○", lines[0].text)
        val i = lines.indexOfLast { it.startMs <= pos }
        return Lines(lines.getOrNull(i - 1)?.text, lines[i].text, lines.getOrNull(i + 1)?.text)
    }

    private suspend fun loadCover(ctx: Context, url: String): Bitmap? {
        if (url == coverUrl) return coverBitmap
        val r = bitmap(ctx, url, 300)
        // a failed load is not remembered: the next update tries again (it used to stay blank until the song changed)
        if (r != null) { coverUrl = url; coverBitmap = r }
        return r
    }

    private suspend fun bitmap(ctx: Context, url: String, px: Int): Bitmap? = runCatching {
        SingletonImageLoader.get(ctx).execute(ImageRequest.Builder(ctx).data(url.sized(px)).size(px).allowHardware(false).build()).image?.toBitmap()
    }.getOrNull()

    /** Draws every placed widget now, from what is known (the app may have just started: the theme and state as stored). */
    fun pushNow(ctx: Context) {
        val app = ctx.applicationContext
        val d = deps(app)
        // the first frame in the theme the user chose, not always A (it showed paper colours until the music changed)
        val theme = d?.let { runCatching { it.settings().settings.value.theme }.getOrNull() } ?: ThemeId.A
        val st = d?.let { runCatching { it.playback().state.value }.getOrNull() }
        val s = last ?: Snap(st?.current?.name ?: "Monaria", st?.current?.artistText ?: "", st?.isPlaying == true, null, Lines(null, null, null), theme,
            st?.current != null, st?.let { progressOf(it) } ?: 0)
        push(app, s)
    }

    private fun push(ctx: Context, s: Snap) {
        last = s
        lastProgressAt = SystemClock.elapsedRealtime()
        val m = AppWidgetManager.getInstance(ctx) ?: return
        for ((cls, layout) in kinds) {
            // one at a time: each is drawn to its own size
            for (id in m.getAppWidgetIds(ComponentName(ctx, cls))) runCatching {
                val (w, h) = sizeOf(m, id, layout)
                m.updateAppWidget(id, views(ctx, layout, cls, s, w, h))
            }
        }
        // the playlists widget follows the theme too
        recLast?.let { r -> if (r.theme != s.theme) pushRec(ctx, r.copy(theme = s.theme)) }
    }

    /** The lines and the progress only, for the widgets that show them. */
    private fun pushLines(ctx: Context, s: Snap) {
        last = s
        lastProgressAt = SystemClock.elapsedRealtime()
        val m = AppWidgetManager.getInstance(ctx) ?: return
        for ((cls, layout) in kinds) {
            if (layout != R.layout.widget_card && layout != R.layout.widget_lyrics) continue
            for (id in m.getAppWidgetIds(ComponentName(ctx, cls))) runCatching {
                val (w, _) = sizeOf(m, id, layout)
                val v = RemoteViews(ctx.packageName, layout)
                lines(ctx, v, layout, s, w)
                m.partiallyUpdateAppWidget(id, v)
            }
        }
    }

    /** The size a widget has on the home screen (portrait: the narrower width and the taller height), in dp. */
    private fun sizeOf(m: AppWidgetManager, id: Int, layout: Int): Pair<Int, Int> {
        val o = runCatching { m.getAppWidgetOptions(id) }.getOrNull()
        val w = o?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH) ?: 0
        val h = o?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT) ?: 0
        val (dw, dh) = defaultSize(layout)
        return (if (w in 40..2000) w else dw) to (if (h in 30..2000) h else dh)
    }

    private fun defaultSize(layout: Int) = when (layout) {
        R.layout.widget_mini -> 250 to 70
        R.layout.widget_bar -> 320 to 70
        R.layout.widget_card -> 320 to 150
        R.layout.widget_square -> 150 to 170
        R.layout.widget_lyrics -> 320 to 220
        else -> 320 to 150
    }

    private fun frame(ctx: Context, v: RemoteViews, t: ThemeId, c: Colors, layout: Int, wDp: Int, hDp: Int) {
        val label = layout != R.layout.widget_mini && layout != R.layout.widget_bar
        val panel = runCatching { WidgetArt.panel(ctx, t, wDp, hDp, ctx.resources.getDimension(R.dimen.widget_radius), label) }.getOrNull()
        if (panel != null) {
            // the drawn panel carries its own frame
            v.setImageViewBitmap(R.id.w_bg, panel)
            v.setViewVisibility(R.id.w_edge, View.GONE)
            return
        }
        v.setInt(R.id.w_bg, "setColorFilter", c.bg)
        // the outline keeps its own ink (A and C are within a shade of it): a colour filter on a stroke-only shape
        // floods the whole panel on some launchers, which showed the widget as a black slab
        v.setViewVisibility(R.id.w_edge, if (c.edge) View.VISIBLE else View.GONE)
    }

    /** A thin ink line round a cover, as covers are framed in the app (the view's own edge: it stays whole however the picture is cropped). */
    private fun coverFrame(ctx: Context, v: RemoteViews, id: Int, t: ThemeId) {
        val ink = when (t) { ThemeId.A -> 0xE6191919.toInt(); ThemeId.C -> 0xE61E2125.toInt(); ThemeId.D -> 0xCC171A10.toInt() }
        val p = maxOf(1, (ctx.resources.displayMetrics.density * .9f).toInt())
        v.setInt(id, "setBackgroundColor", ink)
        v.setViewPadding(id, p, p, p, p)
    }

    /** A in the serif of its pages (the system's; a widget cannot carry the app's own fonts as text). */
    private fun styled(t: ThemeId, text: CharSequence): CharSequence =
        if (t != ThemeId.A || text.isEmpty()) text else SpannableString(text).apply { setSpan(TypefaceSpan("serif"), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }

    private fun lines(ctx: Context, v: RemoteViews, layout: Int, s: Snap, wDp: Int) {
        val c = colors(s.theme)
        val accent = if (s.theme == ThemeId.D) c.key else c.fg
        if (layout == R.layout.widget_card) {
            v.setTextViewText(R.id.w_lyric, styled(s.theme, s.lines.now ?: ""))
            v.setTextColor(R.id.w_lyric, accent)
        }
        if (layout == R.layout.widget_lyrics) {
            v.setTextViewText(R.id.w_l0, styled(s.theme, s.lines.before ?: ""))
            v.setTextViewText(R.id.w_l1, styled(s.theme, s.lines.now ?: ctx.getString(if (s.hasTrack) R.string.widget_no_lyrics else R.string.widget_idle)))
            v.setTextViewText(R.id.w_l2, styled(s.theme, s.lines.after ?: ""))
            v.setTextColor(R.id.w_l0, c.mu); v.setTextColor(R.id.w_l2, c.mu); v.setTextColor(R.id.w_l1, accent)
            val drawn = s.theme != ThemeId.A && runCatching {
                val k = WidgetArt.barScale(ctx)
                v.setImageViewBitmap(R.id.w_pbar, WidgetArt.bar(s.theme, ((wDp - 32) * k).toInt(), (6 * k).toInt(), s.progress, k))
            }.isSuccess
            v.setViewVisibility(R.id.w_pbar, if (drawn) View.VISIBLE else View.GONE)
            v.setViewVisibility(R.id.w_prog, if (drawn) View.INVISIBLE else View.VISIBLE)
            v.setProgressBar(R.id.w_prog, 1000, s.progress, false)
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                v.setColorStateList(R.id.w_prog, "setProgressTintList", ColorStateList.valueOf(accent))
                v.setColorStateList(R.id.w_prog, "setProgressBackgroundTintList", ColorStateList.valueOf(c.mu))
            }
        }
    }

    private fun openApp(ctx: Context, code: Int, extras: Intent.() -> Unit = {}): PendingIntent =
        PendingIntent.getActivity(ctx, code, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            .apply(extras).setData(Uri.parse("monaria://widget/$code")), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun views(ctx: Context, layout: Int, cls: Class<*>, s: Snap, wDp: Int, hDp: Int): RemoteViews {
        val c = colors(s.theme)
        val v = RemoteViews(ctx.packageName, layout)
        frame(ctx, v, s.theme, c, layout, wDp, hDp)
        v.setTextViewText(R.id.w_title, styled(s.theme, if (s.hasTrack) s.title else "Monaria"))
        v.setTextColor(R.id.w_title, c.fg)
        if (layout != R.layout.widget_mini) {
            v.setTextViewText(R.id.w_artist, styled(s.theme, if (s.hasTrack) s.artist else ctx.getString(R.string.widget_idle)))
            v.setTextColor(R.id.w_artist, c.mu)
        }
        lines(ctx, v, layout, s, wDp)
        if (layout == R.layout.widget_lyrics) v.setOnClickPendingIntent(R.id.w_lines, openApp(ctx, 11) { putExtra(OPEN_PLAYER, true) })
        if (s.cover != null) v.setImageViewBitmap(R.id.w_cover, s.cover) else v.setImageViewResource(R.id.w_cover, R.drawable.widget_cover)
        coverFrame(ctx, v, R.id.w_cover, s.theme)
        v.setImageViewResource(R.id.w_play, if (s.playing) R.drawable.ic_w_pause else R.drawable.ic_w_play)
        v.setInt(R.id.w_play, "setColorFilter", c.key)
        // the cover tile's play key sits on a paper disc, so it reads on any artwork
        if (layout == R.layout.widget_square) v.setInt(R.id.w_disc, "setColorFilter", c.bg)
        fun broadcast(action: String, code: Int) = PendingIntent.getBroadcast(ctx, code, Intent(ctx, cls).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        v.setOnClickPendingIntent(R.id.w_play, broadcast(PLAY, 1))
        if (layout != R.layout.widget_square) { v.setInt(R.id.w_next, "setColorFilter", c.fg); v.setOnClickPendingIntent(R.id.w_next, broadcast(NEXT, 2)) }
        if (layout == R.layout.widget_bar || layout == R.layout.widget_card || layout == R.layout.widget_lyrics) {
            v.setInt(R.id.w_prev, "setColorFilter", c.fg); v.setOnClickPendingIntent(R.id.w_prev, broadcast(PREV, 3))
        }
        // the cover opens the player, the title the app
        val player = openApp(ctx, 10) { putExtra(OPEN_PLAYER, true) }
        v.setOnClickPendingIntent(R.id.w_cover, player)
        v.setOnClickPendingIntent(R.id.w_title, if (s.hasTrack) player else openApp(ctx, 0))
        return v
    }

    // ---------- 推荐歌单 ----------

    private data class Rec(val title: String, val note: String, val items: List<PlaylistSummary>, val covers: List<Bitmap?>, val theme: ThemeId)
    private var recLast: Rec? = null
    private var recAt = 0L
    private var recLoading = false
    private var recFor: String? = null
    private var recFollow: kotlinx.coroutines.Job? = null

    private fun recIds(ctx: Context): IntArray = AppWidgetManager.getInstance(ctx)?.getAppWidgetIds(ComponentName(ctx, RecWidget::class.java)) ?: IntArray(0)

    /** Whose recommendations are shown: the catalog's. Empty without one. */
    private fun WidgetDeps.owner() = settings().settings.value.localSourceId.orEmpty()

    /** Loads the playlists (the ones the catalog recommends, else its charts) and draws them; [done] when finished. */
    fun refreshRec(ctx: Context, force: Boolean = false, done: () -> Unit) {
        val app = ctx.applicationContext
        val d = deps(app) ?: run { done(); return }
        val owner = d.owner()
        val same = recFor.isNullOrEmpty() || owner == recFor
        if (recIds(app).isEmpty() || recLoading || (!force && same && recAt != 0L && SystemClock.elapsedRealtime() - recAt < 3_600_000L && recLast != null)) { done(); return }
        recLoading = true
        // another catalog shows its own playlists at once
        if (recFollow == null) recFollow = scope.launch {
            d.settings().settings.map { it.localSourceId }.distinctUntilChanged().collect { refreshRec(app) {} }
        }
        scope.launch {
            try {
                val theme = runCatching { d.settings().settings.value.theme }.getOrDefault(ThemeId.A)
                if (!same) { recLast = null; recAt = 0L }   // what another catalog offered is not shown for this one
                // cached first, so a fresh widget is not empty while the network answers
                if (recLast == null) runCatching { d.discover().cachedRecommendedPlaylists()?.value }.getOrNull()?.takeIf { it.isNotEmpty() }?.let {
                    pushRec(app, Rec(app.getString(R.string.widget_rec_title), "", it.take(4), List(4) { null }, theme))
                }
                val rec = runCatching { d.discover().recommendedPlaylists() }.getOrNull()
                val (title, note, list) = if (rec is Outcome.Success && rec.value.isNotEmpty()) Triple(app.getString(R.string.widget_rec_title), "", rec.value)
                else {
                    val top = runCatching { d.discover().toplists() }.getOrNull()
                    Triple(app.getString(R.string.widget_rec_charts), app.getString(R.string.widget_rec_sign_in), (top as? Outcome.Success)?.value.orEmpty())
                }
                if (list.isNotEmpty()) {
                    val items = list.take(4)
                    val own = d.settings().covers.pictures.value
                    val covers = items.map { p -> own.coverOf(p)?.let { bitmap(app, it, 180) } }
                    recAt = SystemClock.elapsedRealtime()
                    pushRec(app, Rec(title, note, items, covers, theme))
                } else pushRec(app, recLast ?: Rec(app.getString(R.string.widget_rec_title), app.getString(if (owner.isEmpty()) R.string.widget_rec_none else R.string.widget_rec_offline), emptyList(), emptyList(), theme))
            } finally {
                recLoading = false
                recFor = owner.ifEmpty { d.owner() }   // (the settings may not have been read yet when it began)
                // switched while it was loading: once more, for the catalog that is there now
                if (recFor != d.owner()) refreshRec(app, done = done) else done()
            }
        }
    }

    private fun pushRec(ctx: Context, r: Rec) {
        recLast = r
        val m = AppWidgetManager.getInstance(ctx) ?: return
        for (id in recIds(ctx)) runCatching {
            val (w, h) = sizeOf(m, id, R.layout.widget_rec)
            m.updateAppWidget(id, recViews(ctx, r, w, h))
        }
    }

    /** Resized: drawn again from what it shows (loaded when there is nothing yet). */
    fun redrawRec(ctx: Context) { recLast?.let { pushRec(ctx.applicationContext, it) } ?: refreshRec(ctx) {} }

    /** For the widget preview test: a widget of [layout] with a song, in [theme]. */
    internal fun preview(ctx: Context, layout: Int, theme: ThemeId, cover: Bitmap?, lyrics: Boolean = true, wDp: Int = 320, hDp: Int = 150): RemoteViews =
        views(ctx, layout, MiniWidget::class.java, Snap("冬天又来临", "罗言 · 冬天又来临", true, cover,
            if (lyrics) Lines("风把街灯吹得更暗", "冬天又来临 我还在等你", "雪落满了旧窗台") else Lines(null, null, null), theme, true, 420), wDp, hDp)

    internal fun previewRec(ctx: Context, theme: ThemeId, covers: List<Bitmap?>): RemoteViews =
        recViews(ctx, Rec(ctx.getString(R.string.widget_rec_charts), ctx.getString(R.string.widget_rec_sign_in),
            listOf("飙升榜", "新歌榜", "原创榜", "热歌榜").mapIndexed { i, n -> PlaylistSummary(i + 1L, n, null, "", null, 0, 0, null, PlaylistKind.NORMAL, false, false) }, covers, theme), 320, 150)

    private fun recViews(ctx: Context, r: Rec, wDp: Int, hDp: Int): RemoteViews {
        val c = colors(r.theme)
        val v = RemoteViews(ctx.packageName, R.layout.widget_rec)
        frame(ctx, v, r.theme, c, R.layout.widget_rec, wDp, hDp)
        v.setTextViewText(R.id.w_title, styled(r.theme, r.title)); v.setTextColor(R.id.w_title, if (r.theme == ThemeId.D) c.key else c.fg)
        v.setTextViewText(R.id.w_artist, r.note); v.setTextColor(R.id.w_artist, c.mu)
        v.setInt(R.id.w_refresh, "setColorFilter", c.mu)
        v.setOnClickPendingIntent(R.id.w_refresh, PendingIntent.getBroadcast(ctx, 20, Intent(ctx, RecWidget::class.java).setAction(REFRESH), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        v.setOnClickPendingIntent(R.id.w_title, openApp(ctx, 0))
        val cells = listOf(Triple(R.id.w_rc0, R.id.w_ri0, R.id.w_rn0), Triple(R.id.w_rc1, R.id.w_ri1, R.id.w_rn1),
            Triple(R.id.w_rc2, R.id.w_ri2, R.id.w_rn2), Triple(R.id.w_rc3, R.id.w_ri3, R.id.w_rn3))
        cells.forEachIndexed { i, (cell, img, name) ->
            val p = r.items.getOrNull(i)
            if (p == null) { v.setViewVisibility(cell, View.INVISIBLE); return@forEachIndexed }
            v.setViewVisibility(cell, View.VISIBLE)
            v.setTextViewText(name, styled(r.theme, p.name)); v.setTextColor(name, c.fg)
            r.covers.getOrNull(i)?.let { v.setImageViewBitmap(img, it) } ?: v.setImageViewResource(img, R.drawable.widget_cover)
            coverFrame(ctx, v, img, r.theme)
            v.setOnClickPendingIntent(cell, openApp(ctx, 30 + i) { putExtra(OPEN_PLAYLIST, p.id); putExtra(OPEN_TITLE, p.name) })
        }
        return v
    }
}
