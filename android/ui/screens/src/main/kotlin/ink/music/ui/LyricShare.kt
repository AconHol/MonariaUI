package ink.music.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ink.music.core.model.sized
import coil3.request.allowHardware
import coil3.toBitmap
import ink.music.core.model.Track
import ink.music.core.model.ThemeId
import ink.music.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 歌词分享: which song, and the line to start from (the one long-pressed, or the one playing). */
data class LyricShareReq(val track: Track, val line: Int)

private const val MAX_LINES = 8
private const val DEFAULT_CARD_HEADER = "Lyrics"
private data class CardDraft(val header: String, val lines: List<Pair<String, String?>>, val cue: LyricCardCue)
private data class ReadyCard(val draft: CardDraft, val bitmap: Bitmap)

/**
 * Pick lines of the song's lyrics, then copy them as text, or share or save them as a card drawn in the screen's own
 * style: a page of an ink-printed booklet (A), a gray LCD panel with its pixel grid and title bar (C), a segment display
 * with its time code and dot-matrix rows (D).
 */
@Composable
fun LyricShareSheet(req: LyricShareReq, onClose: () -> Unit) {
    val ink = LocalInk.current; val p = ink.palette; val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val t = req.track
    val ly = rememberLyrics(t)
    val lines = ly?.lines.orEmpty()
    val tr = showTranslation()
    var picked by remember(req) { mutableStateOf<Set<Int>>(emptySet()) }
    // the line asked for and the one after it, to start with
    val b = LocalBackend.current
    val positionAtOpen = remember(req) {
        b.playback.state.value.let { if (it.current?.id == t.id) it.positionNow() else 0L }
    }
    val offset = lyricTuning(t.id)?.offsetMs ?: 0L
    val instrumental = ly?.isPureMusic == true
    var header by remember(req) { mutableStateOf(DEFAULT_CARD_HEADER) }
    var body by remember(req) { mutableStateOf(tx("纯音乐")) }
    LaunchedEffect(req, lines) {
        if (picked.isEmpty() && lines.isNotEmpty()) {
            val i = (if (req.line < 0) ly?.indexAt(positionAtOpen - offset) ?: 0 else req.line).coerceIn(0, lines.size - 1)
            picked = listOfNotNull(i, (i + 1).takeIf { it < lines.size && lines[it].text.isNotBlank() }).filter { lines[it].text.isNotBlank() }.toSet()
        }
    }
    var cover by remember(t.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(t.id, t.cover) { cover = loadCardCover(ctx, t.cover) }
    val selected = picked.sorted().mapNotNull { i -> lines.getOrNull(i)?.let { i to it } }
    val chosen = if (instrumental) listOfNotNull(body.trim().takeIf { it.isNotEmpty() }?.let { it to null }) else
        selected.map { (i, line) -> line.text to (if (tr) ly?.translationAt(i) else null) }
    val startMs = (if (instrumental) positionAtOpen else selected.minOfOrNull { it.second.startMs }?.plus(offset) ?: 0L)
        .coerceIn(0L, if (t.durationMs > 0) t.durationMs - 1L else 86_400_000L)
    val draft = CardDraft(header.trim().ifEmpty { DEFAULT_CARD_HEADER }, chosen, t.cardCue(startMs))
    var rendered by remember(req) { mutableStateOf<ReadyCard?>(null) }
    var writing by remember(req) { mutableStateOf(false) }
    LaunchedEffect(draft, cover, ink.theme, ink.palette, ink.lcdColor) {
        if (chosen.isEmpty()) { rendered = null; return@LaunchedEffect }
        val bitmap = withContext(Dispatchers.Default) { lyricCard(ctx, ink, t, cover, chosen, startMs, draft.header) }
        rendered = ReadyCard(draft, bitmap)
    }
    val ready = rendered?.takeIf { it.draft == draft }
    Column(Modifier.fillMaxWidth().background(p.bg).still().padding(start = 18.dp, end = 18.dp, top = 12.dp, bottom = 20.dp)) {
        Txt(tx("歌词分享"), 15.sp, weight = FontWeight.Bold, family = ink.headFont)
        if (!instrumental) Txt(txf("选择要分享的歌词（最多 %d 句）", MAX_LINES), 11.sp, color = p.mu, modifier = Modifier.padding(bottom = 8.dp))
        @Composable fun edit(label: String, value: String, singleLine: Boolean, change: (String) -> Unit) {
            Txt(label, 11.sp, color = p.mu, modifier = Modifier.padding(top = 6.dp, bottom = 3.dp))
            BasicTextField(value, change, singleLine = singleLine, maxLines = if (singleLine) 1 else 2,
                textStyle = fieldStyle(13.sp), cursorBrush = SolidColor(p.fg),
                modifier = Modifier.fillMaxWidth().border(1.dp, p.ln).padding(horizontal = 9.dp, vertical = 6.dp))
        }
        edit(tx("卡片标题"), header, true) { header = it.take(80) }
        if (instrumental) edit(tx("正文"), body, false) { body = it.take(240) }
        // the card as it will be shared, scaled to fit
        Box(Modifier.fillMaxWidth().height(200.dp), contentAlignment = Alignment.Center) {
            Refresh(rendered?.bitmap, picture = true, contentKey = { it != null }) { c ->
                if (c != null) Image(c.asImageBitmap(), null, Modifier.fillMaxHeight().border(1.dp, p.ln), contentScale = ContentScale.Fit)
                else Txt(if (ly == null) tx("正在加载…") else if (instrumental) tx("输入正文后预览") else tx("这首歌没有歌词"), 12.sp, color = p.mu)
            }
        }
        val list = rememberLazyListState()
        LaunchedEffect(picked.isNotEmpty()) { picked.minOrNull()?.let { list.scrollToItem((it - 1).coerceAtLeast(0)) } }
        if (!instrumental) LazyColumn(Modifier.fillMaxWidth().padding(top = 10.dp).heightIn(max = 180.dp), state = list) {
            itemsIndexed(lines) { i, l ->
                if (l.text.isBlank()) return@itemsIndexed
                val on = i in picked
                Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).rule(p.fa, dotted = ink.isC).tap {
                    picked = if (on) picked - i else if (picked.size < MAX_LINES) picked + i else picked
                }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Refresh(on) { o -> Box(Modifier.size(16.dp).border(1.5.dp, p.fg).padding(3.dp)) { if (o) Box(Modifier.fillMaxSize().background(if (ink.isD) ink.accent else p.fg)) } }
                    Txt(l.text, 13.sp, color = if (on) p.fg else p.mu, maxLines = 2, modifier = Modifier.weight(1f))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            @Composable fun key(label: String, primary: Boolean = false, enabled: Boolean = chosen.isNotEmpty() && !writing, onClick: () -> Unit) =
                Box(Modifier.weight(1f).height(42.dp).then(if (primary) Modifier.background(p.fg) else Modifier.border(1.dp, p.fg))
                    .tap { if (enabled) onClick() }, contentAlignment = Alignment.Center) {
                    Txt(label, 14.sp, weight = FontWeight.SemiBold, color = if (primary) p.bg else if (!enabled) p.mu else p.fg)
                }
            key(tx("复制")) {
                val text = chosen.joinToString("\n") { (a, b) -> if (b.isNullOrBlank()) a else "$a\n$b" } + "\n—— 《${t.name}》 ${t.artistText}"
                val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                cm?.setPrimaryClip(android.content.ClipData.newPlainText(t.name, text))
                if (android.os.Build.VERSION.SDK_INT < 33) android.widget.Toast.makeText(ctx, tx("已复制"), android.widget.Toast.LENGTH_SHORT).show()
                onClose()
            }
            key(tx("保存图片"), enabled = ready != null && !writing) {
                ready?.let { c -> writing = true; scope.launch { try { saveCard(ctx, c.bitmap, c.draft.cue) } finally { writing = false } } }
            }
            key(tx("分享图片"), primary = true, enabled = ready != null && !writing) {
                ready?.let { c -> writing = true; scope.launch { try { if (shareCard(ctx, c.bitmap, c.draft.cue)) onClose() } finally { writing = false } } }
            }
        }
    }
}

internal suspend fun loadCardCover(ctx: Context, url: String?): Bitmap? {
    url ?: return null
    sampleCoverBitmap(url, 256)?.let { return it }
    return withContext(Dispatchers.IO) {
        runCatching {
            val req = coil3.request.ImageRequest.Builder(ctx).data(secureUrl(url).sized(400)).size(400).allowHardware(false).build()
            (coil3.SingletonImageLoader.get(ctx).execute(req) as? coil3.request.SuccessResult)?.image?.toBitmap()
        }.getOrNull()
    }
}

private suspend fun saveCard(ctx: Context, bmp: Bitmap, cue: LyricCardCue) = savePng(ctx, "Monaria_lyrics") { LyricCardMetadata.write(bmp, it, cue) }

/** Puts a picture into the phone's album; says how it went. */
internal suspend fun savePng(ctx: Context, name: String, write: (java.io.OutputStream) -> Boolean) {
    val ok = withContext(Dispatchers.IO) {
        runCatching {
            val name = "${name}_${System.currentTimeMillis()}.png"
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                val v = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Monaria")
                    put(android.provider.MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = ctx.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return@runCatching false
                var published = false
                try {
                    if (ctx.contentResolver.openOutputStream(uri)?.use(write) != true) {
                        return@runCatching false
                    }
                    published = ctx.contentResolver.update(uri, android.content.ContentValues().apply {
                        put(android.provider.MediaStore.Images.Media.IS_PENDING, 0)
                    }, null, null) > 0
                    published
                } finally {
                    if (!published) ctx.contentResolver.delete(uri, null, null)
                }
            } else {
                val dir = ctx.getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES) ?: return@runCatching false
                val f = java.io.File(dir, name)
                var written = false
                try {
                    written = f.outputStream().use(write)
                    written
                } finally {
                    if (!written) f.delete()
                }
            }
        }.getOrDefault(false)
    }
    android.widget.Toast.makeText(ctx, if (ok) tx("已保存到相册") else tx("图片保存失败"), android.widget.Toast.LENGTH_SHORT).show()
}

