package app.messageapp

import android.graphics.Bitmap
import android.graphics.Color
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import app.messageapp.go.core.Core
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random

/** Runs on a phone or emulator, with the app's real storage and encryption. */
class PhoneTest {
    private val app = App.of(InstrumentationRegistry.getInstrumentation().targetContext)
    private val opened = mutableListOf<Space>()

    private fun space(name: String): Space {
        app.folder(name).deleteRecursively()
        return Space(app, name).also { opened += it }
    }

    @After fun cleanUp() = opened.forEach { it.destroy() }

    private fun waitFor(what: String, seconds: Int = 60, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!ok()) {
            assertTrue("timed out: $what", System.currentTimeMillis() < end)
            Thread.sleep(100)
        }
    }

    private fun Space.mine() = messages(50).filter { it.mine }
    private fun Space.theirs() = messages(50).filter { !it.mine }

    private fun picture(w: Int, h: Int): Uri {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val r = Random(1)
        repeat(200) { b.setPixel(r.nextInt(w), r.nextInt(h), Color.RED) }
        val f = File(app.cacheDir, "made-up.jpg")
        f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        android.media.ExifInterface(f.path).apply {
            setAttribute("GPSLatitude", "10/1,20/1,30/1"); setAttribute("GPSLatitudeRef", "N")
            setAttribute("GPSLongitude", "10/1,20/1,30/1"); setAttribute("GPSLongitudeRef", "E")
            setAttribute("Orientation", "6")
            saveAttributes()
        }
        return Uri.fromFile(f)
    }

    @Test fun testPartnerWithPiOff() {
        val s = space("test")
        s.setUpTest()
        s.startLive()
        s.sendText("Hello")
        waitFor("read") { s.mine().single().status == Status.Read }
        waitFor("answer") { s.theirs().isNotEmpty() }
        assertEquals("Test partner", s.otherName)

        s.piOff = true
        s.sendText("Waiting for you")
        waitFor("offline shown") { s.link.value == Link.Down }
        assertEquals(Status.Waiting, s.mine().first().status)
        assertEquals(1, s.waiting())
        s.piOff = false
        waitFor("sent later") { s.mine().first().status == Status.Read }
        assertEquals(0, s.missing())

        // A lost phone is shut out, even if the Pi can't be told until later.
        waitFor("second answer") { s.theirs().size == 2 }
        s.piOff = true
        s.shutOutOther()
        assertTrue(s.shutOut.value)
        assertTrue(!s.piKnows())
        s.piOff = false
        waitFor("the Pi told") { s.piKnows() }
        s.sendText("Nobody else can read this")
        waitFor("sent") { s.mine().first().status == Status.Sent }
        Thread.sleep(5_000)
        assertEquals("the lost phone read it", Status.Sent, s.mine().first().status)
        assertEquals(2, s.theirs().size)
        assertEquals(Link.Up, s.link.value)
    }

    /** Two phones with a real server; see the README for how to start it. */
    @Test fun sharedFromOtherApps() {
        fun add(name: String, mime: String, bytes: ByteArray) = app.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            android.content.ContentValues().apply { put("_display_name", name); put("mime_type", mime) },
        )!!.also { uri -> app.contentResolver.openOutputStream(uri)!!.use { it.write(bytes) } }
        val photo = add("made up.jpg", "image/jpeg", File(picture(300, 200).path!!).readBytes())
        val video = add("made up.mp4", "video/mp4", ByteArray(2000))
        val large = add("large.mp4", "video/mp4", ByteArray(50_000_001))
        try {
            val many = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putExtra(Intent.EXTRA_SHORTCUT_ID, "test")
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(photo, video, large))
            val got = Share.read(app, many)!!
            assertEquals(listOf(photo), got.photos)
            assertEquals(listOf("made up.mp4"), got.files.map { it.name })
            assertEquals("test", got.space)
            assertTrue(got.problem!!, got.problem.contains("50.0 MB"))
            val link = Share.read(app, Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, " https://example.com "))!!
            assertEquals("https://example.com" to null, link.text to link.problem)
            // Another app can't make this app give away its own files.
            val own = Camera.uri(app, Camera.newFile(app).also { it.writeBytes(ByteArray(9)) })
            for (bad in listOf(own, Uri.fromFile(app.folder("main")), Uri.parse("content://0@${own.authority}${own.path}"))) {
                val r = Share.read(app, Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, bad))!!
                assertTrue(r.photos.isEmpty() && r.files.isEmpty() && r.problem != null)
            }
        } finally {
            listOf(photo, video, large).forEach { app.contentResolver.delete(it, null, null) }
        }
    }

    @Test fun twoPhones() {
        val code = InstrumentationRegistry.getArguments().getString("code")
        assumeTrue("no server", code != null)
        val a = space("a")
        val b = space("b")
        a.begin(code!!, "Ada")
        val key = Core.newRecoveryKey()
        a.confirmRecovery(key)
        val invite = a.invite()
        b.begin(invite, "Ben")
        a.addOther(b.cardCode())
        b.finish()
        assertEquals("Ben", a.otherName)
        assertEquals("Ada", b.otherName)
        assertTrue(runCatching { space("c").begin(invite, "Eve") }.isFailure)
        a.startLive()
        b.startLive()

        a.sendText("Hej å 👋")
        waitFor("arrived") { b.theirs().any { it.text == "Hej å 👋" } }
        waitFor("delivered") { a.mine().single().status == Status.Delivered }
        b.read(b.unread().map { it.id })
        waitFor("read") { a.mine().single().status == Status.Read }

        // Reduced: smaller, turned the right way up, and without the place.
        val uri = picture(3000, 2000)
        val small = Photos.prepare(app, uri, false)
        assertEquals(1707 to 2560, small.width to small.height)
        assertFalse(String(small.full, Charsets.ISO_8859_1).contains("Exif"))
        b.sendPhoto(small, false)
        waitFor("photo") { a.theirs().any { it.photo != null } }
        val got = a.theirs().first { it.photo != null }
        assertArrayEquals(small.full, a.photoBytes(got.photo!!, false))
        assertTrue(a.photoBytes(got.photo, true).size < small.full.size)

        // Original: the same photo in full, only without the place.
        val file = File(uri.path!!).readBytes()
        val big = Photos.prepare(app, uri, true)
        assertEquals(3000 to 2000, android.media.ExifInterface(big.full.inputStream()).run { getAttributeInt("ImageWidth", 0) to getAttributeInt("ImageLength", 0) })
        assertTrue(big.full.size > file.size * 9 / 10)
        assertTrue(android.media.ExifInterface(file.inputStream()).getAttribute("GPSLatitude") != null)
        assertEquals(null, android.media.ExifInterface(big.full.inputStream()).getAttribute("GPSLatitude"))
        b.sendPhoto(big, true)
        waitFor("original") { a.theirs().any { it.photo?.original == true } }

        // Reactions: one for each person, and choosing it again takes it back.
        a.react(a.theirs().first { it.id == got.id }, "👎")
        waitFor("reaction") { b.mine().first { it.id == got.id }.reactions.singleOrNull()?.emoji == "👎" }
        assertEquals(1, b.unreadReactions().size)
        a.react(a.theirs().first { it.id == got.id }, "👍")
        waitFor("changed") { b.mine().first { it.id == got.id }.reactions.singleOrNull()?.emoji == "👍" }
        a.react(a.theirs().first { it.id == got.id }, "👍")
        waitFor("taken back") { b.mine().first { it.id == got.id }.reactions.isEmpty() }

        // A voice message arrives as it was recorded, and goes when it is deleted.
        val sound = Random(2).nextBytes(20_000)
        a.sendVoice(sound, 1500)
        waitFor("voice") { b.theirs().any { it.voice != null } }
        val heard = b.theirs().first { it.voice != null }
        assertEquals(1500L, heard.voice!!.ms)
        assertArrayEquals(sound, b.voiceBytes(heard.voice))
        a.delete(a.mine().first { it.id == heard.id })
        waitFor("voice deleted") { b.theirs().none { it.voice != null } }
        assertTrue(runCatching { b.voiceBytes(heard.voice) }.isFailure)

        // Any file arrives exactly as it was, under its own name.
        val source = File(app.cacheDir, "Made up å.pdf").also { it.writeBytes(sound) }
        a.sendFiles(listOf(Files.describe(app, Uri.fromFile(source))))
        waitFor("file") { b.theirs().any { it.doc != null } }
        val sent = b.theirs().first { it.doc != null }
        assertEquals("Made up å.pdf", sent.doc!!.name)
        assertTrue(sent.doc.isPdf)
        assertArrayEquals(sound, b.docBytes(sent.doc))
        assertTrue(runCatching { Pdf(sound).use { it.page(0, 100) } }.isFailure)
        b.saveToDownloads(sent)
        app.contentResolver.query(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Downloads._ID, MediaStore.Downloads.DISPLAY_NAME), null, null, "_id DESC",
        )!!.use {
            assertTrue(it.moveToFirst())
            assertTrue(it.getString(1).startsWith("Made up å"))
            val saved = Uri.withAppendedPath(MediaStore.Downloads.EXTERNAL_CONTENT_URI, it.getString(0))
            assertArrayEquals(sound, app.contentResolver.openInputStream(saved)!!.readBytes())
            app.contentResolver.delete(saved, null, null)
        }
        source.delete()

        // Another app gets an ordinary copy, under the same name.
        val share = Files.intent(app, sent.id, b.plain(sent), Way.OneDrive)
        val stream = share.getParcelableExtra(android.content.Intent.EXTRA_STREAM, Uri::class.java)!!
        assertEquals("application/pdf", share.type)
        assertEquals("Made up å.pdf", stream.lastPathSegment)
        assertArrayEquals(sound, app.contentResolver.openInputStream(stream)!!.readBytes())

        // Search doesn't care about capitals or the order of the words, and finds files by name.
        a.sendText("ÅKA skidor på fredag")
        waitFor("text to find") { b.theirs().any { it.text.startsWith("ÅKA") } }
        assertEquals("ÅKA skidor på fredag", b.search(listOf("FREDAG", "åka")).single().text)
        assertEquals(0, b.search(listOf("fredag", "lördag")).size)
        assertEquals(sent.id, b.search(listOf("made UP å")).single().id)
        val hello = b.theirs().first { it.text == "Hej å 👋" }
        assertEquals(b.messages(50).indexOfFirst { it.id == hello.id }, b.newerThan(hello.id))
        assertEquals(b.messages(50).filter { it.photo != null }.map { it.id }, b.photos().map { it.id })
        // Like in the notification: once is enough, and again doesn't take it back.
        b.like(hello.id)
        b.like(hello.id)
        waitFor("liked") { a.mine().first { it.id == hello.id }.reactions.singleOrNull()?.emoji == "👍" }

        // Hidden text: dots on both phones, and only the recovery key or a fingerprint opens it.
        if (app.getSystemService(android.app.KeyguardManager::class.java).isDeviceSecure) {
            waitFor("keys for hidden text") { a.cantHide() == null && b.cantHide() == null }
            a.sendText("The door code is 4711 today", listOf(Span(17, 21)))
            waitFor("hidden text") { b.theirs().any { it.hidden != null } }
            val covered = b.theirs().first { it.hidden != null }
            assertEquals("The door code is ${Hidden.MARK} today", covered.text)
            assertEquals("[\"4711\"]", Core.openHidden(key, covered.hidden!!))
            assertEquals(covered.text, a.mine().first { it.id == covered.id }.text)
            assertEquals(0, b.search(listOf("4711")).size + a.search(listOf("4711")).size)
            // Afterwards, by the one who received it.
            b.hide(b.theirs().first { it.text.startsWith("ÅKA") }, listOf(Span(0, 3)))
            waitFor("hidden afterwards") { a.mine().any { it.text == "${Hidden.MARK} skidor på fredag" } }
            assertEquals("[\"ÅKA\"]", Core.openHidden(key, a.mine().first { it.text.endsWith("på fredag") }.hidden!!))
            assertEquals(0, b.search(listOf("åka")).size + a.search(listOf("åka")).size)
        } else assertTrue(a.cantHide()!!.contains("screen lock"))

        // A reply quotes this phone's own copy, so nothing more shows if that was hidden.
        b.sendText("yes", reply = hello.id)
        waitFor("reply") { a.theirs().any { it.reply == hello.id } }
        assertEquals("Hej å 👋", a.theirs().first { it.reply != null }.quote!!.inShort())
        a.sendVoice(sound, 1000, sent.id)
        waitFor("voice reply") { b.theirs().any { it.voice != null && it.quote?.id == sent.id } }
        a.messages(50).firstOrNull { it.hidden != null }?.let { covered ->
            b.sendText("about that", reply = covered.id)
            waitFor("reply to hidden text") { a.theirs().any { it.reply == covered.id } }
            assertTrue(a.theirs().first { it.reply == covered.id }.quote!!.inShort().contains(Hidden.DOTS))
        }
        // Deleting what a reply is about takes it out of the quote too.
        a.delete(a.mine().first { it.id == hello.id })
        waitFor("quote gone") { b.theirs().first { it.id == hello.id }.type == DELETED }
        for (s in listOf(a, b)) {
            val left = s.messages(50)
            assertEquals(null, left.first { it.reply == hello.id }.quote)
            assertEquals("", left.first { it.id == hello.id }.text)
            assertEquals(0, s.search(listOf("hej")).size)
        }

        // The place is removed from photos taken in the app, and the rest is left alone.
        val shot = Camera.newFile(app).also { it.writeBytes(file) }
        assertTrue(android.media.ExifInterface(shot.path).getAttribute("GPSLatitude") != null)
        Camera.removePlace(shot)
        android.media.ExifInterface(shot.path).run {
            assertEquals(null, getAttribute("GPSLatitude"))
            assertEquals("6", getAttribute("Orientation"))
        }
        b.sendPhotos(listOf(Camera.uri(app, shot)), true)
        waitFor("camera photo") { a.theirs().count { it.photo?.original == true } == 2 }
        waitFor("file deleted") { !shot.exists() }

        // One tap to the gallery, as an ordinary photo.
        a.saveToGallery(got)
        assertTrue(a.theirs().first { it.id == got.id }.saved)
        app.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media._ID, MediaStore.Images.Media.IS_PENDING), null, null, "_id DESC",
        )!!.use {
            assertTrue(it.moveToFirst())
            assertEquals("DCIM/Camera/", it.getString(0))
            assertEquals(0, it.getInt(2))
            val saved = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getString(1))
            assertArrayEquals(small.full, app.contentResolver.openInputStream(saved)!!.readBytes())
            app.contentResolver.delete(saved, null, null)
        }

        // Deleting takes it from both phones, and leaves no "missing message".
        b.delete(b.mine().first { it.id == got.id })
        waitFor("deleted") { a.theirs().first { it.id == got.id }.let { it.type == DELETED && it.photo == null } }
        assertEquals(0, a.missing())
        waitFor("queue empty") { a.waiting() + b.waiting() == 0 }

        // Nothing readable is left in the app's files.
        val words = listOf("Hej å", "AGE-SECRET", "\"Ada\"", key)
        app.folder("a").walk().filter(File::isFile).forEach { f ->
            val raw = String(f.readBytes(), Charsets.UTF_8)
            words.forEach { assertFalse("${f.name} contains $it", raw.contains(it)) }
        }
    }
}
