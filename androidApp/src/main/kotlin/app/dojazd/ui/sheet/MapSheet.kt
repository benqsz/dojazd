package app.dojazd.ui.sheet

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.gestures.forEach
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.dojazd.R
import app.dojazd.ui.theme.ControlSize
import app.dojazd.ui.theme.Spacing
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** The heights a [MapWithSheet]'s sheet comes to rest at. */
enum class SheetStop {
    /** Only the top of the sheet shows; the map takes the screen. */
    Peek,

    /** The sheet takes the lower half of the screen, the map the upper. */
    Half,

    /** The sheet takes the whole screen below the status bar, or as much of it as its content needs. */
    Full,
}

/** Where the sheet of a [MapWithSheet] is, and a way to move it. */
@Stable
class MapSheetState internal constructor(
    internal val draggable: AnchoredDraggableState<SheetStop>,
) {
    /** The height of the space the sheet moves in, how tall the sheet is, and how much of its bottom is padding; zero until it is laid out. */
    internal var area = 0
    internal var height = 0
    internal var bottomPadding = 0

    /** Moves the sheet to [stop], or to the nearest stop below it when the content is too short to reach it. */
    suspend fun animateTo(stop: SheetStop) = draggable.animateTo(stop)

    /** How many pixels at the bottom of the sheet's content are below the screen with the sheet at [stop]; zero when all of it shows. */
    internal fun hiddenAt(stop: SheetStop): Int {
        val anchors = draggable.anchors
        if (!anchors.hasPositionFor(stop)) return 0
        val shown = area - anchors.positionOf(stop)
        return (height - bottomPadding - shown).roundToInt().coerceAtLeast(0)
    }

    /**
     * Scrolls [list], the list at the bottom of the sheet, to bring its item
     * [index] to the top, and tells whether the item then shows with the sheet at
     * [stop]: an item near the end of a long list cannot be scrolled up that far.
     */
    suspend fun scrollIntoView(
        list: LazyListState,
        index: Int,
        stop: SheetStop,
    ): Boolean {
        list.animateScrollToItem(index)
        val layout = list.layoutInfo
        val item = layout.visibleItemsInfo.firstOrNull { it.index == index } ?: return false
        return item.offset + item.size <= layout.viewportEndOffset - hiddenAt(stop)
    }
}

/** The state of a [MapWithSheet], which starts at [initialStop] and keeps its stop when the screen is recreated. */
@Composable
fun rememberMapSheetState(initialStop: SheetStop = SheetStop.Half): MapSheetState {
    val draggable = rememberSaveable(saver = AnchoredDraggableState.Saver()) { AnchoredDraggableState(initialStop) }
    return remember(draggable) { MapSheetState(draggable) }
}

/** The values [MapWithSheet] uses when it is not given others. */
object MapSheetDefaults {
    /** How much of the map stays in view above the sheet at its highest: room for the [MapBackButton]. */
    val topGap = ControlSize.touchTarget + Spacing.small * 2
}

/**
 * A [map] that takes the whole screen with a [sheet] over it that is dragged
 * between three stops (see [SheetStop]) by its handle, by anything in it that
 * does not scroll, and by the content that does once that has scrolled to its
 * top. Back brings a sheet at [SheetStop.Full] down to [SheetStop.Half].
 *
 * The [header] is the top of the sheet's content, above [sheet]: at
 * [SheetStop.Peek] the handle and all of it show, whatever its height, and
 * nothing below it.
 *
 * The map is given how many pixels at its bottom the sheet hides, to keep what
 * it frames in the part left in view; it is read as the sheet moves, so the map
 * is not composed again on every frame of a drag. The sheet is never taller than
 * its content, keeps clear of the status and navigation bars, and leaves
 * [topGap] of the map above it, so that what the map has at its top stays in reach.
 */