private suspend fun shareCard(ctx: Context, bmp: Bitmap, cue: LyricCardCue) =
    sharePng(ctx, "lyrics_${cue.trackId}.png", tx("分享歌词")) { LyricCardMetadata.write(bmp, it, cue) }

internal suspend fun sharePng(ctx: Context, name: String, title: String, write: (java.io.OutputStream) -> Boolean): Boolean {
    val uri = withContext(Dispatchers.IO) {
        runCatching {
            val dir = java.io.File(ctx.cacheDir, "shared").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }   // only the latest card is kept
            val f = java.io.File(dir, name)
            if (!f.outputStream().use(write)) {
                f.delete()
                return@runCatching null
            }
            androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".lyricshare", f)
        }.getOrNull()
    } ?: run { android.widget.Toast.makeText(ctx, tx("图片保存失败"), android.widget.Toast.LENGTH_SHORT).show(); return false }
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("image/png")
        .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    ctx.startActivity(android.content.Intent.createChooser(send, title).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    return true
}

// ---------- the card ----------

private const val W = 1080

/** The card for [lines] (each with its translation, if shown), in the style of the screen in use. */
internal fun lyricCard(ctx: Context, ink: InkStyle, t: Track, cover: Bitmap?, lines: List<Pair<String, String?>>, startMs: Long, header: String = DEFAULT_CARD_HEADER): Bitmap = when (ink.theme) {
    ThemeId.A -> paperCard(ctx, ink, t, cover, lines, header)
    ThemeId.C -> lcdCard(ctx, ink, t, cover, lines, header)
    ThemeId.D -> segmentCard(ctx, ink, t, lines, startMs, header)
}

