package ink.music.ui

import androidx.compose.ui.graphics.graphicsLayer
import ink.music.core.model.ALL_HOME_SECTIONS
import kotlin.math.roundToInt
import ink.music.ui.theme.GlEffects
import ink.music.ui.theme.glEffects
import ink.music.ui.theme.shaderEffects
import ink.music.ui.theme.Appear
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.core.contract.UsbOutputState
import ink.music.core.model.*
import ink.music.ui.theme.InkFonts
import ink.music.ui.theme.Refresh
import ink.music.ui.theme.ScreenVisibility
import ink.music.ui.theme.SegText
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.paletteOf
import ink.music.ui.theme.trueScreenSupported
import ink.music.ui.theme.trueScreenFull
import ink.music.ui.theme.legacyScreenAvailable
import kotlinx.coroutines.launch

/**
 * A setting with several values. On the settings page it shows its current value; tapping opens its own page
 * (a second-level menu) listing every value with a short explanation (design-spec 8.8).
 */
internal class Choice<T>(
    val title: String,
    val options: List<Triple<T, String, String?>>,       // value, label, explanation
    val get: (AppSettings) -> T,
    val set: (AppSettings, T) -> AppSettings,
) {
    fun label(s: AppSettings) = options.firstOrNull { it.first == get(s) }?.second ?: ""
}

internal fun choices(scripts: List<LxScript> = emptyList()): Map<String, Choice<*>> {
    val q = listOf(Quality.STANDARD to tx("标准"), Quality.HIGHER to tx("较高"), Quality.EXHIGH to tx("极高"), Quality.LOSSLESS to tx("无损"), Quality.HIRES to "Hi-Res")
    val qs = mapOf(Quality.STANDARD to "128 kbps", Quality.HIGHER to "192 kbps", Quality.EXHIGH to "320 kbps", Quality.LOSSLESS to "FLAC", Quality.HIRES to "24 bit")
    return mapOf(
        "localCatalog" to Choice(tx("曲库"), scripts.filter { it.catalogCapable }.map { Triple(it.id,it.name,null) },
            { it.localSourceId }, { s,v -> s.copy(localSourceId = v) }),
        "gain" to Choice(tx("音量均衡"), listOf(
            Triple(GainMode.OFF, tx("关"), null),
            Triple(GainMode.TRACK, tx("按歌曲"), null),
            Triple(GainMode.ALBUM, tx("按专辑"), null)), { it.gainMode }, { s, v -> s.copy(gainMode = v) }),
        "localMin" to Choice(tx("忽略短音频"), listOf(
            Triple(0, tx("不过滤"), null), Triple(30, tx("短于 30 秒"), null), Triple(60, tx("短于 60 秒"), null)),
            { it.localMinSec }, { s, v -> s.copy(localMinSec = v) }),
        "coverEdge" to Choice(tx("无边框效果"), listOf(
            Triple(false, tx("经典日冕"), tx("封面边缘化作墨粒向外流散，开启封面粒子时与有边框的日冕一致。")),
            Triple(true, tx("冲蚀下落"), tx("封面边缘不断被冲蚀，墨粒顺着重力剥落；切歌时以冲蚀方式更替。"))),
            { it.coverDustErosion }, { s, v -> s.copy(coverDustErosion = v) }),
        "coverOutline" to Choice(tx("柔边轮廓"), listOf(
            Triple(false, tx("方正"), tx("保留封面的方形，四边平直。")),
            Triple(true, tx("墨迹"), tx("轮廓随封面自然起伏，如同晕开的墨迹，每张封面各不相同。"))),
            { it.coverEdgeInk }, { s, v -> s.copy(coverEdgeInk = v) }),
        "coverGrain" to Choice(tx("墨粒大小"), listOf(
            Triple(1f, tx("细"), tx("每粒一个像素，与文字消散的墨粉一样细。")),
            Triple(1.75f, tx("中"), tx("与有边框封面四周的日冕粒子一样大。")),
            Triple(2.5f, tx("粗"), tx("颗粒分明，近似粗网点印刷。"))),
            { s -> listOf(1f, 1.75f, 2.5f).minBy { kotlin.math.abs(it - s.coverGrain) } }, { s, v -> s.copy(coverGrain = v) }),
        "coverChange" to Choice(tx("封面切换"), listOf(
            Triple(0, tx("跟随样式"), tx("有边框时使用墨迹过渡，无边框时使用碎裂下落。")),
            Triple(1, tx("墨迹过渡"), tx("与界面其他内容一致，按效果设置中的方式过渡。")),
            Triple(2, tx("碎裂下落"), tx("旧封面自一侧碎成墨粒，顺着重力落下，新封面随之显出。"))),
            { it.coverChange }, { s, v -> s.copy(coverChange = v) }),
        "transition" to Choice(tx("切换效果"), listOf(
            Triple(Transition.INK, tx("刷屏过渡"), tx("换页时扫描一遍，小改动只刷那一块")),
            Triple(Transition.ANIM, tx("动画过渡"), tx("像普通 App 一样平滑滑动和淡入")),
            Triple(Transition.NONE, tx("不要效果"), tx("直接切换，最省电"))), { it.transition }, { s, v -> s.copy(transition = v) }),
        "eink" to Choice(tx("墨水屏优化"), listOf(
            Triple(EinkMode.AUTO, tx("自动"), tx("检测到墨水屏机型时打开")),
            Triple(EinkMode.ON, tx("开"), tx("关掉动画，进度每秒更新一次，定期全刷清残影")),
            Triple(EinkMode.OFF, tx("关"), null)), { it.eink }, { s, v -> s.copy(eink = v) }),
        "autoFull" to Choice(tx("自动全刷"), listOf(
            Triple(0, tx("关"), null), Triple(5, txf("每 %d 次换页", 5), null), Triple(8, txf("每 %d 次换页", 8), null), Triple(12, txf("每 %d 次换页", 12), null)),
            { it.autoFullRefreshEvery }, { s, v -> s.copy(autoFullRefreshEvery = v) }),
        "fontScale" to Choice(tx("字体大小"), listOf(Triple(.9f, tx("小"), null), Triple(1f, tx("标准"), null), Triple(1.15f, tx("大"), null), Triple(1.3f, tx("特大"), tx("C、D 的像素字按整格放大"))),
            { s -> listOf(.9f, 1f, 1.15f, 1.3f).minBy { kotlin.math.abs(it - s.fontScale) } }, { s, v -> s.copy(fontScale = v) }),
        "iconStyle" to Choice(tx("图标风格"), listOf(
            Triple(IconStyle.THEME, tx("跟随屏幕"), tx("灰阶液晶用像素图标，段码屏用点阵图标")),
            Triple(IconStyle.LINE, tx("线条"), tx("所有屏幕都用细线图标"))), { it.iconStyle }, { s, v -> s.copy(iconStyle = v) }),
        "cacheLimit" to Choice(tx("播放缓存上限"), listOf(512, 1024, 2048, 4096, 8192).map { mb ->
            Triple(mb, if (mb >= 1024) "${mb / 1024} GB" else "$mb MB", if (mb == 2048) tx("默认") else null) },
            { s -> listOf(512, 1024, 2048, 4096, 8192).minBy { kotlin.math.abs(it - s.cacheLimitMb) } }, { s, v -> s.copy(cacheLimitMb = v) }),
        "playlistOrder" to Choice(tx("歌单排序"), listOf(
            Triple(PlaylistOrder.DEFAULT, tx("默认顺序"), tx("按创建的先后排列")),
            Triple(PlaylistOrder.RECENT, tx("最近打开"), tx("最近打开的歌单排在前面，“我喜欢的音乐”始终第一")),
            Triple(PlaylistOrder.NAME, tx("名称"), tx("从 A 到 Z，中文按拼音与英文混排，“我喜欢的音乐”始终第一"))), { it.playlistOrder }, { s, v -> s.copy(playlistOrder = v) }),
        "coverPress" to Choice(tx("长按封面"), listOf(Triple(CoverPress.VIEW, tx("查看封面"), null), Triple(CoverPress.SAVE, tx("保存图片"), null), Triple(CoverPress.OFF, tx("关"), null)),
            { it.coverPress }, { s, v -> s.copy(coverPress = v) }),
        "language" to Choice(tx("语言"), listOf(Triple(AppLanguage.SYSTEM, tx("跟随系统"), null), Triple(AppLanguage.ZH, "中文", null), Triple(AppLanguage.EN, "English", null)),
            { it.language }, { s, v -> s.copy(language = v) }),
        "stream" to Choice(tx("在线播放音质"), q.map { Triple(it.first, it.second, qs[it.first]) }, { it.streamQuality }, { s, v -> s.copy(streamQuality = v) }),
        "download" to Choice(tx("下载音质"), q.map { Triple(it.first, it.second, qs[it.first]) }, { it.downloadQuality }, { s, v -> s.copy(downloadQuality = v) }),
        "downloadPlace" to Choice(tx("下载位置"), listOf(Triple(DownloadPlace.APP, tx("应用内"), null), Triple(DownloadPlace.MUSIC, "Music/Monaria", null)),
            { it.downloadPlace }, { s, v -> s.copy(downloadPlace = v) }),
        "downloadLyrics" to Choice(tx("写入歌词"), listOf(Triple(LyricTag.OFF, tx("不写入"), null), Triple(LyricTag.LINE, tx("逐行"), null), Triple(LyricTag.WORD, tx("逐字"), null)),
            { it.downloadLyrics }, { s, v -> s.copy(downloadLyrics = v) }),
    )
}

