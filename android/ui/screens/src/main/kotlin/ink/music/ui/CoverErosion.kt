package ink.music.ui

import android.graphics.Bitmap
import androidx.compose.ui.MotionDurationScale
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import ink.music.core.model.AudioPulse
import ink.music.core.model.sized
import ink.music.ui.theme.AgslInputs
import ink.music.ui.theme.ShaderInputs
import ink.music.ui.theme.ShaderPicture
import ink.music.ui.theme.GlClock
import ink.music.ui.theme.glEffects
import ink.music.ui.theme.glPlace
import ink.music.ui.theme.insideBox
import ink.music.ui.theme.rememberGlPicture
import ink.music.ui.theme.runtimeShaders
import ink.music.ui.theme.warmGl
import ink.music.ui.theme.wholeBox
import ink.music.ui.theme.CoverCoronaMotion
import ink.music.ui.theme.DeviceMotion
import ink.music.ui.theme.LegacyGrain
import ink.music.ui.theme.LocalInk
import ink.music.ui.theme.LocalMarkPictures
import ink.music.ui.theme.LocalPictureMarked
import ink.music.ui.theme.multiplyBlend
import ink.music.ui.theme.pictureRect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.*
import ink.music.ui.theme.LegacyCorona
import ink.music.ui.theme.panelPaper

/*
 * 无边框封面 (A): the cover printed straight onto the page. There is no frame and nothing is painted under it: where
 * the picture has worn away, the page itself shows. One shader draws everything on and around the cover:
 *  - the picture, its edge eaten away in ink grains: four straight sides with a wide soft edge whose grains keep
 *    changing;
 *  - 封面粒子: a wide soft edge, rounded at the corners, that changes only slowly, and the framed corona's own grains
 *    leaving from it, spreading out while the music plays and drawn back in when it stops;
 *  - a change of covers (碎裂下落): a ragged front crosses the cover in the direction things fall; behind it the old
 *    picture crumbles, its grains dropping with gravity over the new one and out below the cover; with 3D 沙盘 the
 *    grains fall in depth too, seen in perspective.
 * Each pixel is either the picture's own colour or untouched page, never a mix with paper, so True Screen keeps the
 * picture's colours (its marker) and nothing pale is left behind. (A grain fallen over a picture as light as itself is
 * taken a little darker or lighter, so that it can be seen: apart().)
 */

/** How long a change of covers takes; the front has crossed the cover by [FRONT_SHARE] of it, then crumbs fall. */
internal const val COVER_CHANGE_MS = 1000
/** The portrait player's cover at its largest (dp): smaller ones scale the grains and their reach down with them. */
private const val FULL_COVER_DP = 300f
private const val FRONT_SHARE = .68f
/** How far off the cover the front starts, bands: past its deepest bite (torn(): 2 of its own and 1 of its turning; 3D
 * 沙盘's rag(): 1.05) and the dither (1.1). */
internal const val FRONT_LEAD = 4.2f
/** How fast crumbs and sand gather speed, dp/s²: the sand slower, so that the body of it pouring down stays in sight. */
internal const val CRUMB_ACCEL = 1900f
internal const val SAND_ACCEL = 1300f
internal const val FRONT_LEAD_SAND = 2.4f
/** A change still under way when the next cover is ready plays on this much faster to its end, then the next starts. */
internal const val CHANGE_HURRY = 2.6f

