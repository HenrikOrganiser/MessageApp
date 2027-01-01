package app.messageapp

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp

val SpansSaver = listSaver<List<Span>, Int>({ all -> all.flatMap { listOf(it.start, it.end) } }, { it.chunked(2).map { (a, b) -> Span(a, b) } })

private fun tinted(text: String, spans: List<Span>, colour: Color) = buildAnnotatedString {
    append(text)
    for (s in spans) if (s.end <= text.length) addStyle(SpanStyle(background = colour, textDecoration = TextDecoration.Underline), s.start, s.end)
}

/** Shows the writer which parts will be hidden. */
class Cover(private val spans: List<Span>, private val colour: Color) : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(tinted(text.text, spans, colour), OffsetMapping.Identity)
    override fun equals(other: Any?) = other is Cover && other.spans == spans && other.colour == colour
    override fun hashCode() = spans.hashCode()
}

/** The text of a message, with dots for what is hidden and hasn't been opened, and links to tap. */
@Composable
fun MessageText(m: Message, parts: List<String>?, modifier: Modifier) {
    val (text, spans) = remember(m.text, parts) { Hidden.shown(m.text, parts) }
    val links = remember(text, parts) { Links.find(text, if (parts == null) spans else emptyList()) }
    val context = LocalContext.current
    fun open(link: Span) = try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Links.target(text.substring(link.start, link.end)))))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, "No app on this phone can open this link.", Toast.LENGTH_LONG).show()
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val covered = parts == null && spans.isNotEmpty()
    val bar = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    val shown = if (covered) AnnotatedString(text, spans.map { AnnotatedString.Range(SpanStyle(color = Color.Transparent), it.start, it.end) })
    else tinted(text, spans, MaterialTheme.colorScheme.secondaryContainer)
    Text(
        buildAnnotatedString {
            append(shown)
            for (l in links) addStyle(SpanStyle(textDecoration = TextDecoration.Underline), l.start, l.end)
        },
        // Only a short tap on a link is taken here. Everything else, such as press and hold, is for the message.
        modifier.drawBehind {
            val l = layout?.takeIf { covered && it.layoutInput.text.length == text.length } ?: return@drawBehind
            // A plain bar on each line where something is hidden.
            for (s in spans) (s.start until s.end).groupBy(l::getLineForOffset).forEach { (line, letters) ->
                val boxes = letters.map(l::getBoundingBox)
                val left = boxes.minOf { it.left }
                drawRoundRect(bar, Offset(left, l.getLineTop(line) + 1.dp.toPx()), Size(boxes.maxOf { it.right } - left, l.getLineBottom(line) - l.getLineTop(line) - 2.dp.toPx()), CornerRadius(4.dp.toPx()))
            }
        }.pointerInput(text, links) {
            if (links.isNotEmpty()) awaitEachGesture {
                val at = awaitFirstDown(requireUnconsumed = false).position
                val l = layout ?: return@awaitEachGesture
                val line = l.getLineForVerticalPosition(at.y)
                if (at.y > l.size.height || at.x !in l.getLineLeft(line)..l.getLineRight(line)) return@awaitEachGesture
                val letter = l.getOffsetForPosition(at)
                val link = links.firstOrNull { letter in it.start..it.end } ?: return@awaitEachGesture
                val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { waitForUpOrCancellation() } ?: return@awaitEachGesture
                up.consume()
                open(link)
            }
        }.semantics {
            if (m.hidden != null && parts == null) contentDescription = m.text.replace(Hidden.MARK.toString(), "hidden text")
            if (links.isNotEmpty()) customActions = links.map { CustomAccessibilityAction("Open ${text.substring(it.start, it.end)}") { open(it); true } }
        },
        style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium), // like running text, not like a label
        onTextLayout = { layout = it },
    )
}

/** Hides part of a message that was sent before. */
@Composable
fun HideDialog(m: Message, close: () -> Unit, hide: (List<Span>) -> Unit) {
    var field by remember { mutableStateOf(TextFieldValue(m.text)) }
    AlertDialog(
        close,
        title = { Text("Hide text") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Press and hold a word to choose what to hide. If you choose nothing, all of it is hidden. This can’t be undone.")
                OutlinedTextField(field, { field = it.copy(text = m.text) }, Modifier.fillMaxWidth(), readOnly = true, maxLines = 8)
            }
        },
        confirmButton = {
            TextButton({ hide(Hidden.toggle(m.text, field.selection.start, field.selection.end, emptyList())) }) {
                Text(if (field.selection.collapsed) "Hide all" else "Hide selected")
            }
        },
        dismissButton = { TextButton(close) { Text("Cancel") } },
    )
}
