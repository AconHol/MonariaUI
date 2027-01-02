package ink.music

import android.app.Application
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.Dimension
import dagger.hilt.android.HiltAndroidApp
import ink.music.core.contract.LocalLibrary
import javax.inject.Inject

@HiltAndroidApp
class InkApp : Application(), SingletonImageLoader.Factory {
    @Inject lateinit var local: javax.inject.Provider<LocalLibrary>

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(base)
        ink.music.ui.CrashLog.install(this) { StartFailureActivity.show(this) }   // before anything else can fail
    }

    override fun onCreate() {
        super.onCreate()
        val process = if (android.os.Build.VERSION.SDK_INT >= 28) Application.getProcessName()
            else java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000')
        if (process != packageName) return
        // the first start after an install: the fonts are unpacked while the splash is up (MainActivity waits for them)
        ink.music.ui.theme.BundledFonts.start(this) { ink.music.ui.CrashLog.record(this, ink.music.ui.CrashKind.FONTS, it) }
        ink.music.ui.CrashLog.start(this)
        ink.music.ui.theme.GlEffects.start(this)
        // (made when the first Chinese name is sorted: it takes a moment)
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            val pinyin by lazy { android.icu.text.Transliterator.getInstance("Han-Latin; Latin-ASCII") }
            ink.music.core.contract.Alphabet.latin = { text -> pinyin.transliterate(text) }
            val simple by lazy { runCatching { android.icu.text.Transliterator.getInstance("Traditional-Simplified") }.getOrNull() }
            ink.music.core.model.LyricWords.simplify = { text -> simple?.transliterate(text) ?: text }
        }
        // home-screen widgets follow playback while the process lives (only does anything when one is placed)
        Widgets.start(this)
    }

    /** The app's images as before, plus 本地音乐's covers (`monaria-local://art/<id>`, read through LocalLibrary.artwork). */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context).components { add(LocalArtFetcher.Factory { local.get() }) }.build()
}

private class LocalArtFetcher(private val id: Long, private val px: Int, private val local: () -> LocalLibrary) : Fetcher {
    override suspend fun fetch(): FetchResult {
        val bytes = local().artwork(id, px) ?: error("no artwork for local song $id")
        return SourceFetchResult(ImageSource(okio.Buffer().write(bytes), okio.FileSystem.SYSTEM), null, DataSource.DISK)
    }

    class Factory(private val local: () -> LocalLibrary) : Fetcher.Factory<coil3.Uri> {
        override fun create(data: coil3.Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (data.scheme != "monaria-local" || data.authority != "art") return null
            val id = data.path?.trim('/')?.toLongOrNull() ?: return null
            val px = maxOf((options.size.width as? Dimension.Pixels)?.px ?: 0, (options.size.height as? Dimension.Pixels)?.px ?: 0).takeIf { it > 0 } ?: 600
            return LocalArtFetcher(id, px, local)
        }
    }
}