internal const val EROSION_SKSL = """
uniform float2 size;       // the cover's box, px (its top left at 0, 0)
uniform float cell;        // an ink grain, px
uniform float band;        // how far in the wear reaches at most, px
uniform float flow;        // the worn edge's own clock (s)
uniform float erode;       // how deep it wears (1: normal)
uniform float softness;    // how wide the soft edge is (1: normal)
uniform float style;       // 0: a worn edge; 1: a soft edge (封面粒子: the corona's grains leave from it); 2: hard (framed)
uniform float core;        // soft edge: where the picture is whole, px in from the box's edge
uniform float spread;      // soft edge: how wide it is, px out from there (past the box's edge a little)
uniform float rounding;    // soft edge: the whole part's corners' radius, px
uniform float2 seeds;      // the wear pattern of the leaving cover (x) and of the shown one (y)
uniform shader ragT;       // the change's front's rag's two noises along the leaving cover's seed (RagTable; read raw)
uniform float4 ragU;       // the table: x, y: each noise's first lattice point; z, w: each noise's last entry
uniform float ragRow;      // the table's row the second noise starts on
uniform float3 colU;       // the crumbling front's own columns in it: the row they start on, the first column, the last entry
uniform shader rimT;       // the soft edge's outline (rimOf) where each of its lanes leaves the whole part, for the leaving cover then the shown one (RimTable; read raw)
uniform float4 rimU;       // the table: x lanes a side, y lanes a corner, z rows a cover
uniform shader artA;       // the leaving cover, on the box
uniform shader artB;       // the shown cover
uniform shader fibre;      // paper fibres (封面质感)
uniform float surface;     // 1: pigment on paper (colour matrix, the paper's colour and its fibres)
uniform float4x4 cm;       // the colour matrix (its rows)
uniform float4 co;         // and its offsets, 0..1
layout(color) uniform half4 bg;     // the page's paper
layout(color) uniform half4 paper;  // the paper as the panel shows it (grains sit in it)
layout(color) uniform half4 tint;   // ink
uniform float mark;        // 1: pictures keep their colours on this screen (the 254 marker)
uniform float2 marks;      // which cover can carry the marker (opaque): leaving (x), shown (y)
uniform float pass;        // 0: colour (SrcOver), 1: marker (DstIn)
uniform float4 tr;         // x: 0 still, 1 changing, 2 arriving (nothing leaves here); y: seconds in; z: the front's speed (px/s); w: where it starts (px)
uniform float2 gdir;       // the way the front crosses (unit)
uniform float4 fall;       // x: the crumbs' acceleration (px/s^2); y: how far they may get along gdir from the middle (px); z: thinning at the end; w: the front's dither (px)
uniform float room;        // the space round the cover the crumbs fade out in (px)
uniform float sand;        // 1: 3D 沙盘 (the crumbs fall in depth too)
uniform float4 fall3;      // 3D 沙盘: the way they fall (xyz: x right, y down, z into the paper; unit); w: the viewing distance (px)
uniform float sandReach;   // 3D 沙盘: how far any grain can be seen from where it let go by now (px)
uniform float corona;      // 1: the cover sheds grains
uniform float4 frame;      // where they are born (the whole picture's edge), px
uniform float frameRound;  // its corners' radius, px
uniform float lead;        // from there to the grains' visible root, px
uniform float speed;       // how fast they travel out (1: the corona's pace)
uniform float softPace;    // how fast the soft edge's own grains flow (活跃度; 1: normal, 0: they stand still)
uniform float2 outline;    // how much the soft edge's outline swells and draws in: x its swells, y the finer ones (柔边轮廓: 1 墨迹, less 方正)
uniform float squareP;     // the soft edge's corners: 2 round (墨迹), more nearly square (方正): the norm they are measured in
uniform float upKeep;      // the share of the tilt's and the jolt's drift kept where it carries grains in towards the picture (1: all)
uniform float toneC;       // how far the grains' colour is kept from the paper's (luminance)
uniform float4 boxGeo;     // its middle and half size
uniform float4 pre;        // gk, pitch, twoPiOverLanes, baseDens
uniform float time;
uniform float reach;
uniform float bloom;       // how far out the corona is spread now (1: all of it; 0: drawn into the cover)
uniform float lanes;
uniform float2 lean;
uniform float leanPow;     // 1.3: the corona's drift
uniform float2 push;

float h(float2 g) { float3 p3 = fract(float3(g.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
float vn(float2 x) {
    float2 i = floor(x); float2 f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(h(i), h(i + float2(1, 0)), f.x), mix(h(i + float2(0, 1)), h(i + float2(1, 1)), f.x), f.y);
}
half4 none() { return pass > 0.5 ? half4(1.0) : half4(0.0); }
// a pixel of the picture: its colour, then (marker pass) its alpha alone taken to 254/255
half4 picture(half4 c, float canMark) {
    if (pass > 0.5) return (mark > 0.5 && canMark > 0.5 && c.a > 0.99) ? half4(0.996078) : half4(1.0);
    return c;
}
half4 art(float2 p, float which) {
    half4 c = which < 0.5 ? artA.eval(p) : artB.eval(p);
    if (surface > 0.5) {
        float4 u = float4(c);
        if (u.a > 0.0) u.rgb /= u.a;
        u = clamp(u * cm + co, 0.0, 1.0);
        u.rgb *= float3(bg.rgb) * float3(fibre.eval(p).rgb);
        c = half4(half3(u.rgb * u.a), half(u.a));
    }
    return c;
}
// Is the cover's ink still on the paper at this grain? Near the edge it wears away: outside [gone] all of it, over
// [soft] further in less and less, grain by grain (each grain all picture or all page). The sides stay straight and
// the corners square; patches of grains drift through the soft edge with [flow].
bool present(float2 p, float seed) {
    float2 g = floor(p / cell);
    float2 c = (g + 0.5) * cell;
    float d = min(min(c.x, size.x - c.x), min(c.y, size.y - c.y));
    if (d <= 0.0) return false;
    if (d >= band * (erode * 0.65 + 0.05 + 2.3 * softness)) return true;
    float2 q = c / (band * 1.7) + seed;
    float n = 0.62 * vn(q * 0.9 + float2(flow * 0.11, -flow * 0.07)) + 0.38 * vn(q * 2.3 + float2(4.7 - flow * 0.19, flow * 0.13));
    float gone = band * erode * (0.05 + 0.1 * n);
    float w = vn(q * 0.55 + float2(9.1 + flow * 0.05, flow * 0.04));
    float soft = band * softness * (1.35 + 0.3 * w);
    float k = clamp((d - gone) / soft, 0.0, 1.0);
    // (a long sparse tail outwards: the last grains of the picture stand alone on the paper)
    return 0.74 * h(g + seed * 7.0) + 0.26 * vn(g / 3.1 + seed + float2(flow * 0.23, -flow * 0.17)) < pow(k, 1.35);
}
// The soft edge (封面粒子): inside [core] the picture is whole; from there out it thins into grains, hardly at first,
// then more and more quickly over about [spread] (as wide as the worn edge's soft part, a little of it past the box),
// the last few going gradually (a bell's side: no straight slope, no line where it ends). How far it reaches changes
// round the cover (the outline: rim), each cover its own way, so it ends in no rounded square. It is counted from the
// whole part with its corners rounded ([rounding]), so round the corners it thins out in a curve, not in a square.
// Its grains are the corona's first part: one layer of grains
// flowing out of the picture, hardly moving by the whole picture, faster and fewer further out, so the picture runs on
// into its corona with no line between grains that stand and grains that go. In each lane the grains come one after
// another, never nearer than a grain's length, so a pixel changes only as often as grains pass it: by the whole
// picture, where they creep, seldom (no paper flickers through the picture). The tilt and the jolt carry them as they
// do the corona's grains, from the whole picture out: the picture's edge sags downhill with its corona, as one body.
// ---- the tilt and the jolt (the soft edge's and the corona's): where a grain [k] reaches out has drifted to ----
float2 shiftAt(float k) { return lean * pow(k, leanPow) + push * k; }
// round the soft edge they act from the whole picture out (from this far inside the frame the corona's grains leave
// from), over that and the corona's reach; round a frame, from the grains' visible root
float tiltFrom() { return style > 0.5 && style < 1.5 ? max(core - frame.x, 0.0) : 0.0; }
// how far out from a corner [r] (both >= 0) is: in a circle (墨迹), or nearer and nearer to a square as [squareP] grows
// (方正: along the diagonal the soft edge reaches further, so that it ends in a square with only its tip rounded)
float cornerLen(float2 r) {
    if (squareP <= 2.0) return length(r);
    // (off the corner, straight out from a side: as far as that, the norm's own value there)
    float m = max(r.x, r.y);
    if (min(r.x, r.y) <= 0.0) return max(m, 0.0);
    return m * pow(1.0 + pow(min(r.x, r.y) / m, squareP), 1.0 / squareP);
}
// which way it grows fastest there (its gradient; a unit vector for the circle)
float2 cornerGradOf(float2 r, float len) {
    if (squareP <= 2.0) return normalize(r);
    float L = max(len, 1e-6);
    return float2(pow(r.x / L, squareP - 1.0), pow(r.y / L, squareP - 1.0));
}
float2 cornerGrad(float2 r) { return squareP <= 2.0 ? normalize(r) : cornerGradOf(r, cornerLen(r)); }
// how far out of the whole part [p] is, px (0 inside it)
float softU(float2 p) {
    float2 r = abs(p - size * 0.5) - (size * 0.5 - core - rounding);
    return max(cornerLen(max(r, float2(0.0))) + min(max(r.x, r.y), 0.0) - rounding, 0.0);
}
// the drift [d] where the way out is [nOut] (unit): the part of it that carries grains in towards the picture only
// [upKeep] of it (held upright the soft edge above the picture is not pressed into a hard edge; below, it sags)
float2 keepOut(float2 d, float2 nOut) { float dn = dot(d, nOut); return dn < 0.0 ? d - (1.0 - upKeep) * dn * nOut : d; }
// ---- the outline: how far the soft edge and its corona reach changes round the cover, so that they end in no rounded
// square: a smooth noise along the whole part's edge, read where a lane leaves it ([r]), its swells about a quarter of
// the side apart with smaller and smaller ones in them (spread out to fill 0..1, most of it near either end, so that
// every cover has stretches reaching far out and others held close); [o] where it is read in the noise ----
float rim(float2 r, float2 o) {
    float2 a = r / (0.24 * size.x) + o;
    return clamp(0.5 + (0.55 * vn(a) + 0.3 * vn(a * 2.7 + 5.3) + 0.15 * vn(a * 7.3 + 11.1) - 0.5) * 2.6, 0.0, 1.0);
}
// where [q] leaves the whole part: the nearest point of its edge
float2 rimRoot(float2 q) {
    float2 rel = q - size * 0.5;
    float inner = size.x * 0.5 - core - rounding;
    float2 r = abs(rel) - inner;
    float2 sg = float2(rel.x < 0.0 ? -1.0 : 1.0, rel.y < 0.0 ? -1.0 : 1.0);
    if (r.x > 0.0 && r.y > 0.0) return size * 0.5 + sg * (inner + rounding * normalize(r));
    if (r.x > r.y) return float2(size.x * 0.5 + sg.x * (inner + rounding), q.y);
    return float2(q.x, size.y * 0.5 + sg.y * (inner + rounding));
}
// a cover's own outline (its seed), still: x the outline, y finer swells (a tenth of the side apart) for where the
// soft edge starts to thin out
float2 rimOf(float2 r, float seed) {
    return float2(rim(r, float2(seed * 1.7, seed * 2.3)), clamp(0.5 + (vn(r / (0.09 * size.x) + float2(seed * 3.1, 7.0 - seed)) - 0.5) * 1.5, 0.0, 1.0));
}
// the soft edge where the outline is [n]: how far out of the whole part it starts to thin out (x, up to 0.8 of the
// setting's spread) and over how much (y, 0.55 to 1.45 of it): where it reaches further, it also starts further out,
// and where it starts wanders on its own as much again, so that its thick part is no rounded square either (at most
// SOFT_TAIL spreads out)
float2 softLay(float2 n) {
    // (方正: no swells at all, their middle all round: straight sides)
    n = 0.5 + outline * (n - 0.5);
    return spread * float2(0.4 * n.x + 0.4 * n.y, 0.55 + 0.9 * n.x);
}
// the share of the picture's grains left [x] spreads out from where it starts to thin out: hardly any go at first, then
// more and more quickly, fewest left half way out, and the last few go gradually again (a bell's side, not a straight
// slope), none past one and a half spreads
float softKeep(float x) {
    if (x >= 1.5) return 0.0;
    return exp(-pow(max(x, 0.0) / 0.78, 2.4)) * (1.0 - smoothstep(1.2, 1.5, x));
}
float softKeepAt(float u, float2 lay) { return softKeep((u - lay.x) / lay.y); }
// the lanes' share of places with a grain in them: every place by the whole picture and well out (where nearly every
// grain is left), then fewer, as they speed up (what passes each place per second is the same all along a lane;
// [lam]: how quickly, a lane's own; from [u1] on), down to 2 in 5 of them; past that they open out only slowly, as
// the corona's do (by a reach, half as many), so the last of them drift out at about the corona's pace instead of
// racing off. Never fewer than the grains left: thinning beyond the places is left to chance (which of them have a
// grain: filled in turn they read as lines). softMass: how many grains' lengths lie between the whole part and [u];
// softAt: back.
float softRho(float u, float u1, float lam) {
    float ub = u1 + 0.91629 * lam;
    return u < u1 ? 1.0 : (u < ub ? exp(-(u - u1) / lam) : 0.4 / (1.0 + (u - ub) / reach));
}
float softMass(float u, float u1, float lam) {
    float ub = u1 + 0.91629 * lam;
    if (u < u1) return u;
    if (u < ub) return u1 + lam * (1.0 - exp(-(u - u1) / lam));
    return u1 + 0.6 * lam + 0.4 * reach * log(1.0 + (u - ub) / reach);
}
float softAt(float m, float u1, float lam) {
    float mb = u1 + 0.6 * lam;
    if (m < u1) return m;
    if (m < mb) return u1 - lam * log(max(1.0 - (m - u1) / lam, 1e-6));
    return u1 + 0.91629 * lam + reach * (exp((m - mb) / (0.4 * reach)) - 1.0);
}
// the grains' colour (below): turned gradually, more of them as fewer are left, from none while nearly all are there
// to all of them once fewer than a third are (by how many are left, not by how far out: the turn follows the
// outline, and makes no ring round the frame where the soft edge reaches far past it); none round a soft edge that
// sheds from its own edge
float softToned(float keep) {
    if (core - frame.x <= 0.1 * spread) return 0.0;
    return 1.0 - smoothstep(0.05, 1.0, keep);
}
// x: 0 no picture here, 1 the picture, 2 the picture in the grains' colour; yz: where its colour comes from
// as far out of the whole part as any of the soft edge's grains can be, whatever the outline (softLay's most, a
// little over)
float softFar() {
    float nx = 0.5 + 0.5 * outline.x;
    return min(3.0 * spread, spread * (0.4 * (nx + 0.5 + 0.5 * outline.y) + 1.5 * (0.55 + 0.9 * nx)) + 0.5);
}
// how far past the box the picture's own ink lies: its soft edge's, else none
float beyond() { return style > 0.5 && style < 1.5 ? max(softFar() - core, 0.0) : 0.0; }
// a table's 24-bit value, 0..1, out of its texel's r, g and b. Each byte is put at its own place below 1 and they are
// added up smallest first: some GPUs keep what comes of a half in 16 bits however it is cast, and there r * 65536 is
// infinite and the whole of it over 2^24 not a number (a cover gone to one flat colour). Kept so, the worst such a GPU
// does is round
float unpack24(float4 v) {
    return floor(v.b * 255.0 + 0.5) / 16777216.0 + floor(v.g * 255.0 + 0.5) / 65536.0 + floor(v.r * 255.0 + 0.5) / 256.0;
}
// the soft edge's outline where lane [i] of its table leaves the whole part (the shader's rimOf there, x and y, kept to
// 2^-24), for the leaving cover ([which] 0) or the shown one (1)
float rimTAt(float j, float row0) {
    return unpack24(rimT.eval(float2(mod(j, 1024.0) + 0.5, row0 + floor(j / 1024.0) + 0.5)));
}
float2 laneRim(float i, float which) { float row0 = which * rimU.z; return float2(rimTAt(2.0 * i, row0), rimTAt(2.0 * i + 1.0, row0)); }
float3 softEdge(float2 p, float seed, float which) {
    // the grain seen here: the tilt and the jolt carry a grain [u] out of the whole part as far as the corona's grains
    // that far out (the jolt only up to a quarter of the way: a hard shake would fold the soft edge over itself), so it
    // sits at q = p less that, u being how far out q is: off a side worked out at once, round a corner by Newton's
    // method (the drift changes slowly on the way out: four steps settle it)
    float2 q = p;
    float u0 = softU(p);
    if (u0 <= 0.0) return float3(1.0, p);   // (the whole part, most of the cover: nothing to look for)
    if (dot(abs(lean) + abs(push), float2(1.0)) > 0.0) {
        float span = reach + tiltFrom();
        float pl = length(push);
        float2 ps = pl > 0.25 * span ? push * (0.25 * span / pl) : push;
        // (so far out that no grain can have drifted in to here: nothing to find; the guesses never go past four
        // spreads out, so the drift is never more than from there)
        float km = min(1.6, 4.0 * spread / span);
        if (u0 - (length(lean) * pow(km, leanPow) + length(ps) * km) >= softFar()) return float3(0.0, p);
        float uu = u0;
        // (the way out, for the drift's part inwards: where the last guess lay)
        float2 rl = p - size * 0.5;
        float2 rr = abs(rl) - (size * 0.5 - core - rounding);
        float2 sg = float2(rl.x < 0.0 ? -1.0 : 1.0, rl.y < 0.0 ? -1.0 : 1.0);
        float2 n = rr.x > 0.0 && rr.y > 0.0 ? cornerGrad(rr) * sg : (rr.x > rr.y ? float2(sg.x, 0.0) : float2(0.0, sg.y));
        // (straight out from a side, far enough from its corners that no guess drifts round one, the drift along the
        // side carries the guess along it, not out: only its part out counts, and with the tilt growing as the square
        // of the way out (as it does round the soft edge) how far out is found at once; round the corners, and near
        // them, Newton's method)
        float2 along = float2(abs(n.y), abs(n.x));
        bool side = !(rr.x > 0.0 && rr.y > 0.0) &&
            dot(abs(rl), along) + dot(abs(lean), along) * pow(km, leanPow) + dot(abs(ps), along) * km <= size.x * 0.5 - core - rounding;
        if (side) {
            float A = dot(lean, n);
            float B = dot(ps, n);
            // (only the drift's part out brings grains in from nearer the picture: past its most, nothing to find)
            if (u0 - (max(A, 0.0) * pow(km, leanPow) + max(B, 0.0) * km) >= softFar()) return float3(0.0, p);
            if (leanPow == 2.0) {
                // (its square: how far out solves u + s(A k^2 + B k) = u0 at once, k = u / span, s taking upKeep of the
                // drift inwards; past 1.6 spans it drifts no further)
                float a2 = A / (span * span);
                float b1 = B / span;
                float f = 1.0;
                float uo = 2.0 * u0 / ((1.0 + b1) + sqrt(max((1.0 + b1) * (1.0 + b1) + 4.0 * a2 * u0, 0.0)));
                if (uo * (a2 * uo + b1) < 0.0) {
                    f = upKeep;
                    uo = 2.0 * u0 / ((1.0 + f * b1) + sqrt(max((1.0 + f * b1) * (1.0 + f * b1) + 4.0 * f * a2 * u0, 0.0)));
                }
                if (uo > 1.6 * span) { float dk = A * 2.56 + B * 1.6; uo = u0 - (dk < 0.0 ? upKeep : 1.0) * dk; }
                uu = clamp(uo, 1e-3, 4.0 * spread);
            } else for (int i = 0; i < 4; i++) {
                float k = clamp(uu / span, 0.0, 1.6);
                float kp = pow(k, leanPow);
                float dn = A * kp + B * k;
                float sl = k > 0.0 && k < 1.6 ? (A * (leanPow * kp / k) + B) / span : 0.0;
                float uq = max(u0 - (dn < 0.0 ? upKeep : 1.0) * dn, 0.0);
                uu = clamp(uu - (uq - uu) / min(-(sl < 0.0 ? upKeep : 1.0) * sl - 1.0, -0.2), 1e-3, 4.0 * spread);
            }
        } else for (int i = 0; i < 4; i++) {
            float k = clamp(uu / span, 0.0, 1.6);
            float kp = pow(k, leanPow);
            float2 nu = normalize(n);
            float2 qq = p - keepOut(lean * kp + ps * k, nu);
            rl = qq - size * 0.5;
            rr = abs(rl) - (size * 0.5 - core - rounding);
            sg = float2(rl.x < 0.0 ? -1.0 : 1.0, rl.y < 0.0 ? -1.0 : 1.0);
            float2 slope = k > 0.0 && k < 1.6 ? keepOut((lean * (leanPow * kp / k) + ps) / span, nu) : float2(0.0);
            // (how far out the guess is and which way out it faces from the one corner norm: softU and cornerGrad there)
            float cl = cornerLen(max(rr, float2(0.0)));
            n = rr.x > 0.0 && rr.y > 0.0 ? cornerGradOf(rr, cl) * sg : (rr.x > rr.y ? float2(sg.x, 0.0) : float2(0.0, sg.y));
            float uq = max(cl + min(max(rr.x, rr.y), 0.0) - rounding, 0.0);
            uu = clamp(uu - (uq - uu) / min(-dot(n, slope) - 1.0, -0.2), 1e-3, 4.0 * spread);
        }
        float k = clamp(uu / span, 0.0, 1.6);
        q = p - keepOut(lean * pow(k, leanPow) + ps * k, normalize(n));
    }
    // its lane: a grain wide, straight out from the sides; round the corners fanning out (a grain wide half way out)
    float2 rel = q - size * 0.5;
    float inner = size.x * 0.5 - core - rounding;
    float2 r = abs(rel) - inner;
    float u; float lane; float across; float entry;
    if (r.x > 0.0 && r.y > 0.0) {
        u = cornerLen(r) - rounding;
        across = floor(atan(r.y, r.x) * (rounding + 0.5 * spread) / cell);
        lane = 4000.0 + (rel.x > 0.0 ? 1000.0 : 0.0) + (rel.y > 0.0 ? 2000.0 : 0.0) + across;
        entry = 4.0 * rimU.x + ((rel.x > 0.0 ? 1.0 : 0.0) + (rel.y > 0.0 ? 2.0 : 0.0)) * rimU.y + across;
    } else if (r.x > r.y) {
        u = r.x - rounding;
        across = floor(q.y / cell);
        lane = (rel.x > 0.0 ? 1000.0 : 0.0) + across;
        entry = (rel.x > 0.0 ? 1.0 : 0.0) * rimU.x + across;
    } else {
        u = r.y - rounding;
        across = floor(q.x / cell);
        lane = (rel.y > 0.0 ? 3000.0 : 2000.0) + across;
        entry = (rel.y > 0.0 ? 3.0 : 2.0) * rimU.x + across;
    }
    if (u <= 0.0) return float3(1.0, q);
    if (u >= softFar()) return float3(0.0, p);
    // the lane's spread: the outline's where it leaves the whole part (its middle: rimOf there, from the table)
    float2 lay = softLay(laneRim(entry, which));
    if (u >= lay.x + 1.5 * lay.y) return float3(0.0, p);
    float2 lid = float2(lane, seed * 7.0);
    float lam = 0.25 * lay.y * (0.8 + 0.4 * h(lid + 2.7));
    float u1 = lay.x + 0.6 * lay.y;
    // grains a second down the lane (each lane its own pace and place): by the whole picture slow, so that where the
    // corona's grains leave from (frame) they go about as fast as those (where the soft edge reaches far, slower: by the
    // whole picture never more than half as fast as those); [softPace] the setting
    float ue = max(core - frame.x, 0.1 * spread);
    float rate = 0.8 * 0.285 * reach * speed * softPace * min(exp(-max(ue - u1, 0.0) / lam), 0.55) / cell * (0.7 + 0.6 * h(lid + 1.3));
    float gone = rate * time - h(lid + 4.1);
    // the grain here, if any: each has a place a grain long or longer (longer further out), and lies somewhere in it
    float k = floor(softMass(u, u1, lam) / cell - gone);
    float2 g = float2(lane, k);
    float u0k = softAt((k + gone) * cell, u1, lam);
    float uk = u0k + max(softAt((k + 1.0 + gone) * cell, u1, lam) - u0k - cell, 0.0) * h(g + seed + 41.3);
    if (u < uk || u >= uk + cell) return float3(0.0, p);
    // each grain's threshold: a hash with a patchy noise in it (the grains go in small clumps), taken through that
    // sum's spread so that the thresholds are even: a [softKeep] share of the picture's grains is just what is left
    float th = 0.74 * h(g + seed * 7.0) + 0.26 * vn(g / 3.1 + seed + float2(flow * 0.23, -flow * 0.17));
    th = th < 0.26 ? th * th / 0.3848 : (th < 0.74 ? (th - 0.13) / 0.74 : 1.0 - (1.0 - th) * (1.0 - th) / 0.3848);
    if (th >= softKeepAt(uk, lay) / softRho(uk, u1, lam)) return float3(0.0, p);
    // (its colour turns where it is, gradually; past the box it takes a colour from the picture's edge a little either
    // side of where it left, each grain its own, further apart further out, so that the edge runs on into its grains
    // instead of being drawn out in streaks)
    float2 o = max(abs(q - size * 0.5) - size * 0.5, float2(0.0));
    float2 c = q + (float2(h(g + seed + 51.7), h(g + seed + 77.3)) - 0.5) * (2.0 * min(0.6 * (o.x + o.y), 10.0));
    return float3(1.0 + softToned(softKeepAt(u, lay)), clamp(c, float2(0.5), size - 0.5));
}
// The grains' colour: the picture's, a little inked, and kept apart from the paper (an edge as light as the page would
// shed grains nobody could see; they take a darker shade of its colour)
half3 grainTone(half3 cc) {
    half3 col = mix(cc, tint.rgb, 0.18);
    half3 Y = half3(0.299, 0.587, 0.114);
    float lp = float(dot(paper.rgb, Y));
    float lc = float(dot(col, Y));
    if (abs(lc - lp) < toneC) {
        if (lp > 0.5) col = col * half(max(lp - toneC, 0.0) / max(lc, 1e-3));
        else { float to = min(lp + toneC, 1.0); col = mix(col, half3(1.0), half(clamp((to - lc) / max(1.0 - lc, 1e-3), 0.0, 1.0))); }
    }
    return col;
}
// a pixel of a cover's picture, [tone] its body's x: the soft edge's grains in the grains' colour where it says so, so
// that the picture runs on into its corona in one colour, and round an edge as light as the paper the grains still
// show, thickening gradually towards the edge
half4 inked(half4 c, float tone) { return tone > 1.0 ? half4(mix(c.rgb, grainTone(c.rgb), half(min(tone - 1.0, 1.0))), c.a) : c; }
// x: 1 if the cover (with this wear [seed]) has ink here; yz: where its colour comes from
float3 body(float2 p, float seed, float which) {
    bool inBox = p.x >= 0.0 && p.y >= 0.0 && p.x < size.x && p.y < size.y;
    if (style > 1.5) return float3(inBox ? 1.0 : 0.0, p);
    if (style > 0.5) return softEdge(p, seed, which);
    return float3(inBox && present(p, seed) ? 1.0 : 0.0, p);
}
// the change's front, ragged the same way as the worn edge: two value noises across the cover, both along the leaving
// cover's seed, so each lattice point's pair of hashes (and their blend across) is the same for the whole change: they
// are looked up in a table (24 bits each, in r, g and b, rows of 1024) instead of hashed a dozen times a pixel; worked
// out per pixel they were most of 3D 沙盘's cost
float ragAt(float j, float last, float row) {
    j = clamp(j, 0.0, last);
    return unpack24(ragT.eval(float2(mod(j, 1024.0) + 0.5, row + floor(j / 1024.0) + 0.5)));
}
float ragNoise(float x, float first, float last, float row) {
    float i = floor(x); float f = fract(x); f = f * f * (3.0 - 2.0 * f);
    return mix(ragAt(i - first, last, row), ragAt(i - first + 1.0, last, row), f);
}
float rag(float u, float seed) {
    return band * (1.6 * (ragNoise(u / (band * 2.2), ragU.x, ragU.z, 0.0) - 0.5) + 0.5 * (ragNoise(u / (band * 0.8), ragU.y, ragU.w, ragRow) - 0.5));
}
// the same, with how fast it changes along [u] (y), so that its neighbours need no reading of their own
float2 ragNoiseOn(float x, float first, float last, float row) {
    float i = floor(x); float f = fract(x);
    float a = ragAt(i - first, last, row); float b = ragAt(i - first + 1.0, last, row);
    return float2(mix(a, b, f * f * (3.0 - 2.0 * f)), (b - a) * 6.0 * f * (1.0 - f));
}
float2 ragOn(float u) {
    float2 a = ragNoiseOn(u / (band * 2.2), ragU.x, ragU.z, 0.0);
    float2 b = ragNoiseOn(u / (band * 0.8), ragU.y, ragU.w, ragRow);
    return float2(band * (1.6 * (a.x - 0.5) + 0.5 * (b.x - 0.5)), 1.6 * a.y / 2.2 + 0.5 * b.y / 0.8);
}
// the crumbling front (3D 沙盘 off), column by column of grains: how far each runs before the rest (x, px) and how much
// slower it goes (y, a share of the front's speed): torn into deep and shallow bites with fine teeth in them, no two
// alike, and changing all the way down instead of one profile sliding over the picture (RagTable works them out)
float2 torn(float i) {
    float j = 2.0 * clamp(i - colU.y, 0.0, colU.z);
    return float2((ragAt(j, 1e6, colU.x) - 0.5) * 4.0 * band, (ragAt(j + 1.0, 1e6, colU.x) - 0.5) * 2.0 * band / (0.7072 * size.x));
}
// how far behind the front (along gdir) a point is: > 0 not reached yet; aheadOf: [v] along gdir, its column's [e] known
float aheadOf(float v, float2 e) { return v * (1.0 - e.y) - (tr.z * tr.y - tr.w + e.x); }
float ahead(float2 p) {
    float2 rel = p - size * 0.5;
    float u = dot(rel, float2(gdir.y, -gdir.x));
    float v = dot(rel, gdir);
    if (sand > 0.5) return v - (tr.z * tr.y - tr.w + rag(u, seeds.x));
    return aheadOf(v, torn(floor(u / cell)));
}
// a grain that has come away from its picture, over [under]: where the two are as light as each other it is taken a
// little darker (over a light picture) or lighter (over a dark one), by [amt], so that it can be seen; one that stands
// out already keeps its colour
half4 apart(half4 c, half4 under, float want, float amt) {
    half3 Y = half3(0.299, 0.587, 0.114);
    float lc = float(dot(c.rgb, Y));
    float lu = float(dot(under.rgb, Y));
    float to = lu > 0.5 ? lu - want : lu + want;
    float l = mix(lc, to, amt * (1.0 - smoothstep(0.0, want, abs(lc - lu))));
    half3 rgb = l < lc ? c.rgb * half(l / max(lc, 1e-3)) : mix(c.rgb, half3(c.a), half((l - lc) / max(1.0 - lc, 1e-3)));
    return half4(rgb, c.a);
}
// a grain at [p], told apart (as above) from what shows there with no grain over it: the leaving cover ahead of the
// front ([old]), else the new one, else the paper. In a soft edge it goes from the one to the other as the picture thins
// out: switched at the box's edge the grains changed their tone there all at once (a line along it), and told from a
// mix of the two they were as light as it somewhere on the way, and went dark there (a rim)
half4 over(half4 c, float2 p, bool old, float want, float amt) {
    bool softEdged = style > 0.5 && style < 1.5;
    float k = 0.0;
    if (softEdged) k = softKeepAt(softU(p), softLay(float2(0.5)));
    else if (p.x >= 0.0 && p.y >= 0.0 && p.x < size.x && p.y < size.y) k = 1.0;
    half4 bare = c;
    if (k < 1.0) bare = apart(c, half4(paper.rgb, 1.0), want, amt);
    if (k <= 0.0) return bare;
    half4 on = apart(c, art(softEdged ? clamp(p, float2(0.5), size - 0.5) : p, old ? 0.0 : 1.0), want, amt);
    return mix(bare, on, half(k));
}
// A grain of the leaving cover that the front has passed: the grain seen at (u across, v along gdir from the middle), or
// alpha < 0. Half of the old ink simply goes; a quarter falls at once, and the rest stays behind on the new picture for
// a moment, some of it a good while longer (each column its own time for either), and then falls too, accelerating along gdir, each column on
// its own; for a pixel the grain's start is solved from its fall (two answers: one just let go, one that has dropped
// far). Grains are one [cell] all the way. Here: whether there is one, [src] where it lay in its picture, and [since]
// how long ago the front passed it.
const float CRUMBS = 0.5;      // the share of the old ink that crumbles, the rest simply goes
const float AT_ONCE = 0.24;    // and the share that falls at once, the rest of the crumbs late
bool crumb(float u, float v, float2 e, out float2 src, out float since) {
    src = float2(0.0); since = 0.0;
    // (grains fall from the leaving cover along gdir, never against it nor across: a column beside the box, or a place
    // before it, has none)
    // (a soft edge's ink lies past the box, and crumbles with the rest: without it the box showed as a band)
    float far = beyond();
    if (abs(u) > 0.5 * (size.x * abs(gdir.y) + size.y * abs(gdir.x)) + far + cell ||
        v < -0.5 * (size.x * abs(gdir.x) + size.y * abs(gdir.y)) - far - cell) return false;
    float t = tr.y;
    float i = floor(u / cell);
    float c = tr.z / (1.0 - e.y);
    float F = (tr.w - e.x) / (1.0 - e.y);
    float A = fall.x * (0.75 + 0.5 * h(float2(i, 3.0) + seeds.x));
    // (ahead of the front there are only grains that have overtaken it, none before they are faster than it on average:
    // no further than one let go first of all)
    if (v > c * t - F + max(0.5 * A * t * t - c * t, 0.0) + cell) return false;
    float keep = (1.0 - smoothstep(fall.y - room, fall.y, v)) * (1.0 - fall.z);
    // how long this column's late ones stay behind: a moment in more than half of them, up to a fifth of a second
    float lag = h(float2(i, 12.0) + seeds.x);
    lag = 0.02 + (lag < 0.6 ? 0.0833 * lag : 0.05 + 0.325 * (lag - 0.6));
    // (and the longer they stay, the fewer: a column of them is no line)
    float late = CRUMBS - (lag - 0.02);
    // the grain here: which it is (its place down the column), how far it has dropped, how long since the front passed
    float j = floor(v / cell);
    since = t - ((j + 0.5) * cell + F) / c;
    bool found = false;
    if (since > 0.0 && since <= lag) {
        // still where it was
        float kind = h(float2(i, j) + seeds.x * 1.3);
        found = kind >= AT_ONCE && kind < late && h(float2(j, i) + 8.1) <= keep;
    }
    for (int k = 0; k < 2; k++) {
        if (found) break;
        float tl = k == 0 ? t : t - lag;
        float disc = c * c - 2.0 * A * (c * tl - F - v);
        if (disc < 0.0) continue;
        float sq = sqrt(disc);
        for (int r = 0; r < 2; r++) {
            if (found) break;
            float tau = (c + (r == 0 ? -sq : sq)) / A;
            if (tau < 0.0 || tau > tl) continue;
            j = floor((c * (tl - tau) - F) / cell);
            float v0 = (j + 0.5) * cell;
            float age = tl - (v0 + F) / c;
            float dropped = 0.5 * A * age * age;
            if (age <= 0.0 || abs(v - v0 - dropped) >= 0.5 * cell) continue;
            // which kind it is
            float2 id = float2(i, j);
            float kind = h(id + seeds.x * 1.3);
            if (k == 0 ? kind >= AT_ONCE : (kind < AT_ONCE || kind >= late)) continue;
            // (where a column's grains fall into one another as they drop, only as many as fit: they stay grains, and do
            // not run together into a line); and they thin out as they drop, below the cover and at the end
            if (h(id + 23.9) > abs(1.0 - A * age / c) || h(id.yx + 8.1) > keep * (1.0 - dropped / (size.y * 2.2))) continue;
            since = t - (v0 + F) / c;
            found = true;
        }
    }
    src = size * 0.5 + float2(gdir.y, -gdir.x) * ((i + 0.5) * cell) + gdir * ((j + 0.5) * cell);
    return found && src.x >= -far && src.y >= -far && src.x < size.x + far && src.y < size.y + far;
}
// 3D 沙盘: the leaving cover's ink at grain [g] ([cc] its middle) once it has let go, as body() tells it. Round a soft edge the
// standing cover's grains go on flowing out: asked of them, a falling grain came and went as they passed its place. Loose,
// it is there or not once and for all, as many of them as the soft edge has there (and this takes no more than its share)
float3 loose(float2 cc, float2 g) {
    if (style < 0.5 || style > 1.5) return body(cc, seeds.x, 0.0);
    float u = softU(cc);
    if (u <= 0.0) return float3(1.0, cc);
    float2 q = cc - lean * pow(min(u / (reach + tiltFrom()), 1.6), leanPow);
    u = softU(q);
    if (u <= 0.0) return float3(1.0, q);
    if (u >= softFar()) return float3(0.0, cc);
    float2 rel = q - size * 0.5;
    float2 r = abs(rel) - (size.x * 0.5 - core - rounding);
    float entry;
    if (r.x > 0.0 && r.y > 0.0) entry = 4.0 * rimU.x + ((rel.x > 0.0 ? 1.0 : 0.0) + (rel.y > 0.0 ? 2.0 : 0.0)) * rimU.y + floor(atan(r.y, r.x) * (rounding + 0.5 * spread) / cell);
    else if (r.x > r.y) entry = (rel.x > 0.0 ? 1.0 : 0.0) * rimU.x + floor(q.y / cell);
    else entry = (rel.y > 0.0 ? 3.0 : 2.0) * rimU.x + floor(q.x / cell);
    float keep = softKeepAt(u, softLay(laneRim(entry, 0.0)));
    if (h(g + 61.3) >= keep) return float3(0.0, cc);
    float2 o = max(abs(rel) - size * 0.5, float2(0.0));
    float2 c = q + (float2(h(g + 51.7), h(g + 77.3)) - 0.5) * (2.0 * min(0.6 * (o.x + o.y), 10.0));
    return float3(1.0 + softToned(keep), clamp(c, float2(0.5), size - 0.5));
}
const float SLIP = 2.0;        // how much sooner or later than its row a grain may let go, all told (rows)
const float LASTS = 0.42;      // how long the last of the sand is seen after it let go, on average (s)
const float SAND_STREWN = 6.0; // how many grains to any side of its own place a fallen grain's colour may come from
// 3D 沙盘: the leaving cover crumbles into its own fine grains (one per [cell]), each let go as the front passes it and
// falling, faster and faster, the way the phone points (fall3: across the glass and into the paper, or out of it),
// seen in perspective from in front of the cover's middle. Grains that fall the same way all head straight for one
// vanishing point on the screen (or away from it, coming out of the paper), each scaled about it by how deep it is: so
// a grain seen at p started on the ray from that point through p, and how far along it (x, from p) is solved from its
// fall, as crumb() does for a column (two answers: one just let go, one that has come far). All of it falls as one
// body of sand (no layers of it apart, each a copy of the picture), at one pace. Everything about a grain - when it lets
// go, whether it is there, how long it lasts, its colour - hangs on which grain it is and never on where on the screen it
// is looked for: so the eye can follow it down. (Strewn afresh at every place on the screen, to break up the rows of the
// grid, grains lit up where they were and went out again: the sand flickered instead of falling, at any frame rate. The
// rows are broken up by each grain's own moment instead, and what thins it out goes grain by grain, sooner here and
// later there.) The nearest grain at a pixel is the one seen. Deep in the paper (or near the eye) and past the room
// round the cover it goes.
half4 crumb3(float2 at, float front) {
    float t = tr.y;
    float c = tr.z;
    float2 mid = size * 0.5;
    float2 across = float2(gdir.y, -gdir.x);
    float FL = fall3.w;
    float far = beyond();
    float3 f = fall3.xyz;
    // (depth is foreshortened: in it they go 2.5 times as fast, or sinking into the paper they would hardly move)
    float fz = f.z * 2.5;
    fz = abs(fz) < 0.05 ? (fz < 0.0 ? -0.05 : 0.05) : fz;
    float2 V = mid + f.xy * (FL / fz);
    float2 p = at;
    float alongP = dot(p - mid, gdir);
    float uP = dot(p - mid, across);
    float2 rq = p - V;
    float r = length(rq);
    if (r < 0.5) return half4(-1.0);
    float2 e = rq / r;
    // a grain from p + e x, let go at age = al - beta x ago, is seen at p when gam age^2 = FL x (gam with its strand's
    // pace); solved twice: with the front's rag and the strand across from p (one solve gives both answers), then with
    // those across from where that grain started
    float beta = dot(e, gdir) / c;
    float al0 = t - (alongP + tr.w - rag(uP, seeds.x)) / c;
    float gam0 = 0.5 * fall.x * r * fz;
    float a20 = gam0 * beta * beta;
    float b20 = -(2.0 * gam0 * al0 * beta + FL);
    float c20 = gam0 * al0 * al0;
    float disc0 = b20 * b20 - 4.0 * a20 * c20;
    if (disc0 < 0.0) return half4(-1.0);
    float sq0 = sqrt(disc0);
    float qq0 = -0.5 * (b20 + (b20 < 0.0 ? -sq0 : sq0));
    float down = length(f.xy);
    float2 bestG = float2(0.0);
    float2 bestAt = float2(0.0);   // where the nearest grain seen here takes its colour from
    float bestK = -1.0;
    float bestTone = 1.0;
    float bestD = 0.0;             // and how far it has fallen
    float2 lane = abs(gdir.y) < abs(gdir.x) ? float2(1.0, 0.0) : float2(0.0, 1.0);
    float slack = 2.1 * band / c;  // how far the front's rag can put a first answer out (s)
    for (int root = 0; root < 2; root++) {
        // (sinking into the paper the older of the two is the deeper one: behind a grain already found)
        if (root == 1 && bestK > 0.0 && fz > 0.0) break;
        float x = 0.0;
        bool ok = false;
        if (root == 0) { ok = abs(qq0) > 1e-6; x = ok ? c20 / qq0 : 0.0; }
        else { ok = abs(a20) > 1e-9; x = ok ? qq0 / a20 : 0.0; }
        ok = ok && r + x > 0.0 && abs(x) < size.x * 8.0;
        float had = al0 - beta * x;
        if (!ok || had < -slack || had > LASTS * 1.6 + slack) continue;
        float u1 = dot(p + e * x - mid, across);
        float2 rg = ragOn(u1);
        float al = t - (alongP + tr.w - rg.x) / c;
        float gam = 0.5 * fall.x * r * fz;
        float a2 = gam * beta * beta;
        float b2 = -(2.0 * gam * al * beta + FL);
        float c2 = gam * al * al;
        float disc = b2 * b2 - 4.0 * a2 * c2;
        if (disc < 0.0) continue;
        float sq = sqrt(disc);
        float qq = -0.5 * (b2 + (b2 < 0.0 ? -sq : sq));
        if (root == 0) { ok = abs(qq) > 1e-6; x = ok ? c2 / qq : 0.0; }
        else { ok = abs(a2) > 1e-9; x = ok ? qq / a2 : 0.0; }
        ok = ok && r + x > 0.0 && abs(x) < size.x * 8.0;
        had = al - beta * x;
        if (!ok || had < -SLIP * cell / c || had > LASTS * 1.6) continue;
        float2 s = p + e * x;
        // the share of the sand left here by now: grain by grain it goes, most of it soon and a few much later, sooner
        // in some places than in others, torn like the crumbling front
        had /= 0.5 + 1.1 * ragAt(2.0 * clamp(floor(u1 / cell) - colU.y, 0.0, colU.z), 1e6, colU.x);
        float left = max(1.0 - smoothstep(0.05 * down, 0.25 - 0.03 * down, had), 0.24 * (1.0 - smoothstep(0.1, LASTS, had)));
        left *= 1.0 - fall.z;
        // the grain there and its neighbours along the ray. (Where what let go first runs away from the rest the sand is drawn
        // out: a row of the grid is missing each time it has come a grain further, all along the front at once, and that was a
        // bright line. With every column a part of a grain further on than the next, taken up over the first grain's length,
        // the same gaps lie strewn)
        s -= lane * ((h(float2(floor(dot(s, lane.yx) / cell), 29.3) + seeds.x) - 0.5) * min(length(p - s), cell));
        for (int j = -1; j <= 1; j++) {
            float2 g = floor((s + e * (cell * float(j))) / cell);
            float2 cc = (g + 0.5) * cell;
            if (cc.x < -far || cc.y < -far || cc.x >= size.x + far || cc.y >= size.y + far) continue;
            // a little of the old ink simply goes (asked first: it needs no more than the grain's place)
            float lot = h(g.yx + 8.1);
            if (lot > left || h(g + seeds.x * 1.3) > 0.92) continue;
            float uc = dot(cc - mid, across);
            float slip = (h(g.yx + 5.3) - 0.5) * SLIP * cell / c;
            float age = t - (dot(cc - mid, gdir) + tr.w - rg.x - rg.y * (uc - u1)) / c - slip;
            if (age <= 0.0) continue;
            float d = 0.5 * fall.x * age * age;
            float den = FL + fz * d;
            if (den < FL * 0.4) continue;                               // come out of the paper, too near the eye
            float k = FL / den;
            if (k <= bestK) continue;                                   // a nearer grain is already seen here
            float2 P = V + (cc - V) * k;
            P += lane * ((h(float2(dot(g, lane.yx), 29.3) + seeds.x) - 0.5) * min(length(P - cc), cell));
            float hw = max(0.5 * cell * k, 0.5);
            float2 off = abs(p - P);
            if (off.x > hw || off.y > hw) continue;
            // (where grains fall into one another along the ray, few enough that they stay grains: all of them there ran
            // together into long hairs)
            float go = (r + dot(cc - p, e)) * k * k * fz / FL * fall.x * age;
            float run = k + go * beta;
            if (h(g + 23.9) > 0.01 + 2.2 * run * run || abs(go * slip) > abs(run) * cell) continue;
            // it thins out deep in the paper, near the eye and past the room round the cover, too
            float keep = k < 1.0 ? smoothstep(0.28, 0.62, k) : 1.0 - smoothstep(1.7, 2.4, k);
            keep *= 1.0 - smoothstep(room * 0.35, room, length(max(abs(P - mid) - mid, float2(0.0))));
            if (lot > left * keep) continue;
            float3 b = loose(cc, g);
            if (b.x < 0.5) continue;
            bestG = g; bestAt = b.yz; bestK = k; bestTone = b.x; bestD = d;
        }
    }
    // (the picture is read once, for the grain that is seen, and what it falls over once: the sand on the surface, over
    // the part of its own picture that still stands or over the new one, is told from it by its tone)
    if (bestK < 0.0) return half4(-1.0);
    float2 strewn = (float2(h(bestG + 41.7), h(bestG.yx + 67.3)) * 2.0 - 1.0) * cell
        * min(SAND_STREWN, band * 0.4 / cell) * smoothstep(0.0, band, bestD);
    half4 col = inked(art(clamp(bestAt + strewn, float2(0.5), size - 0.5), 0.0), bestTone);
    if (pass > 0.5) return col;
    return over(col, at, front > 0.0, 0.32, smoothstep(0.0, band * 0.8, bestD));
}
// ---- the grains the cover sheds: the framed corona's lanes, leaving from the whole picture's edge ----
// from the middle out to where the grains are born, along [u] (unit): the frame with its corners rounded as the soft
// edge's are there (a square corner left a fan of bare paper between the picture's round corner and the first grains)
float edgeAt(float2 u) {
    float2 a = abs(u);
    float2 hs = boxGeo.zw;
    float te = min(hs.x / max(a.x, 1e-4), hs.y / max(a.y, 1e-4));
    float rr = min(frameRound, min(hs.x, hs.y));
    float2 c = hs - rr;
    if (rr > 0.0 && a.x * te > c.x && a.y * te > c.y) {
        float b = dot(a, c);
        te = b + sqrt(max(b * b - dot(c, c) + rr * rr, 0.0));
    }
    return te;
}
// how far [q] is outside that rounded frame grown by [grow] (0 inside)
float outside(float2 q, float grow) {
    float rr = min(frameRound, min(boxGeo.z, boxGeo.w));
    float2 r = abs(q - boxGeo.xy) - (boxGeo.zw + grow - rr);
    return max(cornerLen(max(r, float2(0.0))) - rr, 0.0);
}
float4 laneAt(float2 q) {
    float2 rel = q - boxGeo.xy;
    float rho = max(length(rel), 1e-3);
    float2 u = rel / rho;
    float te = edgeAt(u);
    float a0 = (atan(rel.y, rel.x) / 6.2831853 + 0.5) * lanes;
    return float4(mod(floor(a0), lanes), fract(a0), rho, te);
}
float speedOf(float lane) { return (0.5 + 0.9 * h(float2(lane, 3.0))) * reach * 0.3 * speed; }
// how far a grain has come out, in reaches (the tilt and the jolt act from there on): from its root, or round the soft
// edge from the whole picture (over that and a reach: as far out it drifts as far)
float outAt(float fromBirth) { float f = tiltFrom(); return clamp((fromBirth - lead + f) / (reach + f), 0.0, 1.6); }
// round the soft edge, how far out the corona's edge is as it spreads out or draws in ([b] bloom, 1: past all of it), in
// 1.75 fades: so that how much of it shows goes evenly with [b], easing a little in and out (half of it in step with b,
// half a smoothstep's), from the first moment to the last: no quick start and pause, no last part gone at once (fitted
// to how much a 1020 px cover's corona shows with its edge at each place; the last 3% sweeps out the faintest grains)
float spreadOf(float b) {
    float b4 = b * b * b * b;
    return 0.4224 * sqrt(b) - 0.0847 * b + 0.2294 * b * b + 0.2096 * b4 * b4 * b4 + 0.2233 * smoothstep(0.97, 1.0, b);
}
// the way out along [lane]
float2 laneDir(float lane) { float ang = ((lane + 0.5) / lanes - 0.5) * 6.2831853; return float2(cos(ang), sin(ang)); }
// how far out of the frame grain [slot] of a lane going at [sp] is
float dmAt(float sp, float slot, float gk, float pitch) { return (exp(gk * ((slot + 0.5) * pitch + sp * time)) - 1.0) / gk; }
float3 grainAt(float lane, float2 u, float sp, float slot, float gk, float pitch) {
    float te = edgeAt(u);
    float dm = dmAt(sp, slot, gk, pitch);
    float2 jit = (float2(h(float2(lane, slot) + 7.0), h(float2(lane, slot) + 13.0)) - 0.5) * 0.9;
    return float3(boxGeo.xy + u * (te + dm) + jit + keepOut(shiftAt(outAt(dm)), u), dm);
}
half4 shed(float2 p) {
    float d0 = outside(p, 0.0);
    // (round the soft edge the tilt and the jolt may carry grains born on the frame in over it, as they do its own)
    if (d0 <= 0.0) {
        float f = tiltFrom();
        float uIn = softU(p);
        if (f <= 0.0 || uIn <= 0.0 || dot(abs(lean) + abs(push), float2(1.0)) <= 0.0) return none();
        d0 = uIn - f;
    }
    float gk = pre.x;
    float pitch = pre.y;
    float2 q = p - keepOut(shiftAt(outAt(d0)), normalize(p - boxGeo.xy));
    float4 L = laneAt(q);
    if (L.z - L.w <= 0.0) return none();
    float sp = speedOf(L.x);
    float slot = floor((log(1.0 + gk * (L.z - L.w)) / gk - sp * time) / pitch);
    q = p - keepOut(shiftAt(outAt(dmAt(sp, slot, gk, pitch))), laneDir(L.x));
    // counted from the root: thickest there, thinning outwards
    float dq = outside(q, lead);
    if (style > 0.5 && style < 1.5) {
        // (round the soft edge, before its lane is looked up: past the furthest any outline reaches nothing shows,
        // nor past where the corona is cut as it spreads out or draws in, whatever the outline there)
        float fmax = reach * (0.45 + 0.5 * (0.5 + 0.5 * outline.x) + 0.3);
        if (dq >= fmax * 1.05 + 1.0) return none();
        if (bloom < 1.0 && dq >= fmax * 1.75 * spreadOf(bloom) * 1.001 + 1.0) return none();
    }
    L = laneAt(q);
    float d = L.z - L.w;
    if (d <= 0.0) return none();
    float lane = L.x;
    sp = speedOf(lane);
    slot = floor((log(1.0 + gk * d) / gk - sp * time) / pitch);
    float2 out2 = laneDir(lane);
    float3 G = grainAt(lane, out2, sp, slot, gk, pitch);
    float2 g = float2(lane, slot);
    float grow = 1.0 + gk * dq;
    float rm = min(L.z * pre.z, pitch * (1.0 + gk * d));
    float cz = max(1.0, min(cell * grow, rm - 1.0));
    float rr = length(p - G.xy) / (0.5 * cz);
    if (cz < 3.5) {
        float k = floor(cz + 0.5);
        float2 f = floor(p) - floor(G.xy - k * 0.5 + 0.5);
        if (f.x < 0.0 || f.y < 0.0 || f.x >= k || f.y >= k) return none();
    } else if (rr > 1.0) return none();
    float soft = clamp((grow - 1.0) * 1.4, 0.0, 1.0);
    if (h(floor(p) + 0.37) > mix(1.0, 1.0 - smoothstep(0.24, 1.0, rr), soft)) return none();
    float life = fract(h(g + 9.0) + time * (0.35 + 0.4 * h(g + 4.0)));
    if (style > 0.5 && style < 1.5) {
        // (round the soft edge, before the outline is read here: past the furthest any outline reaches nothing shows,
        // and a grain no outline could leave shows nowhere: the most its share can be is with the most reach)
        float fmax = reach * (0.45 + 0.5 * (0.5 + 0.5 * outline.x) + 0.3);
        if (h(g) >= min(0.72, pre.w * 1.18 * exp(-pow(dq / (0.7 * fmax), 2.4)) / (grow * grow)) * 1.0001 + 1e-6) return none();
    }
    float dens;
    // how far out it fades by (round a frame, a reach)
    float fade = reach;
    if (style > 0.5 && style < 1.5) {
        // round the soft edge it carries the soft edge on: its grains as many where they leave as the soft edge's there
        // (or fewer), staying about as many for a while, then thinning out more and more quickly, the last few
        // gradually; and as far out as the outline lies there (the cover's own, a little further where its soft edge
        // reaches further), swelling and shrinking slowly with the grains' clock, so the halo has no rounded square's
        // edge either (all of a grain as where its middle left the whole part)
        float2 rt = rimRoot(G.xy - keepOut(shiftAt(outAt(G.z)), out2));
        // (the outline there: the soft edge's own, read from its lane's entry in the table, as the soft edge reads it)
        float2 rq = rt - size * 0.5;
        float inner = size.x * 0.5 - core - rounding;
        float2 rr = abs(rq) - inner;
        float entry;
        if (rr.x > 0.0 && rr.y > 0.0) entry = 4.0 * rimU.x + ((rq.x > 0.0 ? 1.0 : 0.0) + (rq.y > 0.0 ? 2.0 : 0.0)) * rimU.y + floor(atan(rr.y, rr.x) * (rounding + 0.5 * spread) / cell);
        else if (rr.x > rr.y) entry = (rq.x > 0.0 ? 1.0 : 0.0) * rimU.x + floor(rt.y / cell);
        else entry = (rq.y > 0.0 ? 3.0 : 2.0) * rimU.x + floor(rt.x / cell);
        float2 n = laneRim(entry, 1.0);
        float2 lay = softLay(n);
        fade = reach * (0.45 + 0.5 * (0.5 + outline.x * (n.x - 0.5)) + 0.3 * rim(rt, float2(seeds.y * 0.9 + 31.0 + time * 0.09, 17.0 - time * 0.06)));
        float ue = core - frame.x;
        float kE = softKeepAt(ue, lay);
        dens = min(0.72, pre.w * 1.18 * exp(-pow(dq / (0.7 * fade), 2.4)) / (grow * grow)) * min(kE / 0.3, 1.0);
        // and it comes in as the soft edge's grains thin out: from where they leave none, then as many more as the soft
        // edge has fewer, so the two together thin out evenly, with no ring between them
        dens *= clamp(1.0 - softKeepAt(dq + ue, lay) / max(kE, 1e-3), 0.0, 1.0);
    } else dens = min(0.72, pre.w * (0.9 * exp(-dq / (reach * 0.1)) + 0.28 * exp(-dq / (reach * 0.35))) / (grow * grow));
    if (h(g) >= dens) return none();
    float a = (0.6 + 0.35 * h(g + 2.0)) * smoothstep(0.0, 0.12, life) * (1.0 - smoothstep(0.7, 1.0, life));
    a *= (style > 0.5 && style < 1.5 ? 1.0 - smoothstep(fade * 0.85, fade * 1.05, dq) : 1.0 - smoothstep(reach * 0.5, reach, dq)) / sqrt(grow);
    // drawn in (paused) or spreading out: its outer edge closes in on the cover (all of it out: nothing of this). It
    // starts in quickly over the last sparse grains (round a frame, past half a reach hardly any show) and then closes
    // in at an even pace over the part that shows, its grains fading out softly just inside it (round the soft edge,
    // as far out as the outline lies there: it closes in on its own shape)
    if (bloom < 1.0) {
        float e = style > 0.5 && style < 1.5 ? fade * 1.75 * spreadOf(bloom)
            : reach * mix(0.55 * bloom, 1.3, smoothstep(0.85, 1.0, bloom));
        a *= 1.0 - smoothstep(e * 0.6 - 1.0, e, dq);
    }
    // where it left the picture; during a change, only a part of the cover the front has brought sheds the new one's
    // colours, a part still ahead sheds the leaving one's (or, where nothing is there yet, nothing at all)
    float2 e = clamp(boxGeo.xy + (q - boxGeo.xy) / L.z * (L.w + lead), frame.xy - lead + 1.0, frame.zw + lead - 1.0);
    float which = 1.0;
    if (tr.x > 0.5 && ahead(e) > 0.0) {
        if (tr.x > 1.5) return none();
        which = 0.0;
    }
    // (the soft edge has turned to this colour by where they leave: no step between them)
    half4 col = half4(grainTone(art(e, which).rgb), 1.0);
    if (mark > 0.5 && a > 0.3) return pass > 0.5 ? half4(0.996078) : half4(mix(paper.rgb, col.rgb, half(a)), 1.0);
    return pass > 0.5 ? half4(1.0) : col * half(a);
}
// no cover can have ink at [p] (neither needs working out, nor which of them shows there): round the soft edge further
// out of the whole part than any of its grains reach or drift (a pixel to spare; by its square, which the outline's
// corner norm never undercuts), round a frame off the box
bool inkless(float2 p) {
    if (style < 0.5 || style > 1.5) return p.x < 0.0 || p.y < 0.0 || p.x >= size.x || p.y >= size.y;
    float drift = 0.0;
    if (dot(abs(lean) + abs(push), float2(1.0)) > 0.0) {
        float span = reach + tiltFrom();
        float pl = length(push);
        float2 ps = pl > 0.25 * span ? push * (0.25 * span / pl) : push;
        float km = min(1.6, 4.0 * spread / span);
        drift = length(lean) * pow(km, leanPow) + length(ps) * km;   // (as softEdge bounds it)
    }
    float2 r = abs(p - size * 0.5) - (size * 0.5 - core - rounding);
    return max(r.x, r.y) - rounding - drift >= softFar() + 1.0;
}
half4 main(float2 p) {
    // the marker pass, well inside the box: both covers are whole here (no worn or soft edge reaches this far in)
    // and both carry the marker, so whatever shows (a crumb, the leaving cover, the shown one) is a marked picture
    // pixel; nothing needs working out (a cover still arriving has nothing ahead of its front: worked out as usual)
    if (pass > 0.5 && mark > 0.5 && marks.x > 0.5 && marks.y > 0.5 && tr.x < 1.5) {
        float d = min(min(p.x, size.x - p.x), min(p.y, size.y - p.y));
        float whole = style > 1.5 ? 0.0 : (style > 0.5 ? core + rounding : band * (erode * 0.65 + 0.05 + 2.3 * softness) + cell * 0.5);
        if (d > whole) return half4(0.996078);
    }
    // (at rest, as nearly always: the cover and its corona, with nothing of a change to carry along)
    if (tr.x < 0.5) {
        float3 b = body(p, seeds.y, 1.0);
        if (b.x > 0.5) return picture(inked(art(b.yz, 1.0), b.x), marks.y);
        return corona > 0.5 ? shed(p) : none();
    }
    // which cover shows here (0 the leaving one, 1 the shown one, neither: < 0), and whether a crumb lies over it
    float which = 1.0;
    bool grain = false;
    float2 src = p;
    float since = 0.0;
    float2 rel = p - size * 0.5;
    float2 uv = float2(dot(rel, float2(gdir.y, -gdir.x)), dot(rel, gdir));
    float2 e = sand > 0.5 ? float2(0.0) : torn(floor(uv.x / cell));
    float front = sand > 0.5 ? ahead(p) : aheadOf(uv.y, e);
    if (tr.x < 1.5) {
        // (3D 沙盘's grains fade out within [room] of the box: further out, in the corona, there are none to find;
        // nor further from every grain let go so far than any of them can have got: from the box, and from the part
        // of it the front has crossed, ragged by at most 2.1 bands)
        if (sand > 0.5) {
            float off = length(max(abs(rel) - size * 0.5, float2(0.0)));
            half4 k = off < room + cell * 3.0 + 1.0 && max(off - beyond(), front - band * 2.1) <= sandReach ? crumb3(p, front) : half4(-1.0);
            if (k.a >= 0.0) return picture(k, marks.x);
        } else grain = crumb(uv.x, uv.y, e, src, since);
    }
    // (the front's dither: the new cover shows a little ahead of the crumbs, where the ink that simply goes has gone
    // first, so the old one thins out down to its crumbs with no bright line between; 3D 沙盘's
    // grains are the old cover where they let go, so there the old cover stays a little behind the front instead,
    // thinning out grain by grain: the sand comes away from it gradually, not along a hard line)
    if (inkless(p)) which = -1.0;
    else if (front > (sand > 0.5 ? -fall.w * h(floor(p / cell) + 17.0 + seeds.y)
        : fall.w * max(h(floor(p / cell) + 17.0 + seeds.y) - CRUMBS, 0.0) / (1.0 - CRUMBS))) which = tr.x < 1.5 ? 0.0 : -1.0;
    // the crumb first, then the cover under it (written once for both: a cover's soft edge is most of the program)
    for (int i = 0; i < 2; i++) {
        if (i == 0 ? !grain : which < 0.0) continue;
        float w = i == 0 ? 0.0 : which;
        float3 b = body(i == 0 ? src : p, w < 0.5 ? seeds.x : seeds.y, w);
        if (b.x < 0.5) continue;
        half4 c = inked(art(b.yz, w), b.x);
        if (i == 0 && pass < 0.5) c = over(c, p, false, 0.34, smoothstep(0.0, 0.06, since));
        return picture(c, w < 0.5 ? marks.x : marks.y);
    }
    if (corona > 0.5) return shed(p);
    return none();
}
"""

