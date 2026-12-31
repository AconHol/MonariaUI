package ink.music.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.media.ImageReader
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import ink.music.core.contract.LyricsRepository
import ink.music.core.model.*
import ink.music.core.testing.FakeBackend
import ink.music.ui.theme.InkTheme
import ink.music.ui.theme.Refresh
import ink.music.ui.theme.runtimeShaders
import ink.music.ui.theme.shaderEffects
import java.nio.ByteOrder
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowSystemProperties

/**
 * On Android 8 and 9 the interface is drawn onto the window itself and changes are cut out by blending: a cut that goes too
 * deep leaves the window without a colour there, which a screen shows black. Reported from tablets (2026-12-22): the lyrics
 * beside the page, and the artist page as its introduction opens. Every frame of both is looked at here, on a tablet.
 * (Its own sandbox: the switch to the older path is read once.)
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w960dp-h600dp-mdpi", instrumentedPackages = ["ink.music.older.sandbox"])
@OptIn(InternalComposeUiApi::class)
class LegacyHolesTest {
    private val w = 960; private val h = 600
    private val picture = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(picture)
    private val pixels = IntArray(w * h)

    private fun find(view: View): ViewRootForTest? = view as? ViewRootForTest
        ?: (view as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
    private fun SemanticsNode.named(text: String): SemanticsNode? =
        if (config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true) this else children.firstNotNullOfOrNull { it.named(text) }

    private fun older() {
        ShadowSystemProperties.override("debug.ink.legacy_screen", "2")
        assertFalse("the older path", runtimeShaders || shaderEffects)
        ShadowChoreographer.setPaused(true); ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    /**
     * A device keeps what a layer drew last until something in it changes. Something that is drawn again by itself while it
     * comes or goes (a long line scrolls) must not leave that moment's grains cut out of it, and of the paper, afterwards.
     */
    @Test fun drawnAgainHalfWayItIsWholeAfterwards() {
        older()
        val w = 200; val h = 80
        val screen = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java)
            .also { it.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar) }.setup().visible()
        val activity = controller.get()
        activity.window.setBackgroundDrawable(null)
        var shown by mutableIntStateOf(0); var moved by mutableIntStateOf(0)
        var cutting = 0; var whole = 0; var dark = 0
        try {
            activity.setContent { InkTheme(AppSettings(theme = ThemeId.A)) { Box(Modifier.size(w.dp, h.dp).background(Color(0xffeeeeee))) {
                Refresh(shown, Modifier.padding(20.dp)) { n ->
                    Box(Modifier.size(120.dp, 40.dp).drawBehind { drawRect(Color(0xff202020 + moved), size = size.copy(width = size.width * (2 + n % 2) / 3)) })
                }
            } } }
            val decor = activity.window.decorView
            /** Drawn by the hardware renderer; how many pixels have no colour. */
            fun holes(): Int {
                val c = screen.surface.lockHardwareCanvas()
                try { assertTrue(c.isHardwareAccelerated); c.drawColor(0, PorterDuff.Mode.CLEAR); decor.draw(c) } finally { screen.surface.unlockCanvasAndPost(c) }
                return screen.acquireNextImage().use {
                    val plane = it.planes[0]; val rows = plane.buffer.order(ByteOrder.LITTLE_ENDIAN)
                    dark = (0 until h).sumOf { y -> (0 until w).count { x -> rows.getInt(y * plane.rowStride + x * 4) and 255 < 128 } }
                    (0 until h).sumOf { y -> (0 until w).count { x -> rows.getInt(y * plane.rowStride + x * 4) ushr 24 < 250 } }
                }
            }
            fun step() { Thread.sleep(1); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32)) }
            repeat(8) { step(); holes() }
            assertEquals("at rest", 0, holes())
            for (moves in 3..18 step 3) {   // however far the change is when it is drawn again
                shown++
                val darks = mutableListOf<Int>()
                val seen = (0 until 45).map { n -> if (n == moves) moved++; step(); holes().also { darks += dark } }
                println("drawn again at $moves: $seen $darks")
                if (seen.any { it > 0 }) cutting++
                if (seen.last() == 0) whole++
            }
        } finally { controller.pause().stop().destroy(); shadowOf(Looper.getMainLooper()).idle(); screen.close() }
        assertEquals("left whole, and never cut through, of 6 changes", 6 to 0, whole to cutting)
    }

    @Test fun nothingIsCutThroughToTheWindow() {
        older()
        org.robolectric.shadows.ShadowBuild.setFingerprint("tablet")   // (the lines do not scroll under the screenshot tests)
        val found = linkedSetOf<String>()
        for ((real, way) in listOf(false to Transition.INK, false to Transition.ANIM, true to Transition.INK)) {
            val fake = FakeBackend(clock = SystemClock::elapsedRealtime, latencyMs = 0)
            runBlocking { fake.settings.update { AppSettings(theme = ThemeId.A, language = AppLanguage.ZH, trueScreen = real, transition = way) } }
            // lines too long for their place scroll, and are drawn again whenever they do: also while they change
            val long = Outcome.Success(Lyrics(lines = List(24) { i -> LyricLine(i * 3000L, 3000, "第 $i 句 " + "很长很长的一句歌词 ".repeat(5), null) }, translation = null, credits = emptyList(), isPureMusic = false))
            val words = object : LyricsRepository by fake.lyrics {
                override suspend fun lyrics(trackId: Long) = long
                override suspend fun lyrics(track: Track) = long
                override suspend fun cachedLyrics(trackId: Long): Cached<Lyrics>? = null
            }
            val b = Backend(fake.auth, fake.user, fake.discover, fake.playlists, fake.catalog, fake.search, words, fake.playback, fake.downloads,
                fake.settings, fake.comments, local = fake.local, sources = fake.sources)
            val controller = Robolectric.buildActivity(ComponentActivity::class.java)
                .also { it.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar) }.setup().visible()
            val activity = controller.get()
            activity.window.setBackgroundDrawable(null)   // what is cut through shows as nothing at all
            try {
                activity.setContent { InkMusicApp(b, entrance = false, nav = Nav(listOf(Route.Home, Route.Artist(ink.music.core.testing.SampleData.tracks.first().artists.first().id, "歌手")))) }
                val decor = activity.window.decorView
                fun step() { Thread.sleep(1); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32)) }
                fun draw() { picture.eraseColor(0); decor.draw(canvas); picture.getPixels(pixels, 0, w, 0, 0, w, h) }
                repeat(60) { step(); if (it % 5 == 0) draw() }
                var looked = 0; var changed = 0; var before = pixels.clone()
                fun watch(what: String, frames: Int = 40) = repeat(frames) { n ->
                    step(); draw(); looked++
                    val holes = pixels.count { it ushr 24 < 250 }
                    if (holes > 0 && found.add("$what, true screen $real, $way: $holes pixels in frame $n".also(::println).substringBefore(':')))
                        java.io.File(System.getProperty("shots.dir"), "legacy_hole_${found.size}.png").apply { parentFile!!.mkdirs() }.outputStream()
                            .use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    if (!pixels.contentEquals(before)) changed++
                    before = pixels.clone()
                }
                fun tap(text: String) {
                    val at = checkNotNull(find(decor)!!.semanticsOwner.unmergedRootSemanticsNode.named(text)) { "no $text" }.boundsInRoot.center
                    val t = SystemClock.uptimeMillis()
                    for ((action, late) in listOf(MotionEvent.ACTION_DOWN to 0L, MotionEvent.ACTION_UP to 40L))
                        MotionEvent.obtain(t, t + late, action, at.x, at.y, 0).let { activity.dispatchTouchEvent(it); it.recycle() }
                }
                watch("at rest", 3)
                for (tab in listOf("简介", "专辑", "热门歌曲")) { changed = 0; tap(tab); watch(tab); assertTrue("$tab opens with a change ($changed)", changed > 3) }
                // the lyrics beside the page, line after line; and whatever draws them again half-way
                fake.playback.toggle()
                changed = 0
                for (line in listOf(3, 4, 8, 5)) { fake.playback.seekTo(line * 3_000L + 100); watch("lyrics", 40) }
                assertTrue("the lyrics change ($changed)", changed > 8)
                println("true screen $real, $way: $looked frames")
            } finally { controller.pause().stop().destroy(); shadowOf(Looper.getMainLooper()).idle() }
        }
        assertEquals("pixels without a colour", emptyList<String>(), found.toList())
    }
}
