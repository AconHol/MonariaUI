package ink.music.ui

import ink.music.ui.theme.awaitEntered
import ink.music.ui.theme.rememberKept
import ink.music.ui.theme.Appear
import ink.music.ui.theme.DataRefresh
import ink.music.ui.theme.LeavingRow
import ink.music.ui.theme.LocalPageLoads
import ink.music.ui.theme.LocalPageRefresh
import ink.music.ui.theme.PageLoads
import ink.music.ui.theme.rememberLeaving
import ink.music.ui.theme.Refresh
import ink.music.ui.theme.pageSwap
import ink.music.ui.theme.rememberPageSwap
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ink.music.core.model.*
import ink.music.ui.theme.InkFonts
import ink.music.ui.theme.LocalInk
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// ---------- share ----------
fun share(ctx: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    ctx.startActivity(Intent.createChooser(send, tx("分享")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

fun shareTrack(ctx: Context, t: Track) = share(ctx, txf("分享单曲：%s - %s", t.name, t.artistText))

/** 24310 -> "2.4万" / "24k". */
fun compactCount(n: Int): String = when {
    Lang.en && n >= 1000 -> "${n / 1000}k"
    !Lang.en && n >= 10000 -> "%.1f万".format(n / 10000.0)
    else -> n.toString()
}

fun timeAgo(ms: Long, now: Long = System.currentTimeMillis()): String {
    val m = ((now - ms) / 60_000).coerceAtLeast(0)
    return when { m < 1 -> tx("刚刚"); m < 60 -> txf("%d 分钟前", m); m < 1440 -> txf("%d 小时前", m / 60); else -> txf("%d 天前", m / 1440) }
}

// ---------- comments ----------
/**
 * A comment list that keeps loading as you scroll (design-spec 8.11): the next page is asked for when the end is near.
 * [fetch] gets a page for a cursor.
 */
private class CommentFeed(var scope: kotlinx.coroutines.CoroutineScope, private val cached: (suspend () -> Page<Comment>?)? = null,
                          private val fetch: suspend (String?) -> Outcome<Page<Comment>>) {
    // a new list at every change (not one list changed in place): the rows follow it the screen's way, rows that
    // leave going out and rows that come in arriving (rememberLeaving tells a change by a new list)
    var items by mutableStateOf<List<Comment>>(emptyList()); private set
    var next by mutableStateOf<String?>(null); private set
    var done by mutableStateOf(false); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<AppError?>(null); private set
    var started by mutableStateOf(false); private set
    /** The page showing the feed: comments that come after the list is up (the fresh page replacing the stored copy,
     *  the next page, a refresh) arrive the screen's way on it ([DataRefresh]); they used to just be there. */
    var page: PageLoads? = null
    private fun show(now: List<Comment>) { if (now != items) DataRefresh.mark(page); items = now }
    // a refresh asked for while a page was loading: done when that load ends (dropped, a reply just posted could stay
    // missing, and the pull would find nothing new)
    private var refreshAfter = false
    // the page's count of loads held for that refresh meanwhile, so a pull waits for it too
    private var heldPage: PageLoads? = null
    fun more() {
        if (loading || done) return
        loading = true; started = true
        // (atomic, here and in refresh: it runs to its first wait even on a page already gone, so its finally always
        // clears "loading" again; a plain launch on a cancelled scope never ran, and the kept feed stayed loading)
        scope.launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) { try {
            // first page: show the stored copy at once, then put the fresh page in its place (cache first)
            val first = next == null
            var fromCache = false
            // a page still coming in shows its first comments once it is in, the screen's way, whether they were stored
            // or fetched (the stored copy used to sweep in with the page: no entrance the second time)
            val entering = first && items.isEmpty()
            if (entering) cached?.invoke()?.let { c -> page.awaitEntered(); show(c.items); fromCache = c.items.isNotEmpty() }
            val r = fetch(next)
            if (entering && !fromCache) page.awaitEntered()
            when (r) {
                is Outcome.Success -> {
                    val base = if (first && fromCache) emptyList() else items
                    val known = base.mapTo(HashSet()) { it.id }
                    show(base + r.value.items.filter { it.id !in known }); next = r.value.next; done = r.value.next == null || r.value.items.isEmpty(); error = null
                }
                is Outcome.Failure -> error = r.error
            }
        } finally { loading = false; refreshNowIfAsked() } }      // also when the page goes away mid-load: the kept feed must not stay "loading"
    }
    /** Pull to refresh (or a reply just posted): the first page again in place of the list, comments new since
     *  coming in and those gone going out. Counted among the page's loads, so the pull waits for it. A failure keeps
     *  the list shown. */
    fun refresh() {
        if (loading) { refreshAfter = true; hold(); return }
        loading = true; started = true
        val pl = page; pl?.let { it.pending++ }
        scope.launch(start = kotlinx.coroutines.CoroutineStart.ATOMIC) {
            // cut off by the page going: still owed (a reply just posted must show when the page comes back); only
            // then, so a fetch that keeps failing is never retried in a loop
            var cut = false
            try {
                when (val r = fetch(null)) {
                    is Outcome.Success -> {
                        val seen = HashSet<Long>()
                        show(r.value.items.filter { seen.add(it.id) }); next = r.value.next; done = r.value.next == null || r.value.items.isEmpty(); error = null
                    }
                    is Outcome.Failure -> if (items.isEmpty()) error = r.error
                }
            } catch (e: kotlinx.coroutines.CancellationException) { cut = true; throw e
            } finally { loading = false; if (cut) refreshAfter = true; pl?.let { it.pending-- }; refreshNowIfAsked() }
        }
    }
    // the queued refresh counted on the page showing now (come back meanwhile, it has a new count; the old one is let go)
    private fun hold() {
        val now = page
        if (heldPage !== now) { heldPage?.let { it.pending-- }; heldPage = now?.also { it.pending++ } }
    }
    // the refresh asked for during a load, once it is over (its own count taken before the held one is let go, so
    // the pull never sees none in between). On the feed's scope as it is now: the page gone, it waits for the page to
    // come back ([resume]); the page already back (a new scope while the old load was still being cancelled), now
    private fun refreshNowIfAsked() {
        if (!refreshAfter) return
        if (scope.isActive) { refreshAfter = false; refresh() }
        heldPage?.let { it.pending-- }; heldPage = null
    }
    /** The page showing the feed again (kept while it waited): a refresh asked for before it went is done now. */
    fun resume() {
        if (!refreshAfter) return
        if (!loading) { refreshAfter = false; refresh() } else hold()      // the old load still being cancelled: when it ends
    }
}

/** A feed's rows, coming and going the screen's way (see [CommentFeed.page]); a row on its way out does nothing. */
private fun androidx.compose.foundation.lazy.LazyListScope.commentRows(rows: List<ink.music.ui.theme.ShownRow<Comment>>, row: @Composable (Comment, Boolean) -> Unit) {
    items(rows, key = { it.key }) { r ->
        val page = LocalPageLoads.current
        val moving = LocalListMoving.current
        // came with data that arrived while the list was up (rows scrolled to later just draw)
        val fresh = remember { DataRefresh.recent(page) && !moving() }
        LeavingRow(r) { Appear(enabled = fresh, stagger = true) { row(r.item, r.leaving) } }
    }
}

@Composable
private fun CommentRow(canLike: Boolean, canReply: Boolean, c: Comment, liked: Boolean, likes: Int, onLike: () -> Unit, onReply: () -> Unit, onReplies: (() -> Unit)?) {
    val ink = LocalInk.current; val p = ink.palette
    Row(Modifier.fillMaxWidth().rule(p.fa, dotted = ink.isA || ink.isC).padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Avatar(c.avatarUrl, c.userName, 32.dp, round = true)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Txt(c.userName, 12.sp, weight = FontWeight.SemiBold); Txt(timeAgo(c.timeMs), 10.sp, color = p.mu) }
                Row(Modifier.then(if (canLike) Modifier.tap(onLike) else Modifier).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Refresh(likes) { n -> Txt(compactCount(n), 10.5.sp, color = if (liked) p.fg else p.mu, family = if (ink.isA) InkFonts.serif else InkFonts.sans) }
                    Spacer(Modifier.width(3.dp)); Refresh(liked) { Icon(Ic.heart, size = 14.dp, color = if (it) p.fg else p.mu, style = if (it) IcStyle.LineFill else IcStyle.Line) }
                }
            }
            Txt(c.text, 13.5.sp, maxLines = 12, family = ink.headFont, modifier = Modifier.padding(top = 4.dp))
            c.replyTo?.let { q -> Box(Modifier.padding(top = 6.dp).fillMaxWidth().background(p.fa).padding(horizontal = 8.dp, vertical = 5.dp)) {
                Txt((c.replyToUser?.let { "@$it：" } ?: "") + q, 11.sp, color = p.mu, maxLines = 3) } }
            Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                if (canReply) Txt(tx("回复"), 11.sp, color = p.mu, modifier = Modifier.tap(onReply).padding(vertical = 4.dp))
                if (onReplies != null && c.replyCount > 0) Txt(txf("%d 条回复 ›", c.replyCount), 11.sp, weight = FontWeight.SemiBold, modifier = Modifier.tap(onReplies).padding(vertical = 4.dp))
            }
        }
    }
}