/**
 * How the borderless cover looks (个性设置 → 无边框). [soft]: the soft edge's width (1: normal); [grain]: the grains'
 * size (1: one device pixel, as fine as dissolving text; 1.75 the framed corona's; 2.5 coarse); [scaleSmall]: a
 * smaller cover has finer grains that reach less far; [flow]: how fast the soft edge's grains flow (活跃度; 1: normal,
 * 0: they stand still, 2: twice as fast).
 */
internal data class BorderlessLook(val soft: Float = 1f, val grain: Float = 1f, val scaleSmall: Boolean = true, val flow: Float = 1f,
    val ink: Boolean = false) {
    /** How much the soft edge's outline swells and draws in (柔边轮廓): all of it for 墨迹; not at all for 方正. */
    val swell: Float get() = if (ink) 1f else SQUARE_SWELL
    val fine: Float get() = if (ink) 1f else SQUARE_FINE
    /** Its corners: round for 墨迹, nearly square for 方正 (the norm they are measured in, see the shader's cornerLen). */
    val squareP: Float get() = if (ink) 2f else SQUARE_P
}

/**
 * 柔边轮廓 方正: the outline's swells this much of 墨迹's, its finer wander this much, its corners in this norm: a square with
 * straight sides (the grains alone soften them). Only the front of a crumbling cover is torn, never the cover's own edge.
 */
