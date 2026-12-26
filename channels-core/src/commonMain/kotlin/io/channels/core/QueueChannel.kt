package io.channels.core

import io.channels.core.blocking.NotificationHandle
import kotlinx.atomicfu.atomic
import kotlin.jvm.JvmOverloads

/**
 * A [Queue]-based [Channel].
 * */
class QueueChannel<T : Any>(
    private val queue: Queue<T>,
    private val onClose: () -> Unit = {},
) : Channel<T> {
    private val closed = atomic<Closed?>(null)

    override val notificationHandle = NotificationHandle(this)

    override fun offer(element: T): Boolean {
        if (!isClosed && queue.offer(element)) {
            notificationHandle.signalStateChange()
            return true
        }

        return false
    }

    override fun close() = close(null)

    override fun close(cause: Throwable?) {
        if (closed.compareAndSet(null, Closed(cause))) {
            onClose.invoke()
            notificationHandle.signalStateChange()
        }
    }

    override fun poll(): T? {
        return queue.poll()
    }

    override val isClosed: Boolean
        get() = closed.value != null

    override val closeCause: Throwable?
        get() = closed.value?.cause

    override val size: Int
        get() = queue.size

    companion object {
        /**
         * Returns a [QueueChannel] that uses an unbounded MPSC (multiple-producer, single-consumer) queue.
         * */
        @JvmOverloads
        fun <T : Any> mpscUnbounded(onClose: () -> Unit = {}): QueueChannel<T> {
            return QueueChannel(DefaultQueueFactory.mpscUnbounded(), onClose)
        }

        /**
         * Returns a [QueueChannel] that uses an MPSC (multiple-producer, single-consumer) queue with a bounded
         * capacity.
         * */
        @JvmOverloads
        fun <T : Any> mpscBounded(capacity: Int, onClose: () -> Unit = {}): QueueChannel<T> {
            return QueueChannel(DefaultQueueFactory.mpscBounded(capacity), onClose)
        }

        /**
         * Returns a [QueueChannel] that uses an unbounded SPSC (single-producer, single-consumer) queue.
         * */
        @JvmOverloads
        fun <T : Any> spscUnbounded(onClose: () -> Unit = {}): QueueChannel<T> {
            return QueueChannel(DefaultQueueFactory.spscUnbounded(), onClose)
        }

        /**
         * Returns a [QueueChannel] that uses an SPSC (single-producer, single-consumer) queue with a bounded
         * capacity.
         * */
        @JvmOverloads
        fun <T : Any> spscBounded(capacity: Int, onClose: () -> Unit = {}): QueueChannel<T> {
            return QueueChannel(DefaultQueueFactory.spscBounded(capacity), onClose)
        }
    }
}
