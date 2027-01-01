package app.messageapp

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import java.io.File

class App : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e ->
        // For example work that was under way when the test chat was removed.
        Log.w("app", "background work stopped: ${e.javaClass.simpleName}")
    })
    val notifier by lazy { Notifier(this) }
    val updates by lazy { Updates(this) }

    val player by lazy { Player(this) }

    /** The chat for the two of you. */
    val main by lazy { Space(this, "main") }

    /** The chat with the test partner, or null while it is switched off. */
    val test = MutableStateFlow<Space?>(null)

    private val prefs by lazy { getSharedPreferences("app", MODE_PRIVATE) }

    /** Show the name and text of new messages on the locked screen too. */
    var textWhenLocked: Boolean
        get() = prefs.getBoolean("textWhenLocked", false)
        set(value) {
            prefs.edit().putBoolean("textWhenLocked", value).apply()
            scope.launch { notifier.refresh() }
        }

    /** Ask for a fingerprint or PIN when the app is opened. */
    var appLock: Boolean
        get() = prefs.getBoolean("appLock", false)
        set(value) = prefs.edit().putBoolean("appLock", value).apply()

    /** The person has answered the app's own question about notifications. */
    var notificationsAnswered: Boolean
        get() = prefs.getBoolean("notificationsAnswered", false)
        set(value) = prefs.edit().putBoolean("notificationsAnswered", value).apply()

    override fun onCreate() {
        super.onCreate()
        System.loadLibrary("sqlcipher")
        notifier.createChannel()
        if (prefs.getBoolean("test", false)) test.value = Space(this, "test")
        SyncWorker.schedule(this)
        scope.launch { Camera.tidy(this@App); Recorder.tidy(this@App); Files.tidy(this@App) }
        Push.start(this)
        @OptIn(ExperimentalCoroutinesApi::class)
        scope.launch(Dispatchers.IO) {
            combine<Any?, Unit>(main.phase, main.shutOut, test.flatMapLatest { it?.phase ?: flowOf(null) }, test.flatMapLatest { it?.shutOut ?: flowOf(false) }) { }.collect {
                runCatching { Share.publish(this@App) }.onFailure { Log.w("share", "not offered: ${it.javaClass.simpleName}") }
            }
        }
        // What a notification may show depends on whether the phone is locked.
        registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                scope.launch { notifier.refresh() }
            }
        }, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }, RECEIVER_NOT_EXPORTED)
    }

    /** Shared from another app, until it is clear which chat it is for. */
    val incoming = MutableStateFlow<Shared?>(null)

    fun spaces(): List<Space> = listOfNotNull(main, test.value)

    @Synchronized
    fun startTest() {
        if (test.value != null) return
        val space = Space(this, "test")
        space.setUpTest()
        prefs.edit().putBoolean("test", true).apply()
        test.value = space
        space.startLive() // it is always started from an open screen
    }

    /** Switches the test chat off and deletes everything in it. */
    @Synchronized
    fun removeTest() {
        val space = test.value ?: return
        prefs.edit().putBoolean("test", false).apply()
        test.value = null
        space.destroy()
    }

    fun folder(name: String) = File(filesDir, "chats/$name").apply { mkdirs() }

    companion object {
        fun of(context: Context) = context.applicationContext as App
    }
}
