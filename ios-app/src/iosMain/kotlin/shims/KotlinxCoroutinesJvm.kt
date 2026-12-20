// kotlinx.coroutines' runInterruptible is JVM only (it interrupts the blocked thread). On iOS the block runs on the
// given dispatcher; a cancelled caller stops waiting when the block returns (the blocks pass isCancelled checks).
// (OrcaHandy on iOS.)
package kotlinx.coroutines

import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

suspend fun <T> runInterruptible(context: CoroutineContext = EmptyCoroutineContext, block: () -> T): T =
    withContext(context) { block() }
