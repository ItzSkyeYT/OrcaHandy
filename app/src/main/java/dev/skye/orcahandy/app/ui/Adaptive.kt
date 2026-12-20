package dev.skye.orcahandy.app.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** The window facts screens adapt to. Portrait phones are narrow and tall; landscape phones are wide and short. */
@Immutable
data class WindowShape(val width: Dp, val height: Dp) {
    /** Room for two panes or a grid: landscape phones, foldables, tablets. */
    val isWide: Boolean get() = width >= 600.dp

    /** Too short for large collapsing headers or a tall hero: landscape phones. */
    val isShort: Boolean get() = height < 480.dp

    /** A phone on its side: height is what's short, so the tabs go to the side and what can sits beside, not under. */
    val isPhoneOnItsSide: Boolean get() = isWide && isShort

    /** Clearly wider than tall, a phone on its side or a tablet: a page with two parts shows them side by side. */
    val hasTwoColumns: Boolean get() = isWide && width > height * 1.15f
}

@Composable
fun rememberWindowShape(): WindowShape {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    return remember(size, density) {
        with(density) { WindowShape(size.width.toDp(), size.height.toDp()) }
    }
}

/** Side padding that keeps content at most [maxContentWidth] wide and centred. */
fun centeredSidePadding(availableWidth: Dp, maxContentWidth: Dp = 720.dp, minimum: Dp = 16.dp): Dp =
    maxOf(minimum, (availableWidth - maxContentWidth) / 2)

/** A title bar's height: lower on a phone on its side, where every bit of height counts. */
@Composable
fun barHeight(): Dp = if (rememberWindowShape().isShort) 52.dp else 64.dp

/**
 * A Scaffold's padding without its bottom: a list then runs to the screen's edge (behind the gesture bar
 * and the tab bar) and puts that bottom inside ([insideEdges]), so its last row still scrolls clear.
 *
 * Both are read when the page is laid out, not when it is composed: the edges move when the phone turns, and a page
 * that had copied them kept the old ones, its rows under the title and the side tabs (seen in Files).
 */
fun PaddingValues.withoutBottom(): PaddingValues = Edges(this, top = true)

/** A list's inside: [side] and [top] of its own, and [bottom] on top of what [this] Scaffold's padding has there. */
fun PaddingValues.insideEdges(side: Dp, top: Dp, bottom: Dp): PaddingValues = Edges(this, top = false, side, top, bottom)

@Immutable
private data class Edges(val of: PaddingValues, val top: Boolean, val side: Dp = 0.dp, val above: Dp = 0.dp, val below: Dp? = null) : PaddingValues {
    override fun calculateTopPadding() = if (top) of.calculateTopPadding() else above
    override fun calculateLeftPadding(layoutDirection: LayoutDirection) = if (top) of.calculateLeftPadding(layoutDirection) else side
    override fun calculateRightPadding(layoutDirection: LayoutDirection) = if (top) of.calculateRightPadding(layoutDirection) else side
    override fun calculateBottomPadding() = below?.let { it + of.calculateBottomPadding() } ?: 0.dp
}
