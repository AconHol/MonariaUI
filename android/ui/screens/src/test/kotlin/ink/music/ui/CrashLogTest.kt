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
    @After fun restore() { Thread.setDefaultUncaughtExceptionHandler(before); CrashLog.clear(app) }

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