private fun Color.argb() = toArgb()
internal fun mixArgb(a: Color, b: Color, k: Float) = androidx.compose.ui.graphics.lerp(a, b, k).toArgb()

internal fun cardSerif(ctx: Context, weight: Int): Typeface {
    if (android.os.Build.VERSION.SDK_INT < 29) ink.music.ui.theme.BundledFonts.typeface(ctx, ink.music.ui.theme.BundledFonts.SERIF, weight)?.let { return it }
    val base = ink.music.ui.theme.BundledFonts.typeface(ctx, ink.music.ui.theme.BundledFonts.SERIF) ?: Typeface.SERIF
    return if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(base, weight, false) else Typeface.create(base, if (weight >= 600) Typeface.BOLD else Typeface.NORMAL)
}
internal fun cardPixels(ctx: Context): Typeface =
    ink.music.ui.theme.BundledFonts.typeface(ctx, ink.music.ui.theme.BundledFonts.PIXEL) ?: Typeface.MONOSPACE

internal fun cardTextLayout(text: String, paint: TextPaint, width: Int, spacing: Float = 1f, maxLines: Int = 2): StaticLayout =
    StaticLayout.Builder.obtain(text, 0, text.length, paint, width).setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(0f, spacing).setIncludePad(false).setBreakStrategy(Layout.BREAK_STRATEGY_BALANCED)
        .setMaxLines(maxLines).setEllipsize(android.text.TextUtils.TruncateAt.END).build()

