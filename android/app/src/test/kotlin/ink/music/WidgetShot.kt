package ink.music

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout
import android.widget.RemoteViews
import org.robolectric.RuntimeEnvironment
import ink.music.core.model.ThemeId
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Draws each widget in each screen style to build/shots (a look at layout and colours; no assertions). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi")
class WidgetShot {
    private val ctx = RuntimeEnvironment.getApplication()
    private val dir = File(System.getProperty("shots.dir") ?: "build/shots").apply { mkdirs() }
    private val d = ctx.resources.displayMetrics.density

    private fun cover(seed: Int): Bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).apply {
        val c = Canvas(this); c.drawColor(Color.HSVToColor(floatArrayOf(seed * 70f % 360, .45f, .55f)))
        c.drawCircle(60f, 50f, 26f, android.graphics.Paint().apply { color = Color.rgb(235, 225, 200) })
    }

    private fun render(rv: RemoteViews, wDp: Int, hDp: Int): Bitmap {
        val parent = FrameLayout(ctx)
        val v = rv.apply(ctx, parent)
        val w = (wDp * d).toInt(); val h = (hDp * d).toInt()
        parent.addView(v, FrameLayout.LayoutParams(w, h))
        parent.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, w, h)
        val pad = (12 * d).toInt()
        return Bitmap.createBitmap(w + pad * 2, h + pad * 2, Bitmap.Config.ARGB_8888).also {
            val c = Canvas(it); c.drawColor(Color.rgb(54, 72, 104)); c.translate(pad.toFloat(), pad.toFloat()); parent.draw(c)
        }
    }

    private fun save(name: String, b: Bitmap) = File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }

    @Test fun widgets() {
        val sizes = listOf(Triple("mini", R.layout.widget_mini, 250 to 70), Triple("bar", R.layout.widget_bar, 320 to 70),
            Triple("card", R.layout.widget_card, 320 to 150), Triple("square", R.layout.widget_square, 150 to 170),
            Triple("lyrics", R.layout.widget_lyrics, 320 to 220))
        for (t in ThemeId.entries) {
            for ((n, layout, wh) in sizes) save("w_${n}_$t", render(Widgets.preview(ctx, layout, t, cover(1), wDp = wh.first, hDp = wh.second), wh.first, wh.second))
            save("w_lyrics_none_$t", render(Widgets.preview(ctx, R.layout.widget_lyrics, t, null, lyrics = false, wDp = 320, hDp = 220), 320, 220))
            save("w_rec_$t", render(Widgets.previewRec(ctx, t, (0..3).map { cover(it + 2) }), 320, 150))
        }
    }
}
