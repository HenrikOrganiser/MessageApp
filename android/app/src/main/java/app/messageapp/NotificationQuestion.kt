package app.messageapp

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect

fun openNotificationSettings(context: Context) =
    context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))

/** Looked at again each time the app is opened, since it may have been changed in the phone's settings. */
@Composable
fun notificationsAllowed(): Boolean {
    val context = LocalContext.current
    fun now() = context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    var allowed by remember { mutableStateOf(now()) }
    LifecycleResumeEffect(Unit) {
        allowed = now()
        onPauseOrDispose {}
    }
    return allowed
}

/** Android shows its own question at most twice, so the app asks first. Not asked again until notifications have been on. */
@Composable
fun NotificationQuestion(app: App) {
    val activity = LocalActivity.current ?: return
    val allowed = notificationsAllowed()
    var answered by remember(allowed) {
        if (allowed) app.notificationsAnswered = false
        mutableStateOf(app.notificationsAnswered)
    }
    var refusedBefore by rememberSaveable { mutableStateOf(false) }
    fun refused() = activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        // After two refusals Android answers by itself and shows nothing.
        if (!ok && !refusedBefore && !refused()) openNotificationSettings(activity)
    }
    if (allowed || answered) return
    fun answer() {
        app.notificationsAnswered = true
        answered = true
    }
    AlertDialog(
        ::answer,
        properties = DialogProperties(dismissOnClickOutside = false), // a tap beside it by mistake is not a no
        title = { Text("Turn on notifications?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("This phone doesn’t allow notifications from the app, so you won’t see when a new message arrives.")
                Text("You can also turn them on later, under Settings > Notifications.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            Button({
                answer()
                if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    refusedBefore = refused()
                    ask.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else openNotificationSettings(activity)
            }) { Text("Turn on") }
        },
        dismissButton = { TextButton(::answer) { Text("Not now") } },
    )
}
