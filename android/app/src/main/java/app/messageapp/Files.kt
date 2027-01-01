package app.messageapp

import android.content.ClipData
import android.content.ComponentName
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.messageapp.go.core.Core
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class PickedFile(val uri: Uri, val name: String, val size: Long?, val mime: String)

class Plain(val name: String, val mime: String, val bytes: ByteArray)

/** Ways to give a file to another app. */
enum class Way { Open, Share, OneDrive }

/** Files other than photos and voice messages. They are sent exactly as they are. */
object Files {
    const val LIMIT = 50_000_000
    private const val DAY = 24 * 60 * 60 * 1000L

    /** The message continues a sentence that starts with the file's name. */
    class Unsuitable(message: String) : IOException(message)

    fun describe(context: Context, uri: Uri): PickedFile {
        var name: String? = null
        var size: Long? = null
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use {
                if (it.moveToFirst()) {
                    name = it.getString(0)
                    size = if (it.isNull(1)) null else it.getLong(1)
                }
            }
        }
        val clean = cleanName(name ?: uri.lastPathSegment ?: "")
        return PickedFile(uri, clean, size, context.contentResolver.getType(uri) ?: mimeOf(clean))
    }

    /** The same rules as in core/message.go, which refuses anything else. */
    fun cleanName(name: String): String {
        val plain = name.map { if (it == '/' || it == '\\' || it.isISOControl() || it.category == CharCategory.FORMAT) '_' else it }
            .joinToString("").trim().trimStart('.')
        val ending = plain.substringAfterLast('.', "").take(10).let { if (it.isEmpty()) "" else ".$it" }
        // At most 255 bytes, and a letter can take up to four.
        val short = if (plain.toByteArray().size <= 200) plain else plain.removeSuffix(ending).take(45).trimEnd { it.isSurrogate() } + ending
        return short.ifEmpty { "File" }
    }

    fun read(context: Context, uri: Uri): ByteArray {
        val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readNBytes(LIMIT + 1) }
        if (bytes.size > LIMIT) throw Unsuitable("is larger than 50 MB and wasn’t sent.")
        if (bytes.isEmpty()) throw Unsuitable("is empty and wasn’t sent.")
        return bytes
    }

    fun size(bytes: Long) = when {
        bytes < 1000 -> "$bytes bytes"
        bytes < 1_000_000 -> "${(bytes + 500) / 1000} kB"
        else -> "%.1f MB".format(Locale.UK, bytes / 1e6)
    }

    private fun mimeOf(name: String) =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    fun mimeOf(d: Doc) = if (d.isPdf) "application/pdf" else mimeOf(d.name).takeIf { it != "application/octet-stream" } ?: d.mime.ifEmpty { "application/octet-stream" }

    fun voiceName(v: Voice, at: Long) = "Voice message " + DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(at)) +
        if (v.mime == "audio/wav") ".wav" else ".m4a"

    private fun folder(context: Context) = File(context.cacheDir, "open")

    /** Another app can only read an ordinary copy. It is deleted by [tidy]. */
    fun intent(context: Context, id: String, f: Plain, way: Way): Intent {
        tidy(context)
        val file = File(File(folder(context), id).apply { mkdirs() }, f.name)
        file.writeBytes(f.bytes)
        file.parentFile!!.setLastModified(System.currentTimeMillis())
        val uri = FileProvider.getUriForFile(context, Camera.authority(context), file)
        if (way == Way.Open) return Intent(Intent.ACTION_VIEW).setDataAndType(uri, f.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val send = Intent(Intent.ACTION_SEND).setType(f.mime).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(f.name, uri)
        // OneDrive then asks which folder to put it in.
        return if (way == Way.OneDrive) send.setPackage("com.microsoft.skydrive") else Intent.createChooser(send, null)
            .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
    }

    /** Deletes the copies of a message that was deleted. */
    fun forget(context: Context, id: String) { File(folder(context), id).deleteRecursively() }

    /** The other app may still be reading, so copies stay for a day. */
    fun tidy(context: Context) = folder(context).listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > DAY }?.forEach { it.deleteRecursively() }

    fun saveToDownloads(context: Context, f: Plain) {
        val resolver = context.contentResolver
        val target = resolver.insert(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, f.name)
                put(MediaStore.Downloads.MIME_TYPE, mimeOf(f.name))
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                put(MediaStore.Downloads.IS_PENDING, 1)
            },
        ) ?: throw IOException("Downloads didn’t accept the file")
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(resolver.openFileDescriptor(target, "w")!!).use { it.write(f.bytes); it.fd.sync() }
            val back = resolver.openInputStream(target)!!.use { it.readBytes() }
            if (Core.shA256(back) != Core.shA256(f.bytes)) throw IOException("the copy in Downloads is not identical")
            resolver.update(target, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(target, null, null)
            throw e
        }
    }
}