/** Request the system overlay permission only as desktop lyrics are being enabled. */
internal fun requestDesktopLyricPermission(ctx: android.content.Context, enabling: Boolean) {
    if (enabling && android.os.Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(ctx)) {
        runCatching {
            ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + ctx.packageName)))
        }
    }
}

@Composable
internal fun SettingRow(title: String, sub: String? = null, value: String? = null, sw: Boolean? = null, enabled: Boolean = true, icon: String? = null, onClick: () -> Unit = {}) {
    val ink = LocalInk.current; val p = ink.palette
    run {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).rule(p.fa, dotted = ink.isC).tap { if (enabled) onClick() }, verticalAlignment = Alignment.CenterVertically) {
            icon?.let { path ->
                Icon(path, size = 20.dp, color = if (enabled) p.fg else p.mu)
                Spacer(Modifier.width(14.dp))
            }
            // the text keeps clear of the value / switch on the right
            Column(Modifier.weight(1f).padding(vertical = 8.dp).padding(end = if (sw != null || value != null) 14.dp else 0.dp)) { Txt(title, 14.sp, color = if (enabled) p.fg else p.mu); sub?.let { Txt(it, 11.sp, color = p.mu, maxLines = 3) } }
            // only the value / the switch redraws when it changes, not the whole row
            value?.let { v -> Refresh(v, Modifier.widthIn(max = 160.dp)) { Txt(it, 12.sp, color = p.mu) }; Spacer(Modifier.width(2.dp)); Icon(Ic.chevR, size = 14.dp, color = p.mu) }
            sw?.let { sw0 -> Refresh(sw0) { on ->
                Box(Modifier.size(36.dp, 20.dp).border(1.5.dp, if (enabled) p.fg else p.mu).background(if (on) p.fg else Color.Transparent).padding(2.dp), contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
                    Box(Modifier.size(13.dp).background(if (on) p.bg else p.fg))
                }
            } }
        }
    }
}

@Composable
internal fun Group(title: String) {
    val ink = LocalInk.current; val p = ink.palette
    if (ink.isC) Box(Modifier.padding(top = 16.dp, bottom = 4.dp).background(p.fg).padding(horizontal = 6.dp, vertical = 1.dp)) { Txt(title, 11.sp, weight = FontWeight.Bold, color = p.bg) }
    else Txt(title, 11.sp, weight = FontWeight.SemiBold, color = p.mu, family = if (ink.isA) InkFonts.serif else InkFonts.sans, modifier = Modifier.padding(top = 18.dp, bottom = 2.dp))
}

/** USB 独占输出, and below it the DAC while it is on: what it is given now, or a tap to allow it. */
@Composable
private fun UsbRows(on: Boolean, change: () -> Unit) {
    val usb = LocalBackend.current.usb
    SettingRow(tx("USB 独占输出"), sw = on) { change(); if (!on) usb.askPermission() }
    ScreenVisibility(on) {
        val state by usb.state.collectAsStateWithLifecycle()
        val value = when (state.stage) {
            UsbOutputState.Stage.ABSENT -> tx("未连接")
            UsbOutputState.Stage.NEEDS_PERMISSION -> tx("点按授权")
            UsbOutputState.Stage.READY -> tx("已连接")
            UsbOutputState.Stage.ACTIVE -> usbFormat(state)
            UsbOutputState.Stage.FAILED -> tx("无法使用")
        }
        SettingRow(state.device.ifEmpty { tx("USB 解码器") }, value = value) { usb.askPermission() }
    }
}

/** 24 bit / 96 kHz */
internal fun usbFormat(state: UsbOutputState): String {
    val khz = state.rate / 1000.0
    return "${state.bits} bit / ${if (khz % 1 == 0.0) "%.0f".format(java.util.Locale.ROOT, khz) else "%.1f".format(java.util.Locale.ROOT, khz)} kHz"
}

/** The settings sections behind the first level (id → title, what it holds). */
internal fun settingsSections(): List<Triple<String, String, String>> = listOf(
    Triple("personal", tx("个性设置"), tx("显示大小、字体、图标、首页栏目、趣味效果")),
    Triple("effects", tx("效果设置"), tx("图片显出、墨迹、模糊、仿真、刷新方式")),
    Triple("eink", tx("墨水屏"), tx("墨水屏优化、自动全刷、刷新闪烁")),
    Triple("playback", tx("播放与下载"), tx("音质、缓存、输出设备、通知、定时关闭、下载")),
    Triple("lyrics", tx("歌词"), tx("逐字、翻译、通知栏歌词、桌面歌词")),
    Triple("record", tx("听歌记录"), tx("记录、导出、恢复、清空")),
    Triple("sources", tx("曲库与音源"), tx("音源管理、曲库、播放来源、歌词来源顺序")),
    Triple("general", tx("通用"), tx("语言、播放缓存、备份、调试信息")),
)

internal fun settingsSectionTitle(id: String) = settingsSections().firstOrNull { it.first == id }?.second ?: tx("设置")

/**
 * Settings, first level (design-spec 8.8): the screen — its three tiles and the switches that belong to it — always
 * here, then one row per section ([settingsSections]), then About.
 */
