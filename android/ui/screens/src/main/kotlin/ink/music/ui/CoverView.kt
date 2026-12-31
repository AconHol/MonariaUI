package ink.music.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import coil3.compose.asPainter
import ink.music.ui.theme.AppleEase
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.LocalMarkPictures
import ink.music.ui.theme.pictureMarker
import kotlinx.coroutines.launch

/**
 * 查看封面 (长按封面 in the settings): the picture as large as the page allows, in its own colours. Two fingers or a
 * double tap bring it closer (up to four times, from the picture in its full size), one finger moves it about.
 */
@Composable
internal fun CoverViewPage(nav: Nav, r: Route.CoverView) {
    val ink = LocalInk.current; val p = ink.palette
    val ctx = LocalContext.current; val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.padding(horizontal = if (ink.isC) 0.dp else pad)) { PageHeader(nav, tx("封面")) }
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).clipToBounds(), contentAlignment = Alignment.Center) {
            val side = min(maxWidth, maxHeight) - (if (ink.isC) 24.dp else pad * 2)
            val zoom = remember(r.url) { Animatable(1f) }
            val shift = remember(r.url) { Animatable(Offset.Zero, Offset.VectorConverter) }
            // the picture itself, for looking closer; the one below is only as large as the page shows it
            var full by remember(r.url) { mutableStateOf<coil3.Image?>(null) }
            if (!r.url.startsWith("sample://")) LaunchedEffect(r.url) {
                val req = coil3.request.ImageRequest.Builder(ctx).data(secureUrl(r.url)).size(2048).build()
                full = (coil3.SingletonImageLoader.get(ctx).execute(req) as? coil3.request.SuccessResult)?.image
            }
            Box(Modifier.fillMaxSize()
                .pointerInput(r.url, side) {
                    // never past the picture's own edges
                    fun held(o: Offset, z: Float): Offset {
                        val picture = side.toPx() * z
                        val x = ((picture - size.width) / 2f).coerceAtLeast(0f); val y = ((picture - size.height) / 2f).coerceAtLeast(0f)
                        return Offset(o.x.coerceIn(-x, x), o.y.coerceIn(-y, y))
                    }
                    detectTransformGestures { at, pan, by, _ ->
                        val from = zoom.value; val to = (from * by).coerceIn(1f, 4f)
                        // the point between the fingers stays under them
                        val c = at - Offset(size.width / 2f, size.height / 2f)
                        val next = held(c - (c - shift.value) * (to / from) + pan, to)
                        scope.launch { zoom.snapTo(to); shift.snapTo(next) }
                    }
                }
                .pointerInput(r.url, side) {
                    detectTapGestures(onDoubleTap = { at ->
                        val near = zoom.value < 1.2f
                        val c = at - Offset(size.width / 2f, size.height / 2f)
                        val picture = side.toPx() * 2.5f
                        val x = ((picture - size.width) / 2f).coerceAtLeast(0f); val y = ((picture - size.height) / 2f).coerceAtLeast(0f)
                        val o = c * -1.5f
                        val spec = if (ink.instant) 0 else 320
                        scope.launch { zoom.animateTo(if (near) 2.5f else 1f, tween(spec, easing = AppleEase)) }
                        scope.launch { shift.animateTo(if (near) Offset(o.x.coerceIn(-x, x), o.y.coerceIn(-y, y)) else Offset.Zero, tween(spec, easing = AppleEase)) }
                    })
                }, contentAlignment = Alignment.Center) {
                Box(Modifier.graphicsLayer { scaleX = zoom.value; scaleY = zoom.value; translationX = shift.value.x; translationY = shift.value.y }) {
                    Cover(r.url, side, plain = true)
                    val whole = full
                    if (whole != null && zoom.value > 1f) androidx.compose.foundation.Image(remember(whole) { whole.asPainter(ctx) }, null,
                        Modifier.size(side).pictureMarker(ink.isA && !ink.inkOnImages && LocalMarkPictures.current) { false }, contentScale = ContentScale.Crop)
                }
            }
        }
        Box(Modifier.padding(vertical = 14.dp).border(1.dp, p.fg).tap { scope.launch { saveImage(ctx, r.url) } }.padding(horizontal = 18.dp, vertical = 8.dp)) { Txt(tx("保存图片"), 13.sp) }
    }
}

private val Offset.Companion.VectorConverter get() = androidx.compose.animation.core.TwoWayConverter<Offset, androidx.compose.animation.core.AnimationVector2D>(
    { androidx.compose.animation.core.AnimationVector2D(it.x, it.y) }, { Offset(it.v1, it.v2) })
