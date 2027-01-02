package ink.music.data.repo

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import dagger.hilt.android.qualifiers.ApplicationContext
import ink.music.core.contract.CustomCovers
import ink.music.core.model.AppError
import ink.music.core.model.Outcome
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** As large as a cover is ever shown. */
private const val SIDE = 1200
private val NAME = Regex("((?:song|list)_-?\\d+)_(\\d+)\\.jpg")

/** The pictures the user chose, each a file of its own: <key>_<time>.jpg. A new picture has a new name, so nothing that keeps pictures by address shows the old one. */
@Singleton
internal class CoverFiles @Inject constructor(@ApplicationContext private val context: Context) : CustomCovers {
    private val folder = File(context.filesDir, "covers")
    private val lock = Mutex()
    private val shown by lazy { MutableStateFlow(read()) }
    override val pictures: StateFlow<Map<String, String>> get() = shown

    private fun files() = folder.listFiles().orEmpty().mapNotNull { file -> NAME.matchEntire(file.name)?.let { Triple(it.groupValues[1], it.groupValues[2].toLong(), file) } }
    private fun read() = files().sortedBy { it.second }.associate { (key, _, file) -> key to Uri.fromFile(file).toString() }

    // (not cut short by the menu closing)
    override suspend fun set(key: String, uri: String): Outcome<Unit> = withContext(NonCancellable + Dispatchers.IO) {
        val picture = try { square(Uri.parse(uri)) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null }
            ?: return@withContext Outcome.Failure(AppError.Unknown("无法读取这张图片"))
        lock.withLock {
            val before = files().filter { it.first == key }
            val file = File(folder, "${key}_${max(System.currentTimeMillis(), (before.maxOfOrNull { it.second } ?: 0) + 1)}.jpg")
            val part = File(folder, file.name + ".part")
            try {
                folder.mkdirs()
                part.outputStream().use { if (!picture.compress(Bitmap.CompressFormat.JPEG, 92, it)) throw IOException() }
                if (!part.renameTo(file)) throw IOException()
            } catch (_: IOException) {
                part.delete()
                return@withLock Outcome.Failure(AppError.Unknown("无法保存这张图片"))
            }
            shown.update { it + (key to Uri.fromFile(file).toString()) }
            before.forEach { it.third.delete() }
            Outcome.Success(Unit)
        }
    }

    override suspend fun reset(key: String) = withContext(NonCancellable + Dispatchers.IO) {
        lock.withLock {
            shown.update { it - key }
            files().filter { it.first == key }.forEach { it.third.delete() }
        }
    }

    /** The middle of the picture, upright, on white where it is see-through. */
    private fun square(uri: Uri): Bitmap {
        val matrix = Matrix()
        val whole = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSampleSize(sample(info.size.width, info.size.height))
        } else {
            fun open() = context.contentResolver.openInputStream(uri) ?: throw IOException()
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            open().use { BitmapFactory.decodeStream(it, null, size) }
            val turn = open().use { runCatching { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }.getOrDefault(0) }
            if (turn in setOf(ExifInterface.ORIENTATION_FLIP_HORIZONTAL, ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_FLIP_VERTICAL, ExifInterface.ORIENTATION_TRANSVERSE)) matrix.postScale(-1f, 1f)
            matrix.postRotate(when (turn) {
                ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_TRANSVERSE -> 90f
                ExifInterface.ORIENTATION_ROTATE_180, ExifInterface.ORIENTATION_FLIP_VERTICAL -> 180f
                ExifInterface.ORIENTATION_ROTATE_270, ExifInterface.ORIENTATION_TRANSPOSE -> 270f
                else -> 0f
            })
            open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample(size.outWidth, size.outHeight) }) } ?: throw IOException()
        }
        val from = min(whole.width, whole.height); val side = min(from, SIDE)
        matrix.preTranslate(-whole.width / 2f, -whole.height / 2f)
        matrix.postScale(side / from.toFloat(), side / from.toFloat())
        matrix.postTranslate(side / 2f, side / 2f)
        return Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888).also {
            it.eraseColor(Color.WHITE)
            Canvas(it).drawBitmap(whole, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
    }

    /** How much smaller to read it: the short side no smaller than needed. */
    private fun sample(width: Int, height: Int): Int {
        if (width <= 0 || height <= 0) throw IOException()
        var n = 1
        while (min(width, height) / (n * 2) >= SIDE) n *= 2
        return n
    }
}