internal const val SQUARE_SWELL = 0f
internal const val SQUARE_FINE = 0f
internal const val SQUARE_P = 6f
/** The shader's softFar: as far out of the whole part as the soft edge's grains can be with this outline (px). */
internal fun softFar(spread: Float, swell: Float, fine: Float): Float {
    val nx = .5f + .5f * swell
    return min(3f * spread, spread * (.4f * (nx + .5f + .5f * fine) + 1.5f * (.55f + .9f * nx)) + .5f)
}
/** The furthest the corona round the soft edge fades out by, in reaches (the shader's fmax in shed). */
internal fun softFadeMax(swell: Float): Float = .45f + .5f * (.5f + .5f * swell) + .3f
/** The shader's spreadOf: how far out the corona round the soft edge is cut as it spreads out or draws in. */
internal fun spreadOf(b: Float): Float = LegacyCorona.spreadOf(b)
/** The soft edge's tilt: how it grows out from the picture (the corona round a frame: 1.3), and the share kept inwards. */
internal const val SOFT_LEAN_POW = 2f
internal const val SOFT_UP_KEEP = .4f
/** How far apart from the paper the soft edge's grains and its corona's are kept (luminance; round a frame .3). */
internal const val SOFT_TONE_C = .2f

internal fun ink.music.core.model.AppSettings.borderlessLook() = BorderlessLook(coverEdgeSoft, coverGrain, coverScaleSmall, coverEdgeFlow, coverEdgeInk)