/** The box at the bottom: write a comment, or a reply when [target] is set (tap × to go back to a comment). */
@Composable
private fun CommentComposer(target: Comment?, onClearTarget: () -> Unit, note: String?, send: (String, (Boolean) -> Unit) -> Unit) {
    val ink = LocalInk.current; val p = ink.palette
    var draft by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    val hideKeyboard = rememberHideKeyboard()
    Column(Modifier.fillMaxWidth().background(p.bg).rule(p.fg, bottom = false).aboveKeyboard()) {
        note?.let { Txt(it, 11.sp, color = p.mu, modifier = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)) }
        target?.let { t -> Row(Modifier.padding(horizontal = 14.dp).padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(txf("回复 @%s", t.userName), 11.sp, color = p.mu, modifier = Modifier.weight(1f))
            Box(Modifier.size(24.dp).tap(onClearTarget), contentAlignment = Alignment.Center) { Icon(Ic.close, size = 12.dp, color = p.mu) }
        } }
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f).border(1.dp, p.ln).padding(horizontal = 10.dp, vertical = 8.dp)) {
                if (draft.isEmpty()) Txt(if (target != null) tx("写回复") else tx("写评论"), 13.sp, color = p.mu)
                BasicTextField(draft, { draft = it }, textStyle = fieldStyle(13.sp), cursorBrush = SolidColor(p.fg), modifier = Modifier.fillMaxWidth(), maxLines = 4)
            }
            Box(Modifier.background(if (draft.isBlank() || sending) p.fa else p.fg).tap {
                if (draft.isBlank() || sending) return@tap
                // one send at a time; clear only if the box still holds what was sent
                val text = draft.trim(); sending = true
                send(text) { ok -> sending = false; if (ok) { hideKeyboard(); if (draft.trim() == text) draft = "" } }
            }.padding(horizontal = 14.dp, vertical = 8.dp)) { Txt(tx("发送"), 13.sp, color = if (draft.isBlank()) p.mu else p.bg) }
        }
    }
}

