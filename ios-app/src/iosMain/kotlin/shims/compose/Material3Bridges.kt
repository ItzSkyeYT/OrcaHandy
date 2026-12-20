// Calls Android's screens make with the newer Jetpack Material 3 signatures, bridged to Compose Multiplatform's
// Material 3 1.10.0-alpha05 (an older Jetpack line): same behaviour, the arguments in the order CMP takes them.
package androidx.compose.material3

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Jetpack's newer (value, steps, valueRange) order; CMP's third parameter is onValueChangeFinished. */
@Composable
fun rememberSliderState(value: Float, steps: Int, valueRange: ClosedFloatingPointRange<Float>): SliderState =
    rememberSliderState(value, steps, null, valueRange)

/** A state slider that also reports each change, as Jetpack's newer Slider(state, onValueChange) does. */
@Composable
fun Slider(state: SliderState, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    state.onValueChange = onValueChange
    Slider(state = state, modifier = modifier, enabled = enabled)
}
