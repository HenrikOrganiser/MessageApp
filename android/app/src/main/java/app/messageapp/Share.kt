package app.messageapp

import android.app.Person
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.Icon
import android.net.Uri

/** What another app shared. [space] is the chat, if the person chose one in the share menu. */
class Shared(val text: String, val photos: List<Uri>, val files: List<PickedFile>, val problem: String?, val space: String?)

/** Android's share menu: what comes from other apps, and the chats as people to share with. */
object Share {
    /** Must be the same as in res/xml/shortcuts.xml. */
    private const val CHAT = "app.messageapp.CHAT"

    /** Null if there is nothing to take in. Nothing is sent before the person taps Send. */
    fun read(context: Context, intent: Intent): Shared? {
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java).orEmpty().filterNotNull()
            else -> return null
        }.distinct()
        // Another app must not be able to point at files that only this app can read.
        val allowed = uris.filter { it.scheme == "content" && it.authority?.substringAfter('@')?.startsWith(context.packageName) == false }
        val photos = mutableListOf<Uri>()
        val files = mutableListOf<PickedFile>()
        var problem = if (allowed.size < uris.size) "Something that was shared can’t be read." else null
        for (uri in allowed.take(MOST)) {
            val f = try { Files.describe(context, uri) } catch (_: Exception) {
                problem = "Something that was shared can’t be read."
                continue
            }
            // A file that is quite new may not have a size in the phone's list yet.
            val size = f.size?.takeIf { it > 0 } ?: runCatching { context.contentResolver.openFileDescriptor(uri, "r")!!.use { it.statSize } }.getOrDefault(0)
            if (f.mime.startsWith("image/") && f.mime != "image/svg+xml") photos += uri
            else if (size > Files.LIMIT) problem = "${f.name} is ${Files.size(size)}. Files can be at most 50 MB."
            else files += f
        }
        if (allowed.size > MOST) problem = "Only the first $MOST were added."
        val text = Hidden.clean(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty()).trim()
        if (text.isEmpty() && photos.isEmpty() && files.isEmpty() && problem == null) problem = "There was nothing to share."
        return Shared(text, photos, files, problem, intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID))
    }

    const val MOST = 10

    /** Offers the chats that are set up as people in the share menu. Android decides where they show. */
    fun publish(app: App) {
        val manager = app.getSystemService(ShortcutManager::class.java)
        val chats = app.spaces().filter { it.phase.value == Phase.Ready && !it.shutOut.value && !it.leaving.value }.associate { it.name to it.otherName.ifBlank { "Chat" } }
        if (manager.dynamicShortcuts.associate { it.id to it.shortLabel.toString() } == chats) return
        manager.dynamicShortcuts.map { it.id }.filter { it !in chats }.let { if (it.isNotEmpty()) manager.removeLongLivedShortcuts(it) }
        manager.dynamicShortcuts = chats.map { (id, name) ->
            val picture = letter(name)
            ShortcutInfo.Builder(app, id)
                .setShortLabel(name)
                .setIcon(picture)
                .setPerson(Person.Builder().setName(name).setKey(id).setIcon(picture).build())
                .setCategories(setOf(CHAT))
                .setLongLived(true)
                .setIntent(Intent(app, MainActivity::class.java).setAction(Intent.ACTION_VIEW).putExtra("space", id))
                .build()
        }
    }

    /** Android puts chats that are used more often further forward. */
    fun used(context: Context, space: Space) = context.getSystemService(ShortcutManager::class.java).reportShortcutUsed(space.name)

    private fun letter(name: String): Icon {
        val size = 324
        val picture = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF6E3C5.toInt(); textSize = 130f; textAlign = Paint.Align.CENTER }
        Canvas(picture).apply {
            drawColor(0xFF1F5C57.toInt())
            val first = String(Character.toChars(name.codePointAt(0))).uppercase()
            drawText(first, size / 2f, size / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        }
        return Icon.createWithAdaptiveBitmap(picture)
    }
}
