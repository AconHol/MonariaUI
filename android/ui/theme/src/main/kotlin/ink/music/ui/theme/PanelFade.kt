package ink.music.ui.theme

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.VisibleForTesting
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize

/** Both inputs must reach the fade with their original alpha, before the panel decides which pixels get toner. */
@VisibleForTesting
const val PANEL_FADE_SKSL = """
uniform shader content;
uniform float height;
uniform float progress;
uniform float frozen;
layout(color) uniform half4 paper;

bool marked(float a) { return a > 0.9863 && a < 0.9984; }
float3 toG(float3 c) { return pow(max(c, float3(0.0)), float3(1.0 / 2.2)); }
float3 toL(float3 c) { return pow(max(c, float3(0.0)), float3(2.2)); }
// What the true-screen pass turns a colour without a marker into: its panel white curve (ScreenSim SIM_INK), minus
// grain and gray levels. A mixed pixel keeps the picture marker and skips that pass, so its non-picture part has to
// arrive already converted: raw paper there showed as bright blocks over the darker panel while covers faded.
float3 panelColor(float3 c) { return toL(toG(c) * 0.93 + float3(0.012, 0.012, 0.02)); }
half4 panel(half4 c) {
    if (c.a <= 0.0) return c;
    return half4(half3(panelColor(float3(c.rgb) / float(c.a)) * float(c.a)), c.a);
}

half4 fadeOver(half4 below, half4 above, float opacity) {
    if (opacity <= 0.0 || above.a <= 0.0) return below;
    bool picture = marked(float(above.a));
    bool pictureBelow = marked(float(below.a));
    if (opacity >= 1.0 && (picture || above.a >= 1.0)) return above;
    if (picture || pictureBelow) {
        float4 a = float4(picture ? above : panel(above));
        float4 b = float4(pictureBelow ? below : panel(below));
        float4 src = a * opacity;
        float4 blended = src + b * (1.0 - src.a);
        // Encode the mixed colour as a picture; what shows through its hole is the panel's paper.
        float marker = 254.0 / 255.0;
        float3 rgb = blended.rgb + panelColor(float3(paper.rgb)) * (marker - blended.a);
        return half4(half3(clamp(rgb, 0.0, marker)), half(marker));
    }
    float4 src = float4(above) * opacity;
    return half4(src + float4(below) * (1.0 - src.a));
}

half4 main(float2 p) {
    if (p.y >= height) return half4(0);
    half4 oldPage = content.eval(p);
    half4 newPage = content.eval(p + float2(0.0, height));
    half4 c;
    if (frozen > 0.5) {
        float opacity = 1.0 - progress;
        c = fadeOver(fadeOver(newPage, paper, opacity), oldPage, opacity);
    } else {
        c = fadeOver(oldPage, newPage, progress);
    }
    // Where neither page covers (the strip a sliding page uncovers), lay the paper under it here, inside the panel
    // pass: left transparent, the unprocessed paper behind the effect showed through as a bright strip.
    // Marked pictures keep their marker.
    if (c.a < 1.0 && !marked(float(c.a))) c = c + half4(paper.rgb, 1.0) * (1.0 - c.a);
    return c;
}
"""

private val panelFadeShader by lazy(LazyThreadSafetyMode.NONE) { RuntimeShader(PANEL_FADE_SKSL) }

/**
 * The same by OpenGL (Android 10 to 12, see GlEffects): [pages] draws both halves, [before] what shows until there is a
 * picture of them.
 */
@androidx.annotation.RequiresApi(29)
internal fun DrawScope.glPanelFade(gl: GlLayer, progress: Float, paper: Color, frozen: Boolean = false, before: DrawScope.() -> Unit, pages: DrawScope.() -> Unit) {
    val w = size.width; val height = size.height.toInt().toFloat()
    with(gl) {
        take(tall = 2, pages)
        through(PANEL_FADE_SKSL, 0f, wholeBox(0f, 0f, w, height)) {
            it.setFloatUniform("height", height)
            it.setFloatUniform("progress", progress)
            it.setFloatUniform("frozen", if (frozen) 1f else 0f)
            it.setColorUniform("paper", paper.toArgb())
        }
        if (has) show() else before()
    }
}

/** Whether two pages on a screen of [w] x [h] px are few enough pixels for that. */
internal fun glFadeFits(w: Int, h: Int) = glEffects && w > 0 && h > 0 && (w + 4L) * (2L * h + 8) <= GlStage.MOST

internal fun DrawScope.recordPanelFade(
    layer: GraphicsLayer,
    progress: Float,
    paper: Color,
    frozen: Boolean = false,
    draw: DrawScope.() -> Unit,
) {
    // The caller uses this only when TrueScreen is running an A shader, on API 33+.
    if (!runtimeShaders) return
    val height = size.height.toInt()
    layer.record(size = IntSize(size.width.toInt(), height * 2), block = draw)
    val shader = panelFadeShader.apply {
        setFloatUniform("height", height.toFloat())
        setFloatUniform("progress", progress)
        setFloatUniform("frozen", if (frozen) 1f else 0f)
        setColorUniform("paper", paper.toArgb())
    }
    layer.renderEffect = RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    // Replacing the result preserves its alpha marker over the paper or the live content below it.
    layer.blendMode = BlendMode.Src
}
