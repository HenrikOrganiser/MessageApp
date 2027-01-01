package app.messageapp

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Lets in a new phone with one code: this person's own ([mine]), or the other
 * person's after theirs was lost. The history comes along.
 */
@Composable
fun NewPhonePage(space: Space, mine: Boolean, back: () -> Unit) {
    BackHandler(onBack = back)
    val activity = LocalActivity.current ?: return
    val scope = rememberCoroutineScope()
    val link by space.link.collectAsState()
    val leaving by space.leaving.collectAsState()
    var key by remember { mutableStateOf<String?>(null) } // for hidden text, only while this page is open
    var started by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf<Help?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val name = space.otherName
    val title = if (mine) "Move to a new phone" else "$name’s new phone"
    val moved = mine && leaving && link == Link.Removed

    val view = LocalView.current
    DisposableEffect(started) {
        view.keepScreenOn = started
        onDispose { view.keepScreenOn = false }
    }
    LaunchedEffect(started) {
        if (!started) return@LaunchedEffect
        try {
            space.helpNewPhone(mine, key) {
                help = it
                if (it is Help.Code && space.isTest) scope.launch(Dispatchers.IO) { runCatching { space.testPartnerScans(it.text) }.onFailure { e -> error = e.message } }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = if (e is IOException && e !is Refused) e.message ?: "The Pi can’t be reached." else "That didn’t work. Nothing has been lost, so try again."
            help = null
            started = false
        }
    }

    fun start() {
        error = null
        if (space.hasHidden()) scope.launch {
            try {
                key = space.unlockHidden(activity, title) ?: return@launch
                started = true
            } catch (e: IOException) {
                error = e.message
            }
        } else confirmOwner(activity, title) { started = true }
    }

    Scaffold(topBar = { TopBar(title, null, onBack = back) }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(edge), Arrangement.spacedBy(12.dp)) {
            val now = help
            when {
                moved -> PlainCard {
                    Text("Your chat is on the new phone", style = MaterialTheme.typography.titleMedium)
                    Text("This phone has been shut out, so you can remove the app from it. What was already here stays until you do.")
                }
                now is Help.Code && space.isTest -> Waiting("The test partner is scanning the code…")
                now is Help.Code -> {
                    Text("1. Install this app on the new phone, and open it.")
                    Text("2. Tap “Scan the setup code” there, and scan this:")
                    QrImage(now.text)
                    Text("The code works once, for half an hour. Keep this page open.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                now is Help.Sending -> Waiting("The new phone is in. Passing on the history…")
                now is Help.NoPi -> Waiting("The Pi can’t be reached. This goes on by itself when it can.")
                now is Help.Sent && mine -> Waiting("The history has been passed on. The new phone is now fetching it, and shuts this one out when everything is there.")
                now is Help.Sent -> PlainCard {
                    Text("Done", style = MaterialTheme.typography.titleMedium)
                    Text("$name’s new phone fetches the whole chat now. You can write to each other again.")
                    Button(back, Modifier.fillMaxWidth()) { Text("Back to the settings") }
                }
                else -> PlainCard {
                    if (space.owesHistory()) Text("The new phone is in, but hasn’t got the history yet.")
                    else if (mine) Text("The new phone gets the whole chat: messages, photos, files and hidden text. Messages that wait on this phone are sent first. Then this phone is shut out.")
                    else Text("$name joins again on a new phone and gets the whole chat: messages, photos, files and hidden text. The lost phone stays shut out.")
                    Text("The new phone needs a screen lock.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(::start, Modifier.fillMaxWidth(), enabled = !started) { Text(if (space.owesHistory()) "Pass on the history" else if (space.isTest) "Let it in" else "Show the code") }
                }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (mine && leaving && !moved) OutlinedButton({
                started = false
                help = null
                scope.launch { withContext(Dispatchers.IO) { space.stopLeaving() } }
            }) { Text("Stop, and keep using this phone") }
        }
    }
}

@Composable
private fun Waiting(text: String) = PlainCard {
    Text(text)
    LinearProgressIndicator(Modifier.fillMaxWidth())
}