private fun singleLine(text: String, paint: TextPaint, width: Float): String =
    android.text.TextUtils.ellipsize(text.replace('\r', ' ').replace('\n', ' '), paint, width.coerceAtLeast(0f),
        android.text.TextUtils.TruncateAt.END).toString()

private fun dateText() = java.time.LocalDate.now().let { "%d · %02d · %02d".format(it.year, it.monthValue, it.dayOfMonth) }

/** A: a page of an ink-printed booklet. Masthead and double rule, the lines in bold serif under a large quote mark,
 *  the cover in its frame with the title at the foot; paper grain all over and toner pin holes in the ink. */
private fun paperCard(ctx: Context, ink: InkStyle, t: Track, cover: Bitmap?, lines: List<Pair<String, String?>>, header: String): Bitmap {
    val p = ink.palette; val pad = 88
    val inner = W - pad * 2
    val lyricP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = cardSerif(ctx, 700); textSize = 56f; color = p.fg.argb() }
    val transP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = cardSerif(ctx, 400); textSize = 32f; color = p.mu.argb() }
    val blocks = lines.map { (a, b) -> cardTextLayout(a, lyricP, inner, 1.18f) to b?.takeIf { it.isNotBlank() }?.let { cardTextLayout(it, transP, inner, 1.2f) } }
    val lyricH = blocks.sumOf { (a, b) -> a.height + (b?.let { it.height + 10 } ?: 0) + 34 } - 34
    val top = 210; val footer = 88 + 52 + 176
    val h = top + 60 + lyricH + 70 + footer
    val bmp = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)
    c.drawColor(p.bg.argb())
    val rnd = java.util.Random(t.id)
    // paper grain: faint flecks of ink and of lighter paper
    val fleck = Paint()
    repeat(W * h / 260) {
        fleck.color = if (rnd.nextFloat() < .6f) mixArgb(p.bg, p.fg, .07f + rnd.nextFloat() * .06f) else mixArgb(p.bg, Color.White, .5f)
        val x = rnd.nextInt(W).toFloat(); val y = rnd.nextInt(h).toFloat(); c.drawRect(x, y, x + 2, y + 2, fleck)
    }
    val small = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = cardSerif(ctx, 500); textSize = 26f; color = p.mu.argb(); letterSpacing = .3f }
    val date = dateText()
    val headerY = pad - small.ascent()
    c.drawText(singleLine(header, small, inner - small.measureText(date) - 32f), pad.toFloat(), headerY, small)
    c.drawText(date, W - pad - small.measureText(date), headerY, small)
    val rule = Paint().apply { color = p.fg.argb() }
    c.drawRect(pad.toFloat(), 150f, (W - pad).toFloat(), 156f, rule)
    c.drawRect(pad.toFloat(), 164f, (W - pad).toFloat(), 166f, rule)
    // the quote mark, light, behind the first line
    val quote = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = cardSerif(ctx, 700); textSize = 200f; color = p.mu2.copy(alpha = .55f).argb() }
    c.drawText("“", pad.toFloat(), top + 150f, quote)
    var y = (top + 60).toFloat()
    for ((a, b) in blocks) {
        c.save(); c.translate(pad.toFloat(), y); a.draw(c); c.restore(); y += a.height
        b?.let { c.save(); c.translate(pad.toFloat(), y + 10); it.draw(c); c.restore(); y += it.height + 10 }
        y += 34
    }
    y += 36
    c.drawRect(pad.toFloat(), y, (W - pad).toFloat(), y + 2, Paint().apply { color = p.ln.argb() })
    y += 52
    val cs = 150f
    var tx0 = pad.toFloat()
    if (cover != null) {
        val fr = Paint().apply { color = p.fg.argb(); style = Paint.Style.STROKE; strokeWidth = 2f }
        c.drawRect(pad + 1f, y + 1f, pad + cs + 15f, y + cs + 15f, fr)
        c.drawBitmap(cover, null, RectF(pad + 8f, y + 8f, pad + 8f + cs, y + 8f + cs), Paint(Paint.FILTER_BITMAP_FLAG))
        tx0 = pad + cs + 50f
    }
    val titleP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = cardSerif(ctx, 700); textSize = 40f; color = p.fg.argb() }
    val subP = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = cardSerif(ctx, 400); textSize = 28f; color = p.mu.argb() }
    val tw = (W - pad - tx0).toInt()
    c.drawText(android.text.TextUtils.ellipsize(t.name, titleP, tw.toFloat(), android.text.TextUtils.TruncateAt.END).toString(), tx0, y + 62, titleP)
    c.drawText(android.text.TextUtils.ellipsize("${t.artistText} · ${t.album.name}", subP, tw.toFloat(), android.text.TextUtils.TruncateAt.END).toString(), tx0, y + 110, subP)
    val brand = TextPaint(small).apply { letterSpacing = .2f }
    c.drawText("MONARIA", W - pad - brand.measureText("MONARIA"), h - pad - brand.descent(), brand)
    // toner pin holes over the ink (paper on paper shows nothing; the cover is left alone)
    val hole = Paint().apply { color = p.bg.argb() }
    repeat(W * h / 900) {
        val x = rnd.nextInt(W).toFloat(); val yy = rnd.nextInt(h).toFloat()
        if (cover != null && x in pad.toFloat()..pad + cs + 16 && yy in (y)..(y + cs + 16)) return@repeat
        c.drawRect(x, yy, x + 2, yy + 2, hole)
    }
    return bmp
}

