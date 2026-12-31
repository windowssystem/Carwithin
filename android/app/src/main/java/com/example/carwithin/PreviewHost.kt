package com.example.carwithin

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

enum class PreviewSlotKind { Home, Fullscreen }

/**
 * Geometry of the placeholder that currently hosts the live preview. The single [PreviewView] is
 * owned at the Activity root so its Surface (and the MediaCodec attached to it) survives navigation
 * between the home preview card, fullscreen and PiP.
 */
data class PreviewSlot(
    val token: Any,
    val kind: PreviewSlotKind,
    val bounds: Rect,
    val radius: Dp,
    val border: Color?,
    val active: Boolean,
    val present: Boolean,
    val viewport: Rect?,
)

@Stable
class PreviewHostState {
    var slot by mutableStateOf<PreviewSlot?>(null)
        private set
    var rootOrigin by mutableStateOf(Offset.Zero)
        private set
    var homeViewport by mutableStateOf<Rect?>(null)
        private set
    /**
     * Scroll state of the page scroll container currently hosting the home preview. The root
     * preview overlay reads its live offset during placement so it moves in the same frame as
     * the scrolled content instead of chasing a layout callback a frame later.
     */
    var homeScroll by mutableStateOf<ScrollState?>(null)
        private set

    fun register(slot: PreviewSlot) {
        this.slot = if (slot.kind == PreviewSlotKind.Home) {
            slot.copy(viewport = homeViewport)
        } else {
            slot
        }
    }

    /** Placeholder still composed but should not sit above content (e.g. while waiting for a frame). */
    fun detach(token: Any) {
        val current = slot ?: return
        if (current.token !== token) return
        slot = current.copy(active = false, present = false)
    }

    fun updateRootOrigin(origin: Offset) {
        if (rootOrigin != origin) rootOrigin = origin
    }

    fun updateHomeViewport(rect: Rect?) {
        homeViewport = rect
        val current = slot ?: return
        if (current.kind == PreviewSlotKind.Home) slot = current.copy(viewport = rect)
    }

    fun registerHomeScroll(scroll: ScrollState) {
        if (homeScroll !== scroll) homeScroll = scroll
    }

    fun clearHomeScroll(scroll: ScrollState) {
        if (homeScroll === scroll) homeScroll = null
    }
}

/** Placeholder that reserves the on-screen area for the shared preview and reports its geometry. */
@Composable
fun PreviewSlotBox(
    host: PreviewHostState,
    kind: PreviewSlotKind,
    active: Boolean,
    radius: Dp,
    border: Color?,
    modifier: Modifier = Modifier,
    scrollState: ScrollState? = null,
) {
    val token = remember { Any() }
    var bounds by remember { mutableStateOf<Rect?>(null) }

    DisposableEffect(token) {
        onDispose { host.detach(token) }
    }
    if (scrollState != null) {
        DisposableEffect(scrollState) {
            host.registerHomeScroll(scrollState)
            onDispose { host.clearHomeScroll(scrollState) }
        }
    }
    Box(
        modifier.onGloballyPositioned { coordinates ->
            val topLeft = coordinates.positionInRoot()
            // Store the bounds in the scroll content's own coordinate space (as if scroll = 0).
            // The host subtracts ScrollState.value while placing the overlay, so the preview
            // follows scrolling in the same layout frame and the stored bounds stay stable
            // during a scroll (no per-frame state writes).
            val scroll = scrollState?.value ?: 0
            val top = (topLeft.y + scroll).roundToInt().toFloat()
            val next = Rect(
                topLeft.x,
                top,
                topLeft.x + coordinates.size.width,
                top + coordinates.size.height,
            )
            if (next != bounds) bounds = next
        },
    )
    val currentBounds = bounds
    SideEffect {
        val rect = currentBounds ?: return@SideEffect
        host.register(
            PreviewSlot(
                token = token,
                kind = kind,
                bounds = rect,
                radius = radius,
                border = border,
                active = active,
                present = true,
                viewport = null,
            ),
        )
    }
}

internal const val PREVIEW_OFFSCREEN_OFFSET = -10_000
internal val PreviewDefaultRadius = 0.dp

internal data class PreviewProgress(val session: Any, val received: Long, val rendered: Long)

/** Only recover a visible, starved preview. Leave the transport and instrument decoder alone. */
internal class PreviewStallGuard {
    private var previous: PreviewProgress? = null
    private var stalled = 0
    private var retried = false

    fun sample(next: PreviewProgress?): Boolean {
        val last = previous
        previous = next
        if (next == null || last == null || last.session !== next.session || next.rendered != last.rendered) {
            retried = false
            stalled = 0
            return false
        }
        if (next.received <= last.received || retried) {
            stalled = 0
            return false
        }
        if (++stalled < 3) return false
        retried = true
        return true
    }
}
