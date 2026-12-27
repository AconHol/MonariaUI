package ink.music.ui

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ink.music.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What ended the app: an exception, no answer for five seconds, a native crash, the system; or fonts that did not unpack. */
enum class CrashKind { CRASH, ANR, NATIVE, KILLED, FONTS }

/** One record. [cause] is the first line of its file, [text] the rest. */
data class CrashRecord(val id: String, val at: Long, val kind: CrashKind, val cause: String, val text: String)

/**
 * The last [KEEP] crashes, on this phone only: a file each (`<time>-<kind>.txt`), left out of backups. They leave the phone
 * when the user exports them (调试信息 → 崩溃日志), and what could identify an account or a file is taken out before
 * anything is written ([scrubbed]). Traces of a release build are read with the mapping file kept next to its APK.
 */
object CrashLog {
    private const val KEEP = 10
    private const val LIMIT = 64 * 1024
    private val FAULTS = setOf(4, 5, 6, 7, 8, 11, 31)   // SIGILL, TRAP, ABRT, BUS, FPE, SEGV, SYS
    private val stored = MutableStateFlow<List<CrashRecord>>(emptyList())
    val records = stored.asStateFlow()

    private fun dir(ctx: Context) = File(ctx.noBackupFilesDir, "crashes")

    /**
     * From the moment the main screen is made until it has been up for a while (MainActivity). A crash in between may
     * well happen at every start, and then nobody gets to the page with this log.
     */
    @Volatile var opening = false