/** C: a gray LCD panel in its case. Bevelled glass, an inverted title bar, the lines in the pixel font with the gaps of
 *  the pixel grid showing, the cover dithered to the panel's grays, a striped bar at the foot. */
private fun lcdCard(ctx: Context, ink: InkStyle, t: Track, cover: Bitmap?, lines: List<Pair<String, String?>>, header: String): Bitmap {
    val p = ink.palette; val cell = 4
    val margin = 56; val sx = margin + 30; val inner = W - sx * 2
    val px = TextPaint().apply { typeface = cardPixels(ctx); isAntiAlias = false; isFilterBitmap = false; textSize = 48f; color = p.fg.argb() }
    val pxT = TextPaint(px).apply { textSize = 36f; color = p.mu.argb() }
    val blocks = lines.map { (a, b) -> cardTextLayout(a, px, inner, 1.25f) to b?.takeIf { it.isNotBlank() }?.let { cardTextLayout(it, pxT, inner, 1.2f) } }
    val lyricH = blocks.sumOf { (a, b) -> a.height + (b?.let { it.height + 8 } ?: 0) + 28 } - 28
    val screenTop = margin + 6; val bar = 72
    val h = screenTop + bar + 56 + lyricH + 60 + 220 + 60 + margin + 50
    val bmp = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)
    // the case, a shade darker than the glass, and the screen sunk into it
    c.drawColor(mixArgb(p.bg, p.fg, .14f))
    val sl = (margin + 6).toFloat(); val st = screenTop.toFloat(); val sr = (W - margin - 6).toFloat(); val sb = (h - margin - 50).toFloat()
    c.drawRect(sl - 6, st - 6, sr + 6, sb + 6, Paint().apply { color = mixArgb(p.bg, p.fg, .45f) })
    c.drawRect(sr, st - 6, sr + 6, sb + 6, Paint().apply { color = mixArgb(p.bg, Color.White, .45f) })
    c.drawRect(sl - 6, sb, sr + 6, sb + 6, Paint().apply { color = mixArgb(p.bg, Color.White, .45f) })
    c.drawRect(sl, st, sr, sb, Paint().apply { color = p.bg.argb() })
    // the title bar, in reverse
    c.drawRect(sl, st, sr, st + bar, Paint().apply { color = p.fg.argb() })
    val barP = TextPaint(px).apply { textSize = 36f; color = p.bg.argb() }
    val tm = dateText().replace(" ", "")
    c.drawText(singleLine(header, barP, inner - barP.measureText(tm) - 30f), sx.toFloat(), st + 50, barP)
    c.drawText(tm, W - sx - barP.measureText(tm), st + 50, barP)
    var y = st + bar + 56
    for ((a, b) in blocks) {
        c.save(); c.translate(sx.toFloat(), y); a.draw(c); c.restore(); y += a.height
        b?.let { c.save(); c.translate(sx.toFloat(), y + 8); it.draw(c); c.restore(); y += it.height + 8 }
        y += 28
    }
    y += 32
    // dotted rule, as the app's lists
    val dot = Paint().apply { color = p.fa.argb() }
    var x = sx.toFloat(); while (x < W - sx) { c.drawRect(x, y, x + cell, y + cell, dot); x += cell * 2 }
    y += 32
    val cs = 192
    var tx0 = sx.toFloat()
    if (cover != null) {
        val g = ditherCover(cover, cs / cell, p, ink.lcdColor)
        c.drawRect(sx - 4f, y - 4f, sx + cs + 4f, y + cs + 4f, Paint().apply { color = p.fg.argb() })
        c.drawBitmap(g, null, RectF(sx.toFloat(), y, sx + cs.toFloat(), y + cs), Paint())   // nearest: whole LCD pixels
        tx0 = sx + cs + 40f
    }
    val tw = W - sx - tx0
    c.drawText(android.text.TextUtils.ellipsize(t.name, px, tw, android.text.TextUtils.TruncateAt.END).toString(), tx0, y + 56, px)
    c.drawText(android.text.TextUtils.ellipsize(t.artistText, pxT, tw, android.text.TextUtils.TruncateAt.END).toString(), tx0, y + 108, pxT)
    // the striped progress bar of the player
    val bl = tx0; val br = W - sx.toFloat(); val bt = y + 150; val bb = bt + 24
    c.drawRect(bl, bt, br, bb, Paint().apply { color = p.fg.argb(); style = Paint.Style.STROKE; strokeWidth = 4f })
    val stripe = Paint().apply { color = p.fg.argb() }
    x = bl + 8; while (x < bl + (br - bl) * .62f) { c.drawRect(x, bt + 8, x + 8, bb - 8, stripe); x += 16 }
    // the grid: the gaps between the panel's pixels show a little of the unlit glass
    val gap = Paint().apply { color = p.bg.copy(alpha = .28f).argb() }
    var gx = sl; while (gx < sr) { c.drawRect(gx + cell - 1, st + bar, gx + cell, sb, gap); gx += cell }
    var gy = st + bar; while (gy < sb) { c.drawRect(sl, gy + cell - 1, sr, gy + cell, gap); gy += cell }
    val brand = TextPaint(px).apply { textSize = 28f; color = mixArgb(p.bg, p.fg, .55f); letterSpacing = .25f }
    c.drawText("MONARIA  LCD", sl - 6, h - margin - brand.descent(), brand)
    return bmp
}

