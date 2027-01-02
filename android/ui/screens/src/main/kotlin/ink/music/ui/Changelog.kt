package ink.music.ui

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ink.music.ui.theme.InkFonts
import ink.music.ui.theme.LocalInk

/** One release: version, date, and what changed (Chinese and English side by side, picked by the app language). */
class Release(val version: String, val date: String, val zh: List<String>, val en: List<String>)

/** Every release, newest first. Add an entry (and bump versionCode / versionName in app/build.gradle.kts) each update. */
val CHANGELOG = listOf(
    Release("0.31.0", "2027-01-02", listOf(
        "新增歌曲多选：在歌单、搜索结果、最近播放与我的下载等列表中勾选多首歌曲，可一并加到歌单、设为下一首播放、下载或移除；长按可连续选择。",
        "新增音量均衡：自动调整不同歌曲的响度，使音量保持一致，适用于所有来源的歌曲，默认关闭，可在「设置 › 播放与下载」中开启。",
        "提升音频处理精度：解码、采样率转换与变速全程采用 32 位浮点，24 位歌曲不再降为 16 位（需 Android 10 及以上）。",
        "扬声器播放优化现同时适用于蓝牙设备，更名为「扬声器与蓝牙播放优化」。",
        "新增按歌词搜索：在搜索页的「歌词」标签中输入歌词，即可查找已缓存、已选定歌词的歌曲以及本地歌曲，无需网络。",
        "新增歌词时间偏移：在歌曲菜单中将正在播放的歌词提前或延后，每首歌曲分别保存。",
        "新增切换歌词：可从已启用的歌词来源中搜索并选定歌词，也可从文件导入。",
        "新增自定义封面：可在歌曲与歌单的菜单中选择图片作为封面，并可随时恢复原封面。",
        "完善 MusicFree 插件支持：补全插件的运行环境，修复部分插件因提示「unsupported module」而无法使用的问题；支持用户变量、逐字歌词，以及通过订阅链接批量导入。",
        "修复断网时已记住的播放版本被清除、歌曲被连续跳过的问题；因无网络而停止播放时，将显示提示。",
        "修复播放过程中清空缓存后，当前歌曲无法继续播放的问题。",
        "修复没有封面的歌曲在部分界面显示空白或占位图难以辨认，以及没有封面的歌单显示日期数字的问题。",
        "通知栏歌词在暂停时不再持续刷新。",
        "修复 Android 8 设备以及使用遥控器或实体键盘时，搜索后输入法再次弹出的问题。",
        "修正英文界面中部分标签的译文。",
    ), listOf(
        "Added Select: tick several songs in playlists, search results, Recently played, Downloads and other lists, then add them to a playlist, play them next, download them or remove them together. Press and hold to tick a range.",
        "Added Volume levelling: the loudness of different songs is adjusted automatically so that the volume stays even, for songs from every source. Off by default; turn it on under Settings › Playback & downloads.",
        "Higher precision in audio processing: decoding, sample rate conversion and speed changes now use 32-bit floating point throughout, and 24-bit songs are no longer reduced to 16 bits (Android 10 and later).",
        "Enhanced speaker playback now covers Bluetooth devices as well and is called Enhanced speaker and Bluetooth playback.",
        "Added search by lyrics: enter a line under the Lyrics tab of the Search page to find songs whose lyrics are cached or were chosen by you, and songs on this device. No network needed.",
        "Added Lyric timing: move the lyrics of the playing song earlier or later from the song menu. Each song is remembered separately.",
        "Added Change lyrics: search the lyric sources that are turned on and choose which lyrics to use, or import them from a file.",
        "Added custom covers: choose a picture as the cover from the menu of a song or playlist, and restore the original cover at any time.",
        "Better support for MusicFree plugins: the environment they run in is now complete, which fixes plugins that failed with “unsupported module”. User variables, word-by-word lyrics and importing several plugins at once from a subscription link are supported.",
        "Fixed remembered versions being cleared and songs being skipped one after another without a network. A message now appears when playback stops for want of a network.",
        "Fixed the current song being unable to continue after the cache was cleared during playback.",
        "Fixed songs without a cover appearing blank, or with a placeholder that was hard to see, in some places, and playlists without a cover showing the day of the month.",
        "Lyrics in the notification no longer keep refreshing while playback is paused.",
        "Fixed the keyboard coming back after a search on Android 8, and when a remote control or a physical keyboard is used.",
        "Corrected some labels in the English interface.",
    )),
    Release("0.30.1", "2026-12-31", listOf(
        "修复 Android 10 至 12 设备开启「完整视觉效果」后画面冻结的问题。",
        "优化 Android 10 至 12 设备上视觉效果播放时的性能，减少卡顿，画面保持不变。",
        "修复 Android 10 至 12 设备上封面在无边框效果显示前短暂变为灰色，以及视觉效果偶尔不再显示的问题。",
        "「我的」页面的「下载」更名为「我的下载」；英文界面中较长的入口名称改为两行显示。",
    ), listOf(
        "Fixed the screen freezing on Android 10 to 12 with Full visual effects turned on.",
        "Visual effects run more efficiently while they play on Android 10 to 12, with less stuttering and the same look.",
        "Fixed covers briefly turning gray before the borderless effect appears, and visual effects at times no longer appearing, on Android 10 to 12.",
        "The Downloads entry on the Library page has a new name in Chinese. Longer entry names in English now take two lines.",
    )),
    Release("0.30.0", "2026-12-31", listOf(
        "新增听歌时长：在本机记录每次播放，可按周、月、年查看。电子纸以打孔纸卷、灰阶液晶以音序器、段码屏以电平表呈现，点按播放键可将其奏成旋律。",
        "听歌时长列出听得最多的歌曲与歌手，不同来源的同一首歌合并统计，并可存成歌单。电子纸可打印听歌小票，灰阶液晶与段码屏可生成听歌报告，均可保存或分享。",
        "听歌记录仅保存在本机，可在「设置 › 听歌记录」中关闭、导出、恢复或清空；单首歌曲的记录可在听歌时长页的歌曲菜单中删除。",
        "新增支持 Android TV：可从电视桌面启动，并以遥控器操作。",
        "新增 USB 独占输出：连接 USB 解码器后，由应用按歌曲的采样率直接输出，不经过系统混音，默认关闭。",
        "新增扬声器播放优化：由应用以更高精度转换歌曲的采样率，默认开启。",
        "音频设备断开时暂停现适用于蓝牙、USB 与 HDMI 等设备，不再仅限于耳机。",
        "新增「与其他应用同时播放」设置，默认关闭。",
        "桌面歌词可锁定位置；长按封面的操作可设为查看封面、保存图片或关闭。",
        "歌单与本地音乐的排序改为图标按钮。",
        "前奏与间奏的提示点改为在下一句开始前三秒依次亮起；上一句结束后稍作停留，再进入间奏。",
        "「完整视觉效果」改为默认关闭，升级后如需使用，请在「效果设置 › 兼容性」中重新开启；同时优化其在 Android 10 至 12 设备上的性能。",
        "歌曲文件部分损坏时，将跳过损坏处继续播放。",
        "修复真实屏幕下文字与标题栏模糊、三键导航遮挡抽屉底部按键、Android 8 至 10 上状态栏偶尔重叠，以及本地歌曲显示无效的音质切换入口的问题。",
    ), listOf(
        "Added Listening time: every play is recorded on this device and can be viewed by week, month and year, drawn as a punched paper roll on E-ink, a step sequencer on Gray LCD and level meters on Segment LCD. Tap the play button to hear it as a melody.",
        "Listening time lists the songs and artists heard most, counts the same song from different sources as one, and can save them as a playlist. E-ink prints a listening receipt, Gray LCD and Segment LCD show a report; each can be saved or shared.",
        "The listening record stays on this device. It can be turned off, exported, restored or cleared under Settings › Listening record, and the record of a single song can be deleted from the song menu on the Listening time page.",
        "Added support for Android TV: the app can be opened from the TV home screen and used with a remote control.",
        "Added Exclusive USB output: with a USB DAC connected, the app sends songs to it at their own sample rate, bypassing the system mixer. Off by default.",
        "Added Enhanced speaker playback: the app converts the sample rate of songs with higher precision. On by default.",
        "Pause when an audio device disconnects now covers Bluetooth, USB, HDMI and other devices, not only headphones.",
        "Added a Play alongside other apps setting, off by default.",
        "Desktop lyrics can be locked in place. Pressing and holding the artwork can be set to view it, save it, or do nothing.",
        "Sorting in playlists and local music now has an icon button.",
        "The dots shown during intros and interludes now light up one by one over the last three seconds before the next line, and an interlude begins a moment after the previous line ends.",
        "Full visual effects is now off by default. To keep using it after this update, turn it on again under Effects › Compatibility. It also runs more efficiently on Android 10 to 12.",
        "When part of a song file is damaged, playback now skips the damaged part and continues.",
        "Fixed blurred text and title bars in True screen, the three-button navigation bar covering buttons at the bottom of sheets, overlapping status bars at times on Android 8 to 10, and a quality switch without effect on local songs.",
    )),
    Release("0.29.0", "2026-12-27", listOf(
        "Android 10 至 12 的设备现可呈现与 Android 13 及以上版本相同的视觉效果，包括墨迹过渡、歌词虚化、动画过渡、墨韵律动、封面粒子、无边框封面、封面切换（含 3D 沙盘）与真实屏幕，默认开启，可在「效果设置 › 兼容性 › 完整视觉效果」中关闭；图形驱动无法运行时，将自动改用简化效果。",
        "平板与横屏模式下的播放侧栏宽度可调整：拖动侧栏边缘，或在「个性设置 › 播放侧栏宽度」中预览并调整。平板与横屏分别保存。",
        "播放页显示封面时，当前歌词支持逐字显示，播放侧栏与段码屏的播放面板同样适用。",
        "修复 Android 12 及更低版本的设备开启兼容渲染后，在段码屏切换真实屏幕时应用崩溃的问题。",
    ), listOf(
        "Devices on Android 10 to 12 now show the same visual effects as Android 13 and later: ink transitions, blurred lyrics, animated page changes, Ink pulse, Cover dust, borderless covers, cover changes (3D sandbox included) and True screen. This is on by default and can be turned off under Effects › Compatibility › Full visual effects; where the graphics driver cannot run them, the simpler effects are used instead.",
        "The width of the now-playing side panel on tablets and in landscape can be adjusted: drag its edge, or set it with a preview under Personal › Now-playing panel width. Tablets and landscape are remembered separately.",
        "The current lyric line on the cover page now fills word by word, as it does in the side panel and in the segment screen’s player panel.",
        "Fixed the app crashing when True screen was switched on the segment screen with compatibility rendering turned on, on Android 12 and earlier.",
    )),
    Release("0.28.8", "2026-12-27", listOf(
        "修复 Android 12 及更低版本的设备上，应用打开后立即崩溃的问题。",
        "新增启动失败页面：应用打开后随即崩溃时，将直接显示崩溃日志，可导出、复制或重新打开应用。",
        "完善崩溃日志：Android 10 及更低版本的设备同样可记录原生代码崩溃。",
        "最近播放新增移除单首歌曲与清空列表，仅影响本机记录。",
        "新增检查更新：每天自动检查一次 GitHub 上的新版本，发现后提示一次；可在「关于」中手动检查或关闭自动检查。",
    ), listOf(
        "Fixed the app crashing as soon as it was opened on Android 12 and earlier.",
        "Added a page for a failed start: when the app crashes right after opening, its crash log is shown at once and can be exported or copied, and the app opened again.",
        "Improved the crash log: crashes in native code are now recorded on Android 10 and earlier too.",
        "Recently played songs can be removed one at a time, or the whole list cleared. Only the record on this device changes.",
        "Added a check for updates: once a day the app looks for a new version on GitHub and tells you once when there is one. It can be checked by hand, or turned off, under About.",
    )),
    Release("0.28.7", "2026-12-26", listOf(
        "新增播放 APE、ALAC 与 AIFF 格式的歌曲，解码由应用完成，不依赖系统。",
        "系统曲库未收录的 APE 与 AIFF 歌曲，可在「本地音乐设置 › 授权文件夹」中添加所在文件夹，添加后将显示在本地音乐中。",
        "本地音乐新增读取 WMA、Matroska、APE、WavPack、TTA、TAK、Musepack、DSD 等格式的歌曲信息与封面，并完善原有格式的读取。",
        "歌单页新增排序；「我的」页面的歌单可按名称排序。中文按拼音与英文混合排列，适用于歌单与本地音乐。",
        "暂停时拖动进度或切换歌曲，将恢复播放。",
    ), listOf(
        "APE, ALAC and AIFF songs now play, decoded by the app itself and not by the system.",
        "APE and AIFF songs that the system’s library leaves out can be added under Local music settings › Granted folders: grant the folder they are in, and they appear in Local music.",
        "Local music now reads song details and covers from WMA, Matroska, APE, WavPack, TTA, TAK, Musepack, DSD and more, and reads the earlier formats more completely.",
        "Playlists can be sorted, and the playlists on the Library page can be ordered by name. Chinese names are placed by their pinyin among the English ones, in playlists and in local music.",
        "Dragging the progress or changing the song while paused now resumes playback.",
    )),
    Release("0.28.6", "2026-12-25", listOf(
        "新增下载设置：歌曲可直接下载至手机的 Music/Monaria 文件夹，文件管理器与其他播放器均可访问。",
        "新增导出已下载的歌曲：以“歌手 - 歌名”命名，并写入歌曲信息、封面与歌词，歌词可选逐行或逐字。",
    ), listOf(
        "Added download settings: songs can be saved straight to the phone’s Music/Monaria folder, where the file manager and other players can reach them.",
        "Downloaded songs can be exported. Files are named “Artist - Title” and carry the song details, the cover and the lyrics, by line or by word.",
    )),
    Release("0.28.5", "2026-12-25", listOf(
        "自定义音源与 LRCLIB 提供逐字歌词时，将优先采用。",
        "本地歌曲新增逐字歌词：歌词文件与歌曲内嵌歌词均支持 TTML、QRC、KRC、YRC、LYS、SPL、增强 LRC 与 ASS 等逐字格式；较长单词的填色进度更贴合演唱。",
        "本地音乐新增读取歌曲文件中的流派、年份、碟号与曲目号、作词、作曲、专辑歌手等信息，并新增流派与文件夹分类、排序、查找和歌曲信息页。",
        "新增回放增益，可依据歌曲标签平衡本地歌曲之间的音量，默认关闭。",
        "歌词卡片支持本地歌曲与插件歌曲。",
        "支持与动态壁纸 Moongate 联动，显示正在播放的歌曲、封面、进度与歌词。",
        "MusicFree 插件歌曲可直接通过洛雪音源获取对应歌词，匹配更加准确。",
        "修复部分英文歌词在单词中间换行的问题，在线歌词与本地歌词均已处理。",
        "修复灰阶液晶界面无法进入本地音乐设置的问题。",
        "安装包体积缩小约一半；安装后首次启动时需解压字体，用时略有增加。",
        "调试信息新增崩溃日志，仅保存于本机，可查看、导出与清除。",
    ), listOf(
        "Word-by-word lyrics from custom sources and LRCLIB are preferred when available.",
        "Local songs now have word-by-word lyrics, from lyric files or embedded in the song, as TTML, QRC, KRC, YRC, LYS, SPL, enhanced LRC or ASS. Longer words fill at a pace closer to the singing.",
        "Local music now reads genre, year, disc and track number, lyricist, composer, album artist and more from song files, and adds genres, folders, sorting, search and a song info page.",
        "Added ReplayGain, which evens out the volume of local songs using their tags. Off by default.",
        "Lyric cards can be made for local songs and plugin songs.",
        "Works with the Moongate live wallpaper, which can show the current song, its cover, progress and lyrics.",
        "Songs from MusicFree plugins get their lyrics directly from LX sources, with more accurate matches.",
        "Fixed some English lyrics breaking in the middle of a word, for online and local lyrics alike.",
        "Fixed the local music settings being out of reach on the Gray LCD screen.",
        "The download is about half the size. The first start after installing takes slightly longer while the fonts are unpacked.",
        "Added a crash log under Diagnostics. It is kept on this device only and can be viewed, exported and cleared.",
    )),
    Release("0.28.4", "2026-12-22", listOf(
        "修复 Android 12 及更低版本的设备上，电子纸界面的部分区域偶尔显示为黑块的问题，包括平板侧栏歌词与歌手简介页。",
    ), listOf(
        "Fixed areas of the E-paper screen occasionally turning black on Android 12 and earlier, including the lyrics beside the page on tablets and the artist introduction.",
    )),
    Release("0.28.2", "2026-12-22", listOf(
        "优化「碎裂下落」的 3D 沙盘：每粒沙沿各自的轨迹连续下落，不再原地闪烁，并降低了渲染开销。",
    ), listOf(
        "Improved the 3D sand of Crumble: each grain now falls along its own continuous path instead of flickering in place, at a lower rendering cost.",
    )),
    Release("0.28.0", "2026-12-22", listOf(
        "无边框封面「方正」轮廓的四边改为平直；切换封面时，仅「碎裂下落」的下落前沿保持不规则。",
        "修正无边框封面切换时，柔边处缺少残留墨粒而显出方框的问题。",
    ), listOf(
        "The Square outline of borderless covers now has straight sides. During a cover change, only the falling front of Crumble is irregular.",
        "Fixed the box that showed around borderless covers during a change, where the soft edge had no lingering grains.",
    )),
    Release("0.27.3", "2026-12-21", listOf(
        "恢复歌词由模糊变清晰的连续过渡，并改进其绘制方式，拖动歌词时保持流畅。",
    ), listOf(
        "Restored the continuous transition of lyrics coming into focus and improved how it is drawn, so dragging stays smooth.",
    )),
    Release("0.27.2", "2026-12-21", listOf(
        "优化切换歌曲时封面的更新动画，过渡过程中画面保持完整。",
        "进入或返回播放页时，不再重复播放封面加载动画。",
        "优化歌词页拖动时的流畅度，修复歌词由模糊变清晰时滑动延迟的问题。",
        "「碎裂下落」的边缘改为随机起伏，停留在画面上的颗粒更加清晰。开启「3D 沙盘」时，表面下落的沙层更加明显。",
    ), listOf(
        "Refined the cover animation when the song changes. The picture now stays complete throughout.",
        "The cover's loading animation no longer replays when entering or returning to the player.",
        "Dragging lyrics is smoother, with no more lag while blurred lines come into focus.",
        "\"Crumble and fall\" now breaks along a random, uneven edge, and the grains left on the picture are easier to see. With \"3D sandbox\" on, the falling surface layer stands out more.",
    )),
    Release("0.27.1", "2026-12-21", listOf(
        "修复部分平板播放界面封面效果渲染错误的问题。",
        "改进洛雪自定义源与 MusicFree 插件的运行环境，提升脚本兼容性，支持使用 HTTP 地址的音源。",
        "音源导入或加载失败时显示具体原因，并可在「音源管理」中重新加载。",
        "「调试信息」新增「音源日志」，可查看各音源的脚本输出、错误信息与网络请求。日志附带时间，重新启动应用后仍会保留。",
        "获取播放地址时，如某一音质长时间没有响应，将自动尝试下一档音质。",
    ), listOf(
        "Fixed cover effects rendering incorrectly in the player on some tablets.",
        "Improved the runtime for LX sources and MusicFree plugins for better script compatibility, including sources that use HTTP addresses.",
        "When a source fails to import or load, the reason is shown, and it can be reloaded in Manage sources.",
        "Diagnostics now includes source logs with script output, errors and network requests. Entries are timestamped and kept across restarts.",
        "If one quality takes too long to return a stream URL, the next quality is tried automatically.",
    )),
    Release("0.27.0", "2026-12-21", listOf(
        "播放界面和歌词页支持屏幕常亮，可选择在暂停时保持常亮。播放器的「更多」菜单可直接切换此设置。",
        "新增「音源管理」，可导入、启用、更新及移除洛雪自定义源和 MusicFree 插件，并查看各音源的调试日志。",
        "扩展洛雪自定义源兼容性，支持酷我音乐及咪咕音乐导入曲目、歌词与封面请求，并可按优先级切换备用音源。",
    ), listOf(
        "The player and lyrics pages can keep the screen awake, including during pauses if enabled. The player’s More menu also controls this setting.",
        "Added source management for importing, enabling, updating and removing LX sources and MusicFree plugins, with a separate debug log for each source.",
        "Expanded LX support to include imported Kuwo and Migu tracks, lyrics, artwork and ordered fallback between scripts.",
    )),
    Release("0.26.0", "2026-12-20", listOf(
        "新增「本地音乐」，可扫描设备上的音频文件，设置时长与文件夹筛选条件，并读取封面与歌词。",
        "自建歌单支持重命名与删除（视平台支持情况而定），「我喜欢的音乐」不可删除。",
    ), listOf(
        "Local music scans audio files on the device, filters by duration and folder, and displays artwork and lyrics.",
        "Playlists you created can be renamed and deleted where the platform supports it; Liked Songs cannot be deleted.",
    )),
    Release("0.25.10", "2026-12-20", listOf(
        "修复横屏与平板上封面粒子显示不完整的问题：「封面粒子」与无边框柔边的墨粒此前会在封面四周被截成直线，现已为其预留足够的空间，墨粒自然消散。",
        "平板与横屏右侧的播放栏在歌名旁新增「喜欢」按钮。",
        "修复播放栏中「接下来」有时不显示的问题：空间较小时同样显示，并在「设置 → 个性设置」中新增「显示接下来播放」开关（默认开启）。",
        "封面图片加载失败时自动重试，网络不稳定时无边框封面及其效果不再消失。",
    ), listOf(
        "Fixed cover particles being cut off in landscape and on tablets: the grains of Cover particles and of the borderless soft edge were clipped in straight lines round the cover; enough room is now left for them to fade out naturally.",
        "The side panel on tablets and in landscape now has a Like button beside the song title.",
        "Fixed Up next sometimes not showing in the side panel: it now shows in smaller spaces too, and can be turned off with the new Show up next switch in Settings → Personal (on by default).",
        "Cover images that fail to load are retried automatically, so the borderless cover and its effects no longer disappear on an unstable network.",
    )),
    Release("0.25.9", "2026-12-20", listOf(
        "优化封面渲染性能：未开启「3D 沙盘」时，「碎裂下落」切换过程中的渲染开销降低约四分之一，切换时的卡顿明显减少；无边框封面静止显示时的开销同样降低。",
        "无边框「经典日冕」：「方正」轮廓的四角改为近似直角，仅角尖略带圆润，四边的起伏进一步减小，整体更接近正方形。",
        "无边框「经典日冕」：柔边墨粒的颜色改为随密度连续过渡，开始变稀处更加平缓，浅色封面周围不再出现一圈灰色边框；越出封面的墨粒改为取用其离开处附近的画面颜色，不再沿边缘拉出条纹。",
        "无边框「经典日冕」：播放与暂停时，日冕的扩散与回缩改为全程连续变化，开始与结束时不再出现突变或停顿。",
        "无边框「经典日冕」：重新调整重力效果：柔边随倾斜下垂的幅度减小，靠近画面的部分基本保持不动，跟随更平稳且不回摆；竖持手机时上缘不再被压扁或压成硬边。",
        "兼容渲染（安卓 8–12）：以上各项同样适用，与安卓 13 及以上的效果一致。",
    ), listOf(
        "Improved cover rendering performance: without 3D sandbox, the rendering cost of the Crumble and fall transition is reduced by about a quarter, noticeably reducing stutter during the transition; the cost of a borderless cover at rest is reduced as well.",
        "Borderless Classic Corona: the corners of the Square outline are now close to right angles, with only their tips slightly rounded, and the variation along the sides is further reduced, so the outline reads more clearly as a square.",
        "Borderless Classic Corona: the colour of the soft edge's grains now changes continuously with their density, and the start of the thinning is more gradual, so a light-coloured cover is no longer surrounded by a grey border. Grains beyond the cover now take their colour from the picture near the point where they left it, so the edge is no longer drawn out into streaks.",
        "Borderless Classic Corona: when playback starts or pauses, the corona now spreads out and draws back continuously throughout, without jumps or pauses at the beginning or end.",
        "Borderless Classic Corona: the gravity effect has been retuned. The soft edge sags less with the tilt, the part next to the picture stays essentially still, and it follows the phone more smoothly without swinging back; with the phone held upright, the top edge is no longer squashed or pressed into a hard edge.",
        "Compatibility rendering (Android 8–12): all of the above apply as well, matching Android 13 and later.",
    )),
    Release("0.25.8", "2026-12-19", listOf(
        "无边框「经典日冕」：新增「柔边轮廓」设置（个性设置 › 趣味，位于「柔边」下方），可选「方正」或「墨迹」，默认为「方正」。「方正」保留封面的方形，边缘仅略有起伏；「墨迹」即 0.25.7 的效果，轮廓随封面自然起伏。日冕效果与柔边的密度分布不受此设置影响。",
        "兼容渲染（安卓 8–12）：同样支持该设置，与安卓 13 及以上的效果一致。",
    ), listOf(
        "Borderless Classic Corona: added a Soft Edge Outline setting (Personal › Fun, below Soft Edge) with two options, Square and Ink blot; the default is Square. Square keeps the square shape of the cover with only slight variation along its edges; Ink blot is the 0.25.7 look, in which the outline rises and falls naturally around the cover. The corona and the density of the soft edge are not affected by this setting.",
        "Compatibility rendering (Android 8–12): the setting is supported as well, matching Android 13 and later.",
    )),
    Release("0.25.7", "2026-12-19", listOf(
        "无边框「经典日冕」：柔边外轮廓改为沿封面四周自然起伏的不规则形状，各处延伸距离与开始变稀的位置各不相同，且每张封面各异，不再呈现规整的圆角矩形。",
        "无边框「经典日冕」：柔边墨粒的密度改为先缓后急的衰减：靠近画面处几乎不减，随后加速变稀，末端再平缓收尾，不再呈线性递减；加深色调的墨粒随密度分布，不再沿边框形成一圈深色带。",
        "无边框「经典日冕」：播放时日冕粒子延伸得更远、消散得更平缓，外缘同样沿封面轮廓起伏，并随时间缓慢伸缩，不再呈现圆角矩形轮廓。",
        "兼容渲染（安卓 8–12）：以上三项同样适用，与安卓 13 及以上的效果一致。",
    ), listOf(
        "Borderless Classic Corona: the outer outline of the soft edge is now irregular, rising and falling naturally around the cover. How far it reaches and where it begins to thin vary along its length and differ from cover to cover, so it no longer reads as a rounded rectangle.",
        "Borderless Classic Corona: the density of the soft edge's grains now falls off slowly at first and then more quickly, with a gentle tail at the end, instead of decreasing linearly. Toned grains follow the density, so they no longer form a darker band along the frame.",
        "Borderless Classic Corona: during playback the corona grains reach further and fade out more gradually. Their outer edge also follows the irregular outline of the cover and swells and shrinks slowly over time, so it no longer shows a rounded-rectangle outline.",
        "Compatibility rendering (Android 8–12): all of the above apply as well, matching Android 13 and later.",
    )),
    Release("0.25.6", "2026-12-19", listOf(
        "无边框「经典日冕」：柔边的墨粒与日冕粒子一样随手机倾斜与晃动漂移，漂移自完整画面起算；竖持手机时，柔边连同日冕整体向下垂落，上缘收紧、下缘延长。暂停时漂移随日冕回缩，静止后恢复原位，完整画面本身始终不动。",
        "无边框「经典日冕」：柔边外缘改为逐渐稀疏的长尾，延伸至原扩散宽度的两倍后平滑消失，不再在扩散边界处突然截止。",
        "新增「活跃度」设置（个性设置 › 趣味，无边框效果为「经典日冕」时显示），用于调节柔边墨粒的流动速度，范围 0–2，默认 1；设为 0 时柔边静止，日冕粒子不受影响。",
        "兼容渲染（安卓 8–12）：以上三项同样适用，与安卓 13 及以上的效果一致。",
    ), listOf(
        "Borderless Classic Corona: the soft edge's grains now drift with the tilt and movement of the device, as the corona grains do, measured from the solid part of the image. Held upright, the soft edge sags downwards together with the corona, tightening at the top and lengthening at the bottom. When playback pauses, the drift recedes with the corona and the edge returns to its resting position; the solid part of the image never moves.",
        "Borderless Classic Corona: the outer part of the soft edge now thins out gradually in a long, sparse tail that extends to twice the former spread before fading away smoothly, instead of ending abruptly at the edge of the spread.",
        "Added an Activity setting (Personal › Fun, shown when the borderless effect is Classic Corona) that adjusts how fast the soft edge's grains flow, from 0 to 2 (default 1). At 0 the soft edge stands still; the corona grains are not affected.",
        "Compatibility rendering (Android 8–12): all of the above apply as well, matching Android 13 and later.",
    )),
    Release("0.25.5", "2026-12-19", listOf(
        "无边框「经典日冕」：封面柔边与日冕粒子合为同一层墨粒。柔边的墨粒不再静止，而是从完整画面处缓慢向外流动，越往外越稀、越快，在日冕粒子出发处与其速度一致，柔边与日冕之间不再有静止与流动的分界。靠近画面的墨粒移动缓慢，画面边缘不会出现底色闪烁；暂停时墨粒随日冕回流后静止。",
        "兼容渲染（安卓 8–12）：无边框封面的柔边同样以流动墨粒呈现，在后台线程逐粒计算，与安卓 13 及以上的效果一致。",
    ), listOf(
        "Borderless Classic Corona: the soft edge of the artwork and the corona grains are now a single layer. The soft edge's grains no longer stand still; they flow slowly outwards from the solid part of the image, growing sparser and faster further out, and match the corona grains' speed where those set off, so there is no longer a boundary between still and moving grains. Grains near the image move slowly, so the paper does not flicker through the edge of the image. When playback pauses, the grains flow back with the corona and then come to rest.",
        "Compatibility rendering (Android 8–12): the soft edge of borderless artwork also flows, worked out grain by grain on a background thread, matching Android 13 and later.",
    )),
    Release("0.25.4", "2026-12-18", listOf(
        "修复无边框「经典日冕」中日冕粒子与封面柔边之间出现明显分界线的问题：柔边外缘的墨粒逐渐让位于日冕粒子，两者合计的密度由内向外平滑递减。",
        "封面边缘颜色与纸色接近（如白色边缘）时，柔边外缘的墨粒与日冕粒子改用与纸色保持对比的颜色，不再与底色融为一体。",
        "「3D 沙盘」切换时，旧封面作为一个整体的细沙随重力倾泻，不再分成多片同时下落；每帧仅计算细沙可能到达的范围，运算量进一步减少，画面效果不变。",
        "修复开启真实屏幕时，电子纸界面上图片显出动画的落点再次出现白色方块的问题；图片载入前的占位图案也按屏幕效果着色。",
        "兼容渲染（安卓 8–12）：封面粒子与无边框「经典日冕」采用与安卓 13 及以上相同的粒子算法，在后台线程逐粒计算，柔边与粒子的观感与新系统一致；无边框封面的切换、图片的显出与墨迹消散改为按同一颗粒噪声逐粒替换，不再以透明度淡入淡出，开启真实屏幕时封面保持原有颜色；页面「动画过渡」与刷新淡出同样逐粒进行，并修复其过渡期间页面内容停留在旧画面的问题。",
    ), listOf(
        "Fixed a visible boundary between the corona grains and the soft edge of borderless Classic Corona artwork. The soft edge's outer grains now give way to the corona grains, and their combined density falls off smoothly outwards.",
        "When the artwork's edge is close to the paper colour (a white edge, for example), the soft edge's outer grains and the corona grains now take a colour that contrasts with the paper instead of disappearing into it.",
        "In the 3D sandbox, the old artwork now pours away as a single body of fine sand instead of falling in several separate sheets. Each frame only works on the area the sand can reach, which further reduces the work per frame without changing the look.",
        "Fixed white squares reappearing where images land as they appear on the E-ink screen with True Screen on. Placeholders shown before an image loads are now also shaded for the screen.",
        "Compatibility rendering (Android 8–12): cover particles and borderless Classic Corona now use the same grain model as Android 13 and later, worked out grain by grain on a background thread, so the soft edge and the grains look the same as on newer systems. Borderless artwork changes, images appearing and ink dissolves now swap grain by grain using the same noise instead of fading by transparency, so artwork keeps its colours with True Screen on. Page transitions (Animated) and refresh fades also change grain by grain, and pages no longer stay on stale content during the transition.",
    )),
    Release("0.25.3", "2026-12-18", listOf(
        "无边框「经典日冕」：暂停播放时，日冕粒子沿原路回流，向封面收拢后隐去；继续播放时再从封面边缘向外展开。有边框封面的封面粒子同样如此。",
        "无边框「经典日冕」的柔边在四角改为圆弧过渡，不再呈生硬的直角。",
        "修复无边框「经典日冕」动画进行中封面边缘不断透出底色的问题：柔边的墨粒保持静止，仅随时间缓慢变化，靠近封面一侧的过渡更加平缓；向外飘散的效果由日冕粒子呈现。",
    ), listOf(
        "Borderless Classic Corona: when playback pauses, the corona grains flow back along their paths and draw into the artwork before disappearing; when playback resumes, they spread out again from its edge. The cover particles round framed artwork behave the same way.",
        "The soft edge of the borderless Classic Corona now curves round the corners instead of forming hard right angles.",
        "Fixed the page showing through the edge of the borderless Classic Corona while it animated. The soft edge's grains now stay in place and change only slowly, the transition next to the artwork is gentler, and the corona grains carry the outward movement.",
    )),
    Release("0.25.2", "2026-12-18", listOf(
        "优化无边框封面的绘制效率：「3D 沙盘」切换时每帧的运算量大幅减少，动画更加流畅；开启真实屏幕时封面的绘制开销也有所降低，画面效果不变。",
        "「3D 沙盘」切换时，旧封面在前沿后方逐粒散开，新封面不再沿一条生硬的边线显出。",
        "修复画面帧率较低时封面切换动画被拖慢、新封面晚于歌曲出现的问题：切换动画按实际经过的时间推进。",
    ), listOf(
        "Borderless artwork draws more efficiently: the 3D sandbox needs far less work per frame and runs more smoothly, and with True Screen the artwork costs less to draw. The look is unchanged.",
        "In the 3D sandbox, the old artwork now breaks up grain by grain behind the change's front, so the new artwork no longer appears along a hard line.",
        "Fixed artwork changes slowing down when frames are slow, which made new artwork appear later than the track. Changes now follow the time actually elapsed.",
    )),
    Release("0.25.1", "2026-12-18", listOf(
        "无边框「经典日冕」的柔边过渡加宽至与磨损边缘相当，「柔边」设置可明显调节其宽度；外圈的日冕粒子自柔边外缘升起，与有边框时一致。",
        "重新设计「3D 沙盘」：旧封面化作细沙，随切换前沿依次脱落，按手机的倾斜方向带透视落下；竖持时向下倾泻，平放时沉入纸面深处。",
        "墨粒大小「细」改为每粒一个像素，与文字消散的墨粉一致；「中」与有边框封面的日冕粒子同大，「粗」相应加大。",
        "封面切换动画不再被打断：切换进行中又有新封面载入时，当前切换加速完成后再换到最新的封面，封面不会瞬间跳变，下落中的墨粒也不会突然消失；「冲蚀下落」同样依次完成。",
        "图片的显出、更替以及迷你播放器封面飞入播放页改用更平缓的速度曲线，起步轻柔、收尾从容。",
        "墨韵律动在其他应用上显示时，浓度与应用内保持一致。",
        "修复开启墨韵律动后，播放中进出播放页时屏幕边缘的淡墨出现缺口、或覆盖到图片上的问题。",
        "移除无边框的「边缘轮廓」设置，封面四边保持笔直。",
    ), listOf(
        "Borderless Classic Corona: the soft edge is now as wide as the worn edge, and the Soft edge setting visibly changes its width. The outer corona grains rise from the outer part of the soft edge, as round framed artwork.",
        "Redesigned the 3D sandbox: the old artwork turns to fine sand that comes away behind the change's front and falls in perspective the way the phone tilts, pouring downwards when held upright and sinking into the page when lying flat.",
        "Fine grain size is now one pixel per grain, as fine as the toner of dissolving text. Medium matches the corona grains round framed artwork, and Coarse is larger accordingly.",
        "Artwork changes are no longer cut short: when new artwork loads during a change, the current change finishes faster and then moves to the newest artwork, so the artwork never jumps and falling grains never vanish. Falling Erosion also completes its changes in order.",
        "Images appearing and changing, and the mini player's artwork flying into the player, now follow a gentler speed curve with a softer start and a calmer finish.",
        "Ink pulse over other apps now has the same strength as in the app.",
        "Fixed gaps in the ink pulse at the screen's edge, and the wash covering images, when opening or leaving the player during playback.",
        "Removed the borderless Edge outline setting; the artwork's sides stay straight.",
    )),
    Release("0.25.0", "2026-12-18", listOf(
        "重做电子纸无边框封面：封面直接印在纸面上，可独立于封面粒子开启；修复切歌、粒子播放及图片载入动画中出现的白色底边与残留轮廓（包括开启真实屏幕时）。",
        "无边框「经典日冕」：封面边缘化作墨粒向外流散，粒子的密度、飘散、远近层次与晃动惯性与有边框时一致。「冲蚀下落」保留原有的冲蚀边缘与切歌方式，并随设备重力方向变化。",
        "新增「封面切换」设置，有边框与无边框均可选择墨迹过渡或碎裂下落；碎裂下落可开启「3D 沙盘」，旧封面碎成小方块，按手机的倾斜方向（含纵深）立体落下。",
        "新增无边框个性化设置：边缘轮廓（四边笔直或自然起伏）、柔边宽度、墨粒大小，以及小封面是否同比缩放。",
        "墨韵律动新增「在其他应用上显示」：离开应用后以悬浮窗显示在其他应用和桌面上层；悬浮窗不响应触摸，不影响操作。",
        "手机横屏播放页的返回键移至歌曲标题左侧，不再与封面重叠；横屏恢复封面的尺寸与位置，播放来源在状态栏居中显示，播放控件保留安全区页边距。",
        "正在播放的「更多」新增倍速页，0.25×–4× 连续可调，菜单中显示非默认倍速。",
        "歌词卡片支持纯音乐与自定义文案，改进留白与长文字排版；可从搜索栏导入 Monaria 保存的歌词图片，回到对应歌曲与时间点。",
        "重新打开已缓存的歌单时直接播放入场动画，不再闪现「正在加载」；刷新失败时保留已有内容。",
        "修复开启真实屏幕时切歌动画中封面短暂变为黑白的问题。",
    ), listOf(
        "Rebuilt the e-paper borderless artwork: it is printed directly on the page and can be used without cover particles. Fixed the white backing and leftover outlines during track changes, with cover particles, and in the artwork loading animation, including with True Screen.",
        "Borderless Classic Corona: the artwork's edge disperses outwards in grains whose density, drift, depth and inertia match the framed corona. Falling Erosion keeps its own eroding edge and track change, and follows the device's gravity.",
        "Added an Artwork change setting for framed and borderless artwork: Ink transition or Crumble and fall. Crumble and fall offers a 3D sandbox option in which the old artwork breaks into small blocks that fall in 3D the way the phone tilts, including into the page.",
        "Added borderless personalization: edge outline (straight or uneven), soft edge width, grain size, and whether smaller artwork scales them down.",
        "Ink pulse can now be shown over other apps: after you leave the app, it appears over other apps and the home screen in an overlay that ignores touches and does not get in the way.",
        "In the phone landscape player, the back key now sits beside the track title instead of over the artwork. Landscape artwork size and position are restored, the playback source is centred in the status bar, and the controls keep safe-area margins.",
        "The current track's More menu opens a continuous 0.25×–4× speed control and shows a non-default rate.",
        "Lyric cards support instrumental tracks and custom text, with improved margins and long-text layout. A lyric image saved by Monaria can be imported from Search to open the song at that moment.",
        "Reopening a cached playlist plays its entrance animation without flashing a loading indicator, and a failed refresh keeps the content already shown.",
        "Fixed artwork briefly turning grayscale during track changes with True Screen enabled.",
    )),
    Release("0.24.9", "2026-12-16", listOf(
        "新增歌词分享：长按歌词行或在歌曲菜单中选择“歌词分享”，可选择最多 8 句歌词复制文字、保存图片或分享图片；图片按当前屏幕风格生成（电子纸版式、灰阶液晶面板、段码屏点阵）",
        "修复通过系统媒体控件或播放页切换上一首时可能无法切换到上一首的问题",
        "修复平板布局下播放页可能需要点击两次才能退出的问题",
        "性能优化：切换页面时的画面截取改为异步完成，不再阻塞主线程，减少页面切换开始时其他动画的突发停顿；显示效果保持不变",
        "桌面小部件风格强化：电子纸为纸纹与双线框，灰阶液晶为玻璃面板、像素网格与点阵进度条，段码屏为点阵底纹、橙色指示与分段进度条；面板按小部件实际尺寸绘制，播放中的歌词与进度改为局部更新",
        "修复应用切换至后台后桌面歌词不再随重力重新计算效果的问题",
        "封面粒子新增“无边框”选项（电子纸）：去除封面边框，粒子直接从封面边缘分离，封面与背景之间以渐变墨点过渡，颜色取自封面边缘",
        "墨色切屏线出现时不再被上方区域边界生硬裁切，边缘改为柔和过渡",
        "手机横屏播放页重新设计（电子纸）：左侧为整页封面，右侧为标题、歌词与控制区，可切换为歌词专注模式",
        "手机横屏与平板横屏右侧的迷你播放页支持封面特效",
        "新增兼容渲染（实验）：安卓 8.0 至 12 的设备可在“调试信息”中开启，通过 OpenGL 使用与安卓 13 及以上相同的真实屏幕效果",
    ), listOf(
        "New lyric sharing: long-press a lyric line or choose \"Share lyrics\" in the song menu, pick up to 8 lines, then copy the text, save an image or share it; the image follows the current screen style (e-paper layout, grayscale LCD panel, segment LCD dot matrix)",
        "Fixed Previous sometimes not going to the previous song from the system media controls or the player",
        "Fixed the player sometimes needing two taps to close in the tablet layout",
        "Performance: the picture taken at a page change is now captured asynchronously instead of blocking the main thread, reducing sudden pauses in other animations as a page change starts; nothing drawn changes",
        "Stronger widget styling: grained paper with a double rule on e-paper, a glass panel with pixel grid and dotted progress bar on the grayscale LCD, and a dot field, orange marker and segmented progress bar on the segment LCD; panels are drawn to each widget's actual size, and lyrics and progress update in place while playing",
        "Fixed desktop lyrics no longer responding to gravity after the app moved to the background",
        "New \"Borderless\" option for cover particles (e-paper): the cover frame is removed, particles break away directly from the cover edge, and the cover blends into the background through graded ink dots coloured from the cover edge",
        "The ink refresh line is no longer cut off abruptly by the area boundary above it when it appears; its edge now fades softly",
        "Redesigned the phone landscape player (e-paper): a full-height cover on the left, with the title, lyrics and controls on the right, and a lyrics focus mode",
        "The mini player on the right in phone and tablet landscape now supports cover effects",
        "New Compatible rendering (experimental): devices on Android 8.0 to 12 can turn it on in Debug info to get the same True screen effects as Android 13 and later, rendered through OpenGL",
    )),
    Release("0.24.8", "2026-12-14", listOf(
        "设置定时关闭后，播放页显示剩余时间：电子纸显示于进度条下方，灰阶液晶显示于终端顶行，段码屏以七段数字点亮于顶部 SLEEP 区域；横屏与平板布局同步适配",
        "新增“全局显示定时关闭”选项（播放与下载，默认关闭），开启后各页面的状态区均显示剩余时间或睡眠状态",
        "睡眠模式下，未检测到睡眠时显示清醒标识；判定入睡后开始停止倒计时；倒计时期间再次检测到移动时，取消倒计时、恢复清醒标识并重新检测",
        "点击桌面歌词可展开字号调节框，调整时即时预览，字号同步至桌面歌词设置并保存",
    ), listOf(
        "With a sleep timer set, the player shows the time remaining: below the progress bar on e-paper, in the terminal header on the grayscale LCD, and in seven-segment digits in the SLEEP area on the segment LCD; landscape and tablet layouts are supported",
        "New option \"Show sleep timer everywhere\" (Playback & Downloads, off by default) shows the remaining time or sleep state in the status area of every page",
        "In sleep mode, an awake symbol is shown until sleep is detected; the stop countdown then begins, and if movement is detected during the countdown it is cancelled, the awake symbol returns and detection restarts",
        "Tapping the desktop lyrics opens a size adjuster with live preview; the size is saved to the desktop lyrics settings",
    )),
    Release("0.24.7", "2026-12-12", listOf(
        "修复电子纸主题开启真实屏幕时，“动画过渡”切换页面的过程中封面淡出呈现为偏白的半透明色块的问题",
        "修复同一情况下页面滑动时屏幕边缘出现明亮竖条的问题",
    ), listOf(
        "Fixed covers fading out as pale translucent blocks during page changes with the Animated transition on the e-paper theme when True screen is on",
        "Fixed a bright vertical strip appearing at the screen edge while pages slide in the same situation",
    )),
    Release("0.24.6", "2026-12-12", listOf(
        "修复电子纸主题在开启真实屏幕时，使用“动画过渡”切换页面的过程中封面显示为灰度的问题；切换效果设置更改后不再残留上一次过渡的状态",
        "电子纸刷屏过渡的扫描线改用非线性运动曲线：起步较缓，中段加速，末端减速停止，过渡时长保持不变",
    ), listOf(
        "Fixed covers turning grayscale during page changes with the Animated transition on the e-paper theme when True screen is on; changing the transition setting no longer leaves state from the previous transition behind",
        "The e-paper refresh scan line now moves along a non-linear curve: it starts gently, speeds up through the middle and slows to a stop, with the same duration",
    )),
    Release("0.24.5", "2026-12-07", listOf(
        "电子纸主题的横屏及平板播放页新增封面粒子效果，沿用竖屏的开关与强度设置",
        "灰阶液晶宽屏播放页支持从播放队列中移除歌曲；窄屏平板切换至歌词页时隐藏播放队列，为歌词留出更多空间",
        "灰阶液晶手机横屏播放页支持长按保存封面；宽屏播放页新增网络与电量显示，电子纸主题恢复状态栏",
    ), listOf(
        "The e-paper player now shows cover particles in landscape and on tablets, using the same switch and strength settings as portrait",
        "Tracks can be removed from the queue in the wide LCD player; on narrow tablets the lyrics tab hides the queue to give lyrics more room",
        "Artwork can be saved with a long press in the landscape LCD player on phones; wide player headers now show network and battery status, and the e-paper theme restores its status bar",
    )),
    Release("0.24.4", "2026-12-06", listOf(
        "优化歌词拖动时的模糊效果：效果实例在后台预先创建并复用，减少拖动过程中的卡顿，视觉效果保持不变",
    ), listOf(
        "Improved the lyric blur while dragging: effect instances are prepared in the background and reused, reducing stutter; visual appearance is unchanged",
    )),
    Release("0.24.3", "2026-12-06", listOf(
        "优化墨迹、屏幕纹理及模糊效果的渲染性能，减少重复计算，视觉效果保持不变",
        "优化长歌单中点击播放的响应速度：减少播放队列传递的开销，并仅更新受影响的播放状态标记",
    ), listOf(
        "Improved rendering performance of ink, screen texture and blur effects by reducing redundant computation; visual appearance is unchanged",
        "Improved responsiveness when starting playback from a long playlist by reducing queue hand-off overhead and updating only the affected playback indicators",
    )),
    Release("0.24.1", "2026-12-05", listOf(
        "多处墨迹同时变化时不再卡顿：以前每一处墨迹的效果都要在整页上算一遍，同时变化的地方越多越慢；现在每处只在自己周围计算，画面和以前一样",
        "长歌单里点歌更流畅：点歌后那一行的序号、歌名和播放条一起变化时，不再拖慢画面",
        "歌词换行时的点阵模糊也只在每行周围计算，换行和滚动更顺",
    ), listOf(
        "Several ink changes at once no longer stutter: each one's effect used to be worked out over the whole page, so the more that changed at once, the slower it got; now each is worked out only around itself, and looks the same",
        "Tapping a song in a long playlist is smoother: the row's number and title and the player bar changing together no longer slow the screen down",
        "The dotted blur of lyric lines is also worked out only around each line, so line changes and scrolling are smoother",
    )),
    Release("0.24.0", "2026-12-05", listOf(
        "长歌单点歌更流畅：切歌、缓冲、播放状态变化时，列表里只有正在播放的那一行会更新，其他行不再跟着重算",
        "页面内容加载出来时，里面的封面不再先变成黑白、过渡完才恢复颜色（例如歌单页顶部的封面）",
        "抽屉下拉回弹时，顶上不再出现两根横线",
        "更多菜单里点“加到歌单”，抽屉不再先降一半再升上来：菜单打开时就开始读取你的歌单",
        "切歌时进度条不再先往下掉、再回到原位（音质标签暂时消失时，那一行的高度现在会保留）",
        "封面边缘是白色时，封面粒子不再白得看不见：颜色和纸面太接近时会自动压暗，色相不变",
    ), listOf(
        "Tapping a song in a long playlist is smoother: when the song, buffering or play state changes, only the playing row updates; the others are no longer redone",
        "Covers in content that just loaded no longer turn black and white until its change is over (the cover at the top of a playlist, for example)",
        "Pulling a sheet down and letting it spring back no longer shows two lines along its top",
        "\"Add to playlist\" in the More menu no longer drops the sheet halfway and lifts it again: your playlists are read as the menu opens",
        "The progress bar no longer drops and comes back at a song change (the row below keeps its height while the quality badge is away)",
        "Cover particles no longer vanish against a white cover edge: a colour too close to the paper is darkened, keeping its hue",
    )),
    Release("0.23.1", "2026-12-05", listOf(
        "前奏倒数的三个点和歌词之间也按屏幕的方式切换（墨迹消散、渐变或扫描），不再一下子跳过去；三个点一个个亮起仍然是即时的。桌面歌词、播放页、歌词页、宽屏都一样",
    ), listOf(
        "The count-in dots and the lyric that follows them now change the screen's way too (ink, fade or scan) instead of jumping; the dots still light one by one at once. The same on the desktop lyric, the player, the lyrics page and wide screens",
    )),
    Release("0.23.0", "2026-12-05", listOf(
        "墨粒消散回到均匀的细粒：每个像素各走各的，只有少数两三粒连在一起，不再一块块斑块地消失；飘散也更像散开的细墨",
        "封面粒子：每粒都是一个独立的细小墨点，跟着手机倾斜整粒飘移，不再被拉成短线；封面四角的粒子环改成圆角，不再在角上冒尖",
        "缓冲时不再显示成暂停：播放键保持在播放，进度条上一团墨迹从左到右一遍遍扫过，边缘是和歌词一样的颗粒模糊（C 屏和 D 屏是格子依次亮起）",
        "墨迹随方位、封面粒子跟手更快：传感器改为游戏频率，平滑按时间计算，封面粒子的惯性也更紧，不再慢半拍",
        "先显示缓存、再拿到新内容时，变了的封面和文字会按当前屏幕的方式过渡（墨迹消散、渐变或扫描），新出现的歌曲行也会显现，不再一下子硬切",
    ), listOf(
        "The ink dissolve is back to even, fine grains: each pixel goes on its own, only a few in specks of two or three, instead of whole patches coming away; the scatter reads as fine ink too",
        "Cover dust: every grain is a small dot of its own that drifts with the tilt as one piece instead of being drawn out into a dash, and the ring round the cover is rounded at the corners instead of pointing out",
        "Buffering no longer looks paused: the play key stays on play and a drop of ink sweeps along the progress bar from left to right, its edges grained like the lyrics' blur (C and D light their cells in turn)",
        "Motion ink and cover dust follow the phone sooner: the sensors run at the game rate, smoothing goes by time, and the dust's inertia is tighter",
        "When fresh data replaces a cached copy, covers and words that changed make the screen's change (ink, fade or scan) and new song rows come in, instead of switching in one frame",
    )),
    Release("0.22.0", "2026-12-05", listOf(
        "图片切换和文字一样：旧图整体解离成墨粒沉下去（平放时），然后新图的墨粒落下凝聚；不再像一块布落下去、边缘起波浪",
        "去掉了落点上那块深色的影子",
        "墨粒更细：所有消散都改成单个像素的墨粒，按一团团墨迹加细点的顺序消失，文字墨粒边缘柔和，不再像一格格像素",
        "每个元素以自己的中心下落：一行里的封面和每行文字各落各的，不再一起往一个点收",
        "侧着拿手机时，旧墨往低处飘走，新墨从高处落进来；修复横屏时重力方向一直按竖屏计算的问题",
        "封面只入场一次：图片在所在内容入场过程中加载好就直接随入场出现，晚到的等入场结束再替换占位图，不会两段动画叠在一起",
        "抽屉：内容滚动或滑到底再拉时，顶部的线留在原处，也不会露出下面的页面；输入歌单名时抽屉在键盘上方",
        "过渡结束前所有墨粒都已消失，最后一帧不会有残留的墨粒一下子不见",
    ), listOf(
        "Pictures change like text: the old one breaks into grains that sink away (lying flat), then the new one's grains come down and gather; no more falling like a sheet of cloth with wavy edges",
        "The dark shadow at the landing spot is gone",
        "Finer grains: every dissolve now uses single-pixel grains that go in blots of ink with a fine stipple, text grains with soft edges, instead of looking like pixels",
        "Each element falls about its own middle: a row's cover and each line of its text go down on their own instead of drawing together to one point",
        "Held sideways, old ink drifts off downhill and new ink falls in from uphill; fixed gravity always being read as if the phone were upright in landscape",
        "A cover makes one entrance: if it loads while what it sits in is coming in, it comes in with it; if it arrives later, it replaces the placeholder once that has finished, never two animations on top of each other",
        "Sheets: scrolling or pulling past the end keeps the top line in place and no longer shows the page underneath; the sheet stays above the keyboard while you type a playlist name",
        "Every grain is gone before a change ends; no leftover grains vanish all at once on the last frame",
    )),
    Release("0.21.0", "2026-12-05", listOf(
        "平放时的纵深感重做：旧的墨迹一片片沉到纸面下，越深越淡、越虚，并朝屏幕中间透视收拢；新的墨迹从上方落下，投下淡淡的影子后落定",
        "墨迹消散更集中：墨粒沿着最近的边向外散开，保持元素原来的形状，不再扩散成一个大椭圆；大部分墨粒只走一小段，少数飘得远",
        "新增“扩散范围”（效果设置里，“墨迹消散”下方）：在 0%–200% 之间调整墨粒散开的远近",
        "封面粒子加上纵深：粒子升向眼前时变大、变快、变虚，平放时最明显；离封面越远越稀，不会糊成一圈灰雾",
        "所有强度调节改为滑块：5% 一档，可以拖动、点按刻度，也可以用 −/+ 微调",
        "设置项的说明最多显示三行，不再被截断",
    ), listOf(
        "Depth when lying flat redone: old ink sinks below the paper in fragments, fainter and softer the deeper it goes, drawing together towards the middle of the screen in perspective; new ink comes down from above, casting a faint shadow before it settles",
        "The ink dissolve is more concentrated: grains scatter out across the nearest edge, keeping the element's shape instead of spreading into a big oval; most travel a little way, a few further",
        "New Spread setting (Effects, under Ink scatter): 0%–200%, how far the grains scatter",
        "Cover dust gains depth: grains grow larger, faster and softer as they rise towards you, most of all lying flat; they thin out away from the cover instead of blurring into a gray haze",
        "Every strength setting is now a slider in 5% steps: drag it, tap the scale, or nudge it with − and +",
        "Setting descriptions show up to three lines instead of being cut off",
    )),
    Release("0.20.0", "2026-12-05", listOf(
        "“墨点律动”改为“墨韵律动”：不再满屏噪点，改为屏幕四周一圈淡淡的墨晕随音乐呼吸，鼓点时向里晕开；中间的内容保持干净",
        "墨迹消散改为整体同时溶解：不再由外向内推进，只是外缘溶解得更重、飘得更远；离开和出现都一样",
        "凝聚效果加强：新内容的墨粒从更远处聚拢过来，和消散一样明显",
        "图片的溶解颗粒改为一个像素，更细；向外飘散的墨粒更多，并留出更大的空间不被裁掉",
        "墨迹随方位：图片也顺着重力飘落；平放时每个元素以自己为中心透视地沉入纸面（新内容从上方落下），越深越虚",
        "封面粒子：范围缩小成紧贴封面的一圈，越靠近越密；颜色取自封面边缘；四个方向之间不再有分界线；帧率拉满，晃动手机的反应更快",
        "播放页的抽屉里，加到歌单和返回菜单时内容会过渡变化，抽屉高度跟着平滑变化",
        "修复桌面歌词边框变大变小时里面的文字抖动",
        "歌单很长时点歌不再卡顿：播放队列不再在主线程反复解析整张歌单，也不再把每首歌的详情塞给系统的媒体会话（长歌单会超出系统传输上限）；播放进度单独保存，不再每隔几秒重写整个队列",
    ), listOf(
        "Ink pulse is now a faint wash of ink round the screen's edges that breathes with the music and blooms inwards on the beat; the content in the middle stays clean",
        "The ink dissolve now works on the whole element at once instead of moving in from the edge: the rim simply dissolves harder and flies further, leaving and arriving alike",
        "Gathering is stronger again: the new content's grains come together from further away, as visibly as the old ones leave",
        "Pictures dissolve in single-pixel grains, and more of them drift outwards, with room enough not to be cut off",
        "Ink follows the phone: pictures fall with gravity too; lying flat, each element sinks into the paper in perspective about its own middle (new content comes down from above), blurring with depth",
        "Cover dust: a tighter ring that is densest against the cover, coloured from the cover's own edge, with no seams between the four sides; full frame rate and a quicker response to shaking",
        "In the player's drawer, adding to a playlist and going back to the menu now change in place, the drawer's height following smoothly",
        "Fixed the desktop lyric's words twitching while its frame grew or shrank",
        "No more stutter when playing from a long playlist: the queue is no longer decoded again and again on the main thread, and songs' details no longer go to the system media session (long playlists overflowed it); the position is saved on its own instead of rewriting the whole queue every few seconds",
    )),
    Release("0.19.0", "2026-12-05", listOf(
        "“墨痕光团”改为“墨点律动”：不再画圆形光晕，改为背景里细密的墨色噪点随音乐节奏起伏、流动，鼓点处有一部分噪点重新落下",
        "封面粒子重做：像太阳表面的日冕，最里层紧贴封面，墨粒不断升起、向外飘散、渐渐变淡；颗粒和文字消散的颗粒一样细，数量多得多；倾斜和晃动手机会把它们带偏",
        "墨迹随方位重做：手机的每个角度都实时算出各自的飘落方式，不再分几档；图片和文字飘移的距离大幅增加，能看出是朝一个方向飘去；平放时每个元素各自围绕自己的中心沉入纸面",
        "图片和文字的墨迹消散统一：都从外缘开始溶解，外周最分散、内部最晚消失，凝聚时反过来；图片里不再有大块的溶解块",
        "新增强度调节：墨点律动、墨迹随方位、封面粒子各自可以在 25%–200% 之间调整",
        "歌词页返回回到封面页，不再直接退出播放页",
        "切换页面时，按下的反馈动画会继续播放，直到被刷屏扫过，不再被立即清除",
        "修复圆形头像下面的白色方块（触顶、触底回弹时还会跟不上），以及未加载图片下的白块",
        "修复切歌时封面和标题的墨迹过渡被打断、直接跳成新内容",
    ), listOf(
        "Ink glow is now Ink pulse: no more round glows; the fine ink grain behind the page swells and drifts with the music's beat, and part of it falls anew on each beat",
        "Cover dust redone: like a sun's corona, a dense layer clings to the cover and grains keep rising off it, drifting outwards and fading; as fine as the grain of dissolving text, and many more of them; tilting or shaking the phone carries them off",
        "Ink follows the phone redone: every angle of the phone gives its own fall, worked out live (no more steps); pictures and text travel much further, visibly drifting one way; lying flat, each element sinks into the paper about its own centre",
        "Pictures and text dissolve the same way: from the rim inwards, most scattered at the edge and the middle last, and the other way round when they gather; no more large blocks in pictures",
        "New strength settings: Ink pulse, Ink follows the phone and Cover dust can each be set from 25% to 200%",
        "Back from the lyrics returns to the cover page instead of leaving the player",
        "When pages change, a press keeps playing until the refresh sweeps over it instead of being wiped at once",
        "Fixed a white square under round avatars (lagging behind when the list bounced at the top or bottom) and under pictures not loaded yet",
        "Fixed the ink change of the cover and title being cut short when the song changes, jumping straight to the new one",
    )),
    Release("0.18.0", "2026-12-04", listOf(
        "新增“墨痕光团”（个性设置 › 趣味）：背景里几团淡淡的墨色光晕，随音乐节奏缓缓收缩、流动",
        "新增“墨迹随方位”：墨迹消散和出现时，墨粒顺着手机的倾斜方向立体地落下，平放时沉入纸面，晃动时带着惯性",
        "新增“封面粒子”（电子纸）：播放时墨粒从封面边缘脱落、向外飘散，越远越稀疏；转动或晃动手机会改变它们的去向",
        "触摸反馈加强：电子纸的墨点涟漪改为一整片平滑过渡，不再一圈一圈分层；修复点得很快时没有反馈",
        "小部件修复：电子纸和灰阶液晶下整块显示成黑色的问题；刚放上时按当前屏幕风格显示，不再先显示电子纸配色；预览和首帧文字颜色正确；封面方块的播放键垫上圆形底；点封面直接打开播放页",
        "桌面歌词：点一下歌词，下方展开控制按钮（上一首、播放/暂停、下一首、关闭），几秒后自动收起",
        "修复桌面歌词切换时的抽搐：旧的一句不再被挤得换行、出现省略号，窗口也不再跟着来回缩放",
        "桌面歌词无底色模式改用真正的描边，边缘不再出现重影和缺口",
        "修复图片显出、墨迹溶解和快速滑动（动态模糊）时封面变成黑白（未开“图片墨色”时）",
    ), listOf(
        "New Ink glow (Personal › Fun): a few faint glows of ink behind the page, slowly swelling and drifting with the music's beat",
        "New Ink follows the phone: when ink dissolves and gathers, its grains fall the way the phone is tilted, in depth, sinking into the paper when flat, with inertia when shaken",
        "New Cover dust (e-paper): while music plays, ink grains come off the cover's edges and drift outwards, sparser further out; turning or shaking the phone changes where they go",
        "Stronger touch feedback: the e-paper ink ripple is one smooth field instead of rings; quick taps now always show it",
        "Widget fixes: no longer a black slab on the e-paper and gray LCD screens; shown in the current screen style from the start; correct text colours in the preview and first frame; the cover tile's play key sits on a disc; tapping the cover opens the player",
        "Desktop lyric: tap it to unfold the controls (previous, play / pause, next, close) under it; they fold away after a few seconds",
        "Fixed the desktop lyric twitching on each line: the old line is no longer squeezed into a wrap or an ellipsis, and the window no longer resizes back and forth",
        "Desktop lyric without a background: a real outline round the words, no more doubled or broken edges",
        "Fixed covers turning gray while appearing, dissolving or scrolling fast with motion blur (with Ink on images off)",
    )),
    Release("0.17.0", "2026-12-04", listOf(
        "新增“显示大小”（设置 › 个性设置）：可自定义应用内的 DPI，带实时预览，点“应用”后生效；调小后大屏手机也能用上平板布局",
    ), listOf(
        "New Display size (Settings › Personal): set the app's own DPI with a live preview, applied with a key; going lower can bring the tablet layout to a large phone",
    )),
    Release("0.16.8", "2026-12-03", listOf(
        "平板右侧的播放控制改为和播放页一样的五个键（模式、上一首、播放、下一首、播放列表），左右对称，播放键居中",
    ), listOf(
        "The tablet panel's controls are the player's five keys (mode, previous, play, next, queue), symmetric with play in the middle",
    )),
    Release("0.16.7", "2026-12-03", listOf(
        "滑动歌词选句：点播放后从线对着的那一句开始（之前会从偏下的一句开始，线旁的时间也不对）",
        "歌词线上的播放键在暂停时也会开始播放",
        "刚打开 App、还没按播放时，拖动进度条或点歌词也能跳转（之前没反应）",
    ), listOf(
        "Picking a line by dragging the lyrics: play starts from the line under the guide (it started a line further down, and the time beside the guide was wrong)",
        "The play key on the lyric guide also starts playback when paused",
        "Right after opening the app, before pressing Play, the progress bar and lyrics can seek (they did nothing)",
    )),
    Release("0.16.6", "2026-12-03", listOf(
        "修复下载一直“等待下载”不开始：开着 VPN、连有线网时也能下载；“只在 Wi-Fi 下下载”改为只避开移动数据",
        "关闭“只在 Wi-Fi 下下载”后，正在等待的下载立即开始",
        "用移动数据时，等待中的下载会提示在等 Wi-Fi；下载失败的歌点一下即可重试",
    ), listOf(
        "Fixed downloads stuck on “Waiting”: they now run behind a VPN or on Ethernet; “Wi-Fi only” now just avoids mobile data",
        "Turning off “Download on Wi-Fi only” starts waiting downloads at once",
        "On mobile data, waiting downloads say they wait for Wi-Fi; tap a failed download to retry",
    )),
    Release("0.16.5", "2026-12-03", listOf(
        "电子纸图片显现改为更细的墨粒，深色先落、浅色后到，像文字一样从墨里浮现（之前是粗颗粒的均匀溶解）",
        "暂时离开再回来时停在原处：看回复、进播放页、从歌手点开专辑后返回，列表还在刚才的位置",
        "返回或切换标签离开的页面，下次打开从头开始，不再记住旧的位置",
        "灰阶液晶开启真实屏幕时，回弹过程中文字不再变粗变糊",
    ), listOf(
        "E-ink pictures appear in finer ink grain, dark tones first and light ones last, coming out of the ink like text (it was an even, coarse dissolve)",
        "Coming back from a short visit keeps your place: back from replies, the player, or an album opened from an artist, the list is where you left it",
        "A page you left by going back or switching tabs opens from the top next time",
        "Gray LCD with true screen: text stays sharp during edge bounces",
    )),
    Release("0.16.4", "2026-12-03", listOf(
        "触底回弹后立刻反向滑动不再卡住，也不会在没到边的地方出现反向回弹",
        "回弹不再越过原位，回弹过程中文字不再变粗变糊（滑到边缘时动态模糊立即关闭）",
        "很快的轻点也能看到完整的点击效果",
    ), listOf(
        "Swiping the other way right after an edge bounce no longer gets stuck or bounces where there is no edge",
        "Bounces no longer swing past the rest position, and text stays sharp while bouncing (motion blur stops at the ends)",
        "Very quick taps show the full press effect",
    )),
    Release("0.16.3", "2026-12-03", listOf(
        "旋转屏幕、折叠屏展开或调整分屏大小时，停留在当前页面（之前会回到首页）",
        "平板竖屏的灰阶液晶播放页改为两列：正在播放和队列在左，歌词占满右侧（之前歌词被挤成窄条，每句折成好几行）",
        "灰阶液晶的时间、序号统一字体和字号（之前带 0 的数字会大一号）",
        "平板右侧的正在播放面板在空白处显示“接下来”要播的歌，点一下即可播放",
        "设置里的屏幕选项在平板和横屏下不再放得很大",
        "段码屏横屏时顶部状态栏不再重叠",
        "宽屏播放页去掉重复的播放模式和播放列表按钮；灰阶液晶面板的边框贴合封面",
        "电子纸歌词换行更均衡，不再把最后一个字单独折到下一行",
    ), listOf(
        "Rotating, unfolding or resizing a split screen keeps the current page (it used to go back to Home)",
        "Gray LCD player on an upright tablet uses two columns: now playing and the queue on the left, lyrics on the right (lyrics were a narrow strip with lines broken every few characters)",
        "Gray LCD times and numbers share one font and size (numbers with a 0 used to be a size larger)",
        "The tablet now-playing panel lists what plays next in its empty space; tap one to play it",
        "The screen choices in Settings no longer grow huge on tablets and in landscape",
        "The segment display status row no longer overlaps in landscape",
        "Wide player without duplicate play-mode and queue keys; the gray LCD panel frame fits the cover",
        "E-ink lyrics wrap in balanced lines instead of leaving the last character alone on the next line",
    )),
    Release("0.16.2", "2026-12-03", listOf(
        "到顶 / 到底的手感统一：手指拉过头时页面跟手移动，松手后带着松手的速度像弹簧一样弹回（电子纸也一样，同时出墨迹波纹）",
        "回弹途中手指按上去会直接接住页面，从当前位置继续拖，不再和动画打架",
        "修复：灰阶液晶等模式下回弹有时卡在半路，并让文字看起来发糊（页面现在只停在整像素上，并且一定回到原位）",
    ), listOf(
        "One feel at the top and bottom: pulled past the end the page follows the finger, and on release it springs back carrying the release speed (on e-ink paper too, with the ink wave)",
        "A finger landing during a bounce catches the page where it is and keeps dragging from there, instead of fighting the animation",
        "Fixed: the bounce sometimes stopped half way (gray LCD and others), making text look blurred; the page now always returns and only rests on whole pixels",
    )),
    Release("0.16.1", "2026-12-03", listOf(
        "修复：搜索结果里切换单曲 / 歌单 / 歌手 / 专辑会闪退",
        "搜索时加载动画不再卡住：网络数据的解密和解析移出主线程（所有页面都受益）",
        "搜索结果改为逐行加载，出现时只有屏幕内的几行做入场过渡，不再整页一起处理，明显更顺",
        "滑动到顶或到底时仍有速度，页面会像弹簧一样冲出一点再弹回，同时播放触底动画",
        "列表滚动中加载出来的封面改为快速淡入，滚动更流畅",
        "动态模糊再调弱一些",
    ), listOf(
        "Fixed: switching between Songs / Playlists / Artists / Albums in search results crashed",
        "The loading animation no longer freezes while searching: decrypting and parsing network data moved off the main thread (every page benefits)",
        "Search results load row by row and only the rows on screen play the entrance, so results appear much more smoothly",
        "Reaching the top or bottom with speed left, the page springs past the edge and back, with the edge effect",
        "Covers that load while a list is scrolling fade in quickly, for smoother scrolling",
        "Motion blur is a little weaker",
    )),
    Release("0.16.0", "2026-12-02", listOf(
        "应用内的 Monaria 图标（关于页、开屏）换成新图标，电子纸、灰阶液晶、段码屏各有自己的画法",
        "修复：真实屏幕下图片在过渡动画中变成黑白",
        "列表加载完成只过渡一次（之前会先闪出内容再过渡一遍），图片多的页面切换更快更顺；搜索时不再闪现“没有找到”",
        "图片第一次出现时和文字一样墨迹消散：占位图散去的同时图片凝聚出来",
        "播放页的前奏三个点放大并上下居中",
        "睡眠检测与定时关闭更稳定；移除桌面小组件后不再在后台更新，封面加载失败会自动重试",
    ), listOf(
        "The Monaria mark in the app (About, splash) uses the new icon, drawn in each display mode's own way",
        "Fixed: pictures turning black and white during transitions with true screen on",
        "Lists change once when they finish loading (they used to pop in and then change again), so pages full of covers switch faster; no more \"Nothing found\" flash while searching",
        "Pictures first appear with the same ink dissolve as text: the placeholder scatters while the picture gathers",
        "Bigger, vertically centred count-in dots on the player page",
        "Steadier sleep detection and sleep timer; widgets stop updating once removed, and a failed cover is retried",
    )),
    Release("0.15.0", "2026-12-02", listOf(
        "前奏倒数单独显示：三个点切换时没有特效，第一句开始时直接消失，期间不显示翻译；歌词页的点放大，后面的歌词照常显示",
        "修复：前奏时进入歌词页没有歌词；墨水屏进入播放页时播放时间显示 0:00",
        "修复：进入歌单时偶尔出现百叶窗条纹；点按效果遇到刷屏会被冻住；首页进入歌单时问候语左边出现返回键",
        "电子纸点按改为安卓 12 式的颗粒涟漪，没有灰底",
        "歌词拖动时模糊到清晰的过渡更平滑，非当前句也有墨粉效果",
        "桌面歌词可显示翻译",
        "新增四种桌面小组件：迷你、播放条、歌词卡片、封面",
        "应用图标与通知图标按 Material Design 3 规范重新设计",
        "修复：逐字歌词唱到一半时整行轻微抖动",
        "抽屉改为整块从底部滑上来（不再先渐显），动画曲线更顺滑；开屏结束、切换显示模式、频谱等动画改为跟随屏幕刷新率，高刷屏上不再卡顿",
    ), listOf(
        "The intro count-in stands alone: dots switch without effects and vanish when the first line starts, no translation meanwhile; bigger dots on the lyric page, later lines stay visible",
        "Fixed: no lyrics when opening the lyric page during an intro; e-ink player showing 0:00 on open",
        "Fixed: occasional blind stripes when opening a playlist; tap marks frozen by a refresh; a back key next to the greeting when leaving Home",
        "E-ink taps now ripple in fine grains like Android 12, with no gray fill",
        "Smoother blur-to-sharp while dragging lyrics; toner texture on every line",
        "Desktop lyrics can show translations",
        "Four home-screen widgets: mini, bar, lyric card, cover",
        "App and notification icons redesigned to Material Design 3",
        "Fixed: word-by-word lyrics making the whole line jitter",
        "Sheets slide up from the bottom in one piece (no fade first) on a smoother curve; the splash exit, display-mode switch, spectrum and other animations follow the screen's refresh rate, no stutter on high-refresh screens",
    )),
    Release("0.14.0", "2026-12-02", listOf(
        "电子纸的点按效果改为水墨晕开，边缘为纸面颗粒，范围严格限于控件内",
        "歌词：模糊淡出到清晰的过程改为平滑过渡；当前句的着重显示随滚动渐入渐出；前奏倒数时不显示歌词",
        "段码屏换行的歌词每行居中；灰阶液晶的粗体数字不再填满内部",
        "动态模糊大幅减弱，只在快速滚动时出现",
        "三种显示模式的显示设置分别保存",
        "灰阶液晶新增“彩色像素”",
        "桌面歌词样式：边框、底色、透明度、字号、宽度与配色可调",
        "刷屏与墨迹消散只作用于真正变化的区域，播放时序号变为 ♪ 也有过渡；刷屏时进度条、滚动标题等动画不再停住",
        "封面只在第一次出现时播放显出动画（电子纸为墨迹凝聚），刷新数据时不再闪白重播；电子纸封面不再带墨粉纹理",
        "电子纸底部不再边缘溶解；底栏长歌名与时间拉开距离，滚动文字右端渐隐",
        "重新打开歌单从顶部开始；去掉歌单里重复的搜索按钮",
        "新的应用图标与通知栏图标；关于页新增更新日志",
    ), listOf(
        "E-ink taps spread like an ink wash with a paper-grain rim, kept strictly inside the control",
        "Lyrics: the blur clears smoothly; the current line's emphasis eases in and out with the scroll; no lyrics while the intro count-in runs",
        "Wrapped segment-display lyrics are centred line by line; bold LCD digits keep their counters open",
        "Much lighter motion blur, only while scrolling fast",
        "Display settings are kept separately for each display mode",
        "Gray LCD: new colour pixels option",
        "Desktop lyric style: frame, background, opacity, size, width and colours",
        "Page scans and ink morphs touch only what really changed, the number turning into ♪ included; progress bars and scrolling titles keep moving during a scan",
        "Covers reveal only the first time they appear (ink gathering on e-ink) and never flash white when data refreshes; no toner texture on e-ink covers",
        "No dissolve at the bottom edge on e-ink; long titles in the mini player keep clear of the time and fade at the right end",
        "Playlists open at the top again; the duplicate search key in playlists is gone",
        "New app and notification icons; a changelog on the About page",
    )),
    Release("0.13.0", "2026-12-02", listOf(
        "常驻通知、通知栏与锁屏歌词、睡眠检测",
    ), listOf(
        "Persistent notification, lyrics in the notification and on the lock screen, sleep detection",
    )),
    Release("0.12.0", "2026-12-02", listOf(
        "页面状态按路由保留，返回键先回首页再退出",
        "歌词前奏倒数、平滑滚动、长句换行、逐行卡拉 OK",
        "长标题滚动、下拉刷新、边缘溶解、动态模糊、真仿真",
        "首页栏目可自定义；桌面歌词；音频输出切换；歌名翻译",
    ), listOf(
        "Pages keep their state; Back returns Home before leaving",
        "Lyric count-in, smooth glide, wrapped long lines, line-by-line karaoke",
        "Scrolling long titles, pull to refresh, edge dissolve, motion blur, device simulation",
        "Custom home sections; desktop lyrics; output switcher; translated song names",
    )),
    Release("0.11.0", "2026-11-28", listOf(
        "电子纸局部刷新：只刷新变化的区域，打断时冻结并重新刷屏",
    ), listOf(
        "E-ink partial refresh: only the changed area refreshes; an interrupted scan freezes and starts again",
    )),
    Release("0.10.0", "2026-11-27", listOf(
        "应用更名为 Monaria；新的品牌标志",
        "各显示模式的过度滚动、按压反馈与滚动条",
    ), listOf(
        "The app is now Monaria, with a new mark",
        "Per-mode overscroll, press feedback and scrollbars",
    )),
    Release("0.1.0", "2026-11-24", listOf(
        "电子纸、灰阶液晶与段码点阵三种显示模式",
    ), listOf(
        "Three display modes: e-ink, gray LCD, segment dot matrix",
    )),
)

