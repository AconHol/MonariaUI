package ink.music.playback

import android.os.Build
import ink.music.core.model.EinkMode

internal object EinkDevice {
    private val manufacturers = listOf(
        "onyx", "boox", "ireader", "bigme", "meebook", "boyue", "likebook", "hanvon",
        "dasung", "moaan", "pocketbook", "kobo", "tolino",
    )
    private val hisenseModels = setOf("A5", "A6", "A7", "A9")

    private val detected by lazy {
        matches(Build.MANUFACTURER, Build.BRAND, Build.MODEL) || try {
            Class.forName("android.onyx.ViewUpdateHelper", false, EinkDevice::class.java.classLoader)
            true
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }

    fun enabled(mode: EinkMode) = when (mode) {
        EinkMode.AUTO -> detected
        EinkMode.ON -> true
        EinkMode.OFF -> false
    }

    fun matches(manufacturer: String, brand: String, model: String): Boolean {
        val identity = "$manufacturer $brand".lowercase()
        val deviceModel = model.trim().uppercase()
        return manufacturers.any(identity::contains) ||
            ("hisense" in identity && (deviceModel.startsWith("HLTE") || deviceModel in hisenseModels))
    }
}
