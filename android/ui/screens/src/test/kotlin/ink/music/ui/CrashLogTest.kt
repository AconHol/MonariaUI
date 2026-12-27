package ink.music.ui

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CrashLogTest {
    private val app = RuntimeEnvironment.getApplication()
    private val before = Thread.getDefaultUncaughtExceptionHandler()
    @After fun restore() { Thread.setDefaultUncaughtExceptionHandler(before); CrashLog.opening = false; CrashLog.clear(app) }

    @Test fun aCrashIsWrittenAndTheSystemStillHearsOfIt() {
        val heard = mutableListOf<Throwable>()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> heard += e }
        CrashLog.install(app)
        val error = RuntimeException("while drawing", IllegalStateException("no cover for https://example.invalid/song?id=5&token=abc"))
        Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), error)
        assertEquals(listOf<Throwable>(error), heard)
        assertTrue(CrashLog.records.value.isEmpty())   // the process is about to end; the next start reads it

        CrashLog.load(app)
        val r = CrashLog.records.value.single()
        assertEquals(CrashKind.CRASH, r.kind)
        assertEquals("IllegalStateException", r.cause)
        assertTrue(r.text, r.text.startsWith("Monaria ") && "API 35" in r.text && "while drawing" in r.text && "\tat " in r.text)
        assertTrue(r.text, "https://example.invalid/song?…" in r.text && "abc" !in r.text)

        val exported = CrashLog.export(app).readText()
        assertTrue(exported.startsWith("CRASH IllegalStateException\nMonaria "))
        CrashLog.clear(app)
        assertTrue(CrashLog.records.value.isEmpty())
    }

    @Test fun aCrashWhileOpeningShowsTheReportAtOnce() {
        val order = mutableListOf<String>()
        Thread.setDefaultUncaughtExceptionHandler { _, _ -> order += "system" }
        CrashLog.install(app) { order += "report with ${File(app.noBackupFilesDir, "crashes").list()!!.size}"; error("cannot be shown") }
        fun crash() = Thread.getDefaultUncaughtExceptionHandler()!!.uncaughtException(Thread.currentThread(), NoClassDefFoundError("android/graphics/RuntimeShader"))
        crash()                    // later on the log's own page can be reached
        assertEquals(listOf("system"), order)
        CrashLog.opening = true
        crash()                    // written first, and the system hears of it whatever happens to the report
        assertEquals("system", order.last()); assertTrue(order.toString(), order[1].startsWith("report with ")); assertEquals(3, order.size)
    }

    /** As Android 10 writes it (`logcat -b crash -v epoch`), names and addresses made up. */
    @Test fun nativeCrashesAreReadFromTheSystemLog() {
        val log = """
            --------- beginning of crash
              1798300000.101  3411  3411 E AndroidRuntime: FATAL EXCEPTION: main
              1798300100.508  4056  4056 F DEBUG   : *** *** *** *** *** *** *** *** *** *** *** *** *** *** *** ***
              1798300100.508  4056  4056 F DEBUG   : Build fingerprint: 'a/b/c:10/X/1:user/release-keys'
              1798300100.509  4056  4056 F DEBUG   : pid: 3573, tid: 3590, name: ink-gl  >>> ink.music <<<
              1798300100.509  4056  4056 F DEBUG   : signal 11 (SIGSEGV), code 1 (SEGV_MAPERR), fault addr 0x18
              1798300100.510  4056  4056 F DEBUG   :     rax 0000000000000000  rbx 00007f00aa00bb00  rcx 0000000000000001  rdx 0000000000000000
              1798300100.511  4056  4056 F DEBUG   :     x0  0000007f00aa0011  x1  0000000000000001
              1798300100.512  4056  4056 F DEBUG   : backtrace:
              1798300100.512  4056  4056 F DEBUG   :       #00 pc 0000000000001234  /data/app/ink.music-1/lib/arm64/libmonaria_codec.so (decode+52)
              1798300200.001  4100  4100 F DEBUG   : pid: 3700, tid: 3700, name: ink.music  >>> ink.music <<<
              1798300200.001  4100  4100 F DEBUG   : signal 6 (SIGABRT), code -6 (SI_TKILL), fault addr --------
              1798300200.002  4100  4100 F DEBUG   : Abort message: 'glError'
        """.trimIndent()
        val (first, second) = CrashLog.nativeCrashes(log)
        assertEquals(1798300100508L to "signal 11 (SIGSEGV)", first.at to first.cause)
        assertTrue(first.text, "name: ink-gl" in first.text && "libmonaria_codec.so (decode+52)" in first.text && "***" !in first.text)
        assertFalse(first.text, "00007f00aa00bb00" in first.text || "0000007f00aa0011" in first.text)
        assertEquals("signal 6 (SIGABRT)", second.cause); assertTrue("Abort message: 'glError'" in second.text)
        assertTrue(CrashLog.nativeCrashes("logcat: unknown buffer").isEmpty())
    }

    @Test fun onlyTheLastTenAreKept() {
        val dir = File(app.noBackupFilesDir, "crashes").apply { mkdirs() }
        for (i in 1..13) File(dir, "%013d-CRASH.txt".format(i)).writeText("E$i\ntext")
        File(dir, "%013d-CRASH.txt".format(14)).writeText("")   // the phone went off while it was written
        CrashLog.load(app)
        assertEquals((14 downTo 5).map { "%013d-CRASH.txt".format(it) }, CrashLog.records.value.map { it.id })
        assertEquals(10, dir.list()!!.size)
    }

    @Test fun whatTheSystemNotedIsReadOnce() {
        val installed = app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime
        fun exit(reason: Int, after: Long, importance: Int, text: String?, trace: String? = null, process: String = app.packageName, status: Int = 0) = shadowOf(app.getSystemService(ActivityManager::class.java)).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName(process).setStatus(status).setReason(reason).setTimestamp(installed + after)
                .setImportance(importance).setDescription(text).setTraceInputStream(trace?.byteInputStream()).build())
        val seen = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND; val hidden = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
        exit(ApplicationExitInfo.REASON_ANR, -5, seen, "of the version before")
        exit(ApplicationExitInfo.REASON_ANR, 10, seen, "Input dispatching timed out", "header\n\n\"worker\" prio=5\n  at b\n\n\"main\" prio=5\n  at a\n\n\"last\"\n  at c")
        exit(ApplicationExitInfo.REASON_LOW_MEMORY, 20, hidden, "cached")
        exit(ApplicationExitInfo.REASON_LOW_MEMORY, 30, seen, "playing")
        exit(ApplicationExitInfo.REASON_USER_REQUESTED, 40, seen, "swiped away")
        exit(ApplicationExitInfo.REASON_SIGNALED, 42, seen, null, status = 9)
        exit(ApplicationExitInfo.REASON_SIGNALED, 45, seen, "", status = 11)
        exit(ApplicationExitInfo.REASON_CRASH_NATIVE, 47, seen, "crash", process = "com.android.webview:sandboxed_process0")
        exit(ApplicationExitInfo.REASON_CRASH, 50, seen, "recorded when it happened")
        fun started() { CrashLog.start(app); Thread.getAllStackTraces().keys.filter { it.name == "crash-log" }.forEach { it.join() } }
        started()
        assertEquals(listOf(CrashKind.NATIVE to "signal 11", CrashKind.KILLED to "playing", CrashKind.ANR to "Input dispatching timed out"), CrashLog.records.value.map { it.kind to it.cause })
        val threads = CrashLog.records.value.last().text
        assertTrue(threads, threads.indexOf("\"main\"") < threads.indexOf("header") && "\"worker\"" in threads && "\"last\"" in threads)
        CrashLog.clear(app)
        started()
        assertTrue(CrashLog.records.value.isEmpty())
    }

    @Test fun nothingOfTheUserIsKept() {
        val s = scrubbed("""
            GET https://example.invalid/a/b?uin=12345#top failed
            Cookie: MUSIC_U=00AB; __csrf=77
            {"access_token":"secret-value","musickey": "Q_H_L_x"} MUSIC_U=00CD;
            /storage/emulated/0/Music/歌手 - 歌名.mp3: open failed: ENOENT
            mail someone.else@example.com call 13800138000
        """.trimIndent())
        for (gone in listOf("12345", "00AB", "77", "secret-value", "Q_H_L_x", "00CD", "歌手", "歌名", "someone", "example.com", "13800138000")) assertFalse("$gone in $s", gone in s)
        assertTrue(s, "open failed: ENOENT" in s && "https://example.invalid/a/b" in s)
        // what a trace is read by stays
        val frame = "java.lang.IllegalArgumentException: Key \"1901371647\" was already used\n\tat a.b.c(SourceFile:12)\n\tandroid.view.View@1a2b3c4 song 1901371647 at 1798103856701"
        assertEquals(frame, scrubbed(frame))
    }
}
