package no.noteng.cano.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Photo files: downscaled JPEGs in filesDir/photos. Re-encoding drops all EXIF data,
 *  so no location or camera details leave the phone with a shared photo. */
class PhotoStore(context: Context) {
    private val resolver = context.contentResolver
    val dir: File = File(context.filesDir, "photos").apply { mkdirs() }

    data class Stored(val file: String, val width: Int, val height: Int)

    fun file(name: String) = File(dir, name)

    fun delete(name: String?) {
        if (name != null) file(name).delete()
    }

    /** Copies a picked or captured image into the store, rotated upright and at most [maxSide] px. */
    suspend fun import(uri: Uri, maxSide: Int = MAX_SIDE): Stored = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        // With inJustDecodeBounds, decodeStream always returns null: only the stream itself is checked.
        val stream = resolver.openInputStream(uri) ?: throw IOException("Could not open the image")
        stream.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Not an image")
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: throw IOException("Could not read the image")
        val rotation = runCatching {
            resolver.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
        }.getOrDefault(0)
        val scale = minOf(1f, maxSide.toFloat() / maxOf(decoded.width, decoded.height))
        val matrix = Matrix().apply {
            if (scale < 1f) postScale(scale, scale)
            if (rotation != 0) postRotate(rotation.toFloat())
        }
        val upright = if (matrix.isIdentity) decoded
            else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        save(upright).also {
            if (upright !== decoded) upright.recycle()
            decoded.recycle()
        }
    }

    /** Stores bytes that are already a processed JPEG (a downloaded shared photo). */
    suspend fun saveBytes(bytes: ByteArray): Stored = withContext(Dispatchers.IO) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0) throw IOException("Not an image")
        val name = "${UUID.randomUUID()}.jpg"
        file(name).writeBytes(bytes)
        Stored(name, bounds.outWidth, bounds.outHeight)
    }

    suspend fun readBytes(name: String): ByteArray = withContext(Dispatchers.IO) { file(name).readBytes() }

    private fun save(bitmap: Bitmap): Stored {
        val name = "${UUID.randomUUID()}.jpg"
        file(name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
        return Stored(name, bitmap.width, bitmap.height)
    }

    companion object {
        const val MAX_SIDE = 1600
        const val QUALITY = 82
    }
}
