package ink.music.ui.theme

import android.content.Context
import android.graphics.Typeface
import android.graphics.fonts.Font as PlatformFont
import android.graphics.fonts.FontFamily as PlatformFamily
import android.os.Build
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * The large fonts travel compressed in the APK (assets/fonts, packed by tools/fonts/pack.py: 43 MB as 17 MB) and are
 * unpacked once, at the first start after an install or after a font changed. From then on they are memory-mapped from
 * the app's own folder (left out of backups). The bytes are the originals, so nothing drawn depends on this.
 */
object BundledFonts {
    const val SERIF = "noto_serif_sc_vf.ttf"
    const val PIXEL = "fusion_pixel_12.otf"
    @Volatile private var store: FontStore? = null

    private fun store(ctx: Context): FontStore = store ?: synchronized(this) {
        store ?: (ctx.applicationContext ?: ctx).let { app ->
            FontStore(File(app.noBackupFilesDir, "fonts")) { app.assets.open("fonts/$it") }
        }.also { store = it }
    }

    /** Every font is there. Never waits. */
    fun ready(ctx: Context): Boolean = store(ctx).ready()

    /** Starts unpacking in the background when something is missing; [onFailure] hears why it could not be done. */
    fun start(ctx: Context, onFailure: (Throwable) -> Unit = {}) {
        val store = store(ctx)
        if (!store.ready()) Thread({ store.prepare(onFailure) }, "fonts").start()
    }

    /** Waits until the fonts are unpacked. False: this device cannot (no space left), text falls back to the system's fonts. */
    fun prepare(ctx: Context): Boolean = store(ctx).prepare()

    /** The font [name] mapped into memory, waiting for it if need be. */
    internal fun map(ctx: Context, name: String): ByteBuffer? = store(ctx).file(name)?.let { f ->
        runCatching { RandomAccessFile(f, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) } }.getOrNull()
    }

    /**
     * The font [name] on its own, without the fallback chain of [FontChains] (the lyric cards). [weight]: Android 8 and 9
     * only, a variable font at that weight (it comes at its lightest otherwise).
     */
    fun typeface(ctx: Context, name: String, weight: Int? = null): Typeface? = runCatching {
        if (Build.VERSION.SDK_INT < 29) return store(ctx).file(name)?.let { f ->
            Typeface.Builder(f).apply { if (weight != null) setFontVariationSettings("'wght' $weight").setWeight(weight) }.build()
        }
        val font = PlatformFont.Builder(map(ctx, name) ?: return null).build()
        Typeface.CustomFallbackBuilder(PlatformFamily.Builder(font).build()).setStyle(font.style).build()
    }.getOrNull()
}

/**
 * The fonts listed in index.txt, unpacked from their xz parts ([open]) into [dir]. They are used as soon as they are
 * written; the [MARK] file follows only when they are safely on the disk, so a phone that loses power in between unpacks
 * them again instead of keeping damaged ones.
 */
internal class FontStore(private val dir: File, private val open: (String) -> InputStream) {
    private class Packed(val name: String, val bytes: Long, digest: String, val partBytes: Long) {
        val file = name.substringBeforeLast('.') + "-" + digest + "." + name.substringAfterLast('.')
        val parts = ((bytes + partBytes - 1) / partBytes).toInt()
    }

    private val index by lazy {
        open("index.txt").bufferedReader().useLines { lines ->
            lines.filter { it.isNotBlank() }.map { val (name, bytes, digest, part) = it.split(' '); Packed(name, bytes.toLong(), digest, part.toLong()) }.toList()
        }
    }
    @Volatile private var done = false
    private var failed = false

    private fun missing() = index.filter { File(dir, it.file).length() != it.bytes }

    fun ready(): Boolean = done || (File(dir, MARK).exists() && missing().isEmpty()).also { if (it) done = true }

    fun prepare(onFailure: (Throwable) -> Unit = {}): Boolean = ready() || synchronized(this) {
        if (failed) return false
        if (ready()) return true
        try {
            unpack()
            done = true
        } catch (e: Exception) {
            failed = true   // tried again at the next start, not for every line of text
            onFailure((e as? ExecutionException)?.cause ?: e)
        }
        done
    }

    fun file(name: String): File? {
        prepare()
        val font = index.first { it.name == name }
        return File(dir, font.file).takeIf { it.length() == font.bytes }
    }

    private fun unpack() {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("cannot create $dir")
        val mark = File(dir, MARK)
        // without the mark even a file of the right length may be damaged; with it, only fonts that changed are missing
        val keep = if (mark.exists()) index.mapTo(HashSet()) { it.file } else emptySet()
        mark.delete()
        dir.listFiles()?.forEach { if (it.name !in keep) it.delete() }
        val fonts = missing().associateWith { File(dir, it.file + ".tmp") }
        val written = HashMap<Packed, RandomAccessFile>()
        val pool = Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceIn(1, 4)) { Thread(it, "fonts").apply { isDaemon = true } }
        try {
            for ((font, tmp) in fonts) written[font] = RandomAccessFile(tmp, "rw").apply { setLength(font.bytes) }
            // the parts are independent; the biggest font first, so the last thread to finish has little left
            pool.invokeAll(fonts.keys.sortedByDescending { it.bytes }.flatMap { font ->
                (0 until font.parts).map { i -> Callable { part(font, i, written.getValue(font).channel) } }
            }).forEach { it.get() }
            for ((font, tmp) in fonts) if (!tmp.renameTo(File(dir, font.file))) throw IOException("cannot rename $tmp")
        } catch (e: Exception) {
            written.values.forEach { runCatching { it.close() } }
            fonts.values.forEach { it.delete() }
            throw e
        } finally { pool.shutdownNow() }
        Thread({
            runCatching {
                written.values.forEach { file -> file.use { it.fd.sync() } }
                mark.createNewFile()
            }
        }, "fonts-sync").start()
    }

    private fun part(font: Packed, i: Int, out: FileChannel) {
        var at = i * font.partBytes
        val end = minOf(at + font.partBytes, font.bytes)
        XZInputStream(open("${font.name}.$i.xz")).use { xz ->   // checks the CRC of what it unpacks
            val chunk = ByteArray(1 shl 16)
            while (true) {
                val n = xz.read(chunk)
                if (n < 0) break
                if (at + n > end) throw IOException("${font.name}.$i is too long")
                val bytes = ByteBuffer.wrap(chunk, 0, n)
                while (bytes.hasRemaining()) at += out.write(bytes, at)
            }
        }
        if (at != end) throw IOException("${font.name}.$i is cut short")
    }

    companion object { const val MARK = "complete" }
}
