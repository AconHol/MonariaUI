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

    override fun onCreate() {
        super.onCreate()
        // home-screen widgets follow playback while the process lives (only does anything when one is placed)
        val process = if (android.os.Build.VERSION.SDK_INT >= 28) Application.getProcessName()
            else java.io.File("/proc/self/cmdline").readText().substringBefore('\u0000')
        if (process == packageName) Widgets.start(this)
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