@Composable
fun SettingsPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    fun set(f: (AppSettings) -> AppSettings) { scope.launch { b.settings.update(f) } }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp)) {
        item { PageHeader(nav, tx("设置")) }
        item {
            Group(tx("屏幕"))
            // capped: the tiles scale with the width, and on a tablet or a phone on its side they filled the screen
            Row(Modifier.widthIn(max = 420.dp).fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(ThemeId.A to tx("电子纸"), ThemeId.C to tx("灰阶液晶"), ThemeId.D to tx("段码屏")).forEach { (t, n) ->
                    val pal = paletteOf(t, false)
                    Column(Modifier.weight(1f).tap {
                        // capture the old screen first, then switch: ThemeShotLayer takes the old picture away
                        if (t != s.theme) scope.launch { ThemeSwitch.capture(s.theme); b.settings.update { it.switchTheme(t) } }
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        // each screen shown as itself: printed serif on paper, a pixel window on the LCD, segment digits
                        Box(Modifier.fillMaxWidth().aspectRatio(1.3f).border(if (s.theme == t) 2.dp else 1.dp, if (s.theme == t) p.fg else p.ln).background(pal.bg), contentAlignment = Alignment.Center) {
                            when (t) {
                                ThemeId.A -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    androidx.compose.foundation.text.BasicText("墨 Aa", style = ts(18.sp, FontWeight.Bold, InkFonts.serif).copy(color = pal.fg))
                                    Box(Modifier.padding(top = 3.dp).width(44.dp).height(1.dp).background(pal.fg)); Box(Modifier.padding(top = 2.dp).width(44.dp).height(1.dp).background(pal.fg))
                                }
                                ThemeId.C -> Column(Modifier.width(64.dp).border(1.5.dp, pal.fg)) {
                                    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(9.dp).background(pal.bg)) {
                                        var y = 2.dp.toPx(); while (y < size.height - 1.dp.toPx()) { drawRect(pal.fg, Offset(0f, y), Size(size.width, 1.dp.toPx())); y += 2.5.dp.toPx() }
                                    }
                                    Box(Modifier.fillMaxWidth().height(1.5.dp).background(pal.fg))
                                    Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                                        androidx.compose.foundation.text.BasicText("LCD", style = ts(10.sp, family = InkFonts.pixel).copy(color = pal.fg))
                                    }
                                }
                                ThemeId.D -> SegText("8:88", 22.dp, color = pal.fg, allOn = true)
                            }
                        }
                        Txt(n, 11.sp, weight = if (s.theme == t) FontWeight.SemiBold else FontWeight.Normal, modifier = Modifier.padding(top = 6.dp))
                        Txt(when (t) { ThemeId.A -> "E-INK"; ThemeId.C -> "GRAY LCD"; ThemeId.D -> "SEGMENT LCD" }, 8.sp, family = InkFonts.pixel, color = p.mu)
                    }
                }
            }
            if (s.theme != ThemeId.A) SettingRow(tx("背光"), tx("开启后屏幕整体提亮，适合在光线较暗的环境中使用。"), sw = s.backlight) { set { it.copy(backlight = !it.backlight) } }
            SettingRow(tx("封面材质"), tx("为封面叠加当前屏幕的底色与质感；关闭后显示原始图片。"), sw = s.coverTint) { set { it.copy(coverTint = !it.coverTint) } }
            val tsBase = when (s.theme) {
                ThemeId.A -> tx("模拟电子纸屏幕：灰白屏面、柔和墨色、16 级灰度与屏面微粒。封面是否转为灰度由“图片墨色”决定。")
                ThemeId.C -> tx("模拟灰阶液晶屏：8 级灰阶，可见液晶像素格。")
                ThemeId.D -> tx("模拟点阵屏：画面由圆形像素点组成，颜色级数有限。")
            }
            // (on an older Android by OpenGL: 完整视觉效果 or, for Android 8 and 9, 兼容渲染 in the debug page)
            val full = trueScreenFull || glEffects || (s.legacyScreen && legacyScreenAvailable)
            val tsSub = if (full) tsBase else tsBase + tx("（安卓 13 以下为简化效果）")
            SettingRow(tx("真实屏幕"), tsSub, sw = s.trueScreen) {
                PanelSwitch.start(s.theme, ink.instant) { b.settings.update { it.copy(trueScreen = !it.trueScreen) } }
            }
            if (s.theme == ThemeId.C) SettingRow(tx("彩色像素"), if (s.trueScreen) tx("液晶像素显示彩色，封面保留颜色；关闭后为黑白灰阶。") else tx("液晶像素显示彩色；开启“真实屏幕”后生效。"),
                sw = s.lcdColor) { set { it.copy(lcdColor = !it.lcdColor) } }
            if (s.theme == ThemeId.A) SettingRow(tx("图片墨色"), if (full) tx("封面同样呈现墨粉浓淡；开启真实屏幕时封面转为灰度。") else if (GlEffects.available) tx("需要在“效果设置”中开启“完整视觉效果”。") else tx("需要安卓 13 及以上版本。"),
                sw = s.inkOnImages && full, enabled = full) { set { it.copy(inkOnImages = !it.inkOnImages) } }

            Group(tx("更多设置"))
            settingsSections().forEach { (id, title, sub) ->
                val value = when (id) {
                    "eink" -> sectionValue(id, s)
                    else -> ""
                }
                SettingRow(title, sub, value = value) { nav.go(Route.SettingsSection(id)) }
            }
            Group(tx("关于"))
            SettingRow("Monaria", "Less color. Pure aria.", value = versionLine()) { nav.go(Route.About) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** The value a section row shows on the first level, where one says something at a glance. */
private fun sectionValue(id: String, s: AppSettings): String = when (id) {
    "eink" -> when (s.eink) { EinkMode.AUTO -> tx("自动"); EinkMode.ON -> tx("开"); EinkMode.OFF -> tx("关") }
    else -> ""
}

/**
 * A level from [min] to [max] in [step]s, under the setting it adjusts: − and + move it one step; the scale between
 * takes a tap or a drag anywhere along it. Ticks every quarter (the 100% one longer). The value under the finger shows
 * at once; each step is saved as it is reached, so the effect follows the drag.
 */
@Composable
internal fun LevelRow(label: String, v: Float, min: Float, max: Float, step: Float = .05f, onChange: (Float) -> Unit) {
    val ink = LocalInk.current
    val cur = rememberUpdatedState(v); val change = rememberUpdatedState(onChange)
    var held by remember { mutableStateOf<Float?>(null) }
    // the saved value has caught up with the one under the finger, or the finger has been still a moment (a quick
    // move away and back may never change the saved value at all)
    LaunchedEffect(held, v) {
        val h = held ?: return@LaunchedEffect
        if (kotlin.math.abs(h - v) >= 1e-4f) kotlinx.coroutines.delay(1500)
        held = null
    }
    fun now() = held ?: cur.value
    fun put(x: Float) {
        val q = (kotlin.math.round(x / step) * step).coerceIn(min, max)
        if (kotlin.math.abs(q - now()) > 1e-4f) { held = q; change.value(q) }
    }
    val shown = now()
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Txt(label, 13.sp, color = ink.palette.mu, modifier = Modifier.widthIn(min = 44.dp))
        Box(Modifier.size(32.dp).border(1.dp, ink.palette.fg).tap { put(now() - step) }, contentAlignment = Alignment.Center) { Txt("−", 15.sp) }
        androidx.compose.foundation.Canvas(Modifier.weight(1f).height(36.dp)
            // (the scale is drawn 5 dp in from either end: a tap on a tick is that tick's value)
            .pointerInput(min, max) { detectTapGestures { o -> val k = 5.dp.toPx(); put(min + ((o.x - k) / (size.width - 2 * k)).coerceIn(0f, 1f) * (max - min)) } }
            .pointerInput(min, max) { detectHorizontalDragGestures { ch, _ -> ch.consume(); val k = 5.dp.toPx(); put(min + ((ch.position.x - k) / (size.width - 2 * k)).coerceIn(0f, 1f) * (max - min)) } }) {
            val k = 5.dp.toPx(); val x0 = k; val x1 = size.width - k; val y = size.height / 2f
            fun at(f: Float) = x0 + (f - min) / (max - min) * (x1 - x0)
            drawLine(ink.palette.mu, Offset(x0, y), Offset(x1, y), 1.dp.toPx())
            var q = kotlin.math.ceil(min * 4 - 1e-3f) / 4f
            while (q <= max + 1e-4f) {
                val one = kotlin.math.abs(q - 1f) < 1e-4f
                val hh = (if (one) 7.dp else 4.dp).toPx()
                drawLine(if (one) ink.palette.fg else ink.palette.mu, Offset(at(q), y - hh), Offset(at(q), y + hh), 1.dp.toPx())
                q += .25f
            }
            val xv = at(shown)
            drawLine(ink.palette.fg, Offset(x0, y), Offset(xv, y), 3.dp.toPx())
            drawRect(ink.palette.bg, Offset(xv - 4.dp.toPx(), y - 8.dp.toPx()), Size(8.dp.toPx(), 16.dp.toPx()))
            drawRect(ink.palette.fg, Offset(xv - 4.dp.toPx(), y - 8.dp.toPx()), Size(8.dp.toPx(), 16.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5f.dp.toPx()))
        }
        Box(Modifier.size(32.dp).border(1.dp, ink.palette.fg).tap { put(now() + step) }, contentAlignment = Alignment.Center) { Txt("+", 15.sp) }
        Box(Modifier.width(44.dp), contentAlignment = Alignment.CenterEnd) { Txt("${(shown * 100).roundToInt()}%", 13.sp) }
    }
}

