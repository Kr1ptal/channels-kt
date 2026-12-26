package io.channels.core

import io.channels.core.blocking.NotificationHandle
import kotlinx.atomicfu.atomic
import kotlin.jvm.JvmOverloads

/**
 * A [Channel] that can send / receive a single element. After the element is sent and received, the channel is closed
 * and cannot be used again.
 * */
class OneShotChannel<T : Any> @JvmOverloads constructor(value: T? = null) : Channel<T> {
    private val state = atomic<Any?>(value)

    override val notificationHandle = NotificationHandle(this)

    override fun offer(element: T): Boolean {
        if (state.compareAndSet(null, element)) {
            notificationHandle.signalStateChange()
            return true
        }
        return false
    }

    override fun close() = close(null)

    /** Closes the channel with [cause]. Like [close], this discards an element that was not received yet. */
    override fun close(cause: Throwable?) {
        val closed = Closed(cause)
        while (true) {
            val current = state.value
            if (current is Closed) return
            if (state.compareAndSet(current, closed)) {
                notificationHandle.signalStateChange()
                return
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    override fun poll(): T? {
        while (true) {
            val current = state.value
            if (current == null || current is Closed) {
                return null
            }
            if (state.compareAndSet(current, CONSUMED)) {
                return current as T
            }
        }
    }

    override val isClosed: Boolean
        get() = state.value is Closed

    override val closeCause: Throwable?
        get() = (state.value as? Closed)?.cause

    override val size: Int
        get() {
            val ret = state.value
            return if (ret == null || ret is Closed) 0 else 1
        }

    companion object {
        private val CONSUMED = Closed(null)
    }
}