/**
 * How far past a cover [side] across its grains still show (封面粒子's corona; 无边框 with it: the soft edge's tail and
 * the corona round that), dp: the room a layout leaves round the cover. Landscape and the wide panel left a few dp,
 * and the box round the cover cut the grains off there in a straight line. (Past about 0.8 of the shaders' bound the
 * grains are few and faint: a cut there does not show.) 0 without 封面粒子, and outside A.
 */
@Composable
internal fun coverHalo(side: Dp): Dp {
    if (!LocalInk.current.isA) return 0.dp
    val s by LocalBackend.current.settings.settings.collectAsStateWithLifecycle()
    if (!s.coverDust) return 0.dp
    val look = s.borderlessLook()
    val soft = s.coverDustBorderless && !s.coverDustErosion
    val scale = if (soft && look.scaleSmall) (side.value / FULL_COVER_DP).coerceIn(.35f, 1f) else 1f
    val reach = (28f + 18f * s.coverDustLevel.coerceAtMost(2f)) * scale
    return (reach * (if (soft) softFadeMax(look.swell) else 1f) * .8f).dp + (if (soft) 0.dp else 4.dp)
}

/** An ink grain of the borderless cover, px: 细 one device pixel (the ink morph's), 中 the framed corona's, 粗 coarser. */
internal fun borderlessCell(grain: Float, density: Float, scale: Float): Float = when {
    grain < 1.4f -> 1f
    grain < 2.1f -> max(1f, round(density * .75f * scale))
    else -> max(2f, round(density * .75f * scale * 1.75f))
}

/** 碎裂下落 for this cover: the setting, or (跟随样式) for the borderless cover only. */
internal fun ink.music.core.model.AppSettings.crumbleCovers(borderless: Boolean) = when (coverChange) {
    1 -> false
    2 -> true
    else -> borderless
}

/** 3D 沙盘: how long a change of covers takes, and the share of it the front needs to cross the cover. */
internal const val SAND_CHANGE_MS = 1500
private const val SAND_SHARE = .5f

/** A picture loaded for the cover; a new one each time, so the same picture loaded again still counts as news. */
private class Arrival(val ink: CoverInk?)

/**
 * The player's cover printed by one shader (A). Borderless ([hard] false): no frame, the edge worn away, or with
 * [particles] (封面粒子, [strength] its level) a soft edge the framed corona's grains leave from. [hard]: inside the frame,
 * the picture's own square edge (no wear, no grains; the frame's corona is drawn apart) — the shader is there only for
 * 碎裂下落. [ownChange]: a new cover arrives by 碎裂下落 here; false: it just replaces the last (an ink transition
 * round this does the change). [sand]: 3D 沙盘, the leaving cover's grains fall the way the phone points, into the
 * paper too. [fallSpace]: the room round the cover falling ink may use.
 *
 * A change is never cut short: a cover that is ready while one is still changing waits for it, and that one plays on
 * faster ([CHANGE_HURRY]) to its end, so a quick skip never makes a picture jump in or grains vanish mid-fall.
 */
