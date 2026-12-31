package app.messageapp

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

/** The text of a message, with dots for what is hidden and hasn't been opened. */
@Composable
fun MessageText(m: Message, parts: List<String>?, modifier: Modifier) {
    if (m.hidden == null) return Text(m.text, modifier)
    val (text, spans) = Hidden.shown(m.text, parts)
    Text(
        tinted(text, spans, MaterialTheme.colorScheme.secondaryContainer),
        if (parts != null) modifier else modifier.semantics { contentDescription = m.text.replace(Hidden.MARK.toString(), "hidden text") },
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
