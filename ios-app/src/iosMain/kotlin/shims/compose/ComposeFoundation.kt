// androidx.compose.foundation's Android-only modifiers, on iOS.
package androidx.compose.foundation

import androidx.compose.ui.Modifier

/** Android's back gesture starts at the screen's sides; iOS's own edge swipe is the root's. */
fun Modifier.systemGestureExclusion(): Modifier = this
