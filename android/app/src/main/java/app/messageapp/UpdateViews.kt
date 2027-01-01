package app.messageapp

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** At the top of the settings when there is a new version, with what is new. */
@Composable
fun UpdateCard(updates: Updates) {
    val update = updates.available.collectAsState().value ?: return
    val state by updates.state.collectAsState()
    PlainCard {
        Text("Version ${update.name} is ready", style = MaterialTheme.typography.titleMedium)
        update.notes.lines().map { it.removePrefix("•").trim() }.filter { it.isNotEmpty() }.forEach { Bullet(it) }
        Progress(updates, state)
        Button(updates::install, Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 48.dp), state.stage != Stage.Downloading) { Text("Update") }
        Text("Android asks you to confirm. The app closes while it updates, so open it again afterwards. Everything in it is kept.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
    PermissionDialog(updates, state)
}

/** Above the chat, until the person updates or chooses Later. */
@Composable
fun UpdateNotice(updates: Updates) {
    val update = updates.available.collectAsState().value ?: return
    val later by updates.later.collectAsState()
    if (later == update.code) return
    val state by updates.state.collectAsState()
    PlainCard(Modifier.padding(start = edge, end = edge, top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Version ${update.name} is ready", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            if (state.stage == Stage.Idle) TextButton(updates::hide) { Text("Later") }
            Button(updates::install, enabled = state.stage != Stage.Downloading) { Text("Update") }
        }
        Progress(updates, state)
    }
    PermissionDialog(updates, state)
}

@Composable
private fun Progress(updates: Updates, state: UpdateState) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    when (state.stage) {
        Stage.Downloading -> Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp)) {
            Text("Downloading…", color = quiet, style = MaterialTheme.typography.bodySmall)
            LinearProgressIndicator({ state.part }, Modifier.fillMaxWidth(), trackColor = MaterialTheme.colorScheme.primaryContainer)
        }
        Stage.Installing -> Text("Opening Android’s installation. Tap Update there.", color = quiet, style = MaterialTheme.typography.bodySmall)
        else -> {
            val context = LocalContext.current
            state.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (state.offerBrowser) TextButton({
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(updates.address())))
                } catch (_: ActivityNotFoundException) {
                    updates.stopped("There is no browser on this phone.", offerBrowser = false)
                }
            }) { Text("Download in the browser") }
        }
    }
}

/** At the bottom of the settings, under the version. */
@Composable
fun UpdateCheck(updates: Updates) {
    if (updates.available.collectAsState().value != null) return
    val state by updates.state.collectAsState()
    state.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    state.latestAt?.let {
        Text("You have the latest version. Checked at ${time(it)}.", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
    val checking = state.stage == Stage.Checking
    TextButton(updates::checkByHand, enabled = !checking) { Text(if (checking) "Checking for updates…" else "Check for updates") }
}

/** Android wants this once for every app that installs something. */
@Composable
private fun PermissionDialog(updates: Updates, state: UpdateState) {
    if (!state.asksPermission) return
    val context = LocalContext.current
    AlertDialog(
        updates::closePermission,
        title = { Text("Allow updates once") },
        text = { Text("Android needs your permission before the app can update itself. On the next page, turn on the switch for this app. Then come back and tap Update again.") },
        confirmButton = {
            TextButton({
                updates.closePermission()
                try {
                    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
                } catch (_: ActivityNotFoundException) {
                    updates.stopped("This phone has no page for it. Allow this app to install unknown apps in the phone’s settings.", offerBrowser = true)
                }
            }) { Text("Open settings") }
        },
        dismissButton = { TextButton(updates::closePermission) { Text("Cancel") } },
    )
}
