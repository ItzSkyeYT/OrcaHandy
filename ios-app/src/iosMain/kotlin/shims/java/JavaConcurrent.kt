@file:OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)

// java.util.concurrent on iOS, for the app's stores: each executor runs its work one at a time on a coroutine
// dispatcher, in order, as a single-thread executor does. (OrcaHandy on iOS.)
package java.util.concurrent

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

enum class TimeUnit(private val ms: Long) {
    NANOSECONDS(0), MICROSECONDS(0), MILLISECONDS(1), SECONDS(1_000), MINUTES(60_000), HOURS(3_600_000), DAYS(86_400_000);

    fun toMillis(value: Long): Long = when (this) {
        NANOSECONDS -> value / 1_000_000
        MICROSECONDS -> value / 1_000
        else -> value * ms
    }

    fun toNanos(value: Long): Long = when (this) {
        NANOSECONDS -> value
        MICROSECONDS -> value * 1_000
        else -> value * ms * 1_000_000
    }

    fun toSeconds(value: Long): Long = toMillis(value) / 1_000
}

class TimeoutException(message: String? = null) : Exception(message)

class ExecutionException(cause: Throwable?) : Exception(cause)

interface Future<T> {
    fun get(): T
    fun get(timeout: Long, unit: TimeUnit): T
    fun cancel(mayInterrupt: Boolean): Boolean
    val isDone: Boolean
    val isCancelled: Boolean
}

interface ScheduledFuture<T> : Future<T>

interface ThreadFactory {
    fun newThread(runnable: java.lang.Runnable): java.lang.Thread
}

interface Executor {
    fun execute(command: java.lang.Runnable)
}

interface ExecutorService : Executor {
    fun <T> submit(task: () -> T): Future<T>
    fun submit(task: java.lang.Runnable): Future<Unit>
    fun shutdown()
    fun shutdownNow(): List<java.lang.Runnable>
    fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean
    val isShutdown: Boolean
}