@Composable
internal fun BorderlessPlayerCover(
    url: String?, side: Dp, playing: Boolean, particles: Boolean, strength: Float,
    modifier: Modifier = Modifier, fallSpace: Dp = 20.dp, look: BorderlessLook = BorderlessLook(),
    hard: Boolean = false, ownChange: Boolean = true, sand: Boolean = false,
) {
    val context = LocalContext.current
    val ink = LocalInk.current
    val dens = LocalDensity.current.density
    val mark = LocalMarkPictures.current && !LocalPictureMarked.current && !ink.inkOnImages
    val animate = !ink.instant && !ink.eink
    val shaders = remember { ErosionShaders.make(animate && particles && !hard, mark) }
    // Android 10 to 12: the same shader, run by OpenGL
    val gl = if (shaders == null && glEffects) rememberGlPicture() else null
    val clock = remember(gl) { GlClock() }
    val tables = remember(shaders, gl) { shaders?.tables ?: if (gl != null) ErosionTables() else null }
    val shaded = tables != null
    // the playing song's picture is held (PlayerArt): coming back to the page it is there from the first frame. Only a
    // picture that had to be fetched makes an entrance
    var current by remember { mutableStateOf(url?.let(PlayerArt::cover)) }
    var old by remember { mutableStateOf<CoverInk?>(null) }
    var arrived by remember { mutableStateOf<Arrival?>(null) }   // the newest picture loaded
    val elapsed = remember { mutableFloatStateOf(0f) }           // seconds into the change under way
    var changing by remember { mutableStateOf(false) }
    var sandChange by remember { mutableStateOf(false) }         // this change is 3D 沙盘's
    var gravity by remember { mutableStateOf(Offset(0f, 1f)) }
    val depth = remember { floatArrayOf(0f, 1f, 0f) }            // 3D 沙盘: the way grains fall (x right, y down, z into the paper)
    // (stepped only round the soft edge: its own tilt, jolt and clock, see CoverCoronaMotion.soft)
    val motion = remember { CoverCoronaMotion().apply { soft = true } }
    val edge = remember { floatArrayOf(0f) }                     // the worn edge's clock, s
    val tick = remember { mutableLongStateOf(0L) }
    // 封面粒子's corona: the shader's own grains, or (before Android 13) the same grains worked out on the CPU
    val sheds = animate && particles && !hard
    // (3D 沙盘's program made before its first change, not as that starts)
    // (and drawn once, a pixel of it under the still cover, when the page has settled: only a drawn program is compiled)
    val warming = remember { mutableStateOf(false) }
    LaunchedEffect(sand, sheds, mark, gl) {
        if (gl != null) {
            // (the ones first wanted at once, 3D 沙盘's once the page has settled)
            warmGl(glErosion(sheds, false, mark))
            if (sand) { delay(1500); warmGl(glErosion(sheds, true, mark)) }
        }
        if (!sand || shaders == null) return@LaunchedEffect
        if (shaders.program(sheds, true, mark).drawn) return@LaunchedEffect
        delay(1500)
        warming.value = true
    }
    val shedding = sheds && shaded
    // gravity steers the change of covers (read when it starts) and the grains; songs change while the music plays
    DeviceMotion.Track(animate && (playing || sand), fast = sheds)
    if (sheds) DisposableEffect(Unit) { AudioPulse.hold(); onDispose { AudioPulse.drop() } }
    // (not its own change: its first picture still comes in, if it had to be waited for)
    val wantsChange by rememberUpdatedState((ownChange || current == null) && animate && shaded)
    // (no shader at all: Android 8 and 9) the change goes grain by grain, the new cover's grains where the old one's go
    val wantsLegacyChange by rememberUpdatedState(ownChange && animate && !shaded)
    val wantsSand by rememberUpdatedState(sand)
    val partial by rememberUpdatedState(ink.partialRefresh)
    val reveal by rememberUpdatedState(ink.imageReveal)

    LaunchedEffect(url, context) {
        // the last picture stays until the next one has loaded; a failed load never replaces it with anything
        val key = url?.let(::revealKey)
        val newest = arrived.let { if (it != null) it.ink else current }
        if (key != null && newest?.key == key) return@LaunchedEffect
        // back to the picture still shown, while another waits: that one is dropped
        if (key != null && current?.key == key) { arrived = Arrival(current); return@LaunchedEffect }
        val next = if (url == null) null else PlayerArt.loadCover(context, url) ?: return@LaunchedEffect
        if (newest == null && next == null) return@LaunchedEffect
        arrived = Arrival(next)
    }

    // the changes, one after another (each to the newest picture there is when it starts)
    LaunchedEffect(animate, tables, clock) {
        snapshotFlow { arrived }.collect { a ->
            if (a == null) return@collect
            val next = a.ink
            if (next != null && current?.key == next.key || current == null && next == null) return@collect
            val previous = current
            val legacy = wantsLegacyChange && next != null && previous != null && (partial || reveal)
            val run = wantsChange && next != null && (previous != null && partial || reveal) || legacy
            val asSand = run && !legacy && wantsSand && previous != null
            if (run && !legacy && previous != null) withContext(Dispatchers.Default) { runCatching { tables?.prepare(previous, next!!) } }
            elapsed.floatValue = 0f
            gravity = fallDirection(DeviceMotion.fallX, DeviceMotion.fallY)
            depth[0] = DeviceMotion.fallX; depth[1] = DeviceMotion.fallY; depth[2] = -DeviceMotion.fallZ
            old = if (run) previous else null
            current = next
            sandChange = asSand
            changing = run
            if (!run) return@collect
            val total = (if (legacy) LEGACY_CHANGE_MS else if (asSand) SAND_CHANGE_MS else COVER_CHANGE_MS) / 1000f
            val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            try {
                var last = 0L
                while (elapsed.floatValue < total) {
                    if (scale == 0f) { elapsed.floatValue = total; break }
                    withFrameNanos { now ->
                        // the frames' own times, as a tween keeps: a slow frame never makes the change itself slower
                        val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceAtLeast(0f) / scale
                        last = now
                        // a newer cover is waiting: this one hurries to its end (it is never cut short)
                        elapsed.floatValue = min(total, elapsed.floatValue + dt * (if (arrived !== a) CHANGE_HURRY else 1f))
                        clock.ask()
                    }
                }
            } finally {
                changing = false
                old = null
                sandChange = false
            }
        }
    }

    LaunchedEffect(animate, playing, sheds, current != null, clock) {
        if (!animate || current == null) return@LaunchedEffect
        motion.last = 0L
        var last = 0L
        var drawn = 0L
        while (true) {
            val more = withFrameNanos { now ->
                val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, .1f)
                last = now
                val moving = sheds && motion.step(now, playing, dens)
                // the edge wears while the music plays, quicker when it is loud
                if (playing) edge[0] = (edge[0] + dt * (.5f + (if (shedding) .9f * motion.loud else 0f))) % 4096f
                // the grains move every frame; the edge alone changes slowly: 12 steps a second, like a panel's partial refresh
                if (moving || playing && now - drawn >= 83_000_000L) { if (!clock.ask()) tick.longValue = now; drawn = now }
                playing || moving
            }
            // once more, as it stopped: the corona all the way in (the last frame drawn still had a little of it out)
            if (!more) { tick.longValue++; break }
        }
    }

    val filter = remember(ink) { if (ink.coverTint) ColorFilter.colorMatrix(surfaceMatrix(ink)) else null }
    // before Android 13, 封面粒子's soft edge: worked out once a cover on the CPU, off the main thread (see softStill)
    val legacySoft = !shaded && sheds
    val legacyFrames = remember { mutableIntStateOf(0) }
    val legacyCorona = remember {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        LegacyCorona().apply { onReady = { main.post { legacyFrames.intValue++ } } }
    }
    // (whole pixels, as the canvas below is laid out: a fraction off, and a line of paper shows between it and the grains)
    val sidePx = with(LocalDensity.current) { side.roundToPx().toFloat() }
    if (legacySoft) LaunchedEffect(current, old, sidePx, look, ink.palette, ink.coverTint) {
        for (art in listOfNotNull(current, old)) {
            val k = softStillKey(art, sidePx, dens, look, ink)
            if (softStills.get(k) != null) continue
            val made = withContext(Dispatchers.Default) { softStill(art, sidePx, dens, look, ink) }
            softStills.put(k, made)
            tick.longValue++
        }
    }
    /**
     * This moment's picture by the shader, on a canvas [s] px square, [at] seconds into a change: its numbers, its box, and
     * what sets them, handed to [use].
     */
    fun shaded(s: Float, to: CoverInk, from: CoverInk?, at: Float,
               use: (style: Float, core: Float, rounding: Float, box: Rect, setUp: (Boolean, ShaderInputs, Float) -> Unit) -> Unit) {
        val tables = tables ?: return
        val band = erosionBand(s, dens)
        val softness = look.soft.coerceIn(.5f, 2f)
        val scale = if (look.scaleSmall) (s / (FULL_COVER_DP * dens)).coerceIn(.35f, 1f) else 1f
        val cell = borderlessCell(look.grain, dens, scale)
        val erode = 1f + (if (shedding) .35f * motion.loud else 0f)
        val style = if (hard) 2f else if (shedding) 1f else 0f
        // 封面粒子: whole inside [core]; from there the edge thins out over [spread], as wide as the worn edge's soft
        // part (the 柔边 setting widens both), a quarter of it past the box, round the corners on a curve ([rounding]);
        // the framed corona's grains leave from its outer part (where few of its grains are left), so the halo has its
        // thick first layer just round the picture's edge, as round the frame, from a frame rounded the same way there
        val softPx = band * 1.35f * softness
        val whole = min(cell * 2f + softPx * .78f, s * .25f)
        val reachOut = whole + softPx * .3f
        // (it starts thinning hardly at all, so it starts a little further in, to be as wide as it was)
        val core = min(whole + reachOut * .15f, s * .3f)
        val spread = reachOut + (core - whole)
        val rounding = spread * .5f
        val root = max(0f, whole - reachOut * .72f)
        val lv = strength * motion.density
        val shed = shedding && lv > .01f
        val reach = (28f + 18f * strength.coerceAtMost(2f)) * dens * scale
        val emitter = Rect(root, root, s - root, s - root)
        // the tilt and the jolt carry the corona's grains and the soft edge's (style 1: the picture's edge sags downhill
        // with them); as the corona draws in on a pause, the soft edge settles back with it, still once it is all in
        val tilt = if (style == 1f) smoothstep(0f, 1f, motion.bloom) else 1f
        val lean = if (style == 1f) Offset(motion.softLeanX * reach * tilt, motion.softLeanY * reach * tilt)
            else Offset(motion.leanX * reach * tilt, motion.leanY * reach * tilt)
        val push = if (style == 1f) Offset(motion.softPushX * dens * tilt, motion.softPushY * dens * tilt)
            else Offset(motion.pushX * dens * tilt, motion.pushY * dens * tilt)
        val leanPow = if (style == 1f) SOFT_LEAN_POW else 1.3f
        val ms = if (sandChange) SAND_CHANGE_MS else COVER_CHANGE_MS
        val seconds = if (changing) at else ms / 1000f
        val progress = (seconds * 1000f / ms).coerceIn(0f, 1f)
        val share = if (sandChange) SAND_SHARE else FRONT_SHARE
        val accel = if (sandChange) SAND_ACCEL else CRUMB_ACCEL
        val g = gravity
        val extent = .5f * s * (abs(g.x) + abs(g.y))
        val start = extent + band * (if (sandChange) FRONT_LEAD_SAND else FRONT_LEAD)
        val dither = band * 1.1f
        val frontSpeed = (2f * start + dither) / (ms / 1000f * share)
        val room = (fallSpace.value * dens).coerceAtLeast(0f)
        val bg = ink.palette.bg
        val mode = if (!changing) 0f else if (from != null) 1f else 2f
        var fx = depth[0]; var fy = depth[1]; var fz = depth[2]
        val fl = sqrt(fx * fx + fy * fy + fz * fz)
        if (fl < .1f) { fx = 0f; fy = 1f; fz = 0f } else { fx /= fl; fy /= fl; fz /= fl }
        tables.measures = floatArrayOf(s, cell, band, core, rounding, if (style == 1f) spread else 0f)
        fun setUp(generic: Boolean, sh: ShaderInputs, pass: Float) {
            val a = from ?: to
            sh.setFloatUniform("size", s, s)
            sh.setFloatUniform("cell", cell)
            sh.setFloatUniform("band", band)
            sh.setFloatUniform("flow", edge[0])
            sh.setFloatUniform("erode", erode)
            sh.setFloatUniform("softness", softness)
            if (generic || style != 1f) sh.setFloatUniform("style", style)
            sh.setFloatUniform("core", core)
            sh.setFloatUniform("spread", spread)
            sh.setFloatUniform("rounding", rounding)
            sh.setFloatUniform("seeds", a.seed, to.seed)
            tables.rag.apply(sh, a.seed, band, s, cell, still = !changing)
            if (style == 1f) tables.rim.apply(sh, a.seed, to.seed, s, cell, core, rounding, spread) else tables.rim.none(sh)
            sh.setPicture("artA", a.picture(s))
            sh.setPicture("artB", to.picture(s))
            sh.setPicture("fibre", tables.fibre)
            sh.setFloatUniform("surface", if (ink.coverTint) 1f else 0f)
            sh.setFloatUniform("cm", tables.matrix(ink))
            sh.setFloatUniform("co", tables.offsets(ink))
            sh.setColorUniform("bg", bg.copy(alpha = 1f).toArgb())
            sh.setColorUniform("paper", Color(bg.red * .93f + .012f, bg.green * .93f + .012f, bg.blue * .93f + .02f).toArgb())
            sh.setColorUniform("tint", ink.palette.fg.toArgb())
            if (generic) sh.setFloatUniform("mark", if (mark) 1f else 0f)
            sh.setFloatUniform("marks", if (a.opaque) 1f else 0f, if (to.opaque) 1f else 0f)
            if (generic) sh.setFloatUniform("pass", pass)
            sh.setFloatUniform("tr", mode, seconds, frontSpeed, start)
            sh.setFloatUniform("gdir", g.x, g.y)
            sh.setFloatUniform("fall", accel * dens, extent + room, smoothstep(.8f, 1f, progress), dither)
            sh.setFloatUniform("room", max(room, cell * 4f))
            if (generic) sh.setFloatUniform("sand", if (sandChange) 1f else 0f)
            sh.setFloatUniform("fall3", fx, fy, fz, 1.6f * s)
            sh.setFloatUniform("sandReach", if (sandChange) sandReach(seconds, accel * dens, fx, fy, fz, s, cell) else 0f)
            sh.setFloatUniform("corona", if (shed) 1f else 0f)
            sh.setFloatUniform("frame", emitter.left, emitter.top, emitter.right, emitter.bottom)
            sh.setFloatUniform("frameRound", rounding + core - root)
            sh.setFloatUniform("lead", 0f)
            sh.setFloatUniform("speed", 1f)
            sh.setFloatUniform("softPace", look.flow.coerceIn(0f, 2f))
            sh.setFloatUniform("outline", look.swell, look.fine)
            sh.setFloatUniform("squareP", if (style == 1f) look.squareP else 2f)
            sh.setFloatUniform("upKeep", if (style == 1f) SOFT_UP_KEEP else 1f)
            sh.setFloatUniform("toneC", if (style == 1f) SOFT_TONE_C else .3f)
            sh.setFloatUniform("boxGeo", s * .5f, s * .5f, emitter.width * .5f, emitter.height * .5f)
            val lanes = max(8f, round(6.2831853f * (emitter.width / 2f) / (cell * 1.6f)))
            sh.setFloatUniform("pre", max(motion.rise, .01f) / reach, cell * 1.6f, 6.2831853f / lanes,
                1.5f * lv.coerceAtMost(1.6f) * (.85f + .3f * motion.loud))
            sh.setFloatUniform("time", motion.time)
            sh.setFloatUniform("reach", reach)
            sh.setFloatUniform("bloom", motion.bloom)
            sh.setFloatUniform("lanes", lanes)
            sh.setFloatUniform("lean", lean.x, lean.y)
            sh.setFloatUniform("leanPow", leanPow)
            sh.setFloatUniform("push", push.x, push.y)
        }
        // drawn only as far as anything reaches: the grains (further the way the tilt and the jolt carry them), the
        // soft edge's tail past the box (carried as they are) and, during a change, the falling ink in the room round it
        var l = 0f; var t = 0f; var r = s; var b = s
        val far = 1.6f.pow(leanPow)
        val dx = lean.x * far + push.x * 1.6f
        val dy = lean.y * far + push.y * 1.6f
        if (style == 1f) {
            val spill = softFar(spread, look.swell, look.fine) - core + 2f
            l = -spill - max(0f, -dx); t = -spill - max(0f, -dy); r = s + spill + max(0f, dx); b = s + spill + max(0f, dy)
        }
        if (shed) {
            // (round the soft edge as far as the outline can lie furthest out (past its cut nothing shows), and while it
            // spreads out or draws in, no further than it is cut there)
            val m = if (style == 1f) {
                val fmax = reach * softFadeMax(look.swell)
                min(fmax * 1.05f + 2f, if (motion.bloom < 1f) fmax * 1.75f * spreadOf(motion.bloom) + 2f else Float.MAX_VALUE)
            } else reach * 1.05f
            l = min(l, -m - max(0f, -dx)); t = min(t, -m - max(0f, -dy))
            r = max(r, s + m + max(0f, dx)); b = max(b, s + m + max(0f, dy))
        }
        if (from != null) { l = min(l, -room); t = min(t, -room); r = max(r, s + room); b = max(b, s + room) }
        use(style, core, rounding, Rect(l, t, r, b), ::setUp)
    }
    Canvas(modifier.size(side).pictureRect().glPlace(gl)) {
        tick.longValue
        val to = current ?: return@Canvas
        val from = if (changing) old else null
        val s = size.width
        if (s < 8f) return@Canvas
        val band = erosionBand(s, density)
        val softness = look.soft.coerceIn(.5f, 2f)
        // a smaller cover (landscape, the wide panel) sheds finer grains, a shorter way: all of it to scale
        val scale = if (look.scaleSmall) (s / (FULL_COVER_DP * density)).coerceIn(.35f, 1f) else 1f
        val cell = borderlessCell(look.grain, density, scale)
        if (tables == null) {
            // no shader: still, as the shader draws it at rest (the hard square, the worn edge, 封面粒子's whole
            // part; its soft edge's grains and the corona's flow on round it, worked out apart); a change goes grain by
            // grain
            val soft = legacySoft
            val pad = if (soft) softGeo(s, band, cell, softness).let { ceil(it.spread - it.core + 2f) } else 0f
            val bounds = Rect(-pad, -pad, s + pad, s + pad)
            fun DrawScope.still(art: CoverInk) = when {
                hard -> drawImage(art.image, art.crop.first, art.crop.second, dstSize = IntSize(s.roundToInt(), s.roundToInt()), colorFilter = filter, filterQuality = FilterQuality.Medium)
                soft -> softStills.get(softStillKey(art, s, density, look, ink))?.let { drawSoftStill(it, ink.coverTint) }
                    ?: drawStillErosion(art, band, cell, softness, filter, ink.coverTint, ink.palette.bg, false)
                else -> drawStillErosion(art, band, cell, softness, filter, ink.coverTint, ink.palette.bg, false)
            }
            val leaving = from
            val marking = mark && to.opaque && (leaving == null || leaving.opaque)
            // 封面粒子's soft edge and its corona (the shader's grains, on the CPU, a frame behind), round the whole part
            val lv = strength * motion.density
            if (soft) {
                val g = softGeo(s, band, cell, softness)
                val st = softStills.get(softStillKey(to, s, density, look, ink))
                val was = leaving?.let { softStills.get(softStillKey(it, s, density, look, ink)) }
                if (st != null) {
                    val lc = legacyCorona
                    val reach = (28f + 18f * strength.coerceAtMost(2f)) * density * scale
                    val lanes = st.lanes.size
                    val v = if (leaving == null) 1f else (elapsed.floatValue / (LEGACY_CHANGE_MS / 1000f)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
                    // during a change, lane by lane from the old cover's colours to the new one's, as its grains change
                    val colours = if (was == null || was.lanes.size != lanes || v >= 1f) st.lanes else
                        IntArray(lanes) { i -> if (LegacyCorona.hash(i + .5f, 5.3f) < v) st.lanes[i] else was.lanes[i] }
                    val paper = panelPaper(ink.palette.bg)
                    val flowing = LegacyCorona.Band(s, g.core, g.spread, g.rounding, g.core - g.root, cell, .8f * .285f * reach / cell * look.flow.coerceIn(0f, 2f),
                        motion.time, edge[0], st.plain, st.w, to.seed, was?.plain, was?.w ?: 0, leaving?.seed ?: 0f, v,
                        if (ink.coverTint) paperGrainPixels() else null, PAPER_GRAIN_N, ink.palette.fg.toArgb(), paper, reach)
                    // (the tilt and the jolt as the shader has them: the soft edge settles back as the corona draws in)
                    val tilt = smoothstep(0f, 1f, motion.bloom)
                    lc.request(LegacyCorona.Params(g.root, g.root, s - g.root, s - g.root, g.rounding + g.core - g.root, cell, reach,
                        lanes, max(motion.rise, .01f) / reach, if (lv > .01f) 1.5f * lv.coerceAtMost(1.6f) * (.85f + .3f * motion.loud) else 0f,
                        motion.time, motion.bloom, motion.softLeanX * reach * tilt, motion.softLeanY * reach * tilt, motion.softPushX * density * tilt,
                        motion.softPushY * density * tilt, colours, ink.palette.fg.toArgb(), paper, marking, g.core - g.root, g.spread, flowing,
                        tiltFrom = g.core - g.root, swell = look.swell, fine = look.fine, squareP = look.squareP,
                        leanPow = SOFT_LEAN_POW, upKeep = SOFT_UP_KEEP, toneC = SOFT_TONE_C))
                    // (drawn again when the worker has the next frame: paused, the last of it still comes)
                    legacyFrames.intValue
                    lc.draw(this)
                    if (marking) lc.bounds().takeIf { !it.isEmpty }?.let { r -> markInk(r) { lc.drawMarked(this) } }
                }
            } else legacyCorona.reset()
            if (leaving == null) {
                still(to)
                if (marking) markInk(bounds) { still(to) }
            } else {
                val total = LEGACY_CHANGE_MS / 1000f
                val x = (elapsed.floatValue / total).coerceIn(0f, 1f)
                val v = x * x * (3f - 2f * x)
                val d07 = .7f * density
                fun DrawScope.both() {
                    inLayer(bounds) { still(leaving); drawIntoCanvas { LegacyGrain.mask(it.nativeCanvas, bounds.left, bounds.top, bounds.right, bounds.bottom, 1f - v, true, d07) } }
                    inLayer(bounds) { still(to); drawIntoCanvas { LegacyGrain.mask(it.nativeCanvas, bounds.left, bounds.top, bounds.right, bounds.bottom, v, false, d07) } }
                }
                both()
                if (marking) markInk(bounds) { both() }
            }
            return@Canvas
        }
        if (gl != null) {
            // Android 10 to 12: from here on the clocks ask for the pictures (see GlClock)
            var whole = 0f; var round = 0f
            fun ask(at: Float) = current?.let { now ->
                shaded(s, now, if (changing) old else null, at) { style, core, rounding, box, setUp ->
                    whole = if (hard) 0f else core; round = if (style == 1f) rounding else 0f
                    // (with no change under way the cover stands still but for its edge: the whole part (its corners round),
                    // or as far in as the worn edge reaches (see the shader's present); all of the hard square)
                    val edgy = if (hard) 0f else if (style == 1f) core + rounding * .3f + 1f else erosionBand(s, dens) * (.7f + 2.3f * softness) + cell * .5f + 1f
                    gl.draw(glErosion(style == 1f, sandChange, mark), wholeBox(box.left, box.top, box.right, box.bottom),
                        hole = { if (changing) null else insideBox(edgy, edgy, s - edgy, s - edgy) }, filled = true) { setUp(false, it, 0f) }
                }
            }
            clock.now = { ask(elapsed.floatValue) }
            ask(androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { elapsed.floatValue })
            // (its first picture takes a moment: until then the part that is whole, plainly)
            if (!gl.has) (from ?: to).let { art ->
                drawWhole(art, whole, round, filter, ink.coverTint, ink.palette.bg)
                if (mark && art.opaque) markInk(Rect(Offset.Zero, size)) { drawWhole(art, whole, round, filter, ink.coverTint, ink.palette.bg) }
            } else with(gl) { show(mark && to.opaque && (from == null || from.opaque)) }
            return@Canvas
        }
        shaded(s, to, from, elapsed.floatValue) { style, core, rounding, box, setUp ->
            val programs = shaders ?: return@shaded
            val now = programs.program(style == 1f, sandChange, mark)
            fun printed(program: ErosionShaders.Program, topLeft: Offset, size: Size) {
                setUp(program.generic, AgslInputs(program.color), 0f)
                drawRect(program.colorBrush, topLeft, size)
                if (mark) {
                    setUp(program.generic, AgslInputs(program.marker!!), 1f)
                    drawRect(program.markerBrush!!, topLeft, size, blendMode = BlendMode.DstIn)
                }
                program.drawn = true
            }
            // (the pixel is in the cover's middle, which the cover itself then covers)
            if (warming.value && !changing && to.opaque) programs.program(style == 1f, true, mark).let { if (!it.drawn) printed(it, Offset(s / 2f, s / 2f), Size(1f, 1f)) }
            printed(now, box.topLeft, box.size)
        }
    }
}