/** Comments for a song: hot / newest, endless list, likes (optimistic), replies, and a box to comment or reply. */
@Composable
fun CommentsPage(nav: Nav, r: Route.Comments) {
    val canPost = Feature.COMMENT_POST in features() && LocalBackend.current.auth.platform.value == platformOf(r.trackId)
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    // kept while the page waits under the replies: the sort, the feed with every page it loaded, the likes, so coming
    // back finds the same list at the same place (it used to load afresh and start from the first comment)
    var sort by rememberKept("sort") { mutableStateOf(CommentSort.HOT) }
    // remembered across pages (the player shows the same count): no blank count while it loads again
    val count by load(r.trackId, memo = "ccount", entrance = false) { comments.count(r.trackId) }
    val feed = rememberKept("feed/$sort") { CommentFeed(scope, cached = { b.comments.cachedComments(r.trackId, sort)?.value }) { next -> b.comments.comments(r.trackId, sort, next) } }
    feed.scope = scope; feed.page = LocalPageLoads.current
    // pull to refresh: the comments again too (only the count used to load again)
    val tick = LocalPageRefresh.current?.tick ?: 0
    var seenTick by remember { mutableIntStateOf(tick) }
    LaunchedEffect(tick) { if (tick != seenTick) { seenTick = tick; feed.refresh() } }
    val rows = rememberLeaving(feed.items, group = sort) { it.id }
    // a comment just posted: the newest list (kept from earlier, or loading for the first time) shows it, coming in
    var posted by remember { mutableStateOf(false) }
    // (a load already on its way may have left before the comment was in: the refresh then follows it)
    LaunchedEffect(feed, posted) { if (posted && sort == CommentSort.NEW) { posted = false; if (feed.started) feed.refresh() } }
    val feedNow by rememberUpdatedState(feed)
    // hot / newest swap in place with the screen's refresh (e-ink: the old list is scanned off)
    val swap = rememberPageSwap()
    LaunchedEffect(feed) { if (!feed.started) feed.more() else feed.resume() }
    val likes = rememberKept("likes") { mutableStateMapOf<Long, Pair<Boolean, Int>>() } // optimistic overrides
    var target by remember { mutableStateOf<Comment?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    // near the end: ask for the next page
    val nearEnd by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 4 } ?: false } }
    LaunchedEffect(nearEnd, feed.items.size) { if (nearEnd) feed.more() }
    Column(Modifier.fillMaxSize()) {
        InkLazyColumn(Modifier.weight(1f).pageSwap(swap), state = list, contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else 18.dp, vertical = if (ink.isC) 10.dp else 0.dp)) {
            item { PageHeader(nav, r.title, (count as? Outcome.Success)?.value?.let { txf("%d 条评论", it) }) }
            item {
                Row(Modifier.fillMaxWidth().rule(p.fa).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    listOf(CommentSort.HOT to tx("热门"), CommentSort.NEW to tx("最新")).forEach { (k, l) ->
                        Column(Modifier.tap { if (sort != k) swap.run(ready = { feedNow.items.isNotEmpty() || feedNow.done || feedNow.error != null }) { sort = k } }) {
                            Txt(l, 13.sp, weight = if (sort == k) FontWeight.SemiBold else FontWeight.Normal, color = if (sort == k) p.fg else p.mu, modifier = Modifier.padding(vertical = 6.dp))
                            Box(Modifier.height(2.dp).width(26.dp).background(if (sort == k) p.fg else Color.Transparent))
                        }
                    }
                }
            }
            commentRows(rows) { c, gone ->
                val (liked, n) = likes[c.id] ?: (c.liked to c.likedCount)
                CommentRow(canPost, canPost, c, liked, n,
                    onLike = { if (!gone) { likes[c.id] = !liked to (n + if (liked) -1 else 1); scope.launch { if (b.comments.setLiked(r.trackId, c.id, !liked) is Outcome.Failure) likes[c.id] = liked to n } } },
                    onReply = { if (!gone) target = c },
                    onReplies = { if (!gone) nav.go(Route.CommentReplies(r.trackId, c.id, c.userName)) })
            }
            item { FeedFooter(feed.loading, feed.done && feed.items.isNotEmpty(), feed.error, empty = feed.done && feed.items.isEmpty()) { feed.more() } }
        }
        if (canPost) CommentComposer(target, { target = null }, note) { text, done ->
            scope.launch {
                val res = target?.let { b.comments.reply(r.trackId, it.id, text) } ?: b.comments.post(r.trackId, text)
                when (res) {
                    is Outcome.Success -> { note = null; done(true); if (target == null) { sort = CommentSort.NEW; posted = true } else note = tx("已回复"); target = null }
                    is Outcome.Failure -> { note = errorText(res.error); done(false) }
                }
            }
        }
    }
}