/** The cover as the LCD shows it: [n]×[n] panel pixels, 4 grays (or 7 levels a channel with 彩色像素), Bayer dither. */
internal fun ditherCover(src: Bitmap, n: Int, p: Palette, colour: Boolean): Bitmap {
    val s = Bitmap.createScaledBitmap(src, n, n, true)
    val out = IntArray(n * n); s.getPixels(out, 0, n, 0, 0, n, n)
    val bayer = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)
    for (y in 0 until n) for (x in 0 until n) {
        val v = out[y * n + x]; val b = (bayer[(y and 3) * 4 + (x and 3)] + .5f) / 16f
        val r = (v shr 16 and 255) / 255f; val g = (v shr 8 and 255) / 255f; val bl = (v and 255) / 255f
        out[y * n + x] = if (colour) {
            fun q(c: Float) = ((kotlin.math.floor(c * 6 + b) / 6f).coerceIn(0f, 1f) * 255).toInt()
            (0xFF shl 24) or (q(r) shl 16) or (q(g) shl 8) or q(bl)
        } else {
            val l = .299f * r + .587f * g + .114f * bl
            val k = (kotlin.math.floor(l * 3 + b) / 3f).coerceIn(0f, 1f)
            mixArgb(p.fg, p.bg, k)
        }
    }
    return Bitmap.createBitmap(out, n, n, Bitmap.Config.ARGB_8888)
}

