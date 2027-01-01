package app.messageapp

import java.util.Locale
import java.time.format.DateTimeFormatter
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val updating by app.updates.state.collectAsState()
    // The button is at the bottom but the card is at the top, so show what was found.
    LaunchedEffect(updating.justFound) {
        if (updating.justFound) try { scroll.animateScrollTo(0) } finally { app.updates.shown() }
    }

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

    if (page != null) {
        BackHandler { page = null }
        if (page == "mine" || page == "theirs") NewPhonePage(app.main, page == "mine") { page = null }
        else if (page == "test") test?.let { NewPhonePage(it, false) { page = null } }
        else if (page == "notes") NotesPage("Change notes", { page = null }) { ChangeNotesList() }
        else NotesPage(DataNotes.TITLE, { page = null }) { DataNotesList() }
        return
    }
    Scaffold(topBar = { TopBar("Settings", null, onBack = onBack) }) { pad ->
        Column(
            Modifier.padding(pad).fillMaxSize().verticalScroll(scroll).padding(edge),
            Arrangement.spacedBy(8.dp),
        ) {
            UpdateCard(app.updates)
            GroupLabel("Your chat")
            PlainCard {
                if (phase == Phase.Ready) {
                    Text("You are ${app.main.myName}, and you write with ${app.main.otherName}.")
                    Text(linkText(link, app.main.waiting()), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    val leaving by app.main.leaving.collectAsState()
                    LostPhone(app, app.main) { page = "theirs" }
                    TextButton({ page = "mine" }, contentPadding = PaddingValues(0.dp)) { Text(if (leaving) "Moving to a new phone" else "Move to a new phone") }
                } else Text("Not set up yet.")
            }
            GroupLabel("Privacy")
            RowsCard {
                var on by remember { mutableStateOf(app.appLock) }
                SwitchRow(
                    "Lock this app",
                    if (on) "Asks for your fingerprint or PIN when you open the app after more than a minute away." else "Off: the app opens straight away. The phone’s own lock still protects it.",
                    on, true,
                ) { app.appLock = it; on = it }
            }
            val allowed = notificationsAllowed()
            Row(verticalAlignment = Alignment.CenterVertically) {
                GroupLabel("Notifications")
                Spacer(Modifier.weight(1f))
                if (allowed) Text(
                    "Sounds", Modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button) { openNotificationSettings(context) }.padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 2.dp),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            RowsCard {
                if (!allowed) {
                    Column(Modifier.padding(horizontal = edge, vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
                        Text("Notifications are turned off on this phone, so new messages won’t show.", color = MaterialTheme.colorScheme.error)
                        OutlinedButton({ openNotificationSettings(context) }) { Text("Turn on notifications") }
                    }
                    RowDivider()
                }
                var show by remember { mutableStateOf(app.textWhenLocked) }
                SwitchRow(
                    "Show messages on the locked screen",
                    if (show) "Anyone who can see the phone can read new messages." else "Off: a locked phone only says “New message”.",
                    show, true,
                ) { app.textWhenLocked = it; show = it }
            }
            GroupLabel("Try the app")
            RowsCard {
                SwitchRow("Test partner", "A chat of its own on this phone only. It never reaches anyone else.", test != null, !busy) { on ->
                    if (on) work { app.startTest() } else confirm = true
                }
                test?.let { space ->
                    val out by space.shutOut.collectAsState()
                    var off by remember(space) { mutableStateOf(space.piOff) }
                    RowDivider()
                    SwitchRow("Pretend the Pi is off", "What you write waits on the phone until you switch this off.", off, !busy) { on ->
                        work { space.piOff = on; off = space.piOff }
                    }
                    RowDivider()
                    Column(Modifier.padding(horizontal = edge, vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
                        Text("To try a notification: tap the button, then leave the app or lock the phone.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        OutlinedButton({
                            PartnerWorker.later(context, 15)
                            note = "The test partner writes in about 15 seconds."
                        }, enabled = !off && !out) { Text("Write to me in 15 seconds") }
                    }
                    RowDivider()
                    Column(Modifier.padding(horizontal = edge, vertical = 8.dp), Arrangement.spacedBy(4.dp)) {
                        LostPhone(app, space) { page = "test" }
                        Text("To start again, switch the test partner off and on.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            note?.let { Text(it, Modifier.padding(horizontal = 4.dp)) }
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                TextButton({ page = "notes" }, Modifier.semantics { onClick("Show change notes", null) }) {
                    Text("Version ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                UpdateCheck(app.updates)
                TextButton({ page = "data" }) { Text(DataNotes.TITLE) }
            }
        }
    }
    if (confirm) AlertDialog(
        { confirm = false },
        title = { Text("Remove the test chat?") },
        text = { Text("Everything in the test chat is deleted from this phone. Your real chat isn't touched.") },
        confirmButton = { TextButton({ confirm = false; work { app.removeTest() } }) { Text("Remove", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ confirm = false }) { Text("Keep it") } },
    )
}

@Composable
private fun NotesPage(title: String, back: () -> Unit, content: @Composable () -> Unit) = Scaffold(topBar = { TopBar(title, null, onBack = back) }) { pad ->
    Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(edge), Arrangement.spacedBy(8.dp)) { content() }
}

@Composable
private fun ChangeNotesList() {
    Text(underlined(NotePart.read("{Underlined} text is about what the app saves or sends, or where.")), Modifier.padding(horizontal = 4.dp))
    for (r in ChangeNotes.all) PlainCard {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text("Version ${r.version}", style = MaterialTheme.typography.titleMedium)
            Text(r.date.format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        r.notes.forEach { Bullet(underlined(it)) }
    }
}

@Composable
private fun DataNotesList() {
    val now = BuildConfig.VERSION_NAME
    if (DataNotes.all.any { p -> p.notes.any { it.version == now } })
        Text(underlined(NotePart.read("{Underlined} text is new or changed in version $now.")), Modifier.padding(horizontal = 4.dp))
    for (place in DataNotes.all) PlainCard {
        Text(place.title, style = MaterialTheme.typography.titleMedium)
        for (n in place.notes) {
            if (n.version == now) Bullet(underlined(n.parts), if (n.isNew) "New in $now" else "Changed in $now")
            else Bullet(n.plain)
        }
    }
}

@Composable
fun Bullet(text: String) = Bullet(AnnotatedString(text))

@Composable
private fun Bullet(text: AnnotatedString, label: String? = null) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    Text("•")
    Column {
        if (label != null) Text(label, style = MaterialTheme.typography.titleSmall)
        Text(text)
    }
}

private fun underlined(parts: List<NotePart>) = buildAnnotatedString {
    parts.forEach { if (it.marked) withStyle(SpanStyle(textDecoration = TextDecoration.Underline)) { append(it.text) } else append(it.text) }
}

@Composable
private fun SwitchRow(title: String, text: String, on: Boolean, enabled: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, enabled, Role.Switch, onValueChange = change).heightIn(min = 58.dp).padding(horizontal = edge, vertical = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, fontWeight = FontWeight.ExtraBold)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
    Switch(on, null, enabled = enabled)
}

fun linkText(link: Link, waiting: Int): String = when (link) {
    Link.Up -> "Connected"
    Link.Unknown -> "Connecting…"
    Link.Removed -> "This phone has been removed from the chat"
    Link.Down -> if (waiting == 0) "The Pi can’t be reached" else "The Pi can’t be reached. $waiting waiting"
}
