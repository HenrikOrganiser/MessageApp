package app.messageapp

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val speech = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()

/** Asks music and other sound to be quiet for a while. */
private class Quiet(context: Context, lost: () -> Unit) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(speech)
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) lost() }.build()

    fun begin() = manager.requestAudioFocus(request)
    fun end() = manager.abandonAudioFocusRequest(request)
}

/** What the recording bar shows. [since] is when it started, by the phone's running clock. */
class Recording(val running: Boolean, val since: Long, val ms: Long)

/**
 * Records one voice message to the app's private storage. The file is deleted
 * when the message has been encrypted or thrown away. Used from the main thread.
 */
class Recorder(private val app: App) {
    val state = MutableStateFlow<Recording?>(null)
    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private val quiet = Quiet(app) { finish() }

    /** Returns false if the microphone can't be used right now. */
    fun start(): Boolean {
        if (state.value != null) return true
        app.player.pause()
        val f = File(folder(app), "${System.currentTimeMillis()}.m4a")
        val r = MediaRecorder(app)
        try {
            r.setAudioSource(MediaRecorder.AudioSource.MIC)
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(44_100)
            r.setAudioEncodingBitRate(64_000)
            r.setMaxDuration(LONGEST)
            r.setOnInfoListener { _, what, _ -> if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) finish() }
            r.setOutputFile(f)
            r.prepare()
            r.start()
        } catch (e: Exception) {
            Log.w("sound", "can't record: ${e.javaClass.simpleName}")
            r.release()
            f.delete()
            return false
        }
        quiet.begin()
        recorder = r
        file = f
        state.value = Recording(true, SystemClock.elapsedRealtime(), 0)
        return true
    }

    /** Stops recording but keeps what was said, to be sent or thrown away. */
    fun finish() {
        val now = state.value ?: return
        if (!now.running) return
        val ms = SystemClock.elapsedRealtime() - now.since
        val stopped = runCatching { recorder?.stop() }.isSuccess // fails if nothing was recorded yet
        recorder?.release()
        recorder = null
        quiet.end()
        if (stopped || ms >= LONGEST) state.value = Recording(false, now.since, ms) else discard()
    }

    fun discard() {
        recorder?.let { r -> runCatching { r.stop() }; r.release(); quiet.end() }
        recorder = null
        file?.delete()
        file = null
        state.value = null
    }

    /** Hands over the recording. Whoever takes it deletes the file. Null if it was too short to be meant. */
    fun take(): Pair<File, Long>? {
        finish()
        val ms = state.value?.ms ?: return null
        if (ms < SHORTEST) {
            discard()
            return null
        }
        return (file!! to ms).also { file = null; state.value = null }
    }

    companion object {
        private const val LONGEST = 15 * 60 * 1000
        private const val SHORTEST = 700L
        private fun folder(context: Context) = File(context.cacheDir, "voice").apply { mkdirs() }

        /** Recordings left behind if the app was stopped. There is no way back to them. */
        fun tidy(context: Context) = folder(context).listFiles()?.forEach { it.delete() }
    }
}

/** What is being played. [id] is the message. */
data class Playing(val id: String, val playing: Boolean, val at: Long, val ms: Long)

/** Plays one voice message at a time, straight from memory. */
class Player(private val app: App) {
    val state = MutableStateFlow<Playing?>(null)
    private var player: MediaPlayer? = null
    private var job: Job? = null
    private val quiet = Quiet(app) { pause() }

    /** Starts, pauses or goes on. */
    fun toggle(space: Space, m: Message, failed: (String) -> Unit) {
        val p = player
        if (state.value?.id == m.id && p != null) {
            if (p.isPlaying) pause() else play(p)
            return
        }
        stop()
        state.value = Playing(m.id, false, 0, m.voice!!.ms)
        job = app.scope.launch(Dispatchers.Main) {
            try {
                val bytes = withContext(Dispatchers.IO) { space.voiceBytes(m.voice) }
                if (state.value?.id != m.id) return@launch
                val new = MediaPlayer().also { player = it }
                new.setAudioAttributes(speech)
                new.setDataSource(Bytes(bytes))
                new.setOnCompletionListener { stop() }
                new.setOnErrorListener { _, _, _ -> stop(); failed("This voice message can’t be played."); true }
                new.prepare()
                state.value = Playing(m.id, false, 0, new.duration.toLong())
                play(new)
            } catch (e: java.io.IOException) {
                stop()
                failed(if (e is Refused) "This voice message is no longer on the Pi." else "The voice message can’t be fetched right now.")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                stop()
                failed("This voice message can’t be played.")
            }
        }
    }

    private fun play(p: MediaPlayer) {
        quiet.begin()
        p.start()
        job = app.scope.launch(Dispatchers.Main) {
            while (isActive && player === p) {
                state.value = state.value?.copy(playing = p.isPlaying, at = p.currentPosition.toLong())
                if (!p.isPlaying) break
                delay(100)
            }
        }
    }

    fun seek(to: Long) {
        player?.seekTo(to, MediaPlayer.SEEK_CLOSEST)
        state.value = state.value?.copy(at = to)
    }

    fun pause() {
        val p = player ?: return
        if (p.isPlaying) p.pause()
        quiet.end()
        state.value = state.value?.copy(playing = false)
    }

    fun stop() {
        job?.cancel()
        player?.release()
        player = null
        quiet.end()
        state.value = null
    }

    private class Bytes(private val all: ByteArray) : MediaDataSource() {
        override fun getSize() = all.size.toLong()
        override fun close() {}
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= all.size) return -1
            val n = minOf(size, all.size - position.toInt())
            all.copyInto(buffer, offset, position.toInt(), position.toInt() + n)
            return n
        }
    }
}
