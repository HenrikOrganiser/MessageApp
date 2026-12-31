package app.messageapp

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import app.messageapp.go.core.Core
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.max
import kotlin.math.roundToInt

class Prepared(val full: ByteArray, val thumb: ByteArray, val width: Int, val height: Int, val mime: String)

object Photos {
    private const val REDUCED = 2560
    private const val THUMB = 640

    /** Reads a picked photo. Unless the original is wanted, it is made smaller, which also drops the place it was taken. */
    fun prepare(context: Context, uri: Uri, original: Boolean): Prepared {
        val source by lazy { ImageDecoder.createSource(context.contentResolver, uri) }
        if (!original) {
            val picture = decode(source, REDUCED)
            return Prepared(jpeg(picture, 85), jpeg(scale(picture, THUMB), 75), picture.width, picture.height, "image/jpeg")
        }
        val read = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IOException("the photo can't be read")
        // Android removes the place from photos chosen here, but not from all that other apps share.
        val bytes = Camera.withoutPlace(context, read)
        val mime = if (bytes !== read && bytes[0] == 0xFF.toByte()) "image/jpeg" else context.contentResolver.getType(uri) ?: "image/jpeg"
        var w = 0
        var h = 0
        val small = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { d, info, _ ->
            w = info.size.width
            h = info.size.height
            fit(d, info, THUMB)
        }
        return Prepared(bytes, jpeg(small, 75), w, h, mime)
    }

    private fun fit(d: ImageDecoder, info: ImageDecoder.ImageInfo, edge: Int) {
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val longest = max(info.size.width, info.size.height)
        if (longest > edge) {
            val f = edge.toDouble() / longest
            d.setTargetSize(max(1, (info.size.width * f).roundToInt()), max(1, (info.size.height * f).roundToInt()))
        }
    }

    private fun decode(source: ImageDecoder.Source, edge: Int): Bitmap =
        ImageDecoder.decodeBitmap(source) { d, info, _ -> fit(d, info, edge) }

    /** For the screen: large enough to zoom into, small enough for memory. */
    fun decode(bytes: ByteArray, edge: Int): Bitmap = decode(ImageDecoder.createSource(ByteBuffer.wrap(bytes)), edge)

    private fun scale(b: Bitmap, edge: Int): Bitmap {
        val longest = max(b.width, b.height)
        if (longest <= edge) return b
        val f = edge.toDouble() / longest
        return Bitmap.createScaledBitmap(b, max(1, (b.width * f).roundToInt()), max(1, (b.height * f).roundToInt()), true)
    }

    private fun jpeg(b: Bitmap, quality: Int): ByteArray {
        val flat = if (b.hasAlpha()) Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also {
            android.graphics.Canvas(it).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(b, 0f, 0f, null) }
        } else b
        return ByteArrayOutputStream().also { flat.compress(Bitmap.CompressFormat.JPEG, quality, it) }.toByteArray()
    }

    /**
     * Puts an ordinary copy in the camera folder, reads it back, and only
     * succeeds if the copy is identical.
     */
    fun name(mime: String, takenAt: Long): String {
        val ending = when (mime) {
            "image/png" -> "png"
            "image/heic", "image/heif" -> "heic"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> "jpg"
        }
        return DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(takenAt)) + "." + ending
    }

    fun saveToGallery(context: Context, bytes: ByteArray, mime: String, takenAt: Long) {
        val resolver = context.contentResolver
        val target = resolver.insert(
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name(mime, takenAt))
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_DCIM + "/Camera")
                put(MediaStore.Images.Media.DATE_TAKEN, takenAt)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            },
        ) ?: throw IOException("the gallery didn't accept the photo")
        try {
            resolver.openFileDescriptor(target, "w")!!.use { fd ->
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(fd).use { out ->
                    out.write(bytes)
                    out.fd.sync()
                }
            }
            val back = resolver.openInputStream(target)!!.use { it.readBytes() }
            if (Core.shA256(back) != Core.shA256(bytes)) throw IOException("the copy in the gallery is not identical")
            resolver.update(target, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            throw e
        }
    }

    fun thumbnail(bytes: ByteArray): Bitmap? = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}