/** One section of the settings, opened from the first level. */
@Composable
fun SettingsSectionPage(nav: Nav, r: Route.SettingsSection) {
    val ink = LocalInk.current; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    fun set(f: (AppSettings) -> AppSettings) { scope.launch { b.settings.update(f) } }
    val ch = remember(Lang.en) { choices() }
    @Composable fun choiceRow(id: String, sub: String? = null) { val c = ch.getValue(id); SettingRow(c.title, sub, value = c.label(s)) { nav.go(Route.SettingsChoice(id)) } }
    var cache by remember { mutableStateOf<Long?>(null) }
    if (r.id == "general") LaunchedEffect(Unit) { cache = runCatching { b.settings.cacheSizeBytes() }.getOrNull() }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp)) {
        item { PageHeader(nav, settingsSectionTitle(r.id)) }
        item {
            when (r.id) {
                "personal" -> {
                    val sys = LocalSystemDpi.current
                    SettingRow(tx("显示大小"), tx("调整界面的 DPI：数值越小，一屏显示的内容越多，适合平板等大屏幕。"),
                        value = if (s.uiDpi <= 0) txf("跟随系统（%d）", sys) else "${s.uiDpi} dpi") { nav.go(Route.DisplaySize) }
                    choiceRow("fontScale")
                    choiceRow("iconStyle")
                    choiceRow("playlistOrder")
                    choiceRow("coverPress")
                    SettingRow(tx("首页栏目"), tx("选择首页显示的栏目及其顺序。"), value = txf("显示 %d 项", homeSections().second.size)) { nav.go(Route.HomeSections) }
                    SettingRow(tx("显示接下来播放"), tx("在平板和横屏的播放侧栏中，于播放控制下方列出接下来播放的歌曲。"), sw = s.showUpNext) { set { it.copy(showUpNext = !it.showUpNext) } }
                    val panels = panelKinds()
                    if (panels.isNotEmpty()) SettingRow(tx("播放侧栏宽度"), tx("调整平板和横屏时播放侧栏的宽度，也可以直接拖动侧栏的边缘。"),
                        value = panels.map { "${(s.panelScale(it) * 100).roundToInt()}%" }.distinct().joinToString(" · ")) { nav.go(Route.PanelWidth) }
                    Group(tx("趣味"))
                    // strength: shown under each effect while it is on (25%..200%, in 5% steps)
                    @Composable fun level(v: Float, f: (AppSettings, Float) -> AppSettings) = LevelRow(tx("强度"), v, .25f, 2f) { x -> set { f(it, x) } }
                    // drawn by a shader: Android 10 and up
                    val pulseOk = s.theme != ThemeId.D && shaderEffects
                    SettingRow(tx("墨韵律动"), when { s.theme == ThemeId.D -> tx("段码屏上不显示。"); !pulseOk -> (if (GlEffects.available) tx("需要在“效果设置”中开启“完整视觉效果”。") else tx("需要安卓 10 及以上版本。"))
                        else -> tx("屏幕四周的淡墨随音乐呼吸，鼓点时向里晕开一点；中间的内容保持干净。") },
                        sw = s.inkGlow && pulseOk, enabled = pulseOk) { set { it.copy(inkGlow = !it.inkGlow) } }
                    if (s.inkGlow && pulseOk) {
                        level(s.inkGlowLevel) { a, v -> a.copy(inkGlowLevel = v) }
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        SettingRow(tx("在其他应用上显示"), tx("离开应用后，墨韵律动以悬浮窗显示在其他应用和桌面上层；悬浮窗不响应触摸，不影响操作。需要悬浮窗权限，耗电略有增加。"),
                            sw = s.inkGlowOverlay) { val on = !s.inkGlowOverlay; requestDesktopLyricPermission(ctx, on); set { it.copy(inkGlowOverlay = on) } }
                    }
                    SettingRow(tx("墨迹随方位"), if (s.theme == ThemeId.A && s.inkMorph) tx("墨迹消散和出现时，墨粒顺着手机倾斜的方向立体地飘落：平放时旧墨化成墨粒沉入纸面，新墨的墨粒再从上方落下凝聚；侧着拿时旧墨往低处飘走，新墨从高处落进来；晃动手机时带着惯性。")
                        else tx("需要电子纸模式，并打开效果设置里的“墨迹消散”。"), sw = s.motionInk) { set { it.copy(motionInk = !it.motionInk) } }
                    if (s.motionInk) level(s.motionInkLevel) { a, v -> a.copy(motionInkLevel = v) }
                    SettingRow(tx("封面粒子"), if (s.theme == ThemeId.A) tx("播放时，封面四周像日冕一样升起细密的粒子，颜色取自封面边缘：贴着封面最密，向外很快变稀，升向眼前时变大变虚；转动或晃动手机会改变它们的去向。")
                        else tx("仅在电子纸模式下显示。"), sw = s.coverDust) { set { it.copy(coverDust = !it.coverDust) } }
                    if (s.coverDust) level(s.coverDustLevel) { a, v -> a.copy(coverDustLevel = v) }
                    if (s.theme == ThemeId.A) SettingRow(tx("无边框"), tx("封面直接印在纸上，不加边框；边缘随时间缓慢变化。"),
                        sw = s.coverDustBorderless) { set { it.copy(coverDustBorderless = !it.coverDustBorderless) } }
                    // 无边框的个性化：冲蚀下落有自己的边缘和切换，其余几项只对经典日冕
                    if (s.theme == ThemeId.A && s.coverDustBorderless) {
                        choiceRow("coverEdge")
                        if (!s.coverDustErosion) {
                            LevelRow(tx("柔边"), s.coverEdgeSoft, .5f, 2f) { x -> set { it.copy(coverEdgeSoft = x) } }
                            choiceRow("coverOutline")
                            // 柔边墨粒向外流动的快慢：0 时柔边静止，日冕照常
                            LevelRow(tx("活跃度"), s.coverEdgeFlow, 0f, 2f) { x -> set { it.copy(coverEdgeFlow = x) } }
                            choiceRow("coverGrain")
                            SettingRow(tx("随封面缩放"), tx("封面较小时（横屏、宽屏面板），墨粒和飘散范围同比缩小；关闭后与竖屏大封面保持一致。"),
                                sw = s.coverScaleSmall) { set { it.copy(coverScaleSmall = !it.coverScaleSmall) } }
                        }
                    }
                    // 封面切换（有边框和无边框都可用）；碎裂下落时可再选 3D 沙盘
                    if (s.theme == ThemeId.A && !(s.coverDustBorderless && s.coverDustErosion)) {
                        choiceRow("coverChange")
                        if (s.crumbleCovers(s.coverDustBorderless)) SettingRow(tx("3D 沙盘"),
                            tx("切换时旧封面化作细沙，按手机的倾斜方向带着透视落下：竖着拿时落向下方，平放时沉入纸面深处。"),
                            sw = s.coverSand3d) { set { it.copy(coverSand3d = !it.coverSand3d) } }
                    }
                }
                "effects" -> {
                    SettingRow(tx("图片显出动画"), tx("封面加载完成后，以当前屏幕的方式逐步显示。"), sw = s.imageReveal) { set { it.copy(imageReveal = !it.imageReveal) } }
                    if (s.theme == ThemeId.A) SettingRow(tx("墨迹消散"), tx("内容变化时，以墨迹晕开、再重新凝聚的方式过渡；关闭后使用淡入淡出。"), sw = s.inkMorph) { set { it.copy(inkMorph = !it.inkMorph) } }
                    // how far the grains scatter (0: they dissolve where they are)
                    if (s.theme == ThemeId.A && s.inkMorph) LevelRow(tx("扩散范围"), s.inkSpread, 0f, 2f) { x -> set { it.copy(inkSpread = x) } }
                    if (s.theme == ThemeId.A) SettingRow(tx("边缘溶解"), tx("滚动内容经过顶栏边缘时，以网点方式溶解；关闭后为直接裁切。"), sw = s.edgeDissolve) { set { it.copy(edgeDissolve = !it.edgeDissolve) } }
                    SettingRow(tx("动态模糊"), tx("快速滚动时附加轻微的运动模糊，使画面更连贯（安卓 12 及以上）。"), sw = s.motionBlur) { set { it.copy(motionBlur = !it.motionBlur) } }
                    SettingRow(tx("真仿真"), tx("按所选屏幕的刷新率与残影特性显示画面：电子纸约 8 帧/秒，灰阶液晶 24 帧/秒，段码屏 15 帧/秒。"), sw = s.deviceSim) { set { it.copy(deviceSim = !it.deviceSim) } }
                    SettingRow(tx("二值阴影"), tx("阴影与遮罩仅使用墨色和底色两种颜色绘制。"), sw = s.ditherEffects) { set { it.copy(ditherEffects = !it.ditherEffects) } }
                    if (s.theme == ThemeId.A) {
                        Group(tx("刷新"))
                        SettingRow(tx("局部刷新"), tx("仅刷新画面中发生变化的区域。"), sw = s.partialRefresh) { set { it.copy(partialRefresh = !it.partialRefresh) } }
                        choiceRow("transition")
                    }
                    Txt(tx("这些设置跟随屏幕风格，三种屏幕各自保存一份。"), 11.sp, color = ink.palette.mu, maxLines = 3, modifier = Modifier.padding(vertical = 12.dp))
                    if (GlEffects.available) {
                        Group(tx("兼容性"))
                        SettingRow(tx("完整视觉效果"), if (GlEffects.failed) tx("此设备的图形驱动未能运行这些效果，已改用简化效果；重新开启可再次尝试。")
                            else tx("以 OpenGL 呈现与安卓 13 及以上相同的屏幕、墨粒与过渡效果；关闭后使用简化效果，更省电。"), sw = s.fullEffects && glEffects) {
                            val on = !(s.fullEffects && glEffects)
                            GlEffects.turn(on, again = true)
                            set { it.copy(fullEffects = on) }
                        }
                    }
                }
                "eink" -> {
                    val info = LocalEinkInfo.current; val full = LocalFullRefresh.current
                    choiceRow("eink", if (info.detected) txf("检测到：%s", info.name) else tx("未检测到墨水屏设备"))
                    choiceRow("autoFull", tx("仅在墨水屏模式下生效。"))
                    SettingRow(tx("刷新闪烁"), tx("墨水屏模式下，内容变化前先进行一次反色刷新，以减少残影。"), sw = s.einkFlash) { set { it.copy(einkFlash = !it.einkFlash) } }
                    SettingRow(tx("立即全刷"), tx("立即执行一次全屏刷新，清除残影。")) { full.now() }
                }
                "playback" -> {
                    Group(tx("播放"))
                    choiceRow("stream")
                    SettingRow(tx("边听边存"), tx("将播放过的歌曲保存在本地缓存中，再次播放时无需重新下载。"), sw = s.cacheWhilePlaying) { set { it.copy(cacheWhilePlaying = !it.cacheWhilePlaying) } }
                    if (s.cacheWhilePlaying) choiceRow("cacheLimit", tx("超出上限时，优先删除最久未播放的缓存。"))
                    SettingRow(tx("播放界面屏幕常亮"), sw = s.keepScreenOn) {
                        set { it.copy(keepScreenOn = !it.keepScreenOn) }
                    }
                    ScreenVisibility(s.keepScreenOn) {
                        SettingRow(tx("暂停时保持常亮"), sw = s.keepScreenOnPaused) {
                            set { it.copy(keepScreenOnPaused = !it.keepScreenOnPaused) }
                        }
                    }
                    SettingRow(tx("音频设备断开时暂停"), sw = s.pauseOnUnplug) { set { it.copy(pauseOnUnplug = !it.pauseOnUnplug) } }
                    SettingRow(tx("与其他应用同时播放"), sw = s.playWithOthers) { set { it.copy(playWithOthers = !it.playWithOthers) } }
                    choiceRow("gain")
                    SettingRow(tx("扬声器与蓝牙播放优化"), sw = s.speakerRate) { set { it.copy(speakerRate = !it.speakerRate) } }
                    UsbRows(s.usbExclusive) { set { it.copy(usbExclusive = !it.usbExclusive) } }
                    SettingRow(tx("常驻通知"), tx("暂停后通知栏的播放控制仍然保留，不会被划掉。"), sw = s.persistentNotification) { set { it.copy(persistentNotification = !it.persistentNotification) } }
                    LocalSleepCountdownPreference.current?.let { preference ->
                        val enabled by preference.enabled.collectAsStateWithLifecycle(false)
                        SettingRow(tx("全局显示定时关闭"), tx("在各页面的状态区显示剩余时间或睡眠状态。"), sw = enabled) {
                            scope.launch { preference.toggle() }
                        }
                    }
                    SettingRow(tx("定时关闭：播完整首再停"), tx("定时或睡眠到点后，等当前这首播完再停止；关闭则立即暂停。睡眠在播放页的定时里选择。"), sw = s.sleepWaitSong) { set { it.copy(sleepWaitSong = !it.sleepWaitSong) } }
                    Group(tx("下载"))
                    DownloadSettingRows(nav)
                }
                "lyrics" -> {
                    SettingRow(tx("逐字歌词"), tx("歌曲提供逐字时间轴时逐字显示；否则突出显示当前行。"), sw = s.wordByWordLyrics) { set { it.copy(wordByWordLyrics = !it.wordByWordLyrics) } }
                    SettingRow(tx("显示翻译"), tx("歌曲提供翻译时，在原文下方显示译文。"), sw = s.showTranslation) { set { it.copy(showTranslation = !it.showTranslation) } }
                    SettingRow(tx("通知栏歌词"), tx("在通知栏和锁屏的播放控件中显示当前一句歌词。"), sw = s.lockscreenLyrics) { set { it.copy(lockscreenLyrics = !it.lockscreenLyrics) } }
                    val ctxL = androidx.compose.ui.platform.LocalContext.current
                    SettingRow(tx("桌面歌词"), tx("在其他应用上方以悬浮窗显示当前歌词，需要授予悬浮窗权限。"), sw = s.desktopLyrics) {
                        requestDesktopLyricPermission(ctxL, enabling = !s.desktopLyrics)
                        set { it.copy(desktopLyrics = !it.desktopLyrics) }
                    }
                    SettingRow(tx("桌面歌词样式"), tx("边框、底色、透明度、字号与宽度。")) { nav.go(Route.DesktopLyricSettings) }
                }
                "record" -> {
                    SettingRow(tx("记录听歌时长"), sw = s.listeningRecord) { set { it.copy(listeningRecord = !it.listeningRecord) } }
                    RecordRows()
                    SureRow(tx("清空听歌记录"), tx("确认清空")) { b.record.clear() }
                }
                "sources" -> SourcesSection(nav)
                "general" -> {
                    choiceRow("language")
                    SettingRow(tx("清除播放缓存"), cache?.let { txf("已使用 %.1f MB", it / 1048576.0) }) { scope.launch { runCatching { b.settings.clearCache() }; cache = runCatching { b.settings.cacheSizeBytes() }.getOrNull() } }
                    BackupRows()
                    SettingRow(tx("调试信息"), tx("音源日志、崩溃日志、设备与屏幕信息。")) { nav.go(Route.Debug) }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** The system's own DPI (before 显示大小), provided by the shell. */
val LocalSystemDpi = staticCompositionLocalOf { 160 }

/** The DPI values 显示大小 offers around [sys]: steps of 10 from 60 % to 160 % of it. */
internal fun dpiRange(sys: Int): IntRange = (((sys * .6f) / 10).roundToInt() * 10).coerceAtLeast(120)..(((sys * 1.6f) / 10).roundToInt() * 10)

/**
 * 显示大小: the app's own DPI. The value is picked first, with a sample row drawn at it, and applied with a key —
 * changing the whole layout under the finger at every step would move the very keys being pressed.
 */
@Composable
fun DisplaySizePage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    val sys = LocalSystemDpi.current
    val range = dpiRange(sys)
    val current = if (s.uiDpi <= 0) sys else s.uiDpi
    var pick by remember(current) { mutableIntStateOf(current) }
    fun step(d: Int) { pick = ((pick / 10 + d) * 10).coerceIn(range.first, range.last) }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp), refreshable = false) {
        item { PageHeader(nav, tx("显示大小")) }
        item {
            Column {
                Txt(txf("系统 DPI 为 %d。数值越小，文字和按键越小，一屏显示的内容越多；数值越大，看得越清楚、点得越准。平板等大屏幕可以调小一些。", sys), 12.sp, color = p.mu, maxLines = 5, modifier = Modifier.padding(vertical = 10.dp))
                // a sample of the app at the picked DPI: a song row and a key, as they will look
                val dens = androidx.compose.ui.platform.LocalDensity.current
                Box(Modifier.fillMaxWidth().heightIn(min = 120.dp).border(1.dp, p.ln).padding(12.dp)) {
                    CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(pick / 160f, dens.fontScale)) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Txt(tx("预览"), 11.sp, color = p.mu)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(Modifier.size(44.dp).border(1.dp, p.fg).background(p.fa))
                                Column(Modifier.weight(1f)) { Txt(tx("风吹过的街道"), 15.sp, weight = FontWeight.SemiBold, maxLines = 1); Txt(tx("歌手 · 专辑"), 12.sp, color = p.mu, maxLines = 1) }
                                Icon(Ic.play, size = 20.dp)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(tx("播放全部"), tx("收藏")).forEach { Box(Modifier.border(1.dp, p.fg).padding(horizontal = 12.dp, vertical = 6.dp)) { Txt(it, 12.sp, maxLines = 1) } }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(44.dp).border(1.dp, p.fg).tap { step(-1) }, contentAlignment = Alignment.Center) { Txt("−", 18.sp) }
                    Refresh(pick, Modifier.weight(1f)) { v ->
                        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                            Txt("$v dpi", 20.sp, weight = FontWeight.SemiBold, family = ink.headFont)
                            Txt(if (v == sys) tx("与系统相同") else txf("系统的 %d%%", (v * 100f / sys).roundToInt()), 11.sp, color = p.mu)
                        }
                    }
                    Box(Modifier.size(44.dp).border(1.dp, p.fg).tap { step(1) }, contentAlignment = Alignment.Center) { Txt("+", 18.sp) }
                }
                // quick picks: a few sizes around the system's
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(.8f to tx("紧凑"), .9f to tx("较小"), 1f to tx("系统"), 1.15f to tx("较大")).forEach { (k, n) ->
                        val v = (((sys * k) / 10).roundToInt() * 10).coerceIn(range.first, range.last).let { if (k == 1f) sys else it }
                        val on = pick == v
                        Box(Modifier.weight(1f).height(36.dp).border(if (on) 2.dp else 1.dp, if (on) p.fg else p.ln).tap { pick = v }, contentAlignment = Alignment.Center) {
                            Txt(n, 12.sp, weight = if (on) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1)
                        }
                    }
                }
                val fill = !ink.isD
                Box(Modifier.padding(top = 18.dp).fillMaxWidth().height(46.dp).background(if (fill && pick != current) p.fg else Color.Transparent)
                    .border(1.5.dp, if (pick != current) (if (ink.isD) ink.accent else p.fg) else p.ln)
                    .tap { if (pick != current) scope.launch { b.settings.update { it.copy(uiDpi = if (pick == sys) 0 else pick) } } }, contentAlignment = Alignment.Center) {
                    Txt(if (pick != current) tx("应用") else tx("已应用"), 14.sp, weight = FontWeight.SemiBold,
                        color = if (pick == current) p.mu else if (fill) p.bg else ink.accent)
                }
                if (s.uiDpi > 0) SettingRow(tx("恢复跟随系统"), txf("回到系统的 %d dpi。", sys)) { scope.launch { b.settings.update { it.copy(uiDpi = 0) } } }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}

