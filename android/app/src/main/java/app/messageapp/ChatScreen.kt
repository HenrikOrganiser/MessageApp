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
import android.content.ClipDescription
import android.os.PersistableBundle
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.input.TextFieldValue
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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextOverflow
import android.content.ActivityNotFoundException
import androidx.activity.result.contract.ActivityResultContracts.OpenMultipleDocuments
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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

private val british = Locale.UK
private val clock = DateTimeFormatter.ofPattern("HH:mm", british)
fun day(at: Long): LocalDate = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
fun time(at: Long): String = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).format(clock)
fun dayName(d: LocalDate): String = when (d) {
    LocalDate.now() -> "Today"
    LocalDate.now().minusDays(1) -> "Yesterday"
    else -> d.format(DateTimeFormatter.ofPattern(if (d.year == LocalDate.now().year) "EEEE d MMMM" else "d MMMM yyyy", british))
}

/** Decrypted previews, in memory only. */
private val previews = object : LruCache<String, Bitmap>(48 shl 20) {
    override fun sizeOf(key: String, value: Bitmap) = value.byteCount
}

/** PDFs that can't be shown, for example because they need a password. */
private val noPreview: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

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
    var about by rememberSaveable(space.name) { mutableStateOf(false) }
    var album by remember(space) { mutableStateOf<Pair<List<Message>, Int>?>(null) }
    var goTo by remember(space) { mutableStateOf<String?>(null) }
    var pointedAt by remember(space) { mutableStateOf<String?>(null) }
    val onChat = viewing == null && !about
    val picked by space.picked.collectAsState()
    var original by remember(space) { mutableStateOf(false) }
    // A letter that is on its way when the message is sent still belongs to the old text, and would bring all of it back.
    var justSent by remember(space.name) { mutableStateOf(false) }
    LaunchedEffect(justSent) {
        if (justSent) {
            repeat(2) { withFrameNanos { } }
            justSent = false
        }
    }
    var unfolded by remember(space.name) { mutableStateOf(false) } // the buttons beside the box, while something is written
    var field by rememberSaveable(space.name, stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue("")) }
    val text = field.text
    /** The parts of the draft that will be sent as hidden text. */
    var covered by rememberSaveable(space.name, stateSaver = SpansSaver) { mutableStateOf(emptyList<Span>()) }
    /** Hidden text that has been opened, by message. It is forgotten when the chat is left. */
    val opened = remember(space) { mutableStateMapOf<String, List<String>>() }
    var replyTo by rememberSaveable(space.name) { mutableStateOf<String?>(null) }
    val answering = messages.firstOrNull { it.id == replyTo && it.type != DELETED }
    val lastAnswering = remember(space) { arrayOf<Message?>(null) } // still shown while the bar closes
    if (answering != null) lastAnswering[0] = answering
    val typing = remember { FocusRequester() }
    var deleting by remember(space) { mutableStateOf<Message?>(null) }
    var hiding by remember(space) { mutableStateOf<Message?>(null) }
    val list = rememberLazyListState()
    val pick = rememberLauncherForActivityResult(PickMultipleVisualMedia(10)) { chosen -> space.picked.update { (it + chosen).distinct().take(10) } }
    val pickedFiles by space.pickedFiles.collectAsState()
    val pickFiles = rememberLauncherForActivityResult(OpenMultipleDocuments()) { chosen ->
        scope.launch {
            val more = withContext(Dispatchers.IO) { chosen.map { Files.describe(context, it) } }
            space.pickedFiles.update { (it + more).distinctBy { f -> f.uri }.take(10) }
        }
    }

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
        onPauseOrDispose { space.open = false; resumed = false; opened.clear() }
    }
    LaunchedEffect(onChat) { if (!onChat) opened.clear() }
    // Keeps hidden text out of screenshots and the list of recent apps. The flag stays until
    // the app is back on the screen, since Android takes its picture after the app has paused.
    val window = LocalActivity.current?.window
    val secret = opened.isNotEmpty() || covered.isNotEmpty()
    LaunchedEffect(secret, resumed) {
        if (secret) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else if (resumed) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    DisposableEffect(window) { onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    val activity = LocalActivity.current
    fun say(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    fun openHidden(m: Message) {
        if (opened.remove(m.id) != null || activity == null) return
        scope.launch {
            try {
                space.openHidden(activity, m)?.let { opened[m.id] = it }
            } catch (e: java.io.IOException) {
                say(e.message!!)
            }
        }
    }
    /** Does it if hidden text can be used here, or says why it can't. */
    fun ifHideable(work: () -> Unit) = scope.launch {
        val why = withContext(Dispatchers.IO) { space.cantHide() }
        if (why == null) work() else say(why)
    }
    LaunchedEffect(replyTo) { if (replyTo != null) runCatching { typing.requestFocus() } }
    deleting?.let { m -> DeleteDialog(m, { deleting = null }) { deleting = null; opened.remove(m.id); scope.launch(Dispatchers.IO) { space.delete(m) } } }
    hiding?.let { m -> HideDialog(m, { hiding = null }) { spans -> hiding = null; scope.launch(Dispatchers.IO) { space.hide(m, spans) } } }
    LaunchedEffect(messages, resumed, onChat) {
        if (!onChat) return@LaunchedEffect
        val seen = messages.filter { it.unread }.map { it.id }
        if (resumed && seen.isNotEmpty()) withContext(Dispatchers.IO) { space.read(seen) }
        if (resumed) withContext(Dispatchers.IO) { space.reactionsSeen() }
    }
    val sharedText by space.sharedText.collectAsState()
    LaunchedEffect(sharedText) {
        val more = sharedText ?: return@LaunchedEffect
        space.sharedText.value = null
        viewing = null
        album = null
        about = false
        if (more.isEmpty()) return@LaunchedEffect
        val all = if (field.text.isBlank()) more else field.text + "\n" + more
        if (all.length > 20_000) say("The text is too long for one message, so it wasn’t added.")
        else {
            if (field.text.isBlank()) covered = emptyList()
            field = TextFieldValue(all, TextRange(all.length))
        }
    }
    LaunchedEffect(space) { space.problems.collect { Toast.makeText(context, it, Toast.LENGTH_LONG).show() } }
    // Follow the conversation, unless the reader has scrolled up. My own messages always show.
    val newest = messages.firstOrNull()
    LaunchedEffect(newest?.id) { if (newest != null && (newest.mine || list.firstVisibleItemIndex < 3)) list.scrollToItem(0) }
    // Shows a message that was searched for, with what was written around it.
    LaunchedEffect(goTo, messages) {
        val id = goTo ?: return@LaunchedEffect
        val at = messages.indexOfFirst { it.id == id }
        if (at < 0) {
            val newer = withContext(Dispatchers.IO) { space.newerThan(id) }
            if (newer + 50 > limit) limit = newer + 50 else goTo = null // it was deleted
            return@LaunchedEffect
        }
        list.scrollToItem(at + if (preparing > 0) 1 else 0, -list.layoutInfo.viewportSize.height / 3)
        pointedAt = id
        goTo = null
    }
    LaunchedEffect(pointedAt) { if (pointedAt != null) { delay(2500); pointedAt = null } }

    fun save(m: Message) = scope.launch {
        val said = try {
            withContext(Dispatchers.IO) { if (m.photo != null) space.saveToGallery(m) else space.saveToDownloads(m) }
            if (m.photo != null) "Saved to your gallery" else "Saved in Downloads"
        } catch (e: Exception) {
            "Not saved: ${e.message}"
        }
        Toast.makeText(context, said, Toast.LENGTH_LONG).show()
    }

    var opening by remember(space) { mutableStateOf<String?>(null) }
    fun give(m: Message, way: Way) {
        if (opening != null) return
        opening = m.id
        scope.launch {
            try {
                val intent = withContext(Dispatchers.IO) { Files.intent(context, m.id, space.plain(m), way) }
                context.startActivity(intent)
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, if (way == Way.OneDrive) "The OneDrive app isn’t on this phone." else "No app on this phone can open this file. You can still save it.", Toast.LENGTH_LONG).show()
            } catch (_: java.io.IOException) {
                Toast.makeText(context, "The file can’t be fetched right now.", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Toast.makeText(context, "The file couldn’t be opened.", Toast.LENGTH_LONG).show()
            } finally {
                opening = null
            }
        }
    }

    viewing?.let { chosen ->
        val m = messages.firstOrNull { it.id == chosen.id } ?: chosen
        if (m.doc != null) PdfScreen(space, m.doc, { KeepButtons(m, { save(m) }) { give(m, it) } }, { give(m, Way.Open) }) { viewing = null }
        else if (m.photo != null) PhotoScreen(space, listOf(m), 0, { KeepButtons(it, { save(it) }) { way -> give(it, way) } }) { viewing = null }
        else viewing = null // deleted while it was open
        return
    }

    fun show(m: Message) {
        album = null
        about = false
        goTo = m.id
    }
    album?.let { (all, first) ->
        PhotoScreen(space, all, first, { m ->
            val now = messages.firstOrNull { it.id == m.id } ?: m
            TextButton({ show(m) }) { Text("Show in chat") }
            KeepButtons(now, { save(now) }) { give(now, it) }
        }) { album = null }
        return
    }
    if (about) {
        AboutChat(space, { all, i -> album = all to i }, ::show) { about = false }
        return
    }

    val out by space.shutOut.collectAsState()
    val leaving by space.leaving.collectAsState()
    Scaffold(topBar = {
        Column {
            TopBar(space.otherName, linkText(link, counts.first), onSettings = onSettings, onTitle = { about = true }, below = tabs)
            UpdateNotice(App.of(context).updates)
        }
    }) { pad ->
        // The bottom bar itself continues behind the phone's own buttons.
        Column(Modifier.padding(top = pad.calculateTopPadding()).fillMaxSize().imePadding()) {
            if (counts.second > 0) Note(if (counts.second == 1) "One message from ${space.otherName} is missing." else "${counts.second} messages from ${space.otherName} are missing.")
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), list, reverseLayout = true, contentPadding = androidx.compose.foundation.layout.PaddingValues(edge, 10.dp)) {
                if (preparing > 0) item("preparing") {
                    Text("Preparing…", Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.End, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(messages, { _, m -> m.id }) { i, m ->
                    val mark by animateColorAsState(if (pointedAt == m.id) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent, tween(600))
                    Column(Modifier.fillMaxWidth().background(mark, RoundedCornerShape(12.dp))) {
                        if (i == messages.lastIndex || day(messages[i + 1].at) != day(m.at)) {
                            Text(dayName(day(m.at)), Modifier.fillMaxWidth().padding(vertical = 12.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (m.type == "problem") Note("A message arrived that couldn’t be checked, so it wasn’t opened.")
                        else if (m.type == DELETED) Text(
                            "Message deleted", Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp), textAlign = if (m.mine) TextAlign.End else TextAlign.Start,
                            style = MaterialTheme.typography.bodySmall, fontStyle = FontStyle.Italic, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        else SwipeToReply({ replyTo = m.id }) {
                            Bubble(
                                space, m, opening == m.id, { viewing = m }, { give(m, it) }, { save(m) }, opened[m.id], { openHidden(m) },
                                reply = { replyTo = m.id }, showQuoted = { goTo = m.reply }, delete = { deleting = m },
                            ) { ifHideable { hiding = m } }
                        }
                    }
                }
                if (messages.size == limit) item("more") {
                    TextButton({ limit += 200 }, Modifier.fillMaxWidth()) { Text("Show earlier messages") }
                }
                if (messages.isEmpty()) item("empty") {
                    Text("Say hello. Everything you send is locked on this phone before it is sent.", Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (out || leaving) BottomBar {
                Text(
                    if (!leaving) "${space.otherName}’s phone is shut out. You can still read everything here."
                    else if (link == Link.Removed) "You have moved to a new phone, so write there instead."
                    else "You are moving to a new phone. See Settings.", Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp),
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else BottomBar {
                AnimatedVisibility(answering != null) { lastAnswering[0]?.let { ReplyBar(space, it) { replyTo = null } } }
                if (picked.isNotEmpty()) Picked(picked, original, { original = it }) { uri -> space.picked.update { it - uri }; Camera.forget(context, uri) }
                if (pickedFiles.isNotEmpty()) PickedFiles(pickedFiles) { f -> space.pickedFiles.update { it - f } }
                recording?.let { r ->
                    RecordingBar(r, { space.recorder.discard() }) {
                        val taken = space.recorder.take()
                        val about = answering?.id
                        if (taken != null) replyTo = null
                        if (taken == null) Toast.makeText(context, "That was too short to send.", Toast.LENGTH_SHORT).show()
                        // Not tied to the screen, so leaving the chat doesn't stop it.
                        else App.of(context).scope.launch(Dispatchers.IO) {
                            val (file, ms) = taken
                            try {
                                space.sendVoice(file.readBytes(), ms, about)
                            } catch (_: Exception) {
                                space.problems.emit("The voice message couldn’t be sent.")
                            } finally {
                                file.delete()
                            }
                        }
                    }
                    return@BottomBar
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), Arrangement.spacedBy(4.dp), Alignment.Bottom) {
                    // While something is written the box needs the width more, so the buttons fold into one.
                    val attach = @Composable {
                        IconButton({ pickFiles.launch(arrayOf("*/*")) }, Modifier.size(42.dp, 56.dp)) { Icon(painterResource(R.drawable.ic_attach), "Attach files", tint = MaterialTheme.colorScheme.primary) }
                    }
                    if (text.isNotBlank() && !unfolded) IconButton({ unfolded = true }, Modifier.size(36.dp, 56.dp)) {
                        Icon(painterResource(R.drawable.ic_add), "Photos, camera and files", tint = MaterialTheme.colorScheme.primary)
                    } else {
                        IconButton({ pick.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }, Modifier.size(42.dp, 56.dp)) {
                            Icon(painterResource(R.drawable.ic_photo), "Choose photos", tint = MaterialTheme.colorScheme.primary)
                        }
                        IconButton(onCamera, Modifier.size(42.dp, 56.dp)) {
                            Icon(painterResource(R.drawable.ic_camera), "Take a photo", tint = MaterialTheme.colorScheme.primary)
                        }
                        if (text.isNotBlank()) attach()
                    }
                    OutlinedTextField(
                        field, { new ->
                            val now = if (Hidden.MARK in new.text) TextFieldValue(Hidden.clean(new.text)) else new
                            if (now.text.length <= 20_000 && !justSent) {
                                covered = Hidden.edited(field.text, now.text, now.selection.end, covered)
                                if (now.text != field.text) unfolded = false
                                field = now
                            }
                        }, Modifier.weight(1f).focusRequester(typing), visualTransformation = Cover(covered, MaterialTheme.colorScheme.secondaryContainer), placeholder = { Text("Message") }, maxLines = 10, shape = RoundedCornerShape(28.dp), colors = fieldColours(),
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        trailingIcon = if (text.isNotBlank()) ({
                            IconButton({ ifHideable { covered = Hidden.toggle(field.text, field.selection.start, field.selection.end, covered) } }) {
                                Icon(painterResource(R.drawable.ic_hide), "Hide the selected text, or all of it", tint = if (covered.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                            }
                        }) else ({
                            attach()
                        }),
                    )
                    if (text.isBlank() && picked.isEmpty() && pickedFiles.isEmpty()) FilledIconButton({ askMicrophone.launch(Manifest.permission.RECORD_AUDIO) }, Modifier.size(56.dp)) {
                        Icon(painterResource(R.drawable.ic_mic), "Record a voice message")
                    } else FilledIconButton({
                        Share.used(context, space)
                        val words = text.trim()
                        val skipped = text.length - text.trimStart().length
                        val spans = covered.map { Span((it.start - skipped).coerceIn(0, words.length), (it.end - skipped).coerceIn(0, words.length)) }.filter { it.start < it.end }
                        val photos = picked
                        val full = original
                        val documents = pickedFiles
                        val about = answering?.id // goes with the text, or else with the first photo or file
                        replyTo = null
                        space.pickedFiles.value = emptyList()
                        field = TextFieldValue("")
                        justSent = true
                        covered = emptyList()
                        space.picked.value = emptyList()
                        original = false // back to reduced after each send
                        if (photos.isNotEmpty()) space.sendPhotos(photos, full, about.takeIf { words.isEmpty() })
                        if (documents.isNotEmpty()) space.sendFiles(documents, about.takeIf { words.isEmpty() && photos.isEmpty() })
                        if (words.isNotEmpty()) scope.launch(Dispatchers.IO) { space.sendText(words, spans, about) }
                    }, Modifier.size(56.dp)) { Icon(painterResource(R.drawable.ic_send), "Send") }
                }
            }
        }
    }
}

/** Where messages are written, and what is about to be sent with them. */
@Composable
private fun BottomBar(content: @Composable ColumnScope.() -> Unit) =
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) { Column(Modifier.fillMaxWidth().navigationBarsPadding(), content = content) }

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
private fun Note(text: String) = Surface(Modifier.fillMaxWidth().padding(8.dp), RoundedCornerShape(16.dp), MaterialTheme.colorScheme.secondaryContainer) {
    Text(text, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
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
private fun PickedFiles(files: List<PickedFile>, remove: (PickedFile) -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
    Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState()).padding(start = 16.dp, top = 4.dp, bottom = 4.dp)) {
        for (f in files) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(f.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            if (f.size != null) Text(Files.size(f.size), Modifier.padding(start = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            IconButton({ remove(f) }) { Icon(painterResource(R.drawable.ic_close), "Remove ${f.name}") }
        }
    }
}

@Composable
private fun DocRow(space: Space, d: Doc, busy: Boolean) = Column(Modifier.width(260.dp)) {
    if (d.isPdf) {
        // The first page, once the file is on the phone.
        val changes by space.changes.collectAsState()
        val page by produceState(previews[d.fileId], d.fileId, if (previews[d.fileId] == null) changes else 0) {
            if (value == null) value = withContext(Dispatchers.IO) {
                if (d.fileId in noPreview || !space.has(d)) null
                else runCatching { Pdf(space.docBytes(d)).use { it.page(0, 700) } }.onFailure { noPreview += d.fileId }.getOrNull()?.also { previews.put(d.fileId, it) }
            }
        }
        page?.let { Image(it.asImageBitmap(), "First page", Modifier.fillMaxWidth().height(170.dp), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop) }
    }
    Row(Modifier.padding(12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (busy) CircularProgressIndicator(Modifier.size(24.dp)) else Icon(painterResource(R.drawable.ic_file), null)
        Column {
            Text(d.name, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
            Text(Files.size(d.size), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Bubble(space: Space, m: Message, opening: Boolean, view: () -> Unit, give: (Way) -> Unit, save: () -> Unit, parts: List<String>?, openHidden: () -> Unit, reply: () -> Unit, showQuoted: () -> Unit, delete: () -> Unit, hide: () -> Unit) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    val side = if (m.mine) Alignment.End else Alignment.Start
    val colours = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalAlignment = side) {
        Box {
            Surface(
                Modifier.widthIn(max = 300.dp).clip(bubbleShape(m.mine)).combinedClickable(
                    onLongClickLabel = "More", onLongClick = { menu = true }, onClick = { if (m.photo != null || m.doc?.isPdf == true) view() else if (m.doc != null) give(Way.Open) else if (m.hidden != null) openHidden() },
                ),
                bubbleShape(m.mine), if (m.mine) colours.primaryContainer else colours.surfaceContainerHigh,
            ) {
                Column {
                    if (m.reply != null) {
                        QuoteInBubble(space, m.quote, showQuoted)
                        if (m.photo != null) Spacer(Modifier.height(8.dp))
                    }
                    if (m.photo != null) Preview(space, m.photo) else if (m.voice != null) VoiceRow(space, m, m.voice) else if (m.doc != null) DocRow(space, m.doc, opening) else MessageText(m, parts, Modifier.padding(horizontal = 14.dp, vertical = 10.dp))
                }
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
                DropdownMenuItem({ Text("Reply") }, { menu = false; reply() })
                if (m.doc != null) DropdownMenuItem({ Text("Open in another app") }, { menu = false; give(Way.Open) })
                if (m.files.isNotEmpty()) {
                    SaveChoices(m, { menu = false; save() }) { menu = false; give(it) }
                    DropdownMenuItem({ Text("Share") }, { menu = false; give(Way.Share) })
                }
                if (m.hidden != null) DropdownMenuItem({ Text(if (parts == null) "Show hidden text" else "Hide it again") }, { menu = false; openHidden() })
                if (m.type == "text" && m.hidden == null) DropdownMenuItem({ Text("Hide text") }, { menu = false; hide() })
                if (m.type == "text") DropdownMenuItem({ Text("Copy") }, {
                    menu = false
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Message", Hidden.shown(m.text, parts).first).apply {
                        // Android then doesn't show what was copied.
                        if (m.hidden != null && parts != null) description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
                    })) }
                })
                if (m.mine) DropdownMenuItem({ Text("Delete for both of you") }, { menu = false; delete() })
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
            if (m.files.isNotEmpty() && !m.mine) KeepButtons(m, save, give)
        }
    }
}

@Composable
private fun DeleteDialog(m: Message, close: () -> Unit, delete: () -> Unit) = AlertDialog(
    close,
    title = { Text("Delete this message?") },
    text = {
        val what = if (m.photo != null) "The photo" else if (m.doc != null) "The file" else if (m.voice != null) "The voice message" else "The message"
        Text("$what is deleted from both phones and from the Pi. This can’t be undone." + if (m.files.isNotEmpty()) " Copies that either of you has saved or shared stay where they are." else "")
    },
    confirmButton = { TextButton(delete) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(close) { Text("Keep") } },
)

private fun bubbleShape(mine: Boolean) = RoundedCornerShape(22.dp, 22.dp, if (mine) 6.dp else 22.dp, if (mine) 22.dp else 6.dp)

/** Save, with a choice of where, and Share. */
@Composable
private fun KeepButtons(m: Message, save: () -> Unit, give: (Way) -> Unit) = Row {
    var choosing by remember { mutableStateOf(false) }
    Box {
        TextButton({ choosing = true }) { Text(if (m.saved) "Saved" else "Save") }
        DropdownMenu(choosing, { choosing = false }) { SaveChoices(m, { choosing = false; save() }) { choosing = false; give(it) } }
    }
    TextButton({ give(Way.Share) }) { Text("Share") }
}

@Composable
private fun SaveChoices(m: Message, save: () -> Unit, give: (Way) -> Unit) {
    val place = if (m.photo != null) "gallery" else "Downloads"
    DropdownMenuItem({ Text(if (m.saved) "Save to $place again" else "Save to $place") }, save)
    DropdownMenuItem({ Text("Save to OneDrive") }, { give(Way.OneDrive) })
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
private fun Preview(space: Space, p: Photo) =
    Thumb(space, p, Modifier.size(width = 260.dp, height = (260f * p.height / p.width.coerceAtLeast(1)).coerceIn(90f, 340f).dp))

/** The small version of a photo. */
@Composable
fun Thumb(space: Space, p: Photo, modifier: Modifier) {
    val changes by space.changes.collectAsState()
    val picture by produceState(previews[p.thumbId], p.thumbId, if (previews[p.thumbId] == null) changes else 0) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { Photos.thumbnail(space.photoBytes(p, true)) }.getOrNull()?.also { previews.put(p.thumbId, it) }
        }
    }
    val shown = picture
    if (shown != null) Image(shown.asImageBitmap(), "Photo", modifier, contentScale = ContentScale.Crop)
    else Box(modifier.semantics { contentDescription = "Photo, not loaded yet" }, Alignment.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
}

/** One photo at a time. Swipe to see the others. */
@Composable
private fun PhotoScreen(space: Space, photos: List<Message>, first: Int, buttons: @Composable (Message) -> Unit, close: () -> Unit) {
    val pager = rememberPagerState(first) { photos.size }
    BackHandler(onBack = close)
    val m = photos[pager.currentPage]
    Viewer(if (m.mine) "You" else space.otherName, "${dayName(day(m.at))} ${time(m.at)}", "photo", pager, close, { buttons(m) }) {
        ZoomPager(pager, Modifier.fillMaxSize()) { n, zoomed -> FullPhoto(space, photos[n].photo!!, zoomed) }
    }
}

@Composable
private fun FullPhoto(space: Space, p: Photo, zoomed: Modifier) {
    var error by remember { mutableStateOf<String?>(null) }
    val picture by produceState(previews[p.thumbId], p.fullId) {
        try {
            value = withContext(Dispatchers.IO) { Photos.decode(space.photoBytes(p, false), 3000) }
        } catch (_: java.io.IOException) {
            error = "The full photo can’t be fetched right now."
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            error = "The full photo can’t be shown on this phone."
        }
    }
    Box(Modifier.fillMaxSize()) {
        picture?.let { Image(it.asImageBitmap(), "Photo", Modifier.fillMaxSize().then(zoomed), contentScale = ContentScale.Fit) }
        error?.let { Text(it, Modifier.align(Alignment.Center).padding(24.dp), color = Color.White, textAlign = TextAlign.Center) }
    }
}
