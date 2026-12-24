package ink.music.ui.theme

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.PixelFormat
import android.hardware.HardwareBuffer
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A picture of [this] layer, the same pixels as [GraphicsLayer.toImageBitmap], without holding the main thread.
 *
 * toImageBitmap on Android 9+ draws through `Bitmap.createBitmap(Picture)`: the main thread waits while the renderer
 * draws the whole screen (120–170 ms on a slow device), so everything else moving on screen stops for that long at the
 * start of every page change. Here the layer is drawn by the same hardware renderer into an ImageReader's surface
 * (posting it only hands the frame over) and the picture is picked up when it is ready, a frame or two later, while
 * the main thread goes on drawing. The buffer is wrapped as a hardware bitmap as it is: no copy, no conversion.
 * Before Android 10 (no wrappable buffers) and if anything fails, it falls back to toImageBitmap.
 */
suspend fun GraphicsLayer.snapshot(): ImageBitmap? {
    val w = size.width; val h = size.height
    if (w <= 0 || h <= 0) return null
    if (Build.VERSION.SDK_INT >= 29) runCatching { capture29(w, h) }.getOrNull()?.let { return it }
    return runCatching { toImageBitmap() }.getOrNull()
}

@androidx.annotation.RequiresApi(29)
private suspend fun GraphicsLayer.capture29(w: Int, h: Int): ImageBitmap? {
    val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 1,
        HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT)
    try {
        val image = withTimeoutOrNull(2000) {
            suspendCancellableCoroutine<android.media.Image> { cont ->
                reader.setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage() }.getOrNull()?.let { if (cont.isActive) cont.resume(it) else it.close() } },
                    Handler(Looper.myLooper() ?: Looper.getMainLooper()))
                val surface = reader.surface
                val canvas = surface.lockHardwareCanvas()
                try {
                    // as toImageBitmap: a cleared canvas, then the layer
                    canvas.drawColor(android.graphics.Color.BLACK, android.graphics.PorterDuff.Mode.CLEAR)
                    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(canvas), Size(w.toFloat(), h.toFloat())) { drawLayer(this@capture29) }
                } finally { surface.unlockCanvasAndPost(canvas) }
            }
        } ?: return null
        image.use { img ->
            val buffer = img.hardwareBuffer ?: return null
            // the bitmap keeps its own hold on the buffer; the reader is closed below, so nothing draws into it again
            val bmp = buffer.use { Bitmap.wrapHardwareBuffer(it, ColorSpace.get(ColorSpace.Named.SRGB)) } ?: return null
            return bmp.asImageBitmap()
        }
    } finally { reader.close() }
}
