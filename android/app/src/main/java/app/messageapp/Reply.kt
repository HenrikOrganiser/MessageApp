package app.messageapp

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** A message in a few words, for notifications and quotes. Hidden text is never in it. */
fun Message.inShort() = when (type) {
    "photo" -> "Photo"
    "voice" -> "Voice message"
    "file" -> "File: ${doc?.name}"
    else -> Hidden.dots(text)
}

/** Swipe to the right to reply. */
@Composable
fun SwipeToReply(reply: () -> Unit, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val touch = LocalHapticFeedback.current
    val far = with(LocalDensity.current) { 64.dp.toPx() }
    val x = remember { Animatable(0f) }
    Box(
        Modifier.fillMaxWidth().draggable(
            rememberDraggableState { by ->
                val before = x.value
                val now = (before + by).coerceIn(0f, far * 1.3f)
                if (before < far && now >= far) touch.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                scope.launch { x.snapTo(now) }
            },
            Orientation.Horizontal,
            onDragStopped = {
                if (x.value >= far) reply()
                x.animateTo(0f)
            },
        ),
    ) {
        Icon(
            painterResource(R.drawable.ic_reply), null,
            Modifier.align(Alignment.CenterStart).padding(start = 12.dp).size(24.dp).graphicsLayer { alpha = (x.value / far).coerceIn(0f, 1f) },
            tint = MaterialTheme.colorScheme.primary,
        )
        Box(Modifier.graphicsLayer { translationX = x.value }) { content() }
    }
}

/** What a reply is about. It is read from this phone's own copy, so it changes if that is hidden or deleted. */
@Composable
fun Quote(space: Space, m: Message?, modifier: Modifier = Modifier) {
    val colour = MaterialTheme.colorScheme.primary
    Row(modifier.drawBehind { drawRect(colour, size = Size(3.dp.toPx(), size.height)) }.padding(start = 11.dp, top = 4.dp, end = 8.dp, bottom = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (m?.photo != null) Thumb(space, m.photo, Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)))
        Column {
            if (m != null) Text(if (m.mine) "You" else space.otherName, style = MaterialTheme.typography.labelMedium, color = colour)
            Text(m?.inShort() ?: "Message deleted", maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun QuoteInBubble(space: Space, m: Message?, show: () -> Unit) = Quote(
    space, m,
    Modifier.padding(start = 10.dp, top = 8.dp, end = 10.dp).clip(RoundedCornerShape(6.dp))
        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f))
        .then(if (m == null) Modifier else Modifier.clickable(onClickLabel = "Show the message", onClick = show)),
)

/** Above the message field while a reply is being written. */
@Composable
fun ReplyBar(space: Space, m: Message, cancel: () -> Unit) = Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Quote(space, m, Modifier.weight(1f))
        IconButton(cancel) { Icon(painterResource(R.drawable.ic_close), "Don’t reply to this message") }
    }
}
