package io.github.agy.app.runtime

import java.util.ArrayDeque

data class LogEntry(
    val at: Long,
    val stream: String,
    val text: String
) {
    fun toMap(): Map<String, Any?> = mapOf(
        "at" to at,
        "stream" to stream,
        "text" to text
    )
}

/** Bounded log so a chatty agent cannot exhaust memory. */
class LogRingBuffer(private val capacity: Int = 2000) {
    private val deque = ArrayDeque<LogEntry>(capacity)
    private val lock = Any()

    fun add(stream: String, text: String) {
        val entry = LogEntry(System.currentTimeMillis(), stream, text)
        synchronized(lock) {
            if (deque.size >= capacity) deque.removeFirst()
            deque.addLast(entry)
        }
    }

    fun snapshot(limit: Int): List<LogEntry> = synchronized(lock) {
        if (limit <= 0 || limit >= deque.size) deque.toList()
        else deque.toList().takeLast(limit)
    }

    fun clear() = synchronized(lock) { deque.clear() }
}
