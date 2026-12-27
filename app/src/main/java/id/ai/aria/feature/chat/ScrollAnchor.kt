package id.ai.aria.feature.chat

import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.channels.Channel

/**
 * High-water mark of the newest row's height. Only growth past the tallest
 * measure so far is reported: when the row leaves and re-enters composition
 * it first measures at a transient smaller height and then grows back, and
 * compensating either leg of that dip would throw the list to the bottom.
 * Streaming growth is monotonic past the maximum, so it is still reported.
 */
internal class HeightWatch {
    private var id: String? = null
    private var maxHeight = 0

    fun change(id: String, height: Int): Int {
        if (id != this.id) {
            this.id = id
            maxHeight = height
            return 0
        }
        if (height <= maxHeight) return 0
        val change = height - maxHeight
        maxHeight = height
        return change
    }
}

@Stable
class ScrollAnchor internal constructor(
    private val listState: LazyListState,
    private val bottomTolerance: Int,
    private val probe: ScrollProbe? = null,
) {
    private val newest = HeightWatch()
    private var pending = 0
    private var shift by mutableIntStateOf(0)
    private val grown = Channel<Unit>(Channel.CONFLATED)

    val isAtBottom: Boolean
        get() = listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset <= bottomTolerance

    val shifted: Modifier = Modifier.offset { IntOffset(0, shift) }

    fun keepingPlace(id: String): Modifier = Modifier.layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        holdPlace(newest.change(id, placeable.height))
        layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    suspend fun settle() {
        while (true) {
            grown.receive()
            val moved = pending
            pending = 0
            shift = 0
            probe?.anchorDispatch(moved, moved)
            listState.dispatchRawDelta(moved.toFloat())
        }
    }

    private fun holdPlace(change: Int) {
        if (change == 0) return
        val atBottom = Snapshot.withoutReadObservation { isAtBottom }
        if (atBottom) {
            probe?.anchorHold(change, pending, shift, atBottom = true)
            return
        }
        pending += change
        shift = pending
        probe?.anchorHold(change, pending, shift, atBottom = false)
        grown.trySend(Unit)
    }
}

@Composable
fun rememberScrollAnchor(listState: LazyListState, probe: ScrollProbe? = null): ScrollAnchor {
    val tolerance = with(LocalDensity.current) { BOTTOM_TOLERANCE.roundToPx() }
    val anchor = remember(listState, tolerance, probe) { ScrollAnchor(listState, tolerance, probe) }
    LaunchedEffect(anchor) { anchor.settle() }
    return anchor
}

private val BOTTOM_TOLERANCE = 8.dp
