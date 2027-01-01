package app.messageapp

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.util.Log
import app.messageapp.go.core.Core
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class Update(val code: Long, val name: String, val notes: String, val file: String, val sha256: String)

enum class Stage { Idle, Checking, Downloading, Installing }

/** What is going on with an update. [latestAt] is when the person last checked and had the latest version. */
data class UpdateState(
    val stage: Stage = Stage.Idle, val part: Float = 0f, val problem: String? = null, val offerBrowser: Boolean = false,
    val latestAt: Long? = null, val justFound: Boolean = false, val asksPermission: Boolean = false,
)

/**
 * Fetches new versions from the project's public page on GitHub. Nothing about
 * the person or the chat is sent. Android asks before it installs anything.
 */
class Updates(private val app: App) {
    private val prefs = app.getSharedPreferences("app", Context.MODE_PRIVATE)

    /** A newer version than this one. It is remembered, so it still shows after a restart. */
    val available = MutableStateFlow(prefs.getString("update", null)?.let { runCatching { read(it) }.getOrNull() })
    val state = MutableStateFlow(UpdateState())

    /** The version the person chose Later for. It then only shows in the settings. */
    val later = MutableStateFlow(prefs.getLong("updateLater", 0))

    fun hide() {
        val code = available.value?.code ?: return
        prefs.edit().putLong("updateLater", code).apply()
        later.value = code
    }

    /** At most twice a day, when the app is opened. Says nothing if it fails. */
    fun checkNowAndThen() {
        val last = prefs.getLong("updateCheck", 0)
        if (state.value.stage != Stage.Idle || System.currentTimeMillis() - last in 0..HALF_DAY) return
        app.scope.launch(Dispatchers.IO) { quietly { check() } }
    }

    fun checkByHand() {
        if (state.value.stage != Stage.Idle) return
        state.value = UpdateState(Stage.Checking)
        app.scope.launch(Dispatchers.IO) {
            state.value = try {
                check()
                if (available.value == null) UpdateState(latestAt = System.currentTimeMillis()) else UpdateState(justFound = true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UpdateState(problem = reason(e))
            }
        }
    }

    /** The settings have shown what was found. */
    fun shown() = state.update { it.copy(justFound = false) }
    fun closePermission() = state.update { it.copy(asksPermission = false) }

    /** The update did not happen. The person always sees why. */
    fun stopped(problem: String, offerBrowser: Boolean) { state.value = UpdateState(problem = problem, offerBrowser = offerBrowser && available.value != null) }

    /** The same file, for someone who would rather download it in the browser. */
    fun address(): String = BuildConfig.UPDATE_URL + available.value?.file.orEmpty()

    private fun reason(e: Exception) = when (e) {
        is Refusal -> e.message.orEmpty()
        is IOException -> "The update couldn’t be fetched. Check the connection and try again."
        else -> "Something went wrong with the update. Nothing is changed."
    }

    private inline fun quietly(job: () -> Unit) = try {
        job()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        Log.w("update", "failed: ${e.javaClass.simpleName}")
        Unit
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
        if (available.value == null) return
        // While Android's question is open, or was lost, it can be tapped again.
        val stage = state.value.stage
        if (stage == Stage.Checking || stage == Stage.Downloading) return
        if (!app.packageManager.canRequestPackageInstalls()) {
            state.value = UpdateState(asksPermission = true)
            return
        }
        state.value = UpdateState(Stage.Downloading)
        app.scope.launch(Dispatchers.IO) {
            val file = File(app.cacheDir, "update.apk")
            try {
                // A newer one may have been published since the last check.
                quietly { check() }
                val u = available.value
                if (u == null) {
                    state.value = UpdateState()
                    return@launch
                }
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
                            if (total > 0) state.value = UpdateState(Stage.Downloading, (have.toFloat() / total).coerceAtMost(1f))
                        }
                    }
                }
                verify(file, u)
                state.value = UpdateState(Stage.Installing)
                hand(file)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("update", "failed: ${e.javaClass.simpleName}")
                stopped(reason(e), offerBrowser = e !is Refusal)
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

    /** The installation that is going on. */
    @Volatile var session = -1
        private set

    private fun hand(file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
        }
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } } // left from earlier tries
        val id = installer.createSession(params)
        session = id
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
        val updates = App.of(context).updates
        // An earlier try that was given up answers too.
        if (intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, updates.session) != updates.session) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            // A question left open from an earlier try is closed. Android would otherwise show that one again.
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.let { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)) }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> updates.stopped("The update wasn’t installed, so you still have the version from before. Tap Update to try again. If Android or Auto Blocker said that it was blocked, download it in the browser instead.", offerBrowser = true)
        }
    }
}
