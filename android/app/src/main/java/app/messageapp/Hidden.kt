package app.messageapp

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.IOException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.MGF1ParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A part of a text, up to but not including [end]. */
data class Span(val start: Int, val end: Int)

/** Hidden text in a message. Where it stood, the message only has a [MARK]. */
object Hidden {
    const val MARK = '\u2063'

    /** Always as many, so that they don't tell how long the text is. */
    const val DOTS = "••••••"

    fun clean(text: String) = text.filter { it != MARK }

    /** The message with a mark for each hidden part, and the parts. */
    fun split(text: String, spans: List<Span>): Pair<String, List<String>> {
        val out = StringBuilder()
        var at = 0
        for (s in spans) {
            out.append(text, at, s.start).append(MARK)
            at = s.end
        }
        return out.append(text, at, text.length).toString() to spans.map { text.substring(it.start, it.end) }
    }

    /** What may be shown anywhere. */
    fun dots(text: String) = text.replace(MARK.toString(), DOTS)

    /** The text on the screen, with the hidden parts if they have been opened, and where they stand. */
    fun shown(text: String, parts: List<String>?): Pair<String, List<Span>> {
        val out = StringBuilder()
        val spans = mutableListOf<Span>()
        for (c in text) {
            if (c != MARK) { out.append(c); continue }
            val start = out.length
            out.append(if (parts == null) DOTS else parts.getOrElse(spans.size) { "" })
            spans += Span(start, out.length)
        }
        return out.toString() to spans
    }

    /** Hides what is chosen, or everything if nothing is. What was hidden already is shown again. */
    fun toggle(text: String, from: Int, to: Int, spans: List<Span>): List<Span> {
        var start = minOf(from, to)
        var end = maxOf(from, to)
        if (start == end) {
            val inside = spans.firstOrNull { start in it.start..it.end }
            if (inside != null) return spans - inside
            start = 0
            end = text.length
        }
        while (start < end && text[start].isWhitespace()) start++
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start == end) return spans
        val around = spans.firstOrNull { it.start <= start && it.end >= end }
        if (around != null) return (spans - around + Span(around.start, start) + Span(end, around.end)).filter { it.start < it.end }.sortedBy { it.start }
        val touched = spans.filter { it.start <= end && it.end >= start }
        return (spans - touched.toSet() + Span(minOf(start, touched.minOfOrNull { it.start } ?: start), maxOf(end, touched.maxOfOrNull { it.end } ?: end))).sortedBy { it.start }
    }

    /** Moves the hidden parts along when the text is edited. If in doubt, more is hidden, not less. */
    fun edited(old: String, new: String, cursor: Int, spans: List<Span>): List<Span> {
        val grown = new.length - old.length
        val same = minOf(old.commonPrefixWith(new).length, maxOf(0, cursor - maxOf(0, grown)))
        var tail = 0
        while (tail < minOf(old.length, new.length) - same && old[old.length - 1 - tail] == new[new.length - 1 - tail]) tail++
        val oldEnd = old.length - tail
        val newEnd = new.length - tail
        return spans.map { s ->
            when {
                s.end <= same -> s
                s.start >= oldEnd -> Span(s.start + grown, s.end + grown)
                else -> Span(minOf(s.start, same), if (s.end >= oldEnd) s.end + grown else newEnd)
            }
        }.filter { it.start < it.end }
    }
}

/**
 * Locks the key for hidden text. It can be locked at any time, but the phone's
 * secure hardware only unlocks it after a fingerprint, or the phone's PIN,
 * pattern or password, and only once each time.
 */
class HiddenLock(private val context: Context, space: String) {
    private val alias = "hidden-$space"
    private val padding = OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    private fun keys() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    /** Without a screen lock there is nothing to ask for. */
    val possible get() = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

    /** False if there is no key, or if it was lost because the screen lock was taken away. */
    fun works() = try { cipher(); true } catch (_: Exception) { false }

    private fun cipher(): Cipher {
        val key = keys().getKey(alias, null) as PrivateKey? ?: throw KeyPermanentlyInvalidatedException()
        return Cipher.getInstance("RSA/ECB/OAEPPadding").apply { init(Cipher.DECRYPT_MODE, key, padding) }
    }

    fun lock(secret: String): String {
        val made = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
            initialize(
                KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                    .setUserAuthenticationRequired(true)
                    .setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG or KeyProperties.AUTH_DEVICE_CREDENTIAL)
                    .build()
            )
            generateKeyPair().public
        }
        // The public half as an ordinary key, since locking needs no permission.
        val public = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(made.encoded))
        val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding").apply { init(Cipher.ENCRYPT_MODE, public, padding) }
        return Base64.encodeToString(cipher.doFinal(secret.toByteArray()), Base64.NO_WRAP)
    }

    /** Asks for the fingerprint or PIN. Null if the person changed their mind. */
    suspend fun unlock(activity: Activity, locked: String, title: String = "Open hidden text"): String? {
        val cipher = try { cipher() } catch (_: KeyPermanentlyInvalidatedException) {
            throw IOException("This text can’t be opened on this phone any more, because its screen lock was removed.")
        }
        return suspendCancellableCoroutine { done ->
            val signal = CancellationSignal()
            done.invokeOnCancellation { signal.cancel() }
            BiometricPrompt.Builder(activity).setTitle(title).setAllowedAuthenticators(BIOMETRIC_STRONG or DEVICE_CREDENTIAL).build()
                .authenticate(BiometricPrompt.CryptoObject(cipher), signal, activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (!done.isActive) return
                        try {
                            done.resume(String(result.cryptoObject!!.cipher!!.doFinal(Base64.decode(locked, Base64.NO_WRAP))))
                        } catch (_: Exception) {
                            done.resumeWithException(IOException("The hidden text couldn’t be opened."))
                        }
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        if (done.isActive) done.resume(null)
                    }
                })
        }
    }

    fun forget() { runCatching { keys().deleteEntry(alias) } }
}
