package dev.skye.orcahandy.core

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.concurrent.Volatile

/*
 * Thread-safe collections for shared code (shared core, 12 Dec), standing in for Java's
 * CopyOnWriteArrayList and ConcurrentHashMap with only what the gateways use. ConcurrentTest checks them.
 */

/** Listeners, copy-on-write: iterating sees a snapshot, so a listener may add or remove listeners. */
class ListenerList<T> : Iterable<T> {
    private val lock = SynchronizedObject()

    @Volatile
    private var items: List<T> = emptyList()

    operator fun plusAssign(item: T) {
        synchronized(lock) { items = items + item }
    }

    /** Removes the first occurrence, as CopyOnWriteArrayList.remove does. */
    operator fun minusAssign(item: T) {
        synchronized(lock) { items = items - item }
    }

    fun clear() {
        synchronized(lock) { items = emptyList() }
    }

    val size: Int get() = items.size

    fun isEmpty(): Boolean = items.isEmpty()

    override fun iterator(): Iterator<T> = items.iterator()
}

/** A map behind one lock. Views ([keys], [values]) are snapshots. */
class LockedMap<K, V> {
    private val lock = SynchronizedObject()
    private val map = HashMap<K, V>()

    operator fun get(key: K): V? = synchronized(lock) { map[key] }

    operator fun set(key: K, value: V) {
        synchronized(lock) { map[key] = value }
    }

    fun remove(key: K): V? = synchronized(lock) { map.remove(key) }

    fun putIfAbsent(key: K, value: V): V? = synchronized(lock) { map[key] ?: run { map[key] = value; null } }

    fun containsKey(key: K): Boolean = synchronized(lock) { map.containsKey(key) }

    fun removeIf(predicate: (K, V) -> Boolean) {
        synchronized(lock) { map.entries.removeAll { predicate(it.key, it.value) } }
    }

    fun replaceAll(transform: (K, V) -> V) {
        synchronized(lock) { for (entry in map.entries) entry.setValue(transform(entry.key, entry.value)) }
    }

    fun clear() {
        synchronized(lock) { map.clear() }
    }

    val size: Int get() = synchronized(lock) { map.size }
    val keys: Set<K> get() = synchronized(lock) { map.keys.toSet() }
    val values: List<V> get() = synchronized(lock) { map.values.toList() }
}
