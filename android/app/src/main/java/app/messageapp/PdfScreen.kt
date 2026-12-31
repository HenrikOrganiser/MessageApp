package app.messageapp

import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.system.Os
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import java.io.FileOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An open PDF. Android can only read it from a file, so the file is one that exists in memory only. */
class Pdf(bytes: ByteArray) : AutoCloseable {
    private val renderer: PdfRenderer
    private var closed = false

    init {
        val memory = Os.memfd_create("pdf", 0)
        val source = try {
            FileOutputStream(memory).write(bytes)
            ParcelFileDescriptor.dup(memory)
        } finally {
            Os.close(memory)
        }
        renderer = try { PdfRenderer(source) } catch (e: Throwable) { runCatching { source.close() }; throw e }
    }

    val pages = renderer.pageCount

    /** One page at a time, since Android allows no more. */
    @Synchronized
    fun page(n: Int, longest: Int): Bitmap? {
        if (closed) return null
        return renderer.openPage(n).use { p ->
            val scale = longest.toFloat() / maxOf(p.width, p.height, 1)
            val picture = Bitmap.createBitmap((p.width * scale).toInt().coerceAtLeast(1), (p.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
            picture.eraseColor(android.graphics.Color.WHITE)
            p.render(picture, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            picture
        }
    }

    @Synchronized
    override fun close() {
        if (!closed) renderer.close()
        closed = true
    }
}

@Composable
fun PdfScreen(space: Space, doc: Doc, buttons: @Composable () -> Unit, openElsewhere: () -> Unit, close: () -> Unit) {
    val app = App.of(LocalContext.current)
    var error by remember { mutableStateOf<String?>(null) }
    var pdf by remember { mutableStateOf<Pdf?>(null) }
    LaunchedEffect(doc.fileId) {
        try {
            withContext(Dispatchers.IO) { pdf = Pdf(space.docBytes(doc)) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SecurityException) {
            error = "This PDF needs a password. Open it in another app instead."
        } catch (_: Throwable) {
            error = if (space.has(doc)) "This PDF can’t be shown here. Try another app." else "The file can’t be fetched right now."
        }
    }
    DisposableEffect(Unit) { onDispose { pdf?.let { app.scope.launch(Dispatchers.IO) { it.close() } } } }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(8.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            IconButton(close) { Icon(painterResource(R.drawable.ic_close), "Close", tint = Color.White) }
            Text(doc.name, Modifier.weight(1f), color = Color.White, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            Surface(shape = RoundedCornerShape(24.dp)) { buttons() }
        }
        Box(Modifier.weight(1f).fillMaxWidth().clipToBounds(), Alignment.Center) {
            val open = pdf
            if (error != null) Column(Modifier.padding(24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
                Text(error!!, color = Color.White, textAlign = TextAlign.Center)
                Button(openElsewhere) { Text("Open in another app") }
            }
            else if (open == null) CircularProgressIndicator(color = Color.White)
            else Pages(open)
        }
    }
}

@Composable
private fun Pages(pdf: Pdf) {
    val pager = rememberPagerState { pdf.pages }
    var zoom by remember { mutableFloatStateOf(1f) }
    var move by remember { mutableStateOf(Offset.Zero) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(pager.settledPage) { zoom = 1f; move = Offset.Zero }
    fun inside(o: Offset) = Offset(
        o.x.coerceIn(-area.width * (zoom - 1) / 2, area.width * (zoom - 1) / 2),
        o.y.coerceIn(-area.height * (zoom - 1) / 2, area.height * (zoom - 1) / 2),
    )
    val state = rememberTransformableState { z, pan, _ ->
        zoom = (zoom * z).coerceIn(1f, 6f)
        move = inside(move + pan)
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        // A swipe turns the page, unless the page is zoomed in and is being moved.
        HorizontalPager(
            pager, Modifier.weight(1f).clipToBounds().onSizeChanged { area = it }.pointerInput(Unit) {
                detectTapGestures(onDoubleTap = { at ->
                    // Towards the place that was tapped.
                    zoom = if (zoom > 1f) 1f else 2.5f
                    move = if (zoom == 1f) Offset.Zero else inside((Offset(area.width / 2f, area.height / 2f) - at) * (zoom - 1))
                })
            }.transformable(state, canPan = { zoom > 1f }), userScrollEnabled = zoom == 1f,
        ) { n ->
            var broken by remember { mutableStateOf(false) }
            val picture by produceState<Bitmap?>(null, n) {
                withContext(Dispatchers.IO) { runCatching { pdf.page(n, 3000) } }.onSuccess { value = it }.onFailure { broken = true }
            }
            Box(Modifier.fillMaxSize(), Alignment.Center) {
                val shown = picture
                if (shown != null) Image(
                    shown.asImageBitmap(), "Page ${n + 1}",
                    Modifier.fillMaxSize().graphicsLayer {
                        if (n == pager.currentPage) { scaleX = zoom; scaleY = zoom; translationX = move.x; translationY = move.y }
                    },
                    contentScale = ContentScale.Fit,
                )
                else if (broken) Text("This page can’t be shown.", color = Color.White)
                else CircularProgressIndicator(color = Color.White)
            }
        }
        if (pdf.pages > 1) Text("Page ${pager.currentPage + 1} of ${pdf.pages}", Modifier.padding(12.dp), color = Color.White)
    }
}
