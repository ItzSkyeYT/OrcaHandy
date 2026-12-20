@file:OptIn(kotlin.concurrent.atomics.ExperimentalAtomicApi::class)

// java.util.concurrent.atomic on Kotlin's own atomics (OrcaHandy on iOS).
package java.util.concurrent.atomic

import kotlin.concurrent.atomics.AtomicBoolean as KBoolean
import kotlin.concurrent.atomics.AtomicInt as KInt
import kotlin.concurrent.atomics.AtomicLong as KLong
import kotlin.concurrent.atomics.AtomicReference as KReference
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch

class AtomicBoolean(initial: Boolean = false) {
    private val value = KBoolean(initial)
    fun get(): Boolean = value.load()
    fun set(v: Boolean) = value.store(v)
    fun getAndSet(v: Boolean): Boolean = value.exchange(v)
    fun compareAndSet(expect: Boolean, update: Boolean): Boolean = value.compareAndSet(expect, update)
}

class AtomicInteger(initial: Int = 0) {
    private val value = KInt(initial)
    fun get(): Int = value.load()
    fun set(v: Int) = value.store(v)
    fun incrementAndGet(): Int = value.incrementAndFetch()
    fun decrementAndGet(): Int = value.decrementAndFetch()
    fun getAndIncrement(): Int = value.fetchAndAdd(1)
    fun addAndGet(delta: Int): Int = value.addAndFetch(delta)
    fun getAndSet(v: Int): Int = value.exchange(v)
    fun compareAndSet(expect: Int, update: Int): Boolean = value.compareAndSet(expect, update)
    override fun toString(): String = get().toString()
}

class AtomicLong(initial: Long = 0) {
    private val value = KLong(initial)
    fun get(): Long = value.load()
    fun set(v: Long) = value.store(v)
    fun incrementAndGet(): Long = value.incrementAndFetch()
    fun addAndGet(delta: Long): Long = value.addAndFetch(delta)
    fun getAndSet(v: Long): Long = value.exchange(v)
    fun compareAndSet(expect: Long, update: Long): Boolean = value.compareAndSet(expect, update)
}

class AtomicReference<T>(initial: T) {
    private val value = KReference(initial)
    fun get(): T = value.load()
    fun set(v: T) = value.store(v)
    fun getAndSet(v: T): T = value.exchange(v)
    fun compareAndSet(expect: T, update: T): Boolean = value.compareAndSet(expect, update)
}
