package app.messageapp

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.messageapp.go.core.Core
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SetupScreen(app: App, space: Space, tabs: @Composable () -> Unit, onSettings: () -> Unit) {
    val phase by space.phase.collectAsState()
    val test by app.test.collectAsState()
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }

    fun work(job: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { job() }
            } catch (e: Exception) {
                error = when (e) {
                    is java.net.UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException -> "The Pi can't be reached. Check that it is on and that this phone is online."
                    else -> e.message ?: "That didn't work."
                }
            } finally {
                busy = false
            }
        }
    }

    if (scanning) {
        ScanScreen({ scanning = false }) { code ->
            scanning = false
            work { if (phase == Phase.Invite) space.addOther(code) else space.begin(code, name) }
        }
        return
    }

    Scaffold(topBar = { Column { TopBar("Set up", null, onSettings = onSettings, below = tabs); UpdateNotice(app.updates) } }) { pad ->
        Column(
            Modifier.padding(pad).consumeWindowInsets(pad).fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(edge),
            Arrangement.spacedBy(12.dp),
        ) {
            when (phase) {
                Phase.New -> Welcome(name, { name = it }, busy, test == null, { scanning = true }) {
                    work { app.startTest() }
                }
                Phase.Recovery -> Recovery { key -> work { space.confirmRecovery(key) } }
                Phase.Invite -> {
                    var code by remember { mutableStateOf<String?>(null) }
                    LaunchedEffect(Unit) { work { code = space.invite() } }
                    Title("Connect the other phone")
                    Text("1. On the other phone, tap “Scan the setup code” and scan this:", style = MaterialTheme.typography.bodyMedium)
                    code?.let { QrImage(it) }
                    Text("2. The other phone then shows a code of its own. Scan it with this phone.", style = MaterialTheme.typography.bodyMedium)
                    Button({ scanning = true }, Modifier.fillMaxWidth(), enabled = code != null && !busy) { Text("Scan the other phone’s code") }
                    TextButton({ work { code = space.invite() } }) { Text("Make a new code") }
                }
                Phase.ShowCard -> {
                    Title("One last step")
                    Text("Let the first phone scan this code. When it says the chat is ready, tap Done here.", style = MaterialTheme.typography.bodyMedium)
                    QrImage(remember { space.cardCode() })
                    Button({ work { space.finish() } }, Modifier.fillMaxWidth()) { Text("Done") }
                }
                Phase.Arriving -> Arriving(space)
                Phase.Ready -> {}
            }
            if (busy) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable
private fun Title(s: String) = Text(s, style = MaterialTheme.typography.titleLarge)

@Composable
private fun ColumnScope.Welcome(name: String, onName: (String) -> Unit, busy: Boolean, offerTest: Boolean, scan: () -> Unit, test: () -> Unit) {
    Title("Messages for just the two of you")
    Text("Everything is locked on your phone before it is sent. Only your two phones, and the recovery key on paper, can open it.", style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        name, { onName(it.take(40)) }, Modifier.fillMaxWidth(), label = { Text("Your name") }, singleLine = true, shape = RoundedCornerShape(18.dp), colors = fieldColours(),
        supportingText = { Text("Only shown on the other phone. Leave it empty if the code is from a phone that is already in the chat.") },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
    )
    Button(scan, Modifier.fillMaxWidth(), enabled = !busy) { Text("Scan the setup code") }
    if (offerTest) PlainCard {
        Text("Just want to try it?", style = MaterialTheme.typography.titleMedium)
        Text("Chat with a test partner that lives inside this phone. Nobody else sees it, and you can remove it whenever you like.", style = MaterialTheme.typography.bodyMedium)
        OutlinedButton(test, enabled = !busy) { Text("Try it with a test partner") }
    }
}

@Composable
private fun ColumnScope.Recovery(done: (String) -> Unit) {
    // Kept in memory only. If the app is closed here, a new key is made.
    val key = remember { Core.newRecoveryKey() }
    var typed by remember { mutableStateOf("") }
    val activity = LocalActivity.current
    DisposableEffect(Unit) { // no screenshots of the key
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }
    Title("Your recovery key")
    Text("Write this down on two pieces of paper and keep them in different places. With it, you can open the backup even without the phones and this app.", style = MaterialTheme.typography.bodyMedium)
    PlainCard {
        Text(
            key.chunked(4).chunked(4).joinToString("\n") { it.joinToString("  ") },
            fontFamily = FontFamily.Monospace, fontSize = 19.sp, lineHeight = 30.sp,
        )
    }
    Text("It is shown only once and is not kept on this phone. Anyone who has it and a copy of the backup can read everything.", style = MaterialTheme.typography.bodyMedium)
    OutlinedTextField(
        typed, { typed = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("The last 6 characters, from your paper") }, shape = RoundedCornerShape(18.dp), colors = fieldColours(),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
    )
    Button({ done(key) }, Modifier.fillMaxWidth(), enabled = typed.filterNot(Char::isWhitespace).equals(key.takeLast(6), ignoreCase = true)) {
        Text("I have two paper copies")
    }
}

/** This phone takes over from an old one, and the history is on its way. */
@Composable
private fun ColumnScope.Arriving(space: Space) {
    val part by space.arrived.collectAsState()
    val link by space.link.collectAsState()
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    Title("Fetching your chat")
    PlainCard {
        Text(
            when {
                link == Link.Removed -> "This phone isn’t let in any more. Ask for a new code, or remove the app and install it again."
                link == Link.Down -> "The Pi can’t be reached. This goes on by itself when it can."
                part == null -> "Waiting for the other phone to pass on the history. Keep its page open."
                else -> "${(part!! * 100).toInt()}%"
            },
        )
        part?.let { LinearProgressIndicator({ it }, Modifier.fillMaxWidth()) } ?: LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Photos and files are fetched when you look at them.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun ColumnScope.QrImage(text: String) {
    val picture = remember(text) { Qr.draw(text) }
    Image(picture, "Setup code", Modifier.size(300.dp).align(Alignment.CenterHorizontally), filterQuality = FilterQuality.None)
}