/** The bottom of an endless list: loading, the end, an error with retry, or "no comments yet". */
@Composable
private fun FeedFooter(loading: Boolean, end: Boolean, error: AppError?, empty: Boolean, retry: () -> Unit) {
    val p = LocalInk.current.palette
    Box(Modifier.fillMaxWidth().padding(vertical = 20.dp), contentAlignment = Alignment.Center) {
        when {
            loading -> LoadingMark()
            error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(errorText(error), 12.sp, color = p.mu); Box(Modifier.padding(top = 8.dp).border(1.dp, p.fg).tap(retry).padding(horizontal = 14.dp, vertical = 5.dp)) { Txt(tx("重试"), 12.sp) }
            }
            empty -> Txt(tx("还没有评论"), 12.sp, color = p.mu)
            end -> Txt(tx("没有更多了"), 11.sp, color = p.mu)
        }
    }
}

/** Replies under one comment (the floor), endless, with a box to reply. */
@Composable
fun CommentRepliesPage(nav: Nav, r: Route.CommentReplies) {
    val canPost = Feature.COMMENT_POST in features() && LocalBackend.current.auth.platform.value == platformOf(r.trackId)
    val ink = LocalInk.current; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val feed = remember(r) { CommentFeed(scope) { next -> b.comments.replies(r.trackId, r.commentId, next) } }
    feed.page = LocalPageLoads.current
    LaunchedEffect(feed) { if (!feed.started) feed.more() else feed.resume() }
    val tick = LocalPageRefresh.current?.tick ?: 0
    var seenTick by remember { mutableIntStateOf(tick) }
    LaunchedEffect(tick) { if (tick != seenTick) { seenTick = tick; feed.refresh() } }
    val rows = rememberLeaving(feed.items) { it.id }
    val likes = remember { mutableStateMapOf<Long, Pair<Boolean, Int>>() }
    var note by remember { mutableStateOf<String?>(null) }
    val list = androidx.compose.foundation.lazy.rememberLazyListState()
    val nearEnd by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.let { it >= list.layoutInfo.totalItemsCount - 4 } ?: false } }
    LaunchedEffect(nearEnd, feed.items.size) { if (nearEnd) feed.more() }
    Column(Modifier.fillMaxSize()) {
        InkLazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else 18.dp, vertical = if (ink.isC) 10.dp else 0.dp)) {
            item { PageHeader(nav, txf("回复 @%s", r.userName)) }
            commentRows(rows) { c, gone ->
                val (liked, n) = likes[c.id] ?: (c.liked to c.likedCount)
                CommentRow(canPost, false, c, liked, n,
                    onLike = { if (!gone) { likes[c.id] = !liked to (n + if (liked) -1 else 1); scope.launch { if (b.comments.setLiked(r.trackId, c.id, !liked) is Outcome.Failure) likes[c.id] = liked to n } } },
                    onReply = { }, onReplies = null)
            }
            item { FeedFooter(feed.loading, feed.done && feed.items.isNotEmpty(), feed.error, empty = feed.done && feed.items.isEmpty()) { feed.more() } }
        }
        if (canPost) CommentComposer(null, {}, note) { text, done ->
            scope.launch {
                when (val res = b.comments.reply(r.trackId, r.commentId, text)) {
                    is Outcome.Success -> { note = tx("已回复"); done(true); feed.refresh() }
                    is Outcome.Failure -> { note = errorText(res.error); done(false) }
                }
            }
        }
    }
}
