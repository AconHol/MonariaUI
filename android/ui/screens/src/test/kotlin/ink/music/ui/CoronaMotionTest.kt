package ink.music.ui

import ink.music.ui.theme.CoverCoronaMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The cover's corona (封面粒子, framed and borderless): playing, it spreads out from the cover over about a second;
 * paused, its grains flow back the way they came while it closes in on the cover, and once all of it is in, it stops
 * (nothing of it left standing round the cover); on slow frames it takes the same time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CoronaMotionTest {
    private var now = 1_000_000_000L

    /** [seconds] of frames [frame] s apart; what the last step said (whether it still moves). */
    private fun CoverCoronaMotion.run(playing: Boolean, seconds: Float, frame: Float = 1f / 60f): Boolean {
        var more = true
        repeat(Math.round(seconds / frame)) { now += (frame * 1e9f).toLong(); more = step(now, playing, 2f) }
        return more
    }

    @Test fun spreadsOutWhilePlayingAndDrawsBackInWhenPaused() {
        val m = CoverCoronaMotion()
        m.step(now, true, 2f)
        m.run(true, .5f)
        assertTrue("spreading out (${m.on})", m.on in .4f..0.5f && m.bloom == m.on)
        m.run(true, .7f)
        assertEquals(1f, m.on, 0f); assertEquals(1f, m.bloom, 0f); assertEquals(1f, m.density, 0f)
        assertEquals("the grains flow out at their pace", 1f, m.pace, .001f)
        val t0 = m.time
        m.run(true, .5f)
        assertEquals(.5f, m.time - t0, .01f)
        // paused: the clock turns round (the grains go back the way they came) and the corona closes in
        val t1 = m.time
        assertTrue(m.run(false, .3f))
        assertTrue("flowing back in (${m.time - t1})", m.time < t1 && m.pace < -1f)
        assertEquals(1f - .3f, m.on, .02f)
        assertEquals("still all its grains while it closes in", 1f, m.density, 0f)
        assertFalse("all in after 1 s, and then it stops", m.run(false, .75f))
        assertEquals(0f, m.on, 0f); assertEquals(0f, m.bloom, 0f); assertEquals(0f, m.density, 0f)
        assertTrue("slowing down as the last of it goes in (${m.pace})", m.pace > -1f)
        // and out again
        assertTrue(m.run(true, .2f))
        assertTrue("flowing out again (${m.pace}, ${m.on})", m.pace > .7f && m.on > .15f)
    }

    /**
     * Round the borderless soft edge the tilt pulls the grains gently (under a third of a reach, the corona's .55):
     * most of the way in a third of a second, settled in under three quarters, never past it (no swing back).
     */
    @Test fun softEdgeLeansGentlyWithoutSwinging() {
        val m = CoverCoronaMotion().apply { soft = true }
        m.step(now, true, 2f)
        val from = m.softLeanY
        val want = ink.music.ui.theme.DeviceMotion.fallY * .3f
        assertTrue("it leans less than the corona would ($want)", want < .55f * ink.music.ui.theme.DeviceMotion.fallY)
        val ys = ArrayList<Float>()
        repeat(90) { now += (1e9f / 60f).toLong(); m.step(now, true, 2f); ys += m.softLeanY }
        fun share(i: Int) = (ys[i] - from) / (want - from)
        println("soft lean: from $from to $want; at .33 s ${share(19)}, .7 s ${share(41)}, 1.5 s ${share(89)}")
        assertTrue("most of the way in a third of a second (${share(19)})", share(19) > .6f)
        assertTrue("settled in .7 s (${share(41)})", share(41) > .94f)
        assertTrue("never past it (${ys.maxOf { (it - from) / (want - from) }})", ys.all { (it - from) / (want - from) <= 1.005f })
    }

    @Test fun slowFramesTakeTheSameTime() {
        val m = CoverCoronaMotion()
        m.step(now, true, 2f)
        m.run(true, 1.2f, frame = .2f)
        assertEquals("out in 1.1 s at five frames a second", 1f, m.on, 0f)
        m.run(false, 1f, frame = .2f)
        assertEquals("in by 1 s at five frames a second", 0f, m.on, 1e-4f)
    }
}