/**
 * 3D 沙盘: how far from where it let go any grain can be seen [t] seconds into the change, px (a bound: the shader
 * skips the pixels further than this from every grain let go). The fastest column falls 1.25 × [accel]; the drop is
 * seen scaled about the vanishing point by k (grains past the depths where they thin out to nothing do not count), so a
 * grain is moved by its fall across the glass and by its scaling about the middle, at most half the box's diagonal off.
 */
internal fun sandReach(t: Float, accel: Float, fx: Float, fy: Float, fz: Float, side: Float, cell: Float): Float {
    val fl = 1.6f * side
    val d = .5f * accel * 1.25f * t * t
    var z = fz * 2.5f
    if (abs(z) < .05f) z = if (z < 0f) -.05f else .05f
    val kLow = if (z > 0f) max(.28f, fl / (fl + z * d)) else 1f
    val kHigh = if (z < 0f) min(2.4f, fl / max(fl + z * d, .4f * fl)) else 1f
    return side * .7072f * max(1f - kLow, kHigh - 1f) + hypot(fx, fy) * d * kHigh + cell * kHigh + 2f
}

/** How far in the edge may wear: about a twentieth of the cover, 5 to 18 dp. */
internal fun erosionBand(side: Float, density: Float): Float = (side * .055f).coerceIn(5f * density, 18f * density)

/** Screen-space gravity from the sensors (landscape included); straight down when the phone lies flat. */
internal fun fallDirection(x: Float, y: Float): Offset {
    val g = Offset(x, y + (.30f - hypot(x, y)).coerceAtLeast(0f) * 1.5f)
    val l = g.getDistance()
    return if (l > .05f) g / l else Offset(0f, 1f)
}

private fun smoothstep(a: Float, b: Float, x: Float): Float = ((x - a) / (b - a)).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

/**
 * [EROSION_SKSL] written for what holds through a whole draw: a soft edge ([soft]: style 1) or a frame, 3D 沙盘 or not,
 * the marker or not, and the pass: those settings are constants in it instead of uniforms, so the branches for the
 * others drop out of the program and the GPU keeps fewer values in flight for each pixel (a sixth or so faster); what
 * it draws is the same.
 */
internal fun erosionSource(soft: Boolean, sand: Boolean, mark: Boolean, pass: Float): String {
    var s = EROSION_SKSL
    fun fix(name: String, v: Float) {
        val line = Regex("^uniform float $name;.*$", RegexOption.MULTILINE)
        check(line.findAll(s).count() == 1) { name }
        s = line.replace(s, "const float $name = $v;")
    }
    if (soft) fix("style", 1f)
    fix("sand", if (sand) 1f else 0f)
    fix("mark", if (mark) 1f else 0f)
    fix("pass", pass)
    return s
}

/**
 * The shader's programs, each written for the settings it draws with ([erosionSource]) and made as first needed (a
 * colour pass, and with the marker a marker pass), and what they share; or null without runtime shaders (before 13).
 */
private class ErosionShaders private constructor() {
    /** [generic]: the shader as written, every setting a uniform (where a program written for its settings failed). */
    class Program(val color: android.graphics.RuntimeShader, val marker: android.graphics.RuntimeShader?, val generic: Boolean) {
        /** Drawn at least once: the graphics driver compiles a program only then, which can take longer than a frame. */
        var drawn = false
        val colorBrush = ShaderBrush(color)
        val markerBrush = marker?.let { ShaderBrush(it) }
    }
    private val programs = HashMap<Int, Program>()
    fun program(soft: Boolean, sand: Boolean, mark: Boolean): Program =
        programs.getOrPut((if (soft) 1 else 0) or (if (sand) 2 else 0) or (if (mark) 4 else 0)) {
            runCatching {
                Program(android.graphics.RuntimeShader(erosionSource(soft, sand, mark, 0f)),
                    if (mark) android.graphics.RuntimeShader(erosionSource(soft, sand, true, 1f)) else null, false)
            }.getOrElse {
                Program(android.graphics.RuntimeShader(EROSION_SKSL), if (mark) android.graphics.RuntimeShader(EROSION_SKSL) else null, true)
            }
        }
    val tables = ErosionTables()
    companion object {
        /** With the program first wanted ready (null if even the shader as written cannot be made here). */
        fun make(soft: Boolean, mark: Boolean): ErosionShaders? = if (!runtimeShaders) null else runCatching {
            ErosionShaders().apply { program(soft, false, mark) }
        }.getOrNull()
    }
}

/** The shader for OpenGL, written for the settings it draws with; its marker is laid on by blending. */
internal fun glErosion(soft: Boolean, sand: Boolean, mark: Boolean): String =
    glErosions.getOrPut((if (soft) 1 else 0) or (if (sand) 2 else 0) or (if (mark) 4 else 0)) { erosionSource(soft, sand, mark, 0f) }
private val glErosions = java.util.concurrent.ConcurrentHashMap<Int, String>()

/** What the shader reads besides plain numbers, however it runs. */
private class ErosionTables {
    val rag = RagTable()
    val rim = RimTable()
    /** The cover's measures as last drawn: side, cell, band, then the soft edge's core, rounding and spread (none: 0). */
    @Volatile var measures: FloatArray? = null
    /** What a change between these two needs worked out, before its first frame asks for it. */
    fun prepare(from: CoverInk, to: CoverInk) {
        val m = measures ?: return
        rag.prepare(from.seed, m[2], m[0], m[1])
        if (m[5] > 0f) rim.prepare(from.seed, to.seed, m[0], m[1], m[3], m[4], m[5])
    }
    val fibre = ShaderPicture(paperGrainBitmap(), repeat = true) { paperGrainShader() }
    private var matrixFor: Any? = null
    private val m = FloatArray(16)
    private val o = FloatArray(4)
    private fun fill(ink: ink.music.ui.theme.InkStyle) {
        if (matrixFor === ink) return
        matrixFor = ink
        val v = surfaceMatrix(ink).values
        for (row in 0..3) { for (col in 0..3) m[row * 4 + col] = v[row * 5 + col]; o[row] = v[row * 5 + 4] / 255f }
    }
    fun matrix(ink: ink.music.ui.theme.InkStyle): FloatArray { fill(ink); return m }
    fun offsets(ink: ink.music.ui.theme.InkStyle): FloatArray { fill(ink); return o }
}

/**
 * The change's front's rag (rag() in [EROSION_SKSL]) for one cover's wear pattern: its two value noises run along the
 * cover's seed, so each lattice point's blend of the two hashes either side of the seed is fixed for the whole change;
 * they are worked out once here, and the shader looks two up a noise instead of working out eight hashes (3D 沙盘 needs
 * the rag at every grain it tries). Kept to 2^-24 (in r, g and b), read raw so no colour space touches them; the
 * lattice reaches ten covers' width either side, past any grain the shader could find.
 * And the crumbling front's own profile (torn() there), worked out for each column of grains: how far it runs before the
 * rest and how much slower it goes, from swells down to teeth a grain or two across.
 */
internal class RagTable {
    private class Built(val seed: Float, val band: Float, val side: Float, val cell: Float,
        val picture: ShaderPicture, val u: FloatArray, val row: Float, val col: FloatArray) {
        fun fits(seed: Float, band: Float, side: Float, cell: Float) = seed == this.seed && band == this.band && side == this.side && cell == this.cell
    }
    private var built: Built? = null
    @Volatile private var ready: Built? = null

    /** Works a change's table out before it starts, off the main thread. */
    fun prepare(seed: Float, band: Float, side: Float, cell: Float) { ready = build(seed, band, side, cell) }

    /** [still]: nothing is changing, so the table is not read and whichever there is will do. */
    fun apply(sh: ShaderInputs, seed: Float, band: Float, side: Float, cell: Float, still: Boolean = false) {
        val b = built?.takeIf { still || it.fits(seed, band, side, cell) }
            ?: (ready?.takeIf { it.fits(seed, band, side, cell) } ?: build(seed, band, side, cell)).also { built = it; ready = null }
        sh.setPicture("ragT", b.picture)
        sh.setFloatUniform("ragU", b.u)
        sh.setFloatUniform("ragRow", b.row)
        sh.setFloatUniform("colU", b.col)
    }

    private fun noise(x: Float, y: Float): Float {
        val ix = floor(x); val iy = floor(y)
        var fx = x - ix; fx = fx * fx * (3f - 2f * fx)
        var fy = y - iy; fy = fy * fy * (3f - 2f * fy)
        val lo = ErosionMask.h(ix, iy) + (ErosionMask.h(ix + 1f, iy) - ErosionMask.h(ix, iy)) * fx
        val hi = ErosionMask.h(ix, iy + 1f) + (ErosionMask.h(ix + 1f, iy + 1f) - ErosionMask.h(ix, iy + 1f)) * fx
        return lo + (hi - lo) * fy
    }

    /** How far the crumbling front runs before the rest in a column ([x], bands from the middle): 0..1, .5 with the rest. */
    private fun tornAt(x: Float, seed: Float): Float =
        (.50f * noise(x / 3.3f, seed + 40f) + .31f * noise(x / 1.4f, seed + 47f) + .13f * noise(x / .55f, seed + 53f) +
            .06f * noise(x / .2f, seed + 59f) - .5f).let { (.5f + it * 1.8f).coerceIn(0f, 1f) }

    private fun build(seed: Float, band: Float, side: Float, cell: Float): Built {
        val u = FloatArray(4)
        val reach = side * 10f + 64f
        val scales = floatArrayOf(band * 2.2f, band * .8f)
        val ys = floatArrayOf(seed, seed + 9f)
        val firsts = IntArray(2); val counts = IntArray(2)
        for (k in 0..1) {
            firsts[k] = floor(-reach / scales[k]).toInt() - 1
            counts[k] = (floor(reach / scales[k]).toInt() + 2 - firsts[k] + 1).coerceIn(2, 1024 * 64)
        }
        val rows0 = (counts[0] + 1023) / 1024
        val rows1 = rows0 + (counts[1] + 1023) / 1024
        // the crumbling front's columns, corner to corner whichever way it crosses, two entries each
        val firstCol = floor(-.7072f * side / cell).toInt() - 2
        val cols = -2 * firstCol
        val rows = rows1 + (2 * cols + 1023) / 1024
        val px = IntArray(1024 * rows) { 0xff000000.toInt() }
        for (k in 0..1) {
            val iy = floor(ys[k]); var fy = ys[k] - iy; fy = fy * fy * (3f - 2f * fy)
            val base = if (k == 0) 0 else rows0 * 1024
            for (j in 0 until counts[k]) {
                val ix = (firsts[k] + j).toFloat()
                val lo = ErosionMask.h(ix, iy); val hi = ErosionMask.h(ix, iy + 1f)
                val v = lo + (hi - lo) * fy
                val q = (v.toDouble() * 16777216.0).roundToLong().coerceIn(0L, 16777215L).toInt()
                px[base + j] = (0xff shl 24) or q
            }
            u[k] = firsts[k].toFloat(); u[k + 2] = (counts[k] - 1).toFloat()
        }
        fun bits(v: Float) = (0xff shl 24) or (v.toDouble() * 16777216.0).roundToLong().coerceIn(0L, 16777215L).toInt()
        for (i in 0 until cols) {
            val x = (firstCol + i + .5f) * cell / band
            px[rows1 * 1024 + 2 * i] = bits(tornAt(x, seed))
            px[rows1 * 1024 + 2 * i + 1] = bits((.5f + (noise(x / 1.6f, seed + 71f) - .5f) * 1.5f).coerceIn(0f, 1f))
        }
        return Built(seed, band, side, cell, tablePicture(Bitmap.createBitmap(px, 1024, rows, Bitmap.Config.ARGB_8888)), u, rows0.toFloat(), floatArrayOf(rows1.toFloat(), firstCol.toFloat(), (cols - 1).toFloat()))
    }
}

/**
 * The soft edge's outline (rimOf in [EROSION_SKSL]) where each of its lanes leaves the whole part, for the two covers
 * of a change (leaving, shown): the same for the whole cover, so worked out once here instead of four value noises at
 * every pixel of the soft edge. Lanes as the shader counts them: each side's (left, right, top, bottom; one a [cell] of
 * the side), then each corner's (fanning out; one a cell half way out); each its outline (x) then its finer wander (y),
 * kept to 2^-24 in r, g and b, read raw as [RagTable]. A cover's rows are kept while it is one of the two.
 */