/** Second-level menu: every value of one setting, the current one checked. */
@Composable
fun SettingsChoicePage(nav: Nav, r: Route.SettingsChoice) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    val scripts by b.sources.scripts.collectAsStateWithLifecycle()
    val active by b.sources.activeId.collectAsStateWithLifecycle()
    val lx = r.id == "defaultLx"
    @Suppress("UNCHECKED_CAST") val c = remember(r.id, Lang.en, scripts) {
        if (lx) Choice<Any?>(tx("默认洛雪播放源"), listOf(Triple(null, tx("未选择"), null)) +
            scripts.filter { it.type == SourceType.LX && it.available && it.platforms.isNotEmpty() }
                .map { Triple(it.id,it.name,null) }, { null }, { previous, _ -> previous })
        else choices(scripts)[r.id] as Choice<Any?>
    }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp)) {
        item { PageHeader(nav, c.title) }
        c.options.forEach { (v, label, sub) ->
            item {
                val on = (if (lx) active else c.get(s)) == v
                Refresh(on) { sel ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).rule(p.fa, dotted = ink.isC).tap {
                        scope.launch {
                            if (lx) b.sources.setActive(v as String?) else b.settings.update { c.set(it, v) }
                        }
                    },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(18.dp).border(1.5.dp, p.fg).padding(3.dp)) { if (sel) Box(Modifier.fillMaxSize().background(p.fg)) }
                        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                            Txt(label, 14.sp, weight = if (sel) FontWeight.SemiBold else FontWeight.Normal)
                            sub?.let { Txt(it, 11.sp, color = p.mu, maxLines = 3) }
                        }
                    }
                }
            }
        }
        if (lx) {
            val remaining = scripts.orderedLx(s.lxOrder,active).filterNot { it.id == active }
            if (remaining.size > 1) {
                item { Group(tx("音源优先级")) }
                items(remaining.size) { index ->
                    Refresh(remaining[index]) { script ->
                        PriorityRow(script.name,index,remaining.size,null) { step ->
                            val order = remaining.map { it.id }.toMutableList()
                            order.add(index+step,order.removeAt(index))
                            scope.launch { b.settings.update { it.copy(lxOrder = order) } }
                        }
                    }
                }
            }
        }
    }
}


