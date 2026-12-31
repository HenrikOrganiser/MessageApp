package app.messageapp

import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.Dispatchers
import java.io.File
import android.widget.Toast
import android.content.pm.PackageManager
import android.content.ActivityNotFoundException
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.withContext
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

    /** The photo being taken, and the chat it is for. The camera app may push this app out of memory meanwhile. */
    private var shot: Pair<File, String>? = null

    private val takePhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        val (file, name) = shot ?: return@registerForActivityResult
        shot = null
        val space = app.spaces().firstOrNull { it.name == name }
        if (!taken || space == null) {
            file.delete()
            return@registerForActivityResult
        }
        app.scope.launch(Dispatchers.IO) {
            try {
                Camera.removePlace(file)
                space.picked.update { (it + Camera.uri(app, file)).takeLast(10) }
            } catch (_: Exception) {
                file.delete()
                space.problems.emit("The photo couldn’t be read. Try again.")
            }
        }
    }

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) openCamera() else {
            shot = null
            Toast.makeText(this, "Allow the camera for this app in the phone’s settings to take photos.", Toast.LENGTH_LONG).show()
        }
    }

    private fun camera(space: Space) {
        shot = Camera.newFile(this) to space.name
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) openCamera()
        else askCamera.launch(Manifest.permission.CAMERA)
    }

    private fun openCamera() {
        val file = shot?.first ?: return
        try {
            takePhoto.launch(Camera.uri(this, file))
        } catch (_: ActivityNotFoundException) {
            shot = null
            Toast.makeText(this, "There is no camera app on this phone.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        shot?.let { (file, name) -> outState.putStringArray("shot", arrayOf(file.path, name)) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        savedInstanceState?.getStringArray("shot")?.let { (path, name) -> shot = File(path) to name }
        wanted = intent.getStringExtra("space")
        if (savedInstanceState == null) takeShared(intent)
        setContent {
            AppTheme {
                Surface(Modifier.fillMaxSize()) {
                    if (locked) LockScreen(::unlock) else Home(app, wanted, ::camera) { wanted = null }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        wanted = intent.getStringExtra("space")
        takeShared(intent)
    }

    private fun takeShared(intent: Intent) {
        // Opened again from the list of recent apps, Android repeats what was shared before.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        lifecycleScope.launch {
            val shared = withContext(Dispatchers.IO) { runCatching { Share.read(this@MainActivity, intent) }.getOrNull() }
            if (shared != null) app.incoming.value = shared
            else Toast.makeText(this@MainActivity, "What was shared can’t be read.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onStart() {
        super.onStart()
        app.spaces().forEach { it.startLive() }
        app.updates.checkNowAndThen()
        setRecentsScreenshotEnabled(!app.appLock)
        if (!app.appLock) {
            locked = false // the phone's own lock is enough
            return
        }
        if (asking != null) return // back from the phone's own PIN screen
        if (leftAt == 0L || SystemClock.elapsedRealtime() - leftAt > GRACE) {
            locked = true
            unlock()
        } else locked = false
    }

    override fun onPause() {
        super.onPause()
        // The picture among recent apps is taken after this. With the app lock on there is none.
        setRecentsScreenshotEnabled(!app.appLock)
    }

    override fun onStop() {
        super.onStop()
        app.player.pause()
        app.spaces().forEach { it.recorder.finish() } // Android gives no sound to an app that isn't on the screen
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
private fun Home(app: App, wanted: String?, camera: (Space) -> Unit, opened: () -> Unit) {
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

    val incoming by app.incoming.collectAsState()
    incoming?.let { shared ->
        val ready = listOfNotNull(app.main.takeIf { mainPhase == Phase.Ready }, test)
        val context = LocalContext.current
        fun give(to: Space) {
            app.incoming.value = null
            to.take(shared)?.let { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }
            chosen = to.name
            settings = false
        }
        val target = ready.firstOrNull { it.name == shared.space } ?: ready.singleOrNull()
        if (target != null || ready.isEmpty()) LaunchedEffect(shared) {
            if (target != null) return@LaunchedEffect give(target)
            app.incoming.value = null
            Toast.makeText(context, "Set up the chat first, and then share it again.", Toast.LENGTH_LONG).show()
        } else AlertDialog(
            { app.incoming.value = null },
            title = { Text("Who is it for?") },
            text = { Column { for (s in ready) TextButton({ give(s) }, Modifier.fillMaxWidth()) { Text(s.otherName) } } },
            confirmButton = { TextButton({ app.incoming.value = null }) { Text("Cancel") } },
        )
    }

    val askNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val ready = mainPhase == Phase.Ready || test != null
    LaunchedEffect(ready) { if (ready) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS) }

    if (settings) {
        BackHandler { settings = false }
        SettingsScreen(app) { settings = false }
        return
    }
    val tabs: @Composable () -> Unit = {
        UpdateCard(app, short = true)
        if (test != null) PrimaryTabRow(if (space.isTest) 1 else 0) {
            Tab(!space.isTest, { chosen = "main" }, text = { Text(if (mainPhase == Phase.Ready) app.main.otherName else "Set up") })
            Tab(space.isTest, { chosen = "test" }, text = { Text("Test partner") })
        }
    }
    val phase by space.phase.collectAsState()
    if (phase == Phase.Ready) ChatScreen(space, tabs, { camera(space) }) { settings = true }
    else SetupScreen(app, space, tabs) { settings = true }
}
