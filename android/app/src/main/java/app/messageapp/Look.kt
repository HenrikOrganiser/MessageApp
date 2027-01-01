package app.messageapp

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The parts every page is built from. */

/** The space between the edge of the screen and what is on a page. */
val edge = 14.dp

/** The coloured top of every page. It continues behind the phone's status bar. */
@Composable
fun Header(content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = RoundedCornerShape(bottomStart = 24.dp, bottomEnd = 24.dp),
    color = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
) {
    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(start = edge, end = edge, top = 2.dp, bottom = 6.dp), Arrangement.spacedBy(4.dp), content = content)
}

/** A page's title, with the buttons beside it. */
@Composable
fun TopBar(
    title: String, subtitle: String?, onBack: (() -> Unit)? = null, onSettings: (() -> Unit)? = null, onTitle: (() -> Unit)? = null,
    below: @Composable () -> Unit = {},
) = Header {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        if (onBack != null) RoundButton(R.drawable.ic_back, "Back", onBack)
        Column(
            Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                .then(if (onTitle == null) Modifier else Modifier.clickable(onClickLabel = "Photos and search", role = Role.Button, onClick = onTitle))
                .padding(horizontal = 4.dp),
        ) {
            Text(title, style = if (subtitle == null) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge.copy(lineHeight = 24.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall.copy(lineHeight = 17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onSettings != null) RoundButton(R.drawable.ic_settings, "Settings", onSettings)
    }
    below()
}

@Composable
fun RoundButton(@DrawableRes icon: Int, label: String, onClick: () -> Unit) = FilledIconButton(
    onClick, Modifier.size(42.dp), shape = CircleShape,
    colors = IconButtonDefaults.filledIconButtonColors(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.colorScheme.onPrimaryContainer),
) { Icon(painterResource(icon), label, Modifier.size(23.dp)) }

/** A few choices side by side in one frame. */
@Composable
fun Segments(options: List<String>, chosen: Int, choose: (Int) -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainer).padding(3.dp).selectableGroup(),
) {
    options.forEachIndexed { i, option ->
        val on = i == chosen
        Box(
            Modifier.weight(1f).heightIn(min = 34.dp).clip(RoundedCornerShape(21.dp))
                .background(if (on) MaterialTheme.colorScheme.primary else Color.Transparent)
                .selectable(on, role = Role.Tab) { choose(i) }.padding(horizontal = 8.dp),
            Alignment.Center,
        ) {
            Text(
                option, color = if (on) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The heading above a card. */
@Composable
fun GroupLabel(text: String) = Text(text, Modifier.padding(start = 4.dp, top = 6.dp), style = MaterialTheme.typography.titleSmall)

/** A card for what belongs together. */
@Composable
fun PlainCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) = RowsCard(modifier) {
    Column(Modifier.fillMaxWidth().padding(horizontal = edge, vertical = 12.dp), Arrangement.spacedBy(8.dp), content = content)
}

/** A card whose rows reach its edges. */
@Composable
fun RowsCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Surface(modifier.fillMaxWidth(), MaterialTheme.shapes.medium, MaterialTheme.colorScheme.surfaceContainer) { Column(content = content) }

@Composable
fun RowDivider() = HorizontalDivider(color = MaterialTheme.colorScheme.background)

/** The inside of a text field is the same colour as a card. */
@Composable
fun fieldColours() = MaterialTheme.colorScheme.surfaceContainer.let { OutlinedTextFieldDefaults.colors(focusedContainerColor = it, unfocusedContainerColor = it) }