@Composable
internal fun LyricSourcesPage(nav: Nav) {
    val ink = LocalInk.current
    val b = LocalBackend.current
    val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    fun change(block: (AppSettings) -> AppSettings) { scope.launch { b.settings.update(block) } }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad),
        refreshable = false) {
        item { PageHeader(nav, tx("歌词来源顺序")) }
        items(s.lyricOrder.size) { i ->
            Refresh(s.lyricOrder[i]) { source ->
                val label = when (source) {
                    LyricSource.PLATFORM -> tx("本地歌词")
                    LyricSource.PLUGIN -> tx("曲库插件")
                    LyricSource.LX -> tx("洛雪音源")
                    LyricSource.LRCLIB -> "LRCLIB"
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        SettingRow(label, sw = source !in s.disabledLyricSources) {
                            change {
                                val disabled = it.disabledLyricSources
                                it.copy(disabledLyricSources = if (source in disabled) disabled - source else disabled + source)
                            }
                        }
                    }
                    for (step in listOf(-1,1)) {
                        val enabled = i + step in s.lyricOrder.indices
                        Box(Modifier.size(40.dp,48.dp).tap {
                            if (enabled) change { settings ->
                                val order = settings.lyricOrder.toMutableList()
                                val from = order.indexOf(source)
                                if (from >= 0 && from + step in order.indices) order.add(from + step, order.removeAt(from))
                                settings.copy(lyricOrder = order)
                            }
                        }, contentAlignment = Alignment.Center) {
                            Icon(Ic.chevD, size = 16.dp, color = if (enabled) ink.palette.fg else ink.palette.mu2,
                                modifier = Modifier.graphicsLayer { rotationZ = if (step < 0) 180f else 0f })
                        }
                    }
                }
            }
        }
    }
}

