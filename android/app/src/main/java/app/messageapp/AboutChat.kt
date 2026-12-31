package app.messageapp

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Finds messages that hold every word, wherever they stand and however they are written. */
object Search {
    fun words(asked: String) = asked.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    fun matches(text: String, words: List<String>) = words.isNotEmpty() && words.all { text.contains(it, ignoreCase = true) }

    /** The part of a long text around the first word that was found. */
    fun around(text: String, words: List<String>): String {
        val at = words.map { text.indexOf(it, ignoreCase = true) }.filter { it >= 0 }.minOrNull() ?: 0
        if (at < 60) return text
        val start = text.indexOf(' ', at - 40).takeIf { it in 0 until at }?.plus(1) ?: at
        return "…" + text.substring(start)
    }
}

/** The page behind the name at the top: a search box, and all the photos. */
@Composable
fun AboutChat(space: Space, open: (List<Message>, Int) -> Unit, goTo: (Message) -> Unit, back: () -> Unit) {
    BackHandler(onBack = back)
    val changes by space.changes.collectAsState()
    var asked by rememberSaveable(space.name) { mutableStateOf("") }
    val words = remember(asked) { Search.words(asked) }
    val photos by produceState<List<Message>?>(null, space, changes) {
        withContext(Dispatchers.IO) { runCatching { space.photos() } }.onSuccess { value = it }
    }
    val found by produceState<List<Message>?>(null, space, changes, words) {
        if (words.isEmpty()) {
            value = null
            return@produceState
        }
        delay(200) // while still typing
        withContext(Dispatchers.IO) { runCatching { space.search(words) } }.onSuccess { value = it }
    }
    val grid = rememberLazyGridState()
    val list = rememberLazyListState()
    Scaffold(topBar = { TopBar(space.otherName, null, onBack = back) }) { pad ->
        Column(Modifier.padding(pad).consumeWindowInsets(pad).fillMaxSize().imePadding()) {
            OutlinedTextField(
                asked, { asked = it.take(200) }, Modifier.fillMaxWidth().padding(12.dp), placeholder = { Text("Search the messages") },
                leadingIcon = { Icon(painterResource(R.drawable.ic_search), null) },
                trailingIcon = if (asked.isEmpty()) null else ({ IconButton({ asked = "" }) { Icon(painterResource(R.drawable.ic_close), "Clear the search") } }),
                singleLine = true, shape = RoundedCornerShape(28.dp),
            )
            val results = found
            if (words.isNotEmpty()) {
                if (results != null && results.isEmpty()) Empty("Nothing found.")
                else LazyColumn(state = list) {
                    items(results.orEmpty(), { it.id }) { m -> Result(space, m, words) { goTo(m) } }
                    if (results?.size == Space.MOST_FOUND) item { Empty("Only the newest ${Space.MOST_FOUND} are shown. Add a word to find older ones.") }
                }
            } else photos?.let { all ->
                if (all.isEmpty()) Empty("Photos you send and receive show here.")
                else LazyVerticalGrid(GridCells.Adaptive(110.dp), state = grid, contentPadding = PaddingValues(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    itemsIndexed(all, { _, m -> m.id }) { i, m ->
                        Thumb(space, m.photo!!, Modifier.fillMaxWidth().aspectRatio(1f).background(MaterialTheme.colorScheme.surfaceContainer).clickable { open(all, i) })
                    }
                }
            }
        }
    }
}

@Composable
private fun Empty(text: String) = Text(text, Modifier.fillMaxWidth().padding(32.dp), textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Result(space: Space, m: Message, words: List<String>, go: () -> Unit) = Column(Modifier.fillMaxWidth().clickable(onClick = go).padding(horizontal = 16.dp, vertical = 10.dp)) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Text(if (m.mine) "You" else space.otherName, style = MaterialTheme.typography.labelLarge)
        Text("${dayName(day(m.at))} ${time(m.at)}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val text = Search.around(m.doc?.name ?: Hidden.dots(m.text), words)
    Text(buildAnnotatedString {
        append(text)
        for (w in words) {
            var at = text.indexOf(w, ignoreCase = true)
            while (at >= 0) {
                addStyle(SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary), at, at + w.length)
                at = text.indexOf(w, at + w.length, ignoreCase = true)
            }
        }
    }, maxLines = 3, overflow = TextOverflow.Ellipsis)
    HorizontalDivider(Modifier.padding(top = 10.dp))
}