/** 关于 › 更新日志. */
@Composable
fun ChangelogPage(nav: Nav) {
    val ink = LocalInk.current; val p = ink.palette
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp), refreshable = false) {
        item { PageHeader(nav, tx("更新日志")) }
        CHANGELOG.forEachIndexed { i, r ->
            item {
                Column(Modifier.fillMaxWidth().padding(top = if (i == 0) 8.dp else 22.dp)) {
                    Row(Modifier.fillMaxWidth().rule(if (i == 0) p.fg else p.ln).padding(bottom = 6.dp), verticalAlignment = androidx.compose.ui.Alignment.Bottom) {
                        Txt(r.version, 17.sp, weight = FontWeight.Bold, family = if (ink.isA) InkFonts.serif else ink.textFamily, modifier = Modifier.weight(1f))
                        Txt(r.date, 11.sp, color = p.mu, family = if (ink.isA) InkFonts.serif else ink.textFamily)
                    }
                    (if (Lang.en) r.en else r.zh).forEach { line ->
                        Row(Modifier.fillMaxWidth().padding(top = 7.dp)) {
                            Txt(if (ink.isA) "·" else "-", 13.sp, color = p.mu, modifier = Modifier.width(14.dp))
                            Txt(line, 13.sp, maxLines = 6, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        item { Spacer(Modifier.height(28.dp)) }
    }
}
