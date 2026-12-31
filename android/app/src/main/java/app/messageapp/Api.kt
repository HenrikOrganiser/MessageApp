package app.messageapp

import app.messageapp.go.core.Core
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** The server understood the call and refused it. */
class Refused(val status: Int, val code: String, val body: JSONObject) : IOException("$status $code")

/** Signed calls to the Pi. They block, so they run on a background thread. */
class Api(private val url: () -> String, private val identity: String, private val device: String) {
    @Volatile private var clockOffset = 0L
    @Volatile private var held: HttpURLConnection? = null

    fun json(method: String, path: String, body: ByteArray = ByteArray(0), holdSeconds: Int = 0): JSONObject =
        JSONObject(String(call(method, path, body, holdSeconds) { it.inputStream.readBytes() }))

    /** Fetches a file, going on from where an earlier attempt stopped. */
    fun download(path: String, target: File) {
        val part = File(target.path + ".part")
        val have = part.length()
        try {
            call("GET", path, ByteArray(0), 0, if (have > 0) mapOf("Range" to "bytes=$have-") else emptyMap()) { c ->
                FileOutputStream(part, c.responseCode == 206).use { out ->
                    c.inputStream.copyTo(out, 1 shl 16)
                    out.fd.sync()
                }
            }
        } catch (e: Refused) {
            if (e.status != 416) throw e // 416: all of it was already here
        }
        if (!part.renameTo(target)) throw IOException("could not store the photo")
    }

    /** Ends a call that is waiting for news, when the app is closed. */
    fun letGo() { held?.disconnect() }

    private fun <T> call(method: String, path: String, body: ByteArray, holdSeconds: Int, headers: Map<String, String> = emptyMap(), read: (HttpURLConnection) -> T): T {
        repeat(2) { attempt ->
            val c = URL(url() + path).openConnection() as HttpURLConnection
            try {
                if (holdSeconds > 0) held = c
                val now = System.currentTimeMillis() + clockOffset
                val nonce = Core.newID()
                val hash = Core.shA256(body)
                c.requestMethod = method
                c.connectTimeout = 15_000
                c.readTimeout = 30_000 + holdSeconds * 1000
                c.instanceFollowRedirects = false
                c.useCaches = false
                c.setRequestProperty("X-Device", device)
                c.setRequestProperty("X-Time", now.toString())
                c.setRequestProperty("X-Nonce", nonce)
                c.setRequestProperty("X-Body", hash)
                c.setRequestProperty("X-Signature", Core.signRequest(identity, method, path, now, nonce, hash))
                headers.forEach(c::setRequestProperty)
                if (method == "POST") {
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(body.size)
                    c.outputStream.use { it.write(body) }
                }
                if (c.responseCode in 200..299) return read(c)
                val text = c.errorStream?.use { s -> ByteArrayOutputStream().also { s.copyTo(it) }.toString() } ?: ""
                val json = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
                val code = json.optString("error")
                if (code == "clock" && attempt == 0) {
                    // The phone's clock is wrong: use the server's time for signing.
                    clockOffset = json.getLong("now") - System.currentTimeMillis()
                } else {
                    throw Refused(c.responseCode, code, json)
                }
            } finally {
                if (holdSeconds > 0) held = null
                c.disconnect()
            }
        }
        throw IOException("no answer")
    }
}
