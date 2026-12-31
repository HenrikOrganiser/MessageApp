package app.messageapp

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager

/**
 * Notifications. While the phone is locked they only say "New message", unless
 * the person has chosen to see the messages there too.
 */
class Notifier(private val app: App) {
    private val manager = app.getSystemService(NotificationManager::class.java)
    private var shown = emptyMap<String, String>()

    fun createChannel() {
        // Version 0.1 had a channel that always hid the text on the locked screen, which can't be changed afterwards.
        manager.deleteNotificationChannel("messages")
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH))
    }

    /** Makes the notifications match what is unread. */
    @Synchronized
    fun refresh() {
        val showLocked = app.textWhenLocked
        val hide = !showLocked && app.getSystemService(KeyguardManager::class.java).isDeviceLocked
        val now = mutableMapOf<String, String>()
        for (space in app.spaces()) {
            val unread = runCatching { space.unread() }.getOrDefault(emptyList())
            val reactions = runCatching { space.unreadReactions() }.getOrDefault(emptyList())
            if ((unread.isEmpty() && reactions.isEmpty()) || space.open) {
                manager.cancel(space.name, 1)
                continue
            }
            val last = unread.lastOrNull()
            val reaction = reactions.lastOrNull()
            val about = last?.id ?: reaction!!.let { it.message + it.emoji }
            val key = "$about ${last?.hidden != null} ${unread.size} $hide $showLocked"
            now[space.name] = key
            if (shown[space.name] == key) continue
            val isNew = shown[space.name]?.startsWith(about) != true
            val general = builder(space.name, if (last != null) "New message" else "New reaction", if (unread.size > 1) "${unread.size} unread" else null)
            post(space.name, if (hide) general.setSilentIf(!isNew) else {
                val text = if (last != null) words(last) else "${reaction!!.emoji} to: ${space.message(reaction.message)?.let(::words) ?: "your message"}"
                val shows = builder(space.name, space.otherName, if (unread.size > 1) "$text  (${unread.size} unread)" else text)
                    .setStyle(Notification.BigTextStyle())
                    .setPublicVersion(general.build())
                    .setVisibility(if (showLocked) Notification.VISIBILITY_PUBLIC else Notification.VISIBILITY_PRIVATE)
                    .setSilentIf(!isNew)
                if (last != null) QuickAnswer.buttons(app, space, last).forEach { shows.addAction(it) }
                shows
            })
        }
        shown = now
        if (now.isNotEmpty()) manager.cancel(MAYBE, 1)
    }

    /** Shows what was replied. Android wouldn't let go of the notification if it were taken away at once. */
    @Synchronized
    fun replied(space: Space, reply: String) {
        post(space.name, builder(space.name, space.otherName, "You: $reply").setOnlyAlertOnce(true))
        shown = shown - space.name
    }

    private fun words(m: Message) = when (m.type) {
        "photo" -> "Photo"
        "voice" -> "Voice message"
        "file" -> "File: ${m.doc?.name}"
        else -> Hidden.dots(m.text)
    }

    /** A signal came, but the Pi couldn't be reached. */
    fun maybe() = post(MAYBE, builder("main", "You may have a new message", "The Pi can't be reached right now."))

    fun clearMaybe() = manager.cancel(MAYBE, 1)

    private fun Notification.Builder.setSilentIf(silent: Boolean) = apply { setOnlyAlertOnce(silent) }

    private fun builder(space: String, title: String, text: String?) = Notification.Builder(app, CHANNEL)
        .setSmallIcon(R.drawable.ic_message)
        .setColor(0xFF1F5C57.toInt())
        .setContentTitle(title)
        .setContentText(text)
        .setAutoCancel(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setCategory(Notification.CATEGORY_MESSAGE)
        .setContentIntent(
            PendingIntent.getActivity(
                app, space.hashCode(),
                Intent(app, MainActivity::class.java).putExtra("space", space).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        )

    private fun post(tag: String, n: Notification.Builder) {
        if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
            manager.notify(tag, 1, n.build())
        }
    }

    private companion object {
        const val CHANNEL = "new_messages"
        const val MAYBE = "maybe"
    }
}
