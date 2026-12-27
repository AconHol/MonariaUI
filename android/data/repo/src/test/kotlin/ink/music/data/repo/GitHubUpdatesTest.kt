package ink.music.data.repo

import android.content.Context
import ink.music.core.contract.NewVersion
import ink.music.core.contract.UpdateStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class GitHubUpdatesTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("updates-test", Context.MODE_PRIVATE)
    private val server = MockWebServer()
    private var clock = 1_000_000_000_000L
    private val page = "https://github.com/AconHol/MonariaUI/releases/tag/v0.28.10"
    private val file = "https://github.com/AconHol/MonariaUI/releases/download/v0.28.10/Monaria.apk"

    @Before fun start() { prefs.edit().clear().commit(); server.start() }
    @After fun stop() = server.shutdown()

    /** The app started anew. */
    private fun app(installed: String = "0.28.9") =
        GitHubUpdates(prefs, installed, OkHttpClient(), CoroutineScope(Dispatchers.Unconfined), server.url("/latest").toString()) { clock }

    private fun release(tag: String = "v0.28.10", page: String = this.page, assets: String = """{"name":"notes.txt","browser_download_url":"https://github.com/n"},{"name":"Monaria.APK","browser_download_url":"$file"}""") =
        server.enqueue(MockResponse().setBody("""{"tag_name":"$tag","html_url":"$page","draft":false,"assets":[$assets],"body":"x"}"""))

    @Test fun versionsCompareByNumber() {
        assertTrue(later("v0.28.10", "0.28.9")); assertTrue(later("0.29", "0.28.12")); assertTrue(later("1.0.0", "0.99.99")); assertTrue(later("0.28.7.1", "0.28.7"))
        assertFalse(later("0.28.7", "0.28.7")); assertFalse(later("v0.28", "0.28.0")); assertFalse(later("0.28.6", "0.28.7")); assertFalse(later("nightly", "0.28.7"))
        assertFalse(later("99999999999999", "0.28.7-fake"))
    }

    @Test fun aNewVersionIsOfferedOnceAndStaysUntilInstalled() = runBlocking<Unit> {
        release()
        val first = app()
        assertNull(first.opened())   // found while the app is in use: said the next time
        val new = NewVersion("0.28.10", page, file)
        assertEquals(new, first.found.value); assertEquals(UpdateStatus.NONE, first.status.value)
        val request = server.takeRequest()
        assertEquals("Monaria/0.28.9", request.getHeader("User-Agent")); assertNull(request.getHeader("Cookie"))
        assertEquals(new, first.opened())
        val again = app()
        assertEquals(new, again.opened()); again.shown(new); assertNull(again.opened())
        assertEquals(new, app().found.value); assertNull(app().opened())
        assertNull(app("0.28.10").found.value)
        assertEquals(1, server.requestCount)
        // the one after it is offered again
        clock += 24 * 3_600_000L; release("v0.29.0")
        assertNull(app().opened()); assertEquals("0.29.0", app().opened()?.version)
        // taken back by its author: gone here too
        release("v0.28.9"); app().also { it.check(); assertNull(it.found.value); assertEquals(UpdateStatus.NEWEST, it.status.value) }
        assertNull(app().found.value)
    }

    @Test fun asksOnceADayAndSoonerAfterAFailure() = runBlocking<Unit> {
        server.enqueue(MockResponse().setResponseCode(403)); release("0.28.9")
        val app = app()
        app.opened(); assertEquals(UpdateStatus.FAILED, app.status.value)
        clock += 3_599_000L; app.opened(); assertEquals(1, server.requestCount)
        clock += 1_000L; app.opened(); assertEquals(2, server.requestCount); assertEquals(UpdateStatus.NEWEST, app.status.value)
        clock += 23 * 3_600_000L; app.opened(); assertEquals(2, server.requestCount)
        // the clock was a year ahead and is put right
        clock -= 365L * 24 * 3_600_000; release("0.28.9"); app.opened(); assertEquals(3, server.requestCount)
        for (bad in listOf("<html>", "{}", "")) { server.enqueue(MockResponse().setBody(bad)); app.check(); assertEquals(UpdateStatus.FAILED, app.status.value) }
        release(); app.check(); assertNotNull(app.found.value)
        server.shutdown(); app.check()
        assertEquals(UpdateStatus.UNREACHABLE, app.status.value); assertNotNull(app.found.value)
    }

    @Test fun offMeansNoRequestUntilAsked() = runBlocking<Unit> {
        app().setAuto(false)
        val app = app()
        assertFalse(app.auto.value); assertNull(app.opened()); assertEquals(0, server.requestCount)
        release(); app.check()
        assertEquals("0.28.10", app.found.value?.version); assertNull(app.opened())
    }

    @Test fun onlyLinksToGitHubAreTaken() = runBlocking<Unit> {
        release(page = "https://example.com/x"); app().also { it.check(); assertNull(it.found.value); assertEquals(UpdateStatus.FAILED, it.status.value) }
        release(assets = """{"name":"a.apk","browser_download_url":"https://example.com/a.apk"}"""); app().also { it.check(); assertEquals(NewVersion("0.28.10", page, null), it.found.value) }
        release(assets = ""); app().also { it.check(); assertNull(it.found.value?.file) }
    }
}
