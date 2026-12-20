// androidx.activity's BackHandler on iOS: handlers stack up in BackStack, and the iOS root's back (the edge
// swipe, or its own back) calls the newest enabled one. (OrcaHandy on iOS.)
package androidx.activity.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import dev.skye.orcahandy.ios.BackStack

@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) {
    val current = rememberUpdatedState(onBack)
    val entry = remember { BackStack.Entry { current.value() } }
    SideEffect { entry.enabled = enabled }
    DisposableEffect(entry) {
        BackStack.add(entry)
        onDispose { BackStack.remove(entry) }
    }
}