/** D: a segment display. The time code of the first line in seven-segment digits over their unlit ghosts, the legend
 *  and the orange marks of the panel, the lines on a dot matrix (round dots, the unlit ones faintly there). */
private fun segmentCard(ctx: Context, ink: InkStyle, t: Track, lines: List<Pair<String, String?>>, startMs: Long, header: String): Bitmap {
    val p = ink.palette; val pad = 72; val pitch = 6
    val cols = (W - pad * 2) / pitch
    // the matrix rows: the text laid out in the 12 px pixel font, each pixel a dot
    val px = TextPaint().apply { typeface = cardPixels(ctx); isAntiAlias = false; textSize = 12f; color = android.graphics.Color.BLACK }
    val texts = lines.flatMap { (a, b) -> listOfNotNull(a, b?.takeIf { it.isNotBlank() }) }
    val isTrans = lines.flatMap { (_, b) -> listOfNotNull(false, if (b.isNullOrBlank()) null else true) }
    val masks = texts.map { s -> cardTextLayout(s, px, cols, 1.15f).let { l -> Bitmap.createBitmap(cols, l.height.coerceAtLeast(1), Bitmap.Config.ALPHA_8).also { l.draw(Canvas(it)) } } }
    val titleMask = cardTextLayout(singleLine(t.name, px, cols.toFloat()), px, cols, maxLines = 1).let { l -> Bitmap.createBitmap(cols, l.height.coerceAtLeast(1), Bitmap.Config.ALPHA_8).also { l.draw(Canvas(it)) } }
    val rowsH = masks.sumOf { it.height + 4 } * pitch
    val segTop = pad + 51; val segH = 150
    val h = segTop + segH + 90 + rowsH + 60 + titleMask.height * pitch + 64 + pad
    val bmp = Bitmap.createBitmap(W, h, Bitmap.Config.ARGB_8888); val c = Canvas(bmp)
    c.drawColor(p.bg.argb())
    val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.fg.argb() }
    val ghost = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.fg.copy(alpha = .07f).argb() }
    val orange = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ink.accent.argb() }
    // legend, in small caps of the pixel font
    val leg = TextPaint().apply { typeface = cardPixels(ctx); isAntiAlias = false; textSize = 24f; color = p.mu.argb(); letterSpacing = .2f }
    val legendY = pad - leg.ascent()
    val timeX = W - pad - 4 * (segH * .62f) - 40f
    c.drawText(singleLine(header, leg, timeX - pad - 24f), pad.toFloat(), legendY, leg)
    c.drawText("TIME", timeX, legendY, leg)
    c.drawRoundRect(RectF(pad.toFloat(), segTop + 20f, pad + 120f, segTop + 64f), 6f, 6f, orange)
    val mark = TextPaint(leg).apply { color = p.bg.argb() }
    c.drawText("♪ REC", pad + 14f, segTop + 52f, mark)
    // the time code: mm:ss, right-aligned
    val s = (startMs / 1000).toInt(); val digits = "%02d%02d".format(s / 60 % 100, s % 60)
    val dw = segH * .58f; val gapD = 26f
    var x = W - pad - 4 * dw - 3 * gapD - 30f
    digits.forEachIndexed { i, d ->
        sevenSeg(c, x, segTop.toFloat(), dw, segH.toFloat(), d - '0', lit, ghost)
        x += dw + gapD
        if (i == 1) { c.drawCircle(x - gapD / 2 + 2, segTop + segH * .32f, 7f, lit); c.drawCircle(x - gapD / 2 + 2, segTop + segH * .68f, 7f, lit); x += 30f }
    }
    var y = segTop + segH + 90f
    c.drawRect(pad.toFloat(), y - 46, (W - pad).toFloat(), y - 42, Paint().apply { color = p.fg.copy(alpha = .35f).argb() })
    fun matrix(m: Bitmap, top: Float, on: Paint) {
        val buf = ByteArray(m.rowBytes * m.height); m.copyPixelsToBuffer(java.nio.ByteBuffer.wrap(buf))
        val r = pitch * .42f
        for (yy in 0 until m.height) for (xx in 0 until m.width) {
            val a = buf[yy * m.rowBytes + xx].toInt() and 255
            c.drawCircle(pad + xx * pitch + pitch / 2f, top + yy * pitch + pitch / 2f, r, if (a > 100) on else ghost)
        }
    }
    val dim = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = p.mu.argb() }
    masks.forEachIndexed { i, m -> matrix(m, y, if (isTrans.getOrElse(i) { false }) dim else lit); y += (m.height + 4) * pitch }
    y += 40
    matrix(titleMask, y, orange)
    val brandX = W - pad - leg.measureText("MONARIA")
    val footerY = h - pad - leg.descent()
    c.drawText(singleLine(t.artistText, leg, brandX - pad - 24f), pad.toFloat(), footerY, leg)
    c.drawText("MONARIA", brandX, footerY, leg)
    return bmp
}