/** The installed version name, e.g. "0.1.0". */
@Composable
fun appVersion(): String {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    return remember { runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "" }
}

/** About Monaria: the mark, the name and slogan, then what it is made of. */
@Composable
fun AboutPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp)) {
        item { PageHeader(nav, tx("关于")) }
        item {
            Column(Modifier.fillMaxWidth().padding(top = 28.dp, bottom = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                AppMark(Modifier.size(96.dp))
                Spacer(Modifier.height(18.dp))
                Txt("Monaria", 30.sp, weight = FontWeight.Bold, family = ink.headFont)
                Txt("Less color. Pure aria.", 13.sp, color = p.mu, family = if (ink.isA) InkFonts.serif else InkFonts.sans, modifier = Modifier.padding(top = 6.dp))
                Txt(tx("版本") + " " + appVersion(), 11.sp, color = p.mu2, modifier = Modifier.padding(top = 10.dp))
            }
        }
        item { SettingRow(tx("更新日志"), CHANGELOG.first().let { "${it.version} · ${it.date}" }) { nav.go(Route.Changelog) } }
        item { UpdateRows() }
        item {
            Group(tx("显示模式"))
            Txt(tx("Monaria 提供电子纸、灰阶液晶与段码点阵三种显示模式。三者共用同一套界面结构，并分别模拟对应屏幕的灰阶、像素与刷新特性。"), 13.sp, maxLines = 8, modifier = Modifier.padding(vertical = 8.dp))
            Group(tx("内容与数据"))
            Txt(tx("应用不内置任何曲库或音源，也不需要登录。在线内容由用户自行导入的插件与音源提供；歌单、喜欢的音乐和播放记录仅保存在本设备。"), 13.sp, maxLines = 6, modifier = Modifier.padding(vertical = 8.dp))
            Group(tx("开源字体"))
            listOf("Noto Serif SC · Noto Serif · Noto Emoji · Noto Symbols" to "SIL OFL 1.1", "Fusion Pixel Font（Ark Pixel · Cubic 11 · Galmuri）" to "SIL OFL 1.1",
                "Nanum Myeongjo" to "SIL OFL 1.1", "Silkscreen · VT323" to "SIL OFL 1.1").forEach { (n, l) ->
                Row(Modifier.fillMaxWidth().rule(p.fa, dotted = ink.isC).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(n, 12.sp, maxLines = 2, modifier = Modifier.weight(1f).padding(end = 12.dp)); Txt(l, 10.sp, color = p.mu)
                }
            }
            Group(tx("声明"))
            Txt(tx("自定义音源由第三方编写，请仅导入可信的脚本，并遵守版权与当地法律。音乐作品版权归各权利人所有。"), 12.sp, color = p.mu, maxLines = 5, modifier = Modifier.padding(vertical = 8.dp))
            Spacer(Modifier.height(28.dp))
        }
    }
}


