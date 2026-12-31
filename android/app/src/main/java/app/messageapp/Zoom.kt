package app.messageapp

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize

/**
 * Pages to swipe between, with pinch and double tap to zoom. A swipe turns the
 * page, unless the page is zoomed in and is being moved. [page] puts the given
 * modifier on what is to be zoomed.
 */
@Composable
fun ZoomPager(pager: PagerState, modifier: Modifier, page: @Composable (Int, Modifier) -> Unit) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var move by remember { mutableStateOf(Offset.Zero) }
    var area by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(pager.settledPage) { zoom = 1f; move = Offset.Zero }
    fun inside(o: Offset) = Offset(
        o.x.coerceIn(-area.width * (zoom - 1) / 2, area.width * (zoom - 1) / 2),
        o.y.coerceIn(-area.height * (zoom - 1) / 2, area.height * (zoom - 1) / 2),
    )
    val state = rememberTransformableState { z, pan, _ ->
        zoom = (zoom * z).coerceIn(1f, 8f)
        move = inside(move + pan)
    }
    HorizontalPager(
        pager, modifier.clipToBounds().onSizeChanged { area = it }.pointerInput(Unit) {
            detectTapGestures(onDoubleTap = { at ->
                // Towards the place that was tapped.
                zoom = if (zoom > 1f) 1f else 2.5f
                move = if (zoom == 1f) Offset.Zero else inside((Offset(area.width / 2f, area.height / 2f) - at) * (zoom - 1))
            })
        }.transformable(state, canPan = { zoom > 1f }), userScrollEnabled = zoom == 1f,
    ) { n ->
        page(n, Modifier.graphicsLayer {
            if (n == pager.currentPage) { scaleX = zoom; scaleY = zoom; translationX = move.x; translationY = move.y }
        })
    }
}
