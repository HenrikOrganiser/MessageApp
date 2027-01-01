package app.messageapp

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The Like and Reply buttons on a notification. */
class QuickAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = App.of(context)
        val space = app.spaces().firstOrNull { it.name == intent.getStringExtra("space") } ?: return
        if (space.shutOut.value || space.leaving.value) return
        val about = intent.getStringExtra("about") ?: return
        val words = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(WORDS)?.toString()?.trim()?.take(20_000)
        val done = goAsync()
        app.scope.launch(Dispatchers.IO) {
            try {
                if (intent.action == LIKE) space.like(about) else if (!words.isNullOrEmpty()) space.sendText(words) else return@launch
                // Answering means having read what the notification showed, but not what came after it.
                val upTo = space.message(about)?.at ?: 0
                space.read(space.unread().filter { it.at <= upTo }.map { it.id })
            } catch (e: Exception) {
                Log.w("answer", "failed: ${e.javaClass.simpleName}")
            } finally {
                if (!words.isNullOrEmpty()) {
                    app.notifier.replied(space, words)
                    delay(1500)
                }
                app.notifier.refresh()
                done.finish()
            }
        }
    }

    companion object {
        private const val WORDS = "words"
        private const val LIKE = "like"
        private const val REPLY = "reply"

        /** On a locked phone, Android asks for the fingerprint or PIN first. */
        fun buttons(app: App, space: Space, about: Message): List<Notification.Action> = listOf(
            Notification.Action.Builder(Icon.createWithResource(app, R.drawable.ic_message), "👍 Like", intent(app, LIKE, space, about))
                .setAuthenticationRequired(true).build(),
            Notification.Action.Builder(Icon.createWithResource(app, R.drawable.ic_send), "Reply", intent(app, REPLY, space, about))
                .addRemoteInput(RemoteInput.Builder(WORDS).setLabel("Reply to ${space.otherName}").build())
                .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                .setAllowGeneratedReplies(false)
                .setAuthenticationRequired(true).build(),
        )

        private fun intent(app: App, action: String, space: Space, about: Message) = PendingIntent.getBroadcast(
            app, space.hashCode(), Intent(app, QuickAnswer::class.java).setAction(action).putExtra("space", space.name).putExtra("about", about.id),
            // Android puts the reply into the intent, so that one can't be immutable.
            PendingIntent.FLAG_UPDATE_CURRENT or if (action == REPLY) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
