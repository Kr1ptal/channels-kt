package io.channels.core

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.longs.shouldBeLessThan
import io.kotest.matchers.shouldBe
import java.lang.management.ManagementFactory
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Steady-state paths must not allocate. Each case warms up until the JIT has compiled it, then counts the bytes the
 * thread allocated over many elements. A total below one byte per element leaves room for a one-off allocation (a JIT
 * or runtime artifact) while failing for any allocation per element, which is at least 16 bytes.
 */
class AllocationTest : FunSpec({
    test("broadcast offer and poll with state-change callbacks registered allocate nothing") {
        val broadcast = BroadcastChannel.mpscUnbounded<Any>()
        val first = broadcast.subscribe()
        val second = broadcast.subscribe()
        val callbacks = AtomicLong()
        first.notificationHandle.onStateChangeCallback { callbacks.incrementAndGet() }
        second.notificationHandle.onStateChangeCallback { callbacks.incrementAndGet() }

        val bytes = allocatedPerRun {
            broadcast.offer(ELEMENT)
            first.poll()
            second.poll()
        }

        bytes shouldBeLessThan ITERATIONS.toLong()
        // the callbacks really ran on every offer, so their loop was measured
        callbacks.get() shouldBe 2L * (WARMUP + ITERATIONS)
    }

    test("queue channel offer and poll with a state-change callback registered allocate nothing") {
        val channel = QueueChannel.mpscUnbounded<Any>()
        channel.notificationHandle.onStateChangeCallback { }

        val bytes = allocatedPerRun {
            channel.offer(ELEMENT)
            channel.poll()
        }

        bytes shouldBeLessThan ITERATIONS.toLong()
    }

    test("map, filter and mapNotNull poll allocate nothing") {
        val channel = QueueChannel.spscUnbounded<Any>()
        val receiver = channel.map { it }.filter { true }.mapNotNull { it }

        val bytes = allocatedPerRun {
            channel.offer(ELEMENT)
            receiver.poll()
        }

        bytes shouldBeLessThan ITERATIONS.toLong()
    }

    test("take allocates nothing when a platform thread parks for every element") {
        val channel = QueueChannel.mpscUnbounded<Any>()
        val elements = 20_000
        val warmup = 20_000
        val taken = AtomicLong()
        var consumerBytes = Long.MAX_VALUE
        val consumer = thread(isDaemon = true) {
            repeat(warmup) {
                channel.take()
                taken.incrementAndGet()
            }
            val start = threadAllocatedBytes()
            repeat(elements) {
                channel.take()
                taken.incrementAndGet()
            }
            consumerBytes = threadAllocatedBytes() - start
        }

        var producerBytes = 0L
        repeat(warmup + elements) { i ->
            // offer only once the consumer took the previous element and parked again, so every take parks
            while (taken.get() < i || consumer.state != Thread.State.WAITING) Thread.onSpinWait()
            val start = threadAllocatedBytes()
            channel.offer(ELEMENT)
            if (i >= warmup) producerBytes += threadAllocatedBytes() - start
        }
        consumer.join(10_000)

        consumerBytes shouldBeLessThan elements.toLong()
        producerBytes shouldBeLessThan elements.toLong()
    }
})

private val ELEMENT = Any()
private const val WARMUP = 200_000
private const val ITERATIONS = 1_000_000

private val THREADS = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

private fun threadAllocatedBytes(): Long = THREADS.currentThreadAllocatedBytes

private inline fun allocatedPerRun(run: () -> Unit): Long {
    repeat(WARMUP) { run() }
    val start = threadAllocatedBytes()
    repeat(ITERATIONS) { run() }
    return threadAllocatedBytes() - start
}