interface ScheduledExecutorService : ExecutorService {
    fun schedule(command: java.lang.Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*>
    fun <T> schedule(task: () -> T, delay: Long, unit: TimeUnit): ScheduledFuture<T>
    fun scheduleWithFixedDelay(command: java.lang.Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*>
    fun scheduleAtFixedRate(command: java.lang.Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*>
}

private class JobFuture<T>(private val job: Job, private val result: CompletableDeferred<T>) : ScheduledFuture<T> {
    override fun get(): T = runBlocking { result.await() }
    override fun get(timeout: Long, unit: TimeUnit): T = try {
        runBlocking { withTimeout(unit.toMillis(timeout).coerceAtLeast(1)) { result.await() } }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw TimeoutException("timed out")
    }

    override fun cancel(mayInterrupt: Boolean): Boolean {
        val wasRunning = !job.isCompleted
        job.cancel()
        result.cancel()
        return wasRunning
    }

    override val isDone: Boolean get() = result.isCompleted
    override val isCancelled: Boolean get() = result.isCancelled
}

/** One worker: tasks run one after another, in order, on [Dispatchers.Default] limited to one at a time. */
private class SerialExecutor : ScheduledExecutorService {
    private val job = SupervisorJob()
    private val scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + job)
    private var down = false

    private fun <T> launchTask(delayMs: Long, task: () -> T): ScheduledFuture<T> {
        val result = CompletableDeferred<T>()
        val launched = scope.launch {
            if (delayMs > 0) delay(delayMs)
            try {
                result.complete(task())
            } catch (error: Throwable) {
                result.completeExceptionally(ExecutionException(error))
            }
        }
        return JobFuture(launched, result)
    }

    override fun execute(command: java.lang.Runnable) {
        if (down) throw RejectedExecutionException("shut down")
        scope.launch { runCatching { command.run() } }
    }

    override fun <T> submit(task: () -> T): Future<T> = launchTask(0, task)
    override fun submit(task: java.lang.Runnable): Future<Unit> = launchTask(0) { task.run() }
    override fun schedule(command: java.lang.Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*> = launchTask(unit.toMillis(delay)) { command.run() }
    override fun <T> schedule(task: () -> T, delay: Long, unit: TimeUnit): ScheduledFuture<T> = launchTask(unit.toMillis(delay), task)

    override fun scheduleWithFixedDelay(command: java.lang.Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*> {
        val result = CompletableDeferred<Unit>()
        val launched = scope.launch {
            delay(unit.toMillis(initialDelay))
            while (isActive) {
                runCatching { command.run() }
                delay(unit.toMillis(delay))
            }
        }
        return JobFuture(launched, result)
    }

    override fun scheduleAtFixedRate(command: java.lang.Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*> =
        scheduleWithFixedDelay(command, initialDelay, period, unit)

    override fun shutdown() {
        down = true
    }

    override fun shutdownNow(): List<java.lang.Runnable> {
        down = true
        scope.cancel()
        return emptyList()
    }

    override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean = true
    override val isShutdown: Boolean get() = down
}

class RejectedExecutionException(message: String?) : Exception(message)

object Executors {
    fun newSingleThreadExecutor(): ExecutorService = SerialExecutor()
    fun newSingleThreadExecutor(@Suppress("UNUSED_PARAMETER") factory: (java.lang.Runnable) -> java.lang.Thread): ExecutorService = SerialExecutor()
    fun newSingleThreadScheduledExecutor(): ScheduledExecutorService = SerialExecutor()
    fun newSingleThreadScheduledExecutor(@Suppress("UNUSED_PARAMETER") factory: (java.lang.Runnable) -> java.lang.Thread): ScheduledExecutorService = SerialExecutor()
    fun newCachedThreadPool(): ExecutorService = SerialExecutor()
    fun newCachedThreadPool(@Suppress("UNUSED_PARAMETER") factory: (java.lang.Runnable) -> java.lang.Thread): ExecutorService = SerialExecutor()
    fun newFixedThreadPool(@Suppress("UNUSED_PARAMETER") n: Int): ExecutorService = SerialExecutor()
}

/** Not locked: the stores that use it on iOS touch it from one worker. */
class ConcurrentHashMap<K, V> : MutableMap<K, V> by HashMap<K, V>() {
    fun putIfAbsent(key: K, value: V): V? = get(key) ?: run { put(key, value); null }

    companion object {
        /** ConcurrentHashMap.newKeySet(): a set, locked for the few threads that touch it. */
        fun <T> newKeySet(): MutableSet<T> = LockedSet()
    }
}

private class LockedSet<T> : MutableSet<T> {
    private val lock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val items = HashSet<T>()
    override val size: Int get() = kotlinx.atomicfu.locks.synchronized(lock) { items.size }
    override fun isEmpty(): Boolean = size == 0
    override fun contains(element: T): Boolean = kotlinx.atomicfu.locks.synchronized(lock) { element in items }
    override fun containsAll(elements: Collection<T>): Boolean = kotlinx.atomicfu.locks.synchronized(lock) { items.containsAll(elements) }
    override fun add(element: T): Boolean = kotlinx.atomicfu.locks.synchronized(lock) { items.add(element) }
    override fun addAll(elements: Collection<T>): Boolean = kotlinx.atomicfu.locks.synchronized(lock) { items.addAll(elements) }
    override fun remove(element: T): Boolean = kotlinx.atomicfu.locks.synchronized(lock) { items.remove(element) }
    override fun removeAll(elements: Collection<T>): Boolean = kotlinx.atomicfu.locks.synchronized(lock) { items.removeAll(elements.toSet()) }
    override fun retainAll(elements: Collection<T>): Boolean = kotlinx.atomicfu.locks.synchronized(lock) { items.retainAll(elements.toSet()) }
    override fun clear() = kotlinx.atomicfu.locks.synchronized(lock) { items.clear() }
    override fun iterator(): MutableIterator<T> = kotlinx.atomicfu.locks.synchronized(lock) { HashSet(items) }.iterator()
}

class CopyOnWriteArrayList<E> : MutableList<E> by ArrayList<E>()

class CountDownLatch(count: Int) {
    private val done = CompletableDeferred<Unit>()
    private var left = count

    fun countDown() {
        if (--left <= 0) done.complete(Unit)
    }

    fun await(timeout: Long, unit: TimeUnit): Boolean = runCatching {
        runBlocking { withTimeout(unit.toMillis(timeout).coerceAtLeast(1)) { done.await() } }
    }.isSuccess

    val count: Long get() = left.coerceAtLeast(0).toLong()
}
