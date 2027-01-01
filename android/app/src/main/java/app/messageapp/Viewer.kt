package app.messageapp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Dark behind white text, so that it can be read on top of a white page too. */
private fun Modifier.onPicture() = background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(12.dp)).padding(horizontal = 10.dp, vertical = 4.dp)

/** A photo or a PDF on the whole screen. Swipe or use the arrows to see the next one. [kind] is what one of them is called. */
@Composable
fun Viewer(name: String, details: String?, kind: String, pager: PagerState, close: () -> Unit, buttons: @Composable () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val scope = rememberCoroutineScope()
    fun go(step: Int) = scope.launch { (pager.currentPage + step).let { if (it in 0 until pager.pageCount) pager.animateScrollToPage(it) } }
    Box(Modifier.fillMaxSize().background(Color.Black)) {
        content()
        Column(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start = 6.dp, top = 10.dp, end = 70.dp).onPicture()) {
            Text(name, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
            if (details != null) Text(details, color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
        Box(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(edge)) { RoundButton(R.drawable.ic_close, "Close", close) }
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
            if (pager.pageCount > 1) Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                RoundButton(R.drawable.ic_previous, "Previous $kind") { go(-1) }
                Text("${pager.currentPage + 1} of ${pager.pageCount}", Modifier.onPicture(), color = Color.White)
                RoundButton(R.drawable.ic_next, "Next $kind") { go(1) }
            }
            Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainer) { Row(Modifier.padding(horizontal = 6.dp)) { buttons() } }
        }
    }
}