@Composable
fun MapWithSheet(
    map: @Composable (bottomInset: () -> Int) -> Unit,
    modifier: Modifier = Modifier,
    state: MapSheetState = rememberMapSheetState(),
    topGap: Dp = MapSheetDefaults.topGap,
    header: @Composable ColumnScope.() -> Unit = {},
    sheet: @Composable ColumnScope.() -> Unit,
) {
    val draggable = state.draggable
    val scope = rememberCoroutineScope()
    val flingVelocity = with(LocalDensity.current) { FLING_VELOCITY.toPx() }
    val reveal = with(LocalDensity.current) { REVEAL_DISTANCE.toPx() }
    val navigationBars = WindowInsets.navigationBars
    val safeBottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
    // The height of the space the sheet moves in, below the status bar; zero until it is laid out.
    var area by remember { mutableIntStateOf(0) }
    // How tall the handle and the header are together: what shows at Peek. Zero until they are laid out.
    var head by remember { mutableIntStateOf(0) }
    val bottomInset =
        remember(draggable) {
            {
                // No offset yet: the sheet has not been laid out, and hides nothing.
                val top = draggable.offset
                if (top.isNaN()) 0 else (area - top).roundToInt().coerceAtLeast(0)
            }
        }
    val connection = remember(draggable, flingVelocity) { SheetScrollConnection(draggable, flingVelocity) }

    val anchors = draggable.anchors
    val fullAboveHalf =
        anchors.hasPositionFor(SheetStop.Full) &&
            anchors.hasPositionFor(SheetStop.Half) &&
            anchors.positionOf(SheetStop.Full) < anchors.positionOf(SheetStop.Half)
    BackHandler(enabled = draggable.currentValue == SheetStop.Full && fullAboveHalf) {
        scope.launch { draggable.animateTo(SheetStop.Half) }
    }

    Box(modifier) {
        map(bottomInset)
        Box(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars.only(WindowInsetsSides.Top))
                .onSizeChanged { area = it.height },
        ) {
            Surface(
                modifier =
                    Modifier
                        .layout { measurable, constraints ->
                            val height = constraints.maxHeight
                            val gap = topGap.roundToPx().coerceAtMost(height)
                            val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = height - gap))
                            val peek = head + navigationBars.getBottom(this)
                            state.area = height
                            state.height = placeable.height
                            state.bottomPadding = safeBottom.getBottom(this)
                            draggable.updateAnchors(sheetAnchors(height, placeable.height, peek), draggable.targetValue)
                            // As tall as the space it moves in, so that it can be dragged anywhere in it.
                            layout(placeable.width, height) {
                                placeable.place(0, draggable.offset.takeUnless { it.isNaN() }?.roundToInt() ?: height)
                            }
                        }.fillMaxWidth()
                        .nestedScroll(connection)
                        .anchoredDraggable(
                            state = draggable,
                            orientation = Orientation.Vertical,
                            flingBehavior = AnchoredDraggableDefaults.flingBehavior(draggable),
                        ),
                // Rounded at the top only, like Material's bottom sheets.
                shape = MaterialTheme.shapes.extraLarge.copy(bottomStart = ZeroCornerSize, bottomEnd = ZeroCornerSize),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shadowElevation = SHADOW_ELEVATION,
            ) {
                Column(
                    Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
                ) {
                    Column(Modifier.onSizeChanged { head = it.height }) {
                        SheetHandle(draggable)
                        header()
                    }
                    // At Peek the navigation bar would cut through whatever comes after the header, so that fades in as the sheet rises.
                    // While it cannot be seen it cannot be touched or read out either: a tap by the navigation bar lands on nothing.
                    val bodyHidden by remember(draggable, reveal) { derivedStateOf { draggable.shareAbovePeek(reveal) <= 0f } }
                    Column(
                        Modifier
                            .weight(1f, fill = false)
                            .graphicsLayer { alpha = draggable.shareAbovePeek(reveal) }
                            .then(if (bodyHidden) Modifier.outOfReach() else Modifier),
                    ) {
                        sheet()
                    }
                }
            }
        }
    }
}

/**
 * The bar at the top of the sheet. Tapping it moves the sheet a stop up, or
 * down from the top; screen readers can expand and collapse it.
 */
@Composable
private fun SheetHandle(
    draggable: AnchoredDraggableState<SheetStop>,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val anchors = draggable.anchors
    val current = draggable.currentValue
    val at = if (anchors.hasPositionFor(current)) anchors.positionOf(current) else Float.NaN
    val up = if (at.isNaN()) null else anchors.next(at, down = false)
    val down = if (at.isNaN()) null else anchors.next(at, down = true)
    val label = stringResource(R.string.sheet_handle)
    val expandLabel = stringResource(R.string.sheet_expand)
    val collapseLabel = stringResource(R.string.sheet_collapse)
    val stateLabel =
        stringResource(
            when (current) {
                SheetStop.Peek -> R.string.sheet_peek
                SheetStop.Half -> R.string.sheet_half
                SheetStop.Full -> R.string.sheet_full
            },
        )

    fun moveTo(stop: SheetStop?): Boolean {
        stop ?: return false
        scope.launch { draggable.animateTo(stop) }
        return true
    }

    Box(
        modifier
            .fillMaxWidth()
            .height(ControlSize.touchTarget)
            .clickable(onClickLabel = if (up != null) expandLabel else collapseLabel) { moveTo(up ?: down) }
            .semantics {
                contentDescription = label
                stateDescription = stateLabel
                if (up != null) expand(expandLabel) { moveTo(up) }
                if (down != null) collapse(collapseLabel) { moveTo(down) }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = HANDLE_WIDTH, height = HANDLE_HEIGHT)
                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = HANDLE_ALPHA), CircleShape),
        )
    }
}