/** One seven-segment digit at ([x], [y]), [w]×[h]: every segment drawn unlit (the ghost), then the lit ones. */
internal fun sevenSeg(c: Canvas, x: Float, y: Float, w: Float, h: Float, d: Int, lit: Paint, ghost: Paint) {
    val on = intArrayOf(0x3F, 0x06, 0x5B, 0x4F, 0x66, 0x6D, 0x7D, 0x07, 0x7F, 0x6F)[d.coerceIn(0, 9)]
    val tk = w * .18f; val half = h / 2
    fun seg(i: Int, path: android.graphics.Path) = c.drawPath(path, if (on shr i and 1 == 1) lit else ghost)
    fun hseg(cy: Float) = android.graphics.Path().apply {
        moveTo(x + tk * .6f, cy); lineTo(x + tk * 1.1f, cy - tk / 2); lineTo(x + w - tk * 1.1f, cy - tk / 2); lineTo(x + w - tk * .6f, cy)
        lineTo(x + w - tk * 1.1f, cy + tk / 2); lineTo(x + tk * 1.1f, cy + tk / 2); close()
    }
    fun vseg(cx: Float, y0: Float, y1: Float) = android.graphics.Path().apply {
        moveTo(cx, y0 + tk * .6f); lineTo(cx + tk / 2, y0 + tk * 1.1f); lineTo(cx + tk / 2, y1 - tk * 1.1f); lineTo(cx, y1 - tk * .6f)
        lineTo(cx - tk / 2, y1 - tk * 1.1f); lineTo(cx - tk / 2, y0 + tk * 1.1f); close()
    }
    seg(0, hseg(y + tk / 2)); seg(1, vseg(x + w - tk / 2, y, y + half)); seg(2, vseg(x + w - tk / 2, y + half, y + h))
    seg(3, hseg(y + h - tk / 2)); seg(4, vseg(x + tk / 2, y + half, y + h)); seg(5, vseg(x + tk / 2, y, y + half)); seg(6, hseg(y + half))
}