/** 调试信息: the device and screen, the app, the sources' logs. */
@Composable
fun DebugPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val conf = androidx.compose.ui.platform.LocalConfiguration.current
    val eink = LocalEinkInfo.current
    var cache by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(Unit) { cache = runCatching { b.settings.cacheSizeBytes() }.getOrNull() }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp), refreshable = false) {
        item { PageHeader(nav, tx("调试信息")) }
        item {
            @Composable fun row(k: String, v: String) = Row(Modifier.fillMaxWidth().rule(p.fa, dotted = ink.isC).padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(k, 12.5.sp, color = p.mu, modifier = Modifier.width(96.dp)); Txt(v, 12.5.sp, maxLines = 2, modifier = Modifier.weight(1f))
            }
            Group(tx("设备与屏幕"))
            row(tx("系统版本"), "Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
            row(tx("设备型号"), "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            row(tx("屏幕"), "${conf.screenWidthDp} × ${conf.screenHeightDp} dp · ${conf.densityDpi} dpi")
            row(tx("窗口类型"), when (LocalWindow.current) { WindowKind.Phone -> tx("手机"); WindowKind.Landscape -> tx("横屏"); WindowKind.Tablet -> tx("平板") })
            row(tx("墨水屏"), if (eink.detected) eink.name ?: tx("已检测到") else tx("未检测到"))
            row(tx("真实屏幕"), if (trueScreenFull) tx("完整效果") else if (glEffects || s.legacyScreen && legacyScreenAvailable) tx("完整效果（OpenGL）") else tx("简化效果"))
            if (!trueScreenFull && !glEffects) SettingRow(tx("兼容渲染（实验）"), if (legacyScreenAvailable) tx("安卓 13 以下没有运行时着色器。开启后，真实屏幕与电子纸纹理改由 OpenGL 渲染，效果与安卓 13 及以上相同；耗电略高，个别设备可能出现显示异常，届时请关闭。")
                else tx("需要安卓 8.0 及以上版本。"), sw = s.legacyScreen && legacyScreenAvailable, enabled = legacyScreenAvailable) {
                scope.launch { b.settings.update { it.copy(legacyScreen = !it.legacyScreen) } }
            }
            Group(tx("应用"))
            row(tx("版本"), appVersion())
            row(tx("播放缓存"), cache?.let { txf("%.1f MB", it / 1048576.0) } ?: "—")
            val channel by b.lyrics.lyricChannel.collectAsStateWithLifecycle(initialValue = null)
            Refresh(channel) { source ->
                if (source != null) row(tx("歌词来源"),when (source) {
                    "MUSICFREE" -> "MusicFree"
                    "LOCAL" -> tx("本地音乐")
                    LYRIC_FILE -> tx("从文件导入")
                    else -> source
                })
            }
            val crashes by CrashLog.records.collectAsStateWithLifecycle()
            SettingRow(tx("崩溃日志"), value = if (crashes.isEmpty()) tx("暂无") else txf("%d 条", crashes.size)) { nav.go(Route.CrashLogs) }
            val scripts by b.sources.scripts.collectAsStateWithLifecycle()
            Group(tx("音源日志"))
            Refresh(scripts.map { Triple(it.id,it.name,it.status) }) { list ->
                Column {
                    if (list.isEmpty()) Txt(tx("还没有导入音源"),12.sp,color = p.mu,modifier = Modifier.padding(vertical = 8.dp))
                    list.forEach { (id,name,status) ->
                        SettingRow(name,value = when (status) {
                            LxStatus.Loading -> tx("正在加载…")
                            LxStatus.Ready -> tx("就绪")
                            is LxStatus.Failed -> tx("加载失败")
                        }) { nav.go(Route.SourceLog(id)) }
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

/** The home sections the catalog in use can fill, and of those the ones shown, in order. */
@Composable
private fun homeSections(): Pair<List<String>, List<String>> {
    val s by LocalBackend.current.settings.settings.collectAsStateWithLifecycle()
    val available = features()
    val charts = readSources(charts = true)
    val supported = ALL_HOME_SECTIONS.filter { when (it) {
        "discover" -> false
        "playlists" -> Feature.RECOMMENDED_PLAYLISTS in available
        "toplists" -> charts.isNotEmpty()
        "newsongs" -> Feature.NEW_SONGS in available
        "radar" -> Feature.RADAR in available
        "basedon" -> Feature.BASED_ON in available
        else -> true
    } }
    return supported to s.homeOrder().filter { it in supported }
}

/** 首页栏目: which sections the home page shows, and in what order. */
@Composable
fun HomeSectionsPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    val (supported, shown) = homeSections()
    fun label(id: String) = when (id) { "tiles" -> tx("快捷入口"); "playlists" -> tx("推荐歌单"); "radar" -> tx("雷达歌单"); "basedon" -> tx("根据歌曲推荐"); "newsongs" -> tx("新歌速递"); "toplists" -> tx("排行榜"); "recent" -> tx("最近播放"); else -> id }
    fun save(list: List<String>) {
        scope.launch {
            b.settings.update { it.copy(localHomeSections = it.localHomeSections + (s.catalogKey to list)) }
        }
    }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp), refreshable = false) {
        item { PageHeader(nav, tx("首页栏目")) }
        item { Txt(tx("勾选要在首页显示的栏目，使用右侧箭头调整顺序。"), 12.sp, color = p.mu, maxLines = 3, modifier = Modifier.padding(vertical = 10.dp)) }
        val all = shown + supported.filter { it !in shown }
        items(all.size) { i ->
            val id = all[i]; val on = id in shown; val at = shown.indexOf(id)
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).rule(p.fa, dotted = ink.isC).tap { save(if (on) shown - id else shown + id) },
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Refresh(on) { o -> Box(Modifier.size(16.dp).border(1.5.dp, p.fg).padding(3.dp)) { if (o) Box(Modifier.fillMaxSize().background(p.fg)) } }
                Txt(label(id), 14.sp, color = if (on) p.fg else p.mu, modifier = Modifier.weight(1f))
                if (on) {
                    Box(Modifier.size(36.dp).tap { if (at > 0) save(shown.toMutableList().apply { add(at - 1, removeAt(at)) }) }, contentAlignment = Alignment.Center) { Icon(Ic.chevD, size = 16.dp, color = if (at > 0) p.fg else p.mu2, modifier = Modifier.graphicsLayer { rotationZ = 180f }) }
                    Box(Modifier.size(36.dp).tap { if (at < shown.size - 1) save(shown.toMutableList().apply { add(at + 1, removeAt(at)) }) }, contentAlignment = Alignment.Center) { Icon(Ic.chevD, size = 16.dp, color = if (at < shown.size - 1) p.fg else p.mu2) }
                }
            }
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/** 桌面歌词样式: frame, background, opacity, size, width and colours, with the strip shown live at the top. */
@Composable
fun DesktopLyricSettingsPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette; val b = LocalBackend.current; val scope = rememberCoroutineScope()
    val s by b.settings.settings.collectAsStateWithLifecycle()
    val st = s.desktopLyricStyle
    fun set(f: (DesktopLyricStyle) -> DesktopLyricStyle) { scope.launch { b.settings.update { it.copy(desktopLyricStyle = f(it.desktopLyricStyle)) } } }
    @Composable fun stepper(title: String, value: String, minus: () -> Unit, plus: () -> Unit) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).rule(p.fa, dotted = ink.isC), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Txt(title, 14.sp, modifier = Modifier.weight(1f))
            Box(Modifier.size(34.dp).border(1.dp, p.fg).tap(minus), contentAlignment = Alignment.Center) { Txt("−", 16.sp) }
            Refresh(value, Modifier.width(56.dp)) { v -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Txt(v, 13.sp) } }
            Box(Modifier.size(34.dp).border(1.dp, p.fg).tap(plus), contentAlignment = Alignment.Center) { Txt("+", 16.sp) }
        }
    }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp), refreshable = false) {
        item { PageHeader(nav, tx("桌面歌词样式")) }
        // the strip as it will look, over a stand-in for a busy wallpaper
        item {
            Box(Modifier.fillMaxWidth().padding(vertical = 10.dp).height(110.dp).background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(Color(0xFF5B7B8C), Color(0xFFC9A46A), Color(0xFF3C4A3E)))),
                contentAlignment = Alignment.Center) { DesktopLyricStrip(tx("风吹过的街道 还记得你的名字"), st, onClose = null, translation = "The streets the wind blew through still remember your name") }
        }
        item {
            Column {
                SettingRow(tx("边框"), sw = st.frame) { set { it.copy(frame = !it.frame) } }
                SettingRow(tx("底色"), tx("关闭后只显示文字，文字带一圈描边。"), sw = st.background) { set { it.copy(background = !it.background) } }
                SettingRow(tx("跟随显示模式配色"), tx("关闭后为深色底、浅色字，适合任意壁纸。"), sw = st.followTheme) { set { it.copy(followTheme = !it.followTheme) } }
                SettingRow(tx("显示翻译"), tx("歌词有翻译时，在下面一行显示。"), sw = st.translation) { set { it.copy(translation = !it.translation) } }
                SettingRow(tx("宽度自适应"), tx("宽度随歌词长短变化，长句换行；关闭后宽度固定，长句滚动。"), sw = st.autoWidth) { set { it.copy(autoWidth = !it.autoWidth) } }
                stepper(tx("不透明度"), "${(st.opacity * 100).roundToInt()}%", { set { it.copy(opacity = ((it.opacity * 10).roundToInt() - 1).coerceAtLeast(2) / 10f) } },
                    { set { it.copy(opacity = ((it.opacity * 10).roundToInt() + 1).coerceAtMost(10) / 10f) } })
                stepper(tx("字号"), "${(st.scale * 100).roundToInt()}%", { set { it.stepSize(-1) } },
                    { set { it.stepSize(1) } })
                SettingRow(tx("锁定位置"), sw = s.desktopLyricsLocked) { scope.launch { b.settings.update { it.copy(desktopLyricsLocked = !it.desktopLyricsLocked) } } }
                SettingRow(tx("恢复默认样式")) { set { DesktopLyricStyle() } }
                Spacer(Modifier.height(24.dp))
            }
        }
    }
}
