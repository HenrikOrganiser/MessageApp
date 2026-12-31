package app.messageapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File

/**
 * Photos taken from the chat. The phone's own camera app takes the picture and
 * puts it in the app's private storage, never in the gallery. The file is
 * deleted as soon as the photo has been encrypted or removed.
 */
object Camera {
    private const val DAY = 24 * 60 * 60 * 1000L

    private fun folder(context: Context) = File(context.cacheDir, "camera").apply { mkdirs() }
    fun authority(context: Context) = context.packageName + ".camera"

    fun newFile(context: Context) = File(folder(context), "${System.currentTimeMillis()}.jpg")
    fun uri(context: Context, file: File): Uri = FileProvider.getUriForFile(context, authority(context), file)

    /** Deletes the file behind a photo that was taken here. Photos from the gallery are left alone. */
    fun forget(context: Context, uri: Uri) {
        if (uri.authority == authority(context)) File(folder(context), uri.lastPathSegment!!).delete()
    }

    /** Photos that were never sent, for example because the phone was restarted. */
    fun tidy(context: Context) = folder(context).listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DAY }?.forEach { it.delete() }

    private val placeNames by lazy { ExifInterface::class.java.fields.filter { it.name.startsWith("TAG_GPS") }.map { it.get(null) as String } }

    /** The same photo, but without where it was taken. */
    fun withoutPlace(context: Context, photo: ByteArray): ByteArray {
        val found = runCatching { ExifInterface(photo.inputStream()).let { e -> placeNames.any { e.getAttribute(it) != null } } }.getOrDefault(false)
        if (!found) return photo
        val file = File.createTempFile("place", ".jpg", folder(context))
        try {
            file.writeBytes(photo)
            removePlace(file)
            return file.readBytes()
        } finally {
            file.delete()
        }
    }

    /** The camera may write down where the photo was taken. That is removed at once, so it is never sent, not even in an original. */
    fun removePlace(file: File) {
        val names = placeNames
        fun places() = ExifInterface(file.path).let { e -> names.filter { e.getAttribute(it) != null } }
        val clean = runCatching {
            if (places().isNotEmpty()) ExifInterface(file.path).apply { names.forEach { setAttribute(it, null) } }.saveAttributes()
            places().isEmpty()
        }.getOrDefault(false)
        if (clean) return
        val picture = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    }
}
