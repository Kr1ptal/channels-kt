package io.channels.core.blocking

import io.channels.core.ChannelState
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class NotificationHandleTest : FunSpec({
    val waits =
        listOf<Pair<String, (NotificationHandle) -> Unit>>(
            "busy spin" to NotificationHandle::waitWithBusySpin,
            "yield" to NotificationHandle::waitWithYield,
            "parking" to NotificationHandle::waitWithParking,
            "sleep" to { it.waitWithSleep(100_000) },
        )

    waits.forEach { (name, wait) ->
        test("$name wait observes a state change when the channel is still empty") {
            val state = EmptyChannelState()
            val handle = NotificationHandle(state)
            val returned = CountDownLatch(1)
            val waiter = thread(isDaemon = true) {
                wait(handle)
                returned.countDown()
            }

            try {
                state.checked.await(5, TimeUnit.SECONDS) shouldBe true

                handle.signalStateChange()

                returned.await(5, TimeUnit.SECONDS) shouldBe true
            } finally {
                state.closed = true
                handle.signalStateChange()
                waiter.join(5_000)
            }
        }
    }

    test("interrupting a parked wait throws InterruptedException") {
        val state = EmptyChannelState()
        val handle = NotificationHandle(state)
        val thrown = CompletableFuture<Throwable?>()
        val waiter = thread(isDaemon = true) {
            thrown.complete(runCatching { handle.waitWithParking() }.exceptionOrNull())
        }

        awaitParked(waiter)
        waiter.interrupt()

        thrown.get(5, TimeUnit.SECONDS).shouldBeInstanceOf<InterruptedException>()
    }

    test("a second thread parking on the same handle is refused while the first stays parked") {
        val state = EmptyChannelState()
        val handle = NotificationHandle(state)
        val firstReturned = CountDownLatch(1)
        val first = thread(isDaemon = true) {
            handle.waitWithParking()
            firstReturned.countDown()
        }

        try {
            awaitParked(first)

            // on another thread, so a wait that is not refused fails the test by timing out instead of hanging it
            val second = CompletableFuture<Throwable?>()
            thread(isDaemon = true) { second.complete(runCatching { handle.waitWithParking() }.exceptionOrNull()) }
            second.get(5, TimeUnit.SECONDS).shouldBeInstanceOf<IllegalStateException>()

            // the refused waiter must not have unregistered the parked one: a signal still wakes it
            first.state shouldBe Thread.State.WAITING
            handle.signalStateChange()
            firstReturned.await(5, TimeUnit.SECONDS) shouldBe true
        } finally {
            state.closed = true
            handle.signalStateChange()
            first.join(5_000)
        }
    }
})

private fun awaitParked(thread: Thread) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (thread.state != Thread.State.WAITING) {
        check(System.nanoTime() < deadline) { "${thread.name} did not park" }
        Thread.onSpinWait()
    }
}

private class EmptyChannelState : ChannelState {
    val checked = CountDownLatch(1)

    @Volatile
    var closed = false

    override val isClosed: Boolean
        get() = closed

    override val size: Int
        get() {
            checked.countDown()
            return 0
        }
}