    /** As early as possible in every process. The system's own handler still runs after this one. [onFailedStart]: see [opening]. */
    fun install(ctx: Context, onFailedStart: () -> Unit = {}) {
        val system = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(ctx, CrashKind.CRASH, System.currentTimeMillis(), root(error), thread.name, trace(error)) }
            if (opening) runCatching(onFailedStart)
            system?.uncaughtException(thread, error)
        }
    }

    /** At the start, in the background: what the system noted since the last start, then the list. */
    fun start(ctx: Context) {
        Thread({
            runCatching { if (Build.VERSION.SDK_INT >= 30) readExits(ctx) else readCrashBuffer(ctx) }
            load(ctx)
        }, "crash-log").start()
    }

    /** Something that went wrong without ending the app. */
    fun record(ctx: Context, kind: CrashKind, error: Throwable) {
        runCatching { write(ctx, kind, System.currentTimeMillis(), root(error), Thread.currentThread().name, trace(error)) }
        load(ctx)
    }

    fun clear(ctx: Context) {
        files(ctx).forEach { it.delete() }
        load(ctx)
    }

    /** All records in one text file, for the share sheet. */
    fun export(ctx: Context): File {
        val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        return File(dir, "monaria-crash-log.txt").apply { writeText(records.value.joinToString("\n\n" + "=".repeat(60) + "\n\n") { "${it.kind} ${it.cause}\n${it.text}" }) }
    }

    private fun files(ctx: Context) = dir(ctx).listFiles { f -> f.name.endsWith(".txt") }.orEmpty().sortedByDescending { it.name }

    /** Reads the list again. */
    @Synchronized fun load(ctx: Context) {
        val files = files(ctx)
        files.drop(KEEP).forEach { it.delete() }
        stored.value = files.take(KEEP).mapNotNull { f ->
            runCatching {
                val (at, kind) = f.nameWithoutExtension.split('-')
                val text = f.readText()
                CrashRecord(f.name, at.toLong(), CrashKind.valueOf(kind), text.substringBefore('\n'), text.substringAfter('\n'))
            }.getOrNull()
        }
    }

    private fun write(ctx: Context, kind: CrashKind, at: Long, cause: String, where: String, details: String) {
        val dir = dir(ctx).apply { mkdirs() }
        val app = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        val code = app?.let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else @Suppress("DEPRECATION") it.versionCode.toLong() }
        val head = listOf(
            cause,
            "Monaria ${app?.versionName} ($code) ${ctx.packageName}, screen ${ctx.getSharedPreferences("ui", Context.MODE_PRIVATE).getString("theme", "A")}",
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(Date(at)),
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}, ${Build.SUPPORTED_ABIS.firstOrNull()}",
            where, "",
        ).joinToString("\n")
        File(dir, "%013d-%s.txt".format(Locale.ROOT, at, kind)).writeText(head + "\n" + scrubbed(shortened(details)))
    }

    private fun root(error: Throwable): String = generateSequence(error) { it.cause }.take(20).last().javaClass.name.substringAfterLast('.')

    private fun trace(error: Throwable): String {
        val running = (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 1000
        return "$running s after start\n" + StringWriter().also { w -> PrintWriter(w).use(error::printStackTrace) }
    }

    /** Both ends of a long trace: the first exception is at the top, its cause at the bottom. */
    private fun shortened(s: String) = if (s.length <= LIMIT) s else s.take(LIMIT * 3 / 4) + "\n…\n" + s.takeLast(LIMIT / 4)

    /** The time of the last thing read. Nothing from before this version was installed: the record would name the wrong one. */
    private fun seen(ctx: Context) = maxOf(runCatching { File(dir(ctx), "seen").readText().toLong() }.getOrDefault(0L), ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime)
    private fun saw(ctx: Context, at: Long) { dir(ctx).mkdirs(); File(dir(ctx), "seen").writeText(at.toString()) }

    /**
     * Android 8 to 10 keep no list of what ended an app. A native crash is still in the system log's crash buffer, where an
     * app may read the lines of its own processes (no permission needed). No answer and an end by the system leave nothing.
     */
    private fun readCrashBuffer(ctx: Context) {
        val log = ProcessBuilder("logcat", "-d", "-b", "crash", "-v", "epoch").redirectErrorStream(true).start()
        val text = try { log.inputStream.bufferedReader().use { it.readText() } } finally { log.destroy() }
        val from = seen(ctx)
        val found = nativeCrashes(text).filter { it.at > from }
        for (c in found.takeLast(KEEP)) write(ctx, CrashKind.NATIVE, c.at, c.cause, "crash buffer", c.text)
        found.maxOfOrNull { it.at }?.let { saw(ctx, it) }
    }

    internal class NativeCrash(val at: Long, val cause: String, val text: String)
    private val LINE = Regex("""\s*(\d+)\.(\d{3})\d*\s+(\d+)\s+\d+ \w DEBUG\s*: (.*)""")
    private val REGISTERS = Regex("""\s*(\w{2,6}\s+[0-9a-f]{8,16}\s*)+""")

    /** The system's reports of native crashes in [log] (`logcat -v epoch`), without the registers: they hold pieces of the app's memory. */
    internal fun nativeCrashes(log: String): List<NativeCrash> {
        val lines = log.lineSequence().mapNotNull { LINE.matchEntire(it)?.destructured }.toList()
        return lines.groupBy { (_, _, reporter) -> reporter }.values.map { of ->
            val text = of.map { it.component4().trimEnd() }.filterNot { it.isEmpty() || it.startsWith("***") || REGISTERS.matches(it) }
            val signal = text.firstOrNull { it.startsWith("signal ") }?.substringBefore(", code")
            NativeCrash(of.first().let { (s, ms) -> s.toLong() * 1000 + ms.toLong() }, signal ?: text.firstOrNull().orEmpty().take(80), text.joinToString("\n"))
        }.sortedBy { it.at }
    }

    @RequiresApi(30)
    private fun readExits(ctx: Context) {
        val from = seen(ctx)
        val exits = ctx.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(ctx.packageName, 0, 16)
            .filter { it.timestamp > from && it.processName.orEmpty().startsWith(ctx.packageName) }   // not the web view's own processes
        for (exit in exits) {
            val kind = when (exit.reason) {
                ApplicationExitInfo.REASON_ANR -> CrashKind.ANR
                ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> CrashKind.NATIVE
                // some systems report a native crash as the signal that ended the app; signal 9 is an ordinary end
                ApplicationExitInfo.REASON_SIGNALED -> if (exit.status in FAULTS) CrashKind.NATIVE else continue
                // out of the background is everyday life; in sight or playing music is not
                ApplicationExitInfo.REASON_LOW_MEMORY, ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE ->
                    if (exit.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) CrashKind.KILLED else continue
                else -> continue   // an exception is recorded when it happens; the rest is the user or an update
            }
            // the system's own dump of the threads. A native crash's is left alone: it holds pieces of the app's memory.
            val threads = if (kind == CrashKind.ANR) runCatching { exit.traceInputStream?.bufferedReader()?.use { it.readText() } }.getOrNull()?.let(::mainFirst) else null
            val state = "reason ${exit.reason}, status ${exit.status}, importance ${exit.importance}, memory ${maxOf(exit.pss, exit.rss) / 1024} MB"
            val note = exit.description?.trim().orEmpty()   // some systems give an empty one instead of none
            val cause = if (note.isEmpty() && kind == CrashKind.NATIVE && exit.status > 0) "signal ${exit.status}" else scrubbed(note.lineSequence().first().take(80))
            write(ctx, kind, exit.timestamp, cause, state, listOfNotNull(note.ifEmpty { null }, threads).joinToString("\n\n"))
        }
        exits.maxOfOrNull { it.timestamp }?.let { saw(ctx, it) }
    }

    /** The main thread's part of a thread dump on top, the others after it. */
    internal fun mainFirst(dump: String): String {
        val at = dump.indexOf("\"main\"").takeIf { it >= 0 } ?: return dump
        val end = dump.indexOf("\n\n", at).takeIf { it >= 0 } ?: dump.length
        return dump.substring(at, end) + "\n\n" + dump.substring(0, at) + dump.substring(end).trimStart()
    }
}

