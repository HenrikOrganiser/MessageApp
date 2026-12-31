package app.messageapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(app: App, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val test by app.test.collectAsState()
    val phase by app.main.phase.collectAsState()
    val link by app.main.link.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    fun work(job: suspend () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { job() }
            } catch (e: Exception) {
                note = "That didn't work: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    Scaffold(topBar = { TopBar("Settings", null, onBack = onBack) }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            Arrangement.spacedBy(16.dp),
        ) {
            Section("Your chat") {
                if (phase == Phase.Ready) {
                    Text("You are ${app.main.myName}, and you write with ${app.main.otherName}.")
                    Text(linkText(link, app.main.waiting()), color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else Text("Not set up yet.")
            }
            Section("Test partner") {
                SwitchRow("Test partner", "A chat of its own on this phone only. It never reaches anyone else.", test != null, !busy) { on ->
                    if (on) work { app.startTest() } else confirm = true
                }
                test?.let { space ->
                    var off by remember(space) { mutableStateOf(space.piOff) }
                    SwitchRow("Pretend the Pi is off", "What you write waits on the phone until you switch this off.", off, !busy) { on ->
                        work { space.piOff = on; off = space.piOff }
                    }
                    Text("To try a notification: tap the button, then leave the app or lock the phone.", style = MaterialTheme.typography.bodyMedium)
                    OutlinedButton({
                        PartnerWorker.later(context, 15)
                        note = "The test partner writes in about 15 seconds."
                    }, enabled = !off) { Text("Write to me in 15 seconds") }
                }
            }
            note?.let { Text(it) }
            Text("Version ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (confirm) AlertDialog(
        { confirm = false },
        title = { Text("Remove the test chat?") },
        text = { Text("Everything in the test chat is deleted from this phone. Your real chat isn't touched.") },
        confirmButton = { TextButton({ confirm = false; work { app.removeTest() } }) { Text("Remove") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Keep it") } },
    )
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) = Card(Modifier.fillMaxWidth()) {
    Column(Modifier.padding(16.dp), Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        content()
    }
}

@Composable
private fun SwitchRow(title: String, text: String, on: Boolean, enabled: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, enabled, Role.Switch, onValueChange = change), Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
    Switch(on, null, enabled = enabled)
}

fun linkText(link: Link, waiting: Int): String = when (link) {
    Link.Up -> "Connected"
    Link.Unknown -> "Connecting…"
    Link.Removed -> "This phone has been removed from the chat"
    Link.Down -> if (waiting == 0) "The Pi can’t be reached" else "The Pi can’t be reached. $waiting waiting"
}
