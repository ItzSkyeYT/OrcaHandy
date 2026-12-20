@file:OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)

// java.lang.Class, for `Foo::class.java` in Android's screens (OrcaHandy on iOS).
package java.lang

import kotlin.reflect.KClass
import kotlinx.coroutines.launch

class Class<T : Any>(val kotlin: KClass<T>) {
    val simpleName: String? get() = kotlin.simpleName
}

fun interface Runnable {
    fun run()
}

class InterruptedException(message: String? = null) : Exception(message)

/**
 * A thread made by an executor's thread factory (`Thread(it, "name").apply { isDaemon = true }`): on iOS the
 * executor runs the work on a coroutine dispatcher, so this only carries the runnable and its name.
 */
class Thread(val runnable: Runnable, val name: String = "thread") {
    var isDaemon: Boolean = false
    var priority: Int = 5

    fun start() {
        kotlinx.coroutines.GlobalScope.launch(kotlinx.coroutines.Dispatchers.Default) { runnable.run() }
    }

    fun interrupt() = Unit

    companion object {
        fun sleep(ms: Long) {
            platform.posix.usleep((ms * 1000).toUInt())
        }

        fun currentThread(): Thread = Thread(Runnable {}, "current")
    }
}
