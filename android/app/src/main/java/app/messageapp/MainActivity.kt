package app.messageapp

import android.Manifest
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_WEAK
import android.hardware.biometrics.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val app get() = App.of(this)
    private var locked by mutableStateOf(true)
    private var wanted by mutableStateOf<String?>(null)
    private var asking: CancellationSignal? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setRecentsScreenshotEnabled(false) // no preview of the chat among recent apps
        wanted = intent.getStringExtra("space")
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    if (locked) LockScreen(::unlock) else Home(app, wanted) { wanted = null }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        wanted = intent.getStringExtra("space")
    }

    override fun onStart() {
        super.onStart()
        app.spaces().forEach { it.startLive() }
        if (asking != null) return // back from the phone's own PIN screen
        if (leftAt == 0L || SystemClock.elapsedRealtime() - leftAt > GRACE) {
            locked = true
            unlock()
        } else locked = false
    }

    override fun onStop() {
        super.onStop()
        if (!locked) leftAt = SystemClock.elapsedRealtime()
        app.spaces().forEach { it.stopLive() }
        if (app.spaces().any { it.waiting() > 0 }) SyncWorker.now(this)
    }

    private fun unlock() {
        val allowed = BIOMETRIC_WEAK or DEVICE_CREDENTIAL
        if (getSystemService(BiometricManager::class.java).canAuthenticate(allowed) != BiometricManager.BIOMETRIC_SUCCESS) {
            // The phone has no lock at all, so there is nothing to check against.
            locked = false
            return
        }
        if (asking != null) return
        val signal = CancellationSignal().also { asking = it }
        BiometricPrompt.Builder(this).setTitle("Open your messages").setAllowedAuthenticators(allowed).build()
            .authenticate(signal, mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    asking = null
                    locked = false
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                    asking = null // the Unlock button starts it again
                }
            })
    }

    private companion object {
        /** Time to pick a photo or answer a call without unlocking again. */
        const val GRACE = 60_000L
        var leftAt = 0L // forgotten when the app is closed, so a fresh start always asks
    }
}

@Composable
private fun LockScreen(unlock: () -> Unit) = Column(
    Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
) {
    Text("Your messages are locked", style = MaterialTheme.typography.titleLarge)
    Button(onClick = unlock) { Text("Unlock") }
}

@Composable
private fun Home(app: App, wanted: String?, opened: () -> Unit) {
    val test by app.test.collectAsState()
    val mainPhase by app.main.phase.collectAsState()
    // Before the real chat is set up, the test chat is the one to open.
    var chosen by rememberSaveable { mutableStateOf(if (app.main.phase.value == Phase.New && app.test.value != null) "test" else "main") }
    var hadTest by rememberSaveable { mutableStateOf(app.test.value != null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(wanted) {
        if (wanted != null) {
            chosen = wanted
            settings = false
            opened()
        }
    }
    LaunchedEffect(test) { // just switched on: show it; switched off: go back
        if ((test != null) != hadTest) chosen = if (test != null) "test" else "main"
        if (test != null && !hadTest) settings = false
        hadTest = test != null
    }
    val space = test?.takeIf { chosen == "test" } ?: app.main

    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val ready = mainPhase == Phase.Ready || test != null
    LaunchedEffect(ready) { if (ready) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) }

    if (settings) {
        BackHandler { settings = false }
        SettingsScreen(app) { settings = false }
        return
    }
    val tabs: @Composable () -> Unit = {
        if (test != null) PrimaryTabRow(if (space.isTest) 1 else 0) {
            Tab(!space.isTest, { chosen = "main" }, text = { Text(if (mainPhase == Phase.Ready) app.main.otherName else "Set up") })
            Tab(space.isTest, { chosen = "test" }, text = { Text("Test partner") })
        }
    }
    val phase by space.phase.collectAsState()
    if (phase == Phase.Ready) ChatScreen(space, tabs) { settings = true }
    else SetupScreen(app, space, tabs) { settings = true }
}
