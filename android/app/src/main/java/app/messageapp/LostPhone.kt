package app.messageapp

import android.app.Activity
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.CancellationSignal
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Asks for the fingerprint or PIN, so that someone who picks up this phone can't do it. */
fun confirmOwner(activity: Activity, title: String, done: () -> Unit) {
    val allowed = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
    // A phone without a lock has nothing to ask for.
    if (activity.getSystemService(BiometricManager::class.java).canAuthenticate(allowed) != BiometricManager.BIOMETRIC_SUCCESS) return done()
    BiometricPrompt.Builder(activity).setTitle(title).setAllowedAuthenticators(allowed).build()
        .authenticate(CancellationSignal(), activity.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done()
        })
}

/** The button that shuts out the other person's phone, and how that went. */
@Composable
fun LostPhone(app: App, space: Space, newPhone: () -> Unit) {
    val out by space.shutOut.collectAsState()
    val changes by space.changes.collectAsState()
    val activity = LocalActivity.current ?: return
    var asking by remember { mutableStateOf(false) }
    val name = space.otherName
    val small = MaterialTheme.typography.bodySmall
    val grey = MaterialTheme.colorScheme.onSurfaceVariant
    if (out) {
        val told = remember(changes) { space.piKnows() }
        Text("$name’s phone is shut out.", style = MaterialTheme.typography.titleSmall)
        Text(
            if (told) "It can’t send or fetch anything any more."
            else "New messages can’t be opened on it. The Pi hasn’t been reached yet, and shuts the phone out as soon as it is.",
            style = small, color = grey,
        )
        if (told) Button(newPhone) { Text("Connect $name’s new phone") }
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        TextButton({ asking = true }, contentPadding = PaddingValues(0.dp)) { Text("Shut out $name’s phone", color = MaterialTheme.colorScheme.error) }
        Text("If it is lost or stolen.", style = small, color = grey)
    }
    if (asking) AlertDialog(
        { asking = false },
        title = { Text("Shut out $name’s phone?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("It can’t send or fetch anything more, and new messages can’t be opened on it.")
                Text("What is already on that phone stays there, behind its screen lock.")
                Text("It can’t be let in again, but $name can join on a new phone and get the whole chat.")
            }
        },
        confirmButton = {
            TextButton({
                asking = false
                confirmOwner(activity, "Shut out $name’s phone") { app.scope.launch(Dispatchers.IO) { space.shutOutOther() } }
            }) { Text("Shut out", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton({ asking = false }) { Text("Cancel") } },
    )
}