/**
 * Lets the content of the sheet move the sheet: pushing it up raises the sheet
 * to its top stop before the content scrolls, and pulling it down once it is
 * scrolled to its top lowers the sheet. A fling ends at a stop.
 */
private class SheetScrollConnection(
    private val draggable: AnchoredDraggableState<SheetStop>,
    /** The speed, in pixels a second, from which a fling goes on to the next stop instead of the closest one. */
    private val flingVelocity: Float,
) : NestedScrollConnection {
    override fun onPreScroll(
        available: Offset,
        source: NestedScrollSource,
    ): Offset =
        if (available.y < 0 && source == NestedScrollSource.UserInput) {
            Offset(0f, draggable.dispatchRawDelta(available.y))
        } else {
            Offset.Zero
        }

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset =
        if (source == NestedScrollSource.UserInput) {
            Offset(0f, draggable.dispatchRawDelta(available.y))
        } else {
            Offset.Zero
        }

    override suspend fun onPreFling(available: Velocity): Velocity {
        val top = draggable.offset
        // Flung up before the sheet reached its top stop: the sheet goes up, the content stays.
        if (available.y < 0 && !top.isNaN() && top > draggable.anchors.minPosition()) {
            settle(available.y)
            return available
        }
        return Velocity.Zero
    }

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity {
        settle(available.y)
        return available
    }

    /** Brings the sheet to a stop: the next one the way it was flung when that was fast enough, otherwise the closest. */
    private suspend fun settle(velocity: Float) {
        val top = draggable.offset
        if (top.isNaN() || draggable.anchors.size == 0) return
        val anchors = draggable.anchors
        val target =
            (if (abs(velocity) >= flingVelocity) anchors.next(top, down = velocity > 0) else null)
                ?: anchors.closestAnchor(top)
                ?: return
        draggable.animateTo(target)
    }
}

/**
 * Where the top of the sheet is at each stop, in pixels from the top of the
 * [area] it moves in, for a sheet whose content is [sheet] pixels tall and of
 * which [peek] pixels show at [SheetStop.Peek]. No stop lifts the sheet higher
 * than its content reaches, and no stop is above the one over it.
 */
private fun sheetAnchors(
    area: Int,
    sheet: Int,
    peek: Int,
): DraggableAnchors<SheetStop> {
    val full = (area - sheet).coerceAtLeast(0).toFloat()
    val half = maxOf(full, area * (1 - HALF_SHARE))
    val peekTop = maxOf(half, (area - peek).toFloat())
    return DraggableAnchors {
        SheetStop.Full at full
        SheetStop.Half at half
        SheetStop.Peek at peekTop
    }
}

/**
 * How far the sheet has come up from [SheetStop.Peek], from 0 there to 1 once it
 * is [distance] pixels higher, or at its top stop when that is closer. A sheet
 * that cannot go higher than Peek counts as all the way up.
 */
private fun AnchoredDraggableState<SheetStop>.shareAbovePeek(distance: Float): Float {
    val top = offset
    if (top.isNaN() || !anchors.hasPositionFor(SheetStop.Peek)) return 1f
    val peek = anchors.positionOf(SheetStop.Peek)
    val room = minOf(distance, peek - anchors.minPosition())
    return if (room < SAME_PLACE) 1f else ((peek - top) / room).coerceIn(0f, 1f)
}

/** Keeps touches and screen readers away from content that is laid out but not shown. */
private fun Modifier.outOfReach(): Modifier =
    clearAndSetSemantics { }.pointerInput(Unit) {
        awaitPointerEventScope {
            // Taken before what is inside sees them.
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

/** The closest stop above or below [from] (in pixels from the top), not counting a stop right at it; null when there is none. */
internal fun DraggableAnchors<SheetStop>.next(
    from: Float,
    down: Boolean,
): SheetStop? {
    var next: SheetStop? = null
    var nextAt = 0f
    forEach { stop, at ->
        val ahead = if (down) at > from + SAME_PLACE else at < from - SAME_PLACE
        if (ahead && (next == null || abs(at - from) < abs(nextAt - from))) {
            next = stop
            nextAt = at
        }
    }
    return next
}

/** How much of the space it moves in the sheet takes at [SheetStop.Half]. */
private const val HALF_SHARE = 0.5f

/** Stops closer together than this, in pixels, are at the same place. */
private const val SAME_PLACE = 1f

/** How fast a fling of the content must be to carry the sheet on to the next stop. */
private val FLING_VELOCITY = 125.dp

/** How far above [SheetStop.Peek] the sheet is when what comes after its header shows in full. */
private val REVEAL_DISTANCE = 48.dp

private val SHADOW_ELEVATION = 8.dp
private val HANDLE_WIDTH = 32.dp
private val HANDLE_HEIGHT = 4.dp
private const val HANDLE_ALPHA = 0.4f
