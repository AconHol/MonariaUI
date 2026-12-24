package ink.music.ui

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import ink.music.ui.theme.LocalInk

/**
 * E-ink device detection and the one vendor call we trust.
 *
 * Detection: a list of e-ink brands and models, plus the Onyx framework class (present on every BOOX).
 * Refresh: Onyx exposes `android.onyx.ViewUpdateHelper.applyGCOnce()` (a single full GC refresh). The method was
 * found by reading the bytecode of Onyx's own device SDK (onyxsdk-device 1.3.7), which calls it through reflection.
 * Other vendors publish no API, so on them a full refresh is our own black-then-white flash, which clears ghosting
 * on any panel. Fast/A2 modes are left to the device's system settings, which override apps on BOOX anyway.
 */
object EinkDevice {
    data class Info(val detected: Boolean, val name: String?)

    private val brands = listOf("onyx", "boox", "ireader", "bigme", "meebook", "boyue", "likebook", "hanvon", "dasung", "moaan", "pocketbook", "kobo", "tolino")

    fun detect(): Info {
        val man = Build.MANUFACTURER.orEmpty().lowercase(); val brand = Build.BRAND.orEmpty().lowercase(); val model = Build.MODEL.orEmpty()
        val onyx = runCatching { Class.forName("android.onyx.ViewUpdateHelper") }.isSuccess
        val hisense = (man.contains("hisense") || brand.contains("hisense")) &&
            (model.uppercase().startsWith("HLTE") || Regex("""\bA[5679]""").containsMatchIn(model.uppercase()))
        val listed = brands.any { man.contains(it) || brand.contains(it) }
        val hit = onyx || hisense || listed
        return Info(hit, if (hit) "${Build.MANUFACTURER} ${Build.MODEL}".trim() else null)
    }

    /** One full refresh through the vendor API; false when there is none (the caller then flashes). */
    fun vendorFullRefresh(): Boolean = runCatching {
        val c = Class.forName("android.onyx.ViewUpdateHelper")
        c.getMethod("applyGCOnce").invoke(null); true
    }.getOrDefault(false)
}

/** Ask for a full refresh; [FullRefreshLayer] draws the fallback flash. */
@Stable
class FullRefresh {
    var flashes by mutableIntStateOf(0); private set
    fun now() { if (!EinkDevice.vendorFullRefresh()) flashes++ }
}

val LocalFullRefresh = staticCompositionLocalOf { FullRefresh() }

/** Black, then paper, then gone: two hard frames each, the way an e-ink GC waveform looks. */
@Composable
fun FullRefreshLayer(r: FullRefresh) {
    val ink = LocalInk.current
    var phase by remember { mutableIntStateOf(0) } // 0 none, 1 black, 2 paper
    LaunchedEffect(r.flashes) {
        if (r.flashes == 0) return@LaunchedEffect
        phase = 1; kotlinx.coroutines.delay(120); phase = 2; kotlinx.coroutines.delay(160); phase = 0
    }
    if (phase != 0) Box(Modifier.fillMaxSize().background(if (phase == 1) Color(0xFF161616) else ink.palette.bg))
}