internal class RimTable {
    private class Built(val key: List<Float>, val picture: ShaderPicture, val u: FloatArray)
    private var built: Built? = null
    @Volatile private var ready: Built? = null
    private val rows = java.util.concurrent.ConcurrentHashMap<List<Float>, IntArray>()
    private val empty by lazy { tablePicture(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }

    /** No soft edge here (its table is never read): a pixel stands in for it. */
    fun none(sh: ShaderInputs) {
        sh.setPicture("rimT", empty)
        sh.setFloatUniform("rimU", 0f, 0f, 0f, 0f)
    }

    fun apply(sh: ShaderInputs, seedA: Float, seedB: Float, size: Float, cell: Float, core: Float, rounding: Float, spread: Float) {
        val k = listOf(seedA, seedB, size, cell, core, rounding, spread)
        // (at rest only the shown cover's rows are read: a change's table does for the cover it brought)
        val b = built?.takeIf { it.key == k || seedA == seedB && it.key.subList(1, 7) == k.subList(1, 7) }
            ?: (ready?.takeIf { it.key == k } ?: build(seedA, seedB, size, cell, core, rounding, spread)).also { built = it; ready = null }
        sh.setPicture("rimT", b.picture)
        sh.setFloatUniform("rimU", b.u)
    }

    /** Works a change's table out before it starts, off the main thread. */
    fun prepare(seedA: Float, seedB: Float, size: Float, cell: Float, core: Float, rounding: Float, spread: Float) {
        ready = build(seedA, seedB, size, cell, core, rounding, spread)
    }

    private fun build(seedA: Float, seedB: Float, size: Float, cell: Float, core: Float, rounding: Float, spread: Float): Built {
        val nSide = ceil(size / cell).toInt() + 2
        val nCorner = floor(1.5707963f * (rounding + .5f * spread) / cell).toInt() + 2
        val texels = 2 * (4 * nSide + 4 * nCorner)
        val rowsPer = (texels + 1023) / 1024
        fun cover(seed: Float): IntArray = rows.getOrPut(listOf(seed, size, cell, core, rounding, spread)) {
            val px = IntArray(1024 * rowsPer) { 0xff000000.toInt() }
            val inner = size * .5f - core - rounding
            var e = 0
            fun put(x: Float, y: Float) {
                for ((i, v) in listOf(LegacyCorona.rimOf(x, y, size, seed), LegacyCorona.rimFine(x, y, size, seed)).withIndex()) {
                    val q = (v.toDouble() * 16777216.0).roundToLong().coerceIn(0L, 16777215L).toInt()
                    px[2 * e + i] = (0xff shl 24) or q
                }
                e++
            }
            for (side in 0..3) for (a in 0 until nSide) {
                val along = (a + .5f) * cell
                when (side) {
                    0 -> put(size * .5f + -1f * (inner + rounding), along)
                    1 -> put(size * .5f + 1f * (inner + rounding), along)
                    2 -> put(along, size * .5f + -1f * (inner + rounding))
                    else -> put(along, size * .5f + 1f * (inner + rounding))
                }
            }
            for (c in 0..3) {
                val sx = if (c and 1 != 0) 1f else -1f; val sy = if (c and 2 != 0) 1f else -1f
                for (a in 0 until nCorner) {
                    val ph = min((a + .5f) * cell / (rounding + .5f * spread), 1.5707963f)
                    put(size * .5f + sx * (inner + rounding * cos(ph)), size * .5f + sy * (inner + rounding * sin(ph)))
                }
            }
            px
        }
        val a = cover(seedA); val b = cover(seedB)
        // (only the two covers' rows are kept)
        rows.keys.retainAll { it[0] == seedA || it[0] == seedB }
        val px = IntArray(1024 * rowsPer * 2)
        System.arraycopy(a, 0, px, 0, a.size); System.arraycopy(b, 0, px, a.size, b.size)
        return Built(listOf(seedA, seedB, size, cell, core, rounding, spread), tablePicture(Bitmap.createBitmap(px, 1024, rowsPer * 2, Bitmap.Config.ARGB_8888)),
            floatArrayOf(nSide.toFloat(), nCorner.toFloat(), rowsPer.toFloat(), 0f))
    }
}

/** A table of numbers kept in a bitmap, read as they are. */
private fun tablePicture(table: Bitmap) = ShaderPicture(table, smooth = false, raw = true) {
    android.graphics.BitmapShader(table, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply {
        if (android.os.Build.VERSION.SDK_INT >= 33) filterMode = android.graphics.BitmapShader.FILTER_MODE_NEAREST
    }
}

/** Reuse the exact centred crop for the picture and its shader. */
internal fun coverInkCrop(w: Int, h: Int) = minOf(w, h).let { d -> IntOffset((w - d) / 2, (h - d) / 2) to IntSize(d, d) }

internal class CoverInk(val key: String, private val bitmap: Bitmap) {
    /** Where its wear pattern sits in the noise (each cover wears its own way). */
    val seed = ((key.hashCode() ushr 3) and 1023) / 16f
    val image = bitmap.asImageBitmap()
    // Decoded PNGs and drawn sample art are often flagged as having alpha though every pixel is opaque; only a truly
    // see-through picture opts out of the True Screen marker. Scanned once, on the loading dispatcher.
    val opaque = !bitmap.hasAlpha() || bitmap.isActuallyOpaque()
    val crop = coverInkCrop(bitmap.width, bitmap.height)
    private var shader: android.graphics.Shader? = null
    private var shaderSide = -1f
    // (on its way to the graphics memory at once, not on the first frame that shows it)
    init { bitmap.prepareToDraw() }
    /** The picture's square, [w] px a side (smoothly scaled). */
    fun scaled(w: Int): Bitmap {
        val (origin, extent) = crop
        val sq = Bitmap.createBitmap(bitmap, origin.x, origin.y, extent.width, extent.height)
        return if (sq.width == w && sq.height == w) sq else Bitmap.createScaledBitmap(sq, w, w, true)
    }
    private var printed: ShaderPicture? = null
    private var printedSide = -1f
    /** The picture over a box [side] px wide, for the shader. */
    fun picture(side: Float): ShaderPicture {
        printed?.let { if (printedSide == side) return it }
        val (origin, extent) = crop
        return ShaderPicture(bitmap, extent.width / side, extent.height / side, origin.x.toFloat(), origin.y.toFloat()) { shader(side) }.also { printed = it; printedSide = side }
    }
    /** The picture over a box [side] px wide, smoothly sampled. */
    fun shader(side: Float): android.graphics.Shader {
        val made = shader
        if (made != null && shaderSide == side) return made
        val (origin, extent) = crop
        return android.graphics.BitmapShader(bitmap, android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP).apply {
            if (android.os.Build.VERSION.SDK_INT >= 33) filterMode = android.graphics.BitmapShader.FILTER_MODE_LINEAR
            setLocalMatrix(android.graphics.Matrix().apply {
                setTranslate(-origin.x.toFloat(), -origin.y.toFloat()); postScale(side / extent.width, side / extent.height)
            })
        }.also { shader = it; shaderSide = side }
    }
}

private fun Bitmap.isActuallyOpaque(): Boolean {
    val scanline = IntArray(width)
    for (y in 0 until height) {
        getPixels(scanline, 0, width, 0, y, width, 1)
        if (scanline.any { it ushr 24 != 255 }) return false
    }
    return true
}

// ---- before Android 13: the same worn edge, still (no runtime shaders) ----

private val stillMasks = android.util.LruCache<String, Pair<ImageBitmap, ImageBitmap>>(4)

private fun DrawScope.drawStillErosion(art: CoverInk, band: Float, cell: Float, softness: Float, filter: ColorFilter?, surface: Boolean, bg: Color, mark: Boolean) {
    val w = size.width.roundToInt()
    val key = "$w/${art.seed}/$band/$cell/$softness"
    val (holes, marker) = stillMasks.get(key) ?: ErosionMask.masks(w, art.seed, band, cell, softness).also { stillMasks.put(key, it) }
    drawIntoCanvas { c ->
        c.saveLayer(Rect(0f, 0f, size.width, size.height), Paint())
        drawImage(art.image, art.crop.first, art.crop.second, dstSize = IntSize(w, w), colorFilter = filter, filterQuality = FilterQuality.Medium)
        if (surface) { drawRect(bg.copy(alpha = 1f), blendMode = multiplyBlend); drawRect(paperGrainBrush(), blendMode = multiplyBlend) }
        drawImage(holes, blendMode = BlendMode.DstOut)
        c.restore()
    }
    if (mark && art.opaque) drawImage(marker, blendMode = BlendMode.DstIn)
}

/** The part of the picture that is whole ([inset] px in from its box, its corners [round]), plainly. */
private fun DrawScope.drawWhole(art: CoverInk, inset: Float, round: Float, filter: ColorFilter?, surface: Boolean, bg: Color) {
    val w = IntSize(size.width.roundToInt(), size.height.roundToInt())
    val part = androidx.compose.ui.graphics.Path().apply {
        addRoundRect(androidx.compose.ui.geometry.RoundRect(Rect(inset, inset, size.width - inset, size.height - inset), androidx.compose.ui.geometry.CornerRadius(round)))
    }
    clipPath(part) {
        inLayer(Rect(Offset.Zero, size)) {
            drawImage(art.image, art.crop.first, art.crop.second, dstSize = w, colorFilter = filter, filterQuality = FilterQuality.Medium)
            if (surface) { drawRect(bg.copy(alpha = 1f), blendMode = multiplyBlend); drawRect(paperGrainBrush(), blendMode = multiplyBlend) }
        }
    }
}

/** How long a change of covers takes before Android 13 (grain by grain, see LegacyGrain), ms. */
private const val LEGACY_CHANGE_MS = 700

/** What [block] draws, in a layer of its own over [r] (so blending inside it touches nothing else). */
private inline fun DrawScope.inLayer(r: Rect, block: DrawScope.() -> Unit) = drawIntoCanvas { c ->
    c.saveLayer(r, Paint()); block(); c.restore()
}

/** The marker (alpha 254/255) on what [block] draws, where it has ink and nowhere else (see markArtworkInk). */
private inline fun DrawScope.markInk(r: Rect, block: DrawScope.() -> Unit) = drawIntoCanvas { c ->
    c.saveLayer(r, markInkPaint); block(); c.restore()
}
private val markInkPaint by lazy(LazyThreadSafetyMode.NONE) { Paint().apply { blendMode = BlendMode.DstOut; alpha = 1f / 255f } }

/** 封面粒子's geometry (the shader's core, spread, rounding and where its grains leave from), as the player works it out. */
internal class SoftGeo(val core: Float, val spread: Float, val rounding: Float, val root: Float)
internal fun softGeo(s: Float, band: Float, cell: Float, softness: Float): SoftGeo {
    val softPx = band * 1.35f * softness
    val whole = min(cell * 2f + softPx * .78f, s * .25f)
    val reachOut = whole + softPx * .3f
    val core = min(whole + reachOut * .15f, s * .3f)
    val spread = reachOut + (core - whole)
    return SoftGeo(core, spread, spread * .5f, max(0f, whole - reachOut * .72f))
}

/**
 * 封面粒子 before Android 13: the whole part of the picture ([pad] px past the box all round, the rest of it clear), the
 * picture as it is printed ([plain], [w] px square: the colour matrix and the paper's colour in it, not its fibres) for
 * the soft edge's grains (worked out each frame, see LegacyCorona.Band), and its corona's colours, a lane each (see shed).
 */
internal class SoftStill(val bitmap: ImageBitmap, val pad: Float, val lanes: IntArray = IntArray(0), val plain: IntArray = IntArray(0), val w: Int = 0)
private val softStills = android.util.LruCache<String, SoftStill>(3)
private fun softStillKey(art: CoverInk, s: Float, density: Float, look: BorderlessLook, ink: ink.music.ui.theme.InkStyle) =
    "${art.key}/${s.roundToInt()}/$density/$look/${ink.palette}/${ink.coverTint}"

/**
 * 封面粒子 before Android 13, on the CPU, as the shader draws it: the whole part of the picture (inside the core, its
 * corners rounded) with the surface's colour matrix and the paper's colour (the paper's fibre is laid over afterwards);
 * the soft edge's grains round it flow, worked out each frame (LegacyCorona.Band) from the same colours.
 */
private fun softStill(art: CoverInk, s: Float, density: Float, look: BorderlessLook, ink: ink.music.ui.theme.InkStyle): SoftStill =
    softStill(art, s, density, look, ink.palette.bg, ink.palette.fg, if (ink.coverTint) surfaceMatrix(ink).values else null)

internal fun softStill(art: CoverInk, s: Float, density: Float, look: BorderlessLook, bg: Color, fg: Color, m: FloatArray?): SoftStill {
    val w = s.roundToInt().coerceAtLeast(8)
    val scale = if (look.scaleSmall) (s / (FULL_COVER_DP * density)).coerceIn(.35f, 1f) else 1f
    val cell = borderlessCell(look.grain, density, scale)
    val band = erosionBand(s, density)
    val g = softGeo(s, band, cell, look.soft.coerceIn(.5f, 2f))
    val pad = ceil(g.spread - g.core + 2f).toInt()
    val n = w + 2 * pad
    val src = art.scaled(w)
    val pic = IntArray(w * w).also { src.getPixels(it, 0, w, 0, 0, w, w) }
    val pr = bg.red * .93f + .012f; val pg = bg.green * .93f + .012f; val pb = bg.blue * .93f + .02f
    // the picture as printed: through the colour matrix, on the paper's colour
    val plain = if (m == null) IntArray(w * w) { pic[it] or (0xff shl 24) } else IntArray(w * w) { i ->
        val c = pic[i]
        val r = android.graphics.Color.red(c) / 255f; val gg = android.graphics.Color.green(c) / 255f; val b = android.graphics.Color.blue(c) / 255f
        val r2 = (m[0] * r + m[1] * gg + m[2] * b + m[3] + m[4] / 255f).coerceIn(0f, 1f) * bg.red
        val g2 = (m[5] * r + m[6] * gg + m[7] * b + m[8] + m[9] / 255f).coerceIn(0f, 1f) * bg.green
        val b2 = (m[10] * r + m[11] * gg + m[12] * b + m[13] + m[14] / 255f).coerceIn(0f, 1f) * bg.blue
        android.graphics.Color.argb(255, (r2 * 255f).roundToInt().coerceIn(0, 255), (g2 * 255f).roundToInt().coerceIn(0, 255), (b2 * 255f).roundToInt().coerceIn(0, 255))
    }
    val half = s / 2f; val inner = half - g.core - g.rounding
    val out = IntArray(n * n)
    for (yy in 0 until n) for (xx in 0 until n) {
        val px = xx - pad + .5f; val py = yy - pad + .5f
        val rx = abs(px - half) - inner; val ry = abs(py - half) - inner
        // (its corners in the outline's norm, as the shader's softU: round for 墨迹, nearly square for 方正; a circle's
        // corner here left a sliver of paper between the whole part and the soft edge's grains)
        val u = max(LegacyCorona.cornerLen(max(rx, 0f), max(ry, 0f), look.squareP) + min(max(rx, ry), 0f) - g.rounding, 0f)
        if (u > 0f) continue
        val sx = px.coerceIn(.5f, s - .5f).toInt().coerceIn(0, w - 1); val sy = py.coerceIn(.5f, s - .5f).toInt().coerceIn(0, w - 1)
        out[yy * n + xx] = plain[sy * w + sx]
    }
    // the corona's colours (shed): each lane's where it leaves the frame, a pixel inside it, the picture's colour there
    // as printed, toned (grainTone)
    val lanes = max(8f, round(6.2831853f * ((s - 2f * g.root) / 2f) / (cell * 1.6f))).toInt()
    val e = FloatArray(2)
    val paper = android.graphics.Color.rgb((pr * 255f).roundToInt().coerceIn(0, 255), (pg * 255f).roundToInt().coerceIn(0, 255), (pb * 255f).roundToInt().coerceIn(0, 255))
    val tint = fg.toArgb()
    val tones = IntArray(lanes) { i ->
        LegacyCorona.laneEdge(g.root, g.root, s - g.root, s - g.root, g.rounding + g.core - g.root, i, lanes, e)
        val x = e[0].coerceIn(g.root + 1f, s - g.root - 1f); val y = e[1].coerceIn(g.root + 1f, s - g.root - 1f)
        LegacyCorona.grainTone(plain[y.toInt().coerceIn(0, w - 1) * w + x.toInt().coerceIn(0, w - 1)], tint, paper, SOFT_TONE_C)
    }
    return SoftStill(Bitmap.createBitmap(out, n, n, Bitmap.Config.ARGB_8888).asImageBitmap(), pad.toFloat(), tones, plain, w)
}

private fun DrawScope.drawSoftStill(still: SoftStill, surface: Boolean) {
    val at = IntOffset(-still.pad.roundToInt(), -still.pad.roundToInt())
    val n = still.bitmap.width
    if (!surface) { drawImage(still.bitmap, dstOffset = at, dstSize = IntSize(n, n), filterQuality = FilterQuality.None); return }
    // the paper's fibre over it, where it has ink
    val r = Rect(at.x.toFloat(), at.y.toFloat(), at.x + n.toFloat(), at.y + n.toFloat())
    inLayer(r) {
        drawImage(still.bitmap, dstOffset = at, dstSize = IntSize(n, n), filterQuality = FilterQuality.None)
        drawRect(paperGrainBrush(), r.topLeft, r.size, blendMode = multiplyBlend)
        drawImage(still.bitmap, dstOffset = at, dstSize = IntSize(n, n), filterQuality = FilterQuality.None, blendMode = BlendMode.DstIn)
    }
}

/** The shader's [present] at rest (flow 0, normal wear), on the CPU. */
internal object ErosionMask {
    private fun fract(x: Float) = x - floor(x)
    fun h(x: Float, y: Float): Float {
        var p0 = fract(x * .1031f); var p1 = fract(y * .1031f); var p2 = fract(x * .1031f)
        val d = p0 * (p1 + 33.33f) + p1 * (p2 + 33.33f) + p2 * (p0 + 33.33f)
        p0 += d; p1 += d; p2 += d
        return fract((p0 + p1) * p2)
    }
    fun vn(x: Float, y: Float): Float {
        val ix = floor(x); val iy = floor(y)
        var fx = x - ix; var fy = y - iy
        fx = fx * fx * (3f - 2f * fx); fy = fy * fy * (3f - 2f * fy)
        val a = h(ix, iy); val b = h(ix + 1f, iy); val c = h(ix, iy + 1f); val d = h(ix + 1f, iy + 1f)
        return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fy
    }
    fun present(px: Float, py: Float, side: Float, seed: Float, band: Float, cell: Float, softness: Float,
                erode: Float = 1f, flow: Float = 0f): Boolean {
        val gx = floor(px / cell); val gy = floor(py / cell)
        val cx = (gx + .5f) * cell; val cy = (gy + .5f) * cell
        val d = min(min(cx, side - cx), min(cy, side - cy))
        if (d <= 0f) return false
        if (d >= band * (erode * .65f + .05f + 2.3f * softness)) return true
        val qx = cx / (band * 1.7f) + seed; val qy = cy / (band * 1.7f) + seed
        val n = .62f * vn(qx * .9f + flow * .11f, qy * .9f - flow * .07f) + .38f * vn(qx * 2.3f + 4.7f - flow * .19f, qy * 2.3f + flow * .13f)
        val gone = band * erode * (.05f + .1f * n)
        val w = vn(qx * .55f + 9.1f + flow * .05f, qy * .55f + flow * .04f)
        val soft = band * softness * (1.35f + .3f * w)
        val k = ((d - gone) / soft).coerceIn(0f, 1f)
        return .74f * h(gx + seed * 7f, gy + seed * 7f) + .26f * vn(gx / 3.1f + seed + flow * .23f, gy / 3.1f + seed - flow * .17f) < k.pow(1.35f)
    }
    /** (holes: opaque where the page shows, for DstOut; marker: 254 on the picture, 255 elsewhere, for DstIn). */
    fun masks(w: Int, seed: Float, band: Float, cell: Float, softness: Float): Pair<ImageBitmap, ImageBitmap> {
        val holes = IntArray(w * w); val marker = IntArray(w * w)
        for (y in 0 until w) for (x in 0 until w) {
            val on = present(x + .5f, y + .5f, w.toFloat(), seed, band, cell, softness)
            holes[y * w + x] = if (on) 0 else -0x1000000
            marker[y * w + x] = if (on) 0xFE000000.toInt() else -0x1000000
        }
        return Bitmap.createBitmap(holes, w, w, Bitmap.Config.ARGB_8888).asImageBitmap() to
            Bitmap.createBitmap(marker, w, w, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
}
