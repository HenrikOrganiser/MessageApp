package app.messageapp

import kotlinx.coroutines.delay
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.DisposableEffect
import androidx.compose.material3.Slider
import androidx.compose.foundation.layout.width
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import android.os.SystemClock
import android.Manifest
import android.content.ClipData
import android.graphics.Bitmap
import android.net.Uri
import android.util.LruCache
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickMultipleVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TopBar(title: String, subtitle: String?, onBack: (() -> Unit)? = null, onSettings: (() -> Unit)? = null) = TopAppBar(
    title = {
        Column {
            Text(title, style = MaterialTheme.typography.titleLarge)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    },
    navigationIcon = { if (onBack != null) IconButton(onBack) { Icon(painterResource(R.drawable.ic_back), "Back") } },
    actions = { if (onSettings != null) IconButton(onSettings) { Icon(painterResource(R.drawable.ic_settings), "Settings") } },
)

private val british = Locale.UK
private val clock = DateTimeFormatter.ofPattern("HH:mm", british)
private fun day(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
private fun time(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(clock)
private fun dayName(d: LocalDate): String = when (d) {
    LocalDate.now() -> "Today"
    LocalDate.now().minusDays(1) -> "Yesterday"
    else -> d.format(DateTimeFormatter.ofPattern(if (d.year == LocalDate.now().year) "EEEE d MMMM" else "d MMMM yyyy", british))
}

/** Decrypted previews, in memory only. */
private val previews = object : LruCache<String, Bitmap>(48 shl 20) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

@Composable
fun ChatScreen(space: Space, tabs: @Composable () -> Unit, onCamera: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val changes by space.changes.collectAsState()
    val link by space.link.collectAsState()
    val preparing by space.preparing.collectAsState()
    var limit by remember(space) { mutableIntStateOf(100) }
    val messages by produceState(emptyList<Message>(), space, changes, limit) {
        withContext(Dispatchers.IO) { runCatching { space.messages(limit) } }.onSuccess { value = it }
    }
    val counts by produceState(0 to 0, space, changes, link) {
        withContext(Dispatchers.IO) { runCatching { space.waiting() to space.missing() } }.onSuccess { value = it }
    }
    var viewing by remember(space) { mutableStateOf<Message?>(null) }
    val picked by space.picked.collectAsState()
    var original by remember(space) { mutableStateOf(false) }
    var text by rememberSaveable(space.name) { mutableStateOf("") }
    val list = rememberLazyListState()
    val pick = rememberLauncherForActivityResult(PickMultipleVisualMedia(10)) { chosen -> space.picked.update { (it + chosen).distinct().take(10) } }

    val recording by space.recorder.state.collectAsState()
    val askMicrophone = rememberLauncherForActivityResult(RequestPermission()) { ok ->
        val said = if (!ok) "Allow the microphone for this app in the phone’s settings to record." else if (!space.recorder.start()) "The microphone is busy." else null
        if (said != null) Toast.makeText(context, said, Toast.LENGTH_LONG).show()
    }

    // Messages count as read only while the chat is on an open, unlocked screen.
    var resumed by remember { mutableStateOf(false) }
    LifecycleResumeEffect(space) {
        space.open = true
        resumed = true
        onPauseOrDispose { space.open = false; resumed = false }
    }
    LaunchedEffect(messages, resumed) {
        val seen = messages.filter { it.unread }.map { it.id }
        if (resumed && seen.isNotEmpty()) withContext(Dispatchers.IO) { space.read(seen) }
        if (resumed) withContext(Dispatchers.IO) { space.reactionsSeen() }
    }
    LaunchedEffect(space) { space.problems.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }
    // Follow the conversation, unless the reader has scrolled up. My own messages always show.
    val newest = messages.firstOrNull()
    LaunchedEffect(newest?.id) { if (newest != null && (newest.mine || list.firstVisibleItemIndex < 3)) list.scrollToItem(0) }

    fun save(m: Message) = scope.launch {
        val said = try {
            withContext(Dispatchers.IO) { space.saveToGallery(m) }
            "Saved to your gallery"
        } catch (e: Exception) {
            "Not saved: ${e.message}"
        }
        Toast.makeText(context, said, Toast.LENGTH_LONG).show()
    }

    viewing?.let { chosen ->
        val m = messages.firstOrNull { it.id == chosen.id } ?: chosen
        PhotoScreen(space, m, { save(m) }) { viewing = null }
        return
    }

    Scaffold(topBar = {
        Column { TopBar(space.otherName, linkText(link, counts.first), onSettings = onSettings); tabs() }
    }) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).fillMaxSize().imePadding()) {
            if (counts.second > 0) Note(if (counts.second == 1) "One message from ${space.otherName} is missing." else "${counts.second} messages from ${space.otherName} are missing.")
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, reverseLayout = true, contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
                if (preparing > 0) item("preparing") {
                    Text(if (preparing == 1) "Preparing a photo…" else "Preparing $preparing photos…", Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.End, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(messages, { _, m -> m.id }) { i, m ->
                    Column(Modifier.fillMaxWidth()) {
                        if (i == messages.lastIndex || day(messages[i + 1].at) != day(m.at)) {
                            Text(dayName(day(m.at)), Modifier.fillMaxWidth().padding(vertical = 12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (m.type == "problem") Note("A message arrived that couldn’t be checked, so it wasn’t opened.")
                        else Bubble(space, m, { viewing = m }, { save(m) })
                    }
                }
                if (messages.size == limit) item("more") {
                    TextButton({ limit += 200 }, Modifier.fillMaxWidth()) { Text("Show earlier messages") }
                }
                if (messages.isEmpty()) item("empty") {
                    Text("Say hello. Everything you send is locked on this phone before it is sent.", Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (picked.isNotEmpty()) Picked(picked, original, { original = it }) { uri -> space.picked.update { it - uri }; Camera.forget(context, uri) }
            recording?.let { r ->
                RecordingBar(r, { space.recorder.discard() }) {
                    val taken = space.recorder.take()
                    if (taken == null) Toast.makeText(context, "That was too short to send.", Toast.LENGTH_SHORT).show()
                    // Not tied to the screen, so leaving the chat doesn't stop it.
                    else App.of(context).scope.launch(Dispatchers.IO) {
                        val (file, ms) = taken
                        try {
                            space.sendVoice(file.readBytes(), ms)
                        } catch (_: Exception) {
                            space.problems.emit("The voice message couldn’t be sent.")
                        } finally {
                            file.delete()
                        }
                    }
                }
                return@Column
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), Arrangement.spacedBy(4.dp), Alignment.Bottom) {
                IconButton({ pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }, Modifier.size(44.dp, 56.dp)) {
                    Icon(painterResource(R.drawable.ic_photo), "Choose photos", tint = MaterialTheme.colorScheme.primary)
                }
                IconButton(onCamera, Modifier.size(44.dp, 56.dp)) {
                    Icon(painterResource(R.drawable.ic_camera), "Take a photo", tint = MaterialTheme.colorScheme.primary)
                }
                OutlinedTextField(
                    text, { text = it.take(20_000) }, Modifier.weight(1f), placeholder = { Text("Message") }, maxLines = 6, shape = RoundedCornerShape(28.dp),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                if (text.isBlank() && picked.isEmpty()) FilledIconButton({ askMicrophone.launch(Manifest.permission.RECORD_AUDIO) }, Modifier.size(56.dp)) {
                    Icon(painterResource(R.drawable.ic_mic), "Record a voice message")
                } else FilledIconButton({
                    val words = text.trim()
                    val photos = picked
                    val full = original
                    text = ""
                    space.picked.value = emptyList()
                    original = false // back to reduced after each send
                    if (photos.isNotEmpty()) space.sendPhotos(photos, full)
                    if (words.isNotEmpty()) scope.launch(Dispatchers.IO) { space.sendText(words) }
                }, Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_send), "Send") }
            }
        }
    }
}

private fun length(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

@Composable
private fun RecordingBar(r: Recording, discard: () -> Unit, send: () -> Unit) {
    val ms by produceState(r.ms, r) {
        while (r.running) {
            value = SystemClock.elapsedRealtime() - r.since
            delay(200)
        }
    }
    val view = LocalView.current
    DisposableEffect(r.running) {
        view.keepScreenOn = r.running
        onDispose { view.keepScreenOn = false }
    }
    Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        IconButton(discard, Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_close), "Throw away the recording") }
        Box(Modifier.size(12.dp).background(if (r.running) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.outline, CircleShape))
        Text((if (r.running) "Recording " else "Recorded ") + length(ms), Modifier.weight(1f))
        FilledIconButton(send, Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_send), "Send the voice message") }
    }
}

@Composable
private fun VoiceRow(space: Space, m: Message, voice: Voice) {
    val context = LocalContext.current
    val player = App.of(context).player
    val state by player.state.collectAsState()
    val mine = state?.takeIf { it.id == m.id }
    val playing = mine?.playing == true
    Row(Modifier.width(260.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton({ player.toggle(space, m) { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }) {
            Icon(painterResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play), if (playing) "Pause" else "Play the voice message")
        }
        Slider(
            (mine?.at ?: 0L).toFloat(), { player.seek(it.toLong()) }, Modifier.weight(1f), enabled = mine != null,
            valueRange = 0f..(mine?.ms ?: voice.ms).coerceAtLeast(1).toFloat(),
        )
        Text(length(mine?.at ?: voice.ms), Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun Note(text: String) = Surface(Modifier.fillMaxWidth().padding(8.dp), RoundedCornerShape(12.dp), MaterialTheme.colorScheme.secondaryContainer) {
    Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun Picked(uris: List<Uri>, original: Boolean, onOriginal: (Boolean) -> Unit, remove: (Uri) -> Unit) {
    val context = LocalContext.current
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(12.dp), Arrangement.spacedBy(8.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(uris, { it.toString() }) { uri ->
                    val small by produceState<Bitmap?>(null, uri) {
                        value = withContext(Dispatchers.IO) { runCatching { context.contentResolver.loadThumbnail(uri, android.util.Size(240, 240), null) }.getOrNull() }
                    }
                    Box(Modifier.size(80.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                        small?.let { Image(it.asImageBitmap(), "Chosen photo", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                        IconButton({ remove(uri) }, Modifier.align(Alignment.TopEnd).size(36.dp)) {
                            Icon(painterResource(R.drawable.ic_close), "Remove photo", Modifier.background(Color(0x99000000), RoundedCornerShape(12.dp)).padding(3.dp).size(16.dp), tint = Color.White)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().toggleable(original, role = Role.Switch, onValueChange = onOriginal), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Original")
                    Text(
                        if (original) "Full size and quality, just this time" else "Off: slightly reduced, quicker to send",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(original, null)
            }
        }
    }
}

@Composable
private fun Bubble(space: Space, m: Message, view: () -> Unit, save: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    val side = if (m.mine) Alignment.End else Alignment.Start
    val colours = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalAlignment = side) {
        Box {
            Surface(
                Modifier.widthIn(max = 300.dp).clip(bubbleShape(m.mine)).combinedClickable(
                    onLongClickLabel = "More", onLongClick = { menu = true }, onClick = { if (m.photo != null) view() },
                ),
                bubbleShape(m.mine), if (m.mine) colours.primaryContainer else colours.surfaceContainerHigh,
            ) {
                if (m.photo != null) Preview(space, m.photo) else if (m.voice != null) VoiceRow(space, m, m.voice) else Text(m.text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
            }
            DropdownMenu(menu, { menu = false }) {
                Row(Modifier.padding(horizontal = 8.dp)) {
                    for (emoji in listOf("👍", "👎", "❤️", "😂", "😮", "😢")) {
                        val chosen = m.reactions.any { it.mine && it.emoji == emoji }
                        Box(
                            Modifier.size(44.dp).clip(CircleShape).background(if (chosen) colours.secondaryContainer else Color.Transparent)
                                .selectable(chosen, role = Role.Button) {
                                    menu = false
                                    scope.launch(Dispatchers.IO) { space.react(m, emoji) }
                                },
                            Alignment.Center,
                        ) { Text(emoji, style = MaterialTheme.typography.titleLarge) }
                    }
                }
                if (m.photo != null) DropdownMenuItem({ Text(if (m.saved) "Save to gallery again" else "Save to gallery") }, { menu = false; save() })
                if (m.type == "text") DropdownMenuItem({ Text("Copy") }, {
                    menu = false
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Message", m.text))) }
                })
                if (m.mine) DropdownMenuItem({ Text("Delete for both of you") }, {
                    menu = false
                    scope.launch(Dispatchers.IO) { space.delete(m) }
                })
            }
        }
        if (m.reactions.isNotEmpty()) Surface(Modifier.padding(top = 2.dp), CircleShape, colours.secondaryContainer) {
            Text(
                m.reactions.joinToString(" ") { it.emoji },
                Modifier.padding(horizontal = 8.dp, vertical = 2.dp).semantics {
                    contentDescription = m.reactions.joinToString { "${if (it.mine) "You" else space.otherName} reacted ${it.emoji}" }
                },
            )
        }
        Row(Modifier.padding(horizontal = 6.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            Text(
                time(m.at) + if (m.mine) " · " + statusText(m.status) else "",
                Modifier.padding(vertical = 2.dp), style = MaterialTheme.typography.labelSmall,
                color = if (m.status == Status.Failed) colours.error else colours.onSurfaceVariant,
            )
            if (m.photo?.original == true) Text("· Original", style = MaterialTheme.typography.labelSmall, color = colours.onSurfaceVariant)
            if (m.photo != null && !m.mine) SaveButton(m, save)
        }
    }
}

private fun bubbleShape(mine: Boolean) = RoundedCornerShape(18.dp, 18.dp, if (mine) 4.dp else 18.dp, if (mine) 18.dp else 4.dp)

@Composable
private fun SaveButton(m: Message, save: () -> Unit) {
    var busy by remember(m.saved) { mutableStateOf(false) }
    TextButton({ busy = true; save() }, enabled = !busy) { Text(if (m.saved) "Saved" else "Save") }
    LaunchedEffect(busy) { if (busy) { kotlinx.coroutines.delay(4000); busy = false } }
}

private fun statusText(s: Status) = when (s) {
    Status.Preparing -> "Preparing"
    Status.Waiting -> "Waiting"
    Status.Sent -> "Sent"
    Status.Delivered -> "Delivered"
    Status.Read -> "Read"
    Status.Failed -> "Not sent"
}

@Composable
private fun Preview(space: Space, p: Photo) {
    val changes by space.changes.collectAsState()
    val shape = Modifier.size(width = 260.dp, height = (260f * p.height / p.width.coerceAtLeast(1)).coerceIn(90f, 340f).dp)
    val picture by produceState(previews[p.thumbId], p.thumbId, if (previews[p.thumbId] == null) changes else 0) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { Photos.thumbnail(space.photoBytes(p, true)) }.getOrNull()?.also { previews.put(p.thumbId, it) }
        }
    }
    val shown = picture
    if (shown != null) Image(shown.asImageBitmap(), "Photo", shape, contentScale = ContentScale.Crop)
    else Box(shape.semantics { contentDescription = "Photo, not loaded yet" }, Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
}

@Composable
private fun PhotoScreen(space: Space, m: Message, save: () -> Unit, close: () -> Unit) {
    val p = m.photo!!
    var error by remember { mutableStateOf<String?>(null) }
    val picture by produceState(previews[p.thumbId], p.fullId) {
        try {
            value = withContext(Dispatchers.IO) { Photos.decode(space.photoBytes(p, false), 3000) }
        } catch (_: java.io.IOException) {
            error = "The full photo can’t be fetched right now."
        } catch (_: Throwable) {
            error = "The full photo can’t be shown on this phone."
        }
    }
    var zoom by remember { mutableFloatStateOf(1f) }
    var move by remember { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { z, pan, _ ->
        zoom = (zoom * z).coerceIn(1f, 8f)
        move = if (zoom == 1f) Offset.Zero else move + pan
    }
    BackHandler(onBack = close)
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        picture?.let {
            Image(
                it.asImageBitmap(), "Photo",
                Modifier.fillMaxSize().pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { zoom = if (zoom > 1f) 1f else 2.5f; move = Offset.Zero })
                }.transformable(state).graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = move.x; translationY = move.y },
                contentScale = ContentScale.Fit,
            )
        }
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), Arrangement.SpaceBetween) {
            IconButton(close, Modifier.background(Color(0x66000000), RoundedCornerShape(24.dp))) { Icon(painterResource(R.drawable.ic_close), "Close", tint = Color.White) }
            Surface(shape = RoundedCornerShape(24.dp)) { SaveButton(m, save) }
        }
        error?.let { Text(it, Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(24.dp), color = Color.White) }
    }
}