private val scrubRules = listOf(
    Regex("""(https?://[^\s?#"'<>]+)[?#][^\s"'<>]*""") to "$1?…",
    Regex("""(?i)\b(set-cookie2?|cookie|authorization)(\s*[=:]\s*)[^\n]+""") to "$1$2…",
    Regex("""(?i)([\w-]*(?:MUSIC_U|MUSIC_A|csrf|token|secret|password|passwd|musickey|keyst|openid|unionid|deviceid|userid|uin)[\w-]*)("?\s*[=:]\s*"?)[^\s;,&"')}\]]+""") to "$1$2…",
    Regex("""(/storage/|/sdcard/|/mnt/media_rw/)[^"'\n:]*""") to "$1…",
    Regex("""[\w.+-]+@[\w-]+(\.[\w-]+)*\.[A-Za-z]{2,}\b""") to "…@…",
    Regex("""(?<!\d)1[3-9]\d{9}(?!\d)""") to "1…",
)

/** Without what an error message may carry of the user: link parameters, sign-in values, file names, addresses, phone numbers. */
internal fun scrubbed(text: String): String = scrubRules.fold(text) { s, (rule, by) -> s.replace(rule, by) }

// ---------- 崩溃日志 ----------

/** The share sheet with every record in one file. Reads and writes: off the main thread. Null: it could not be written. */
fun shareCrashLog(ctx: Context): android.content.Intent? = runCatching {
    val uri = androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".lyricshare", CrashLog.export(ctx))
    android.content.Intent.createChooser(
        android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION),
        tx("导出崩溃日志")).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
}.getOrNull()

private fun CrashKind.label() = when (this) {
    CrashKind.CRASH -> tx("崩溃")
    CrashKind.ANR -> tx("无响应")
    CrashKind.NATIVE -> tx("原生代码崩溃")
    CrashKind.KILLED -> tx("被系统结束")
    CrashKind.FONTS -> tx("字体解压失败")
}

@Composable
internal fun CrashLogPage(nav: Nav) {
    val ink = LocalInk.current; val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    val list by CrashLog.records.collectAsStateWithLifecycle()
    val rows = rememberLeaving(list) { it.id }
    var opened by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(600); opened = true }
    val time = remember { SimpleDateFormat("MM-dd HH:mm", Locale.ROOT) }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp), refreshable = false) {
        item {
            PageHeader(nav, tx("崩溃日志"))
            SettingRow(tx("导出"), enabled = list.isNotEmpty()) {
                scope.launch {
                    val share = withContext(Dispatchers.IO) { shareCrashLog(ctx) }
                    if (share == null) android.widget.Toast.makeText(ctx, tx("导出失败"), android.widget.Toast.LENGTH_SHORT).show()
                    else ctx.startActivity(share)
                }
            }
            SettingRow(tx("清空"), enabled = list.isNotEmpty()) { scope.launch(Dispatchers.IO) { CrashLog.clear(ctx) } }
        }
        // the note waits until the last row has gone
        if (rows.isEmpty()) item { Appear(enabled = opened) { Txt(tx("没有崩溃记录"), 12.sp, color = ink.palette.mu, modifier = Modifier.padding(vertical = 14.dp)) } }
        items(rows.size, key = { rows[it].key }) { i ->
            val row = rows[i]; val r = row.item
            val appear = remember { opened }
            LeavingRow(row) { Appear(enabled = appear) {
                SettingRow(r.kind.label(), sub = r.cause.ifBlank { null }, value = time.format(Date(r.at))) { nav.go(Route.CrashReport(r.id)) }
            } }
        }
    }
}

@Composable
internal fun CrashReportPage(nav: Nav, id: String) {
    val ink = LocalInk.current; val p = ink.palette
    val list by CrashLog.records.collectAsStateWithLifecycle()
    // kept while the page slides away, also when the list was emptied meanwhile
    val r = remember(id) { list.firstOrNull { it.id == id } }
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val lines = remember(r) { r?.text?.lines().orEmpty() }
    InkLazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = if (ink.isC) 12.dp else pad, vertical = if (ink.isC) 6.dp else 0.dp), refreshable = false) {
        item {
            PageHeader(nav, r?.kind?.label() ?: tx("崩溃日志"))
            SettingRow(tx("复制"), enabled = r != null) { r?.let { clipboard.setText(androidx.compose.ui.text.AnnotatedString("${it.cause}\n${it.text}")) } }
            r?.cause?.takeIf { it.isNotBlank() }?.let { Txt(it, 13.sp, maxLines = 4, weight = FontWeight.SemiBold, modifier = Modifier.padding(top = 14.dp, bottom = 6.dp)) }
        }
        items(lines.size) { i ->
            val line = lines[i]; val frame = line.startsWith("\tat ") || line.startsWith("  at ")
            Txt(line.trim().removePrefix("at ").ifEmpty { " " }, 11.sp, maxLines = 12, color = if (frame) p.mu else p.fg, modifier = Modifier.padding(start = if (frame) 10.dp else 0.dp, top = 2.dp, bottom = 2.dp))
        }
        item { Spacer(Modifier.height(28.dp)) }
    }
}
