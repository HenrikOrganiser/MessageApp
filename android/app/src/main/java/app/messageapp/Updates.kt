package app.messageapp

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import app.messageapp.go.core.Core
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class Update(val code: Long, val name: String, val notes: String, val file: String, val sha256: String)

/**
 * Fetches new versions from the project's public page on GitHub. Nothing about
 * the person or the chat is sent. Android asks before it installs anything.
 */
class Updates(private val app: App) {
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)

    /** A newer version than this one. It is remembered, so it still shows after a restart. */
    val available = MutableStateFlow(prefs.getString("update", null)?.let { runCatching { read(it) }.getOrNull() })

    /** What is going on, in words, or null. */
    val note = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)

    /** At most twice a day, when the app is opened. Says nothing if it fails. */
    fun checkNowAndThen() {
        val last = prefs.getLong("updateCheck", 0)
        if (System.currentTimeMillis() - last !in 0..HALF_DAY) work { check() }
    }

    fun checkByHand() = work {
        note.value = "Checking…"
        note.value = try {
            check()
            if (available.value == null) "You have the latest version." else null
        } catch (_: IOException) {
            "Couldn’t check for updates. Try again when you’re online."
        }
    }

    private fun work(job: () -> Unit) {
        if (!busy.compareAndSet(false, true)) return
        app.scope.launch(Dispatchers.IO) {
            try {
                job()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w("update", "failed: ${e.javaClass.simpleName}")
            } finally {
                busy.value = false
            }
        }
    }

    private fun check() {
        val text = try {
            String(open("update.json").use { it.inputStream.readBytes() })
        } catch (_: FileNotFoundException) {
            null // nothing has been published yet
        }
        val found = try {
            text?.let(::read)
        } catch (e: JSONException) {
            throw IOException(e)
        }
        prefs.edit().putLong("updateCheck", System.currentTimeMillis()).putString("update", text).apply()
        available.value = found
    }

    private fun read(text: String): Update? = JSONObject(text)
        .run { Update(getLong("versionCode"), getString("versionName"), optString("notes"), getString("file"), getString("sha256")) }
        .takeIf { it.code > BuildConfig.VERSION_CODE }

    fun install() {
        val u = available.value ?: return
        if (!app.packageManager.canRequestPackageInstalls()) {
            note.value = "Switch on “Allow from this source”, go back here, and tap Update again. You only do this once."
            app.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        work {
            val file = File(app.cacheDir, "update.apk")
            try {
                note.value = "Downloading…"
                open(u.file).use { c ->
                    val total = c.contentLength.toLong()
                    file.outputStream().use { out ->
                        val part = ByteArray(1 shl 16)
                        var have = 0L
                        while (true) {
                            val n = c.inputStream.read(part)
                            if (n < 0) break
                            out.write(part, 0, n)
                            have += n
                            if (have > MAX_SIZE) throw IOException("too large")
                            if (total > 0) note.value = "Downloading… ${have * 100 / total}%"
                        }
                    }
                }
                verify(file, u)
                note.value = "Android asks you to confirm."
                hand(file)
            } catch (e: Refusal) {
                note.value = e.message
            } catch (_: IOException) {
                note.value = "The download stopped. Try again when you’re online."
            } finally {
                file.delete()
            }
        }
    }

    private class Refusal(message: String) : Exception(message)

    /** Only a newer version of this very app, signed with the same key, goes any further. */
    private fun verify(file: File, u: Update) {
        val pm = app.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val new = pm.getPackageArchiveInfo(file.path, flags)
        val mine = pm.getPackageInfo(app.packageName, flags)
        val ok = Core.shA256(file.readBytes()) == u.sha256 && new != null && new.packageName == app.packageName &&
            new.longVersionCode > mine.longVersionCode && signers(new).isNotEmpty() && signers(new) == signers(mine)
        if (!ok) throw Refusal("The file isn’t a genuine update of this app, so it wasn’t installed.")
    }

    private fun signers(p: PackageInfo): Set<String> =
        p.signingInfo?.apkContentsSigners.orEmpty().map { Core.shA256(it.toByteArray()) }.toSet()

    private fun hand(file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("app", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            // Android fills in the answer, so this intent has to be changeable. It can only reach our own receiver.
            val answer = Intent(app, InstallReceiver::class.java).setPackage(app.packageName)
            s.commit(PendingIntent.getBroadcast(app, id, answer, PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT).intentSender)
        }
    }

    private fun open(name: String): HttpURLConnection {
        val c = URL(BuildConfig.UPDATE_URL + name).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.useCaches = false
        c.setRequestProperty("User-Agent", "app")
        when (val status = c.responseCode) {
            200 -> return c
            404 -> { c.disconnect(); throw FileNotFoundException() }
            else -> { c.disconnect(); throw IOException("status $status") }
        }
    }

    private fun <T> HttpURLConnection.use(job: (HttpURLConnection) -> T): T = try { job(this) } finally { disconnect() }

    private companion object {
        const val HALF_DAY = 12 * 60 * 60 * 1000L
        const val MAX_SIZE = 200_000_000L
    }
}

/** Android's answer about the installation. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val note = App.of(context).updates.note
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> note.value = null
            else -> note.value = "Android couldn’t install the update."
        }
    }
}
