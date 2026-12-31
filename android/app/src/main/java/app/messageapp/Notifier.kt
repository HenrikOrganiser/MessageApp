package app.messageapp

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager

/** Notifications. While the phone is locked they only say "New message". */
class Notifier(private val app: App) {
    private val manager = app.getSystemService(NotificationManager::class.java)
    private var shown = emptyMap<String, String>()

    fun createChannel() = manager.createNotificationChannel(
        NotificationChannel(CHANNEL, "Messages", NotificationManager.IMPORTANCE_HIGH).apply {
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
    )

    /** Makes the notifications match what is unread. */
    @Synchronized
    fun refresh() {
        val locked = app.getSystemService(KeyguardManager::class.java).isDeviceLocked
        val now = mutableMapOf<String, String>()
        for (space in app.spaces()) {
            val unread = runCatching { space.unread() }.getOrDefault(emptyList())
            if (unread.isEmpty() || space.open) {
                manager.cancel(space.name, 1)
                continue
            }
            val last = unread.last()
            val key = "${last.id} ${unread.size} $locked"
            now[space.name] = key
            if (shown[space.name] == key) continue
            val isNew = shown[space.name]?.startsWith(last.id) != true
            val general = builder(space.name, "New message", if (unread.size > 1) "${unread.size} unread" else null)
            post(space.name, if (locked) general.setSilentIf(!isNew) else {
                val text = if (last.type == "photo") "Photo" else last.text
                builder(space.name, space.otherName, if (unread.size > 1) "$text  (${unread.size} unread)" else text)
                    .setStyle(Notification.BigTextStyle())
                    .setPublicVersion(general.build())
                    .setSilentIf(!isNew)
            })
        }
        shown = now
        if (now.isNotEmpty()) manager.cancel(MAYBE, 1)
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
        const val CHANNEL = "messages"
        const val MAYBE = "maybe"
    }
}
