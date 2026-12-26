package io.channels.core

import io.channels.core.blocking.NotificationHandle
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

class CloseCauseTest : FunSpec({
    val factories = listOf<Pair<String, () -> Channel<Int>>>(
        "QueueChannel" to { QueueChannel.mpscUnbounded() },
        "OneShotChannel" to { OneShotChannel() },
    )

    factories.forEach { (name, newChannel) ->
        test("$name has no cause while open or after a normal close") {
            val channel = newChannel()
            channel.closeCause shouldBe null

            channel.close()
            channel.isClosed shouldBe true
            channel.closeCause shouldBe null
        }

        test("$name exposes the cause it was closed with") {
            val cause = IllegalStateException("failed")
            val channel = newChannel()
            channel.close(cause)

            channel.isClosed shouldBe true
            channel.closeCause shouldBeSameInstanceAs cause
            channel.offer(1) shouldBe false
        }

        test("$name keeps the outcome of the first close") {
            val cause = IllegalStateException("first")
            val failed = newChannel()
            failed.close(cause)
            failed.close(IllegalStateException("second"))
            failed.close()
            failed.closeCause shouldBeSameInstanceAs cause

            val completed = newChannel()
            completed.close()
            completed.close(cause)
            completed.closeCause shouldBe null
        }

        test("$name wakes a suspended receive when closed with a cause") {
            val cause = IllegalStateException("failed")
            val channel = newChannel()
            val result = async(start = CoroutineStart.UNDISPATCHED) { channel.receive() }

            channel.close(cause)

            result.await() shouldBe null
            channel.closeCause shouldBeSameInstanceAs cause
        }

        test("$name never shows a close without its cause, or a cause that changes") {
            val channels = List(20_000) { newChannel() }
            val closers = List(2) { closer ->
                launch(Dispatchers.Default) {
                    channels.forEach { it.close(IllegalStateException("closer $closer")) }
                }
            }
            val causes = async(Dispatchers.Default) {
                channels.map {
                    while (!it.isClosed) yield()
                    it.closeCause
                }
            }

            val seen = causes.await()
            closers.forEach { it.join() }

            seen.count { it == null } shouldBe 0
            channels.indices.count { channels[it].closeCause !== seen[it] } shouldBe 0
        }
    }

    test("remaining elements are delivered before a close with a cause ends consumption") {
        val cause = IllegalStateException("failed")
        val channel = QueueChannel.spscUnbounded<Int>()
        repeat(3) { channel.offer(it) }
        channel.close(cause)

        channel.poll() shouldBe 0
        channel.receive() shouldBe 1

        val elements = mutableListOf<Int>()
        channel.forEachSuspend { elements.add(it) }

        elements shouldBe listOf(2)
        channel.receive() shouldBe null
        channel.closeCause shouldBeSameInstanceAs cause
    }

    test("QueueChannel exposes the cause to its close callback") {
        val cause = IllegalStateException("failed")
        var seen: Throwable? = null
        lateinit var channel: QueueChannel<Int>
        channel = QueueChannel.spscUnbounded { seen = channel.closeCause }

        channel.close(cause)

        seen shouldBeSameInstanceAs cause
    }

    test("a consumed OneShotChannel is closed without a cause") {
        val channel = OneShotChannel(1)
        channel.poll() shouldBe 1
        channel.close(IllegalStateException("late"))

        channel.isClosed shouldBe true
        channel.closeCause shouldBe null
    }

    test("closing a OneShotChannel with a cause discards its pending element, as close() does") {
        val cause = IllegalStateException("failed")
        val channel = OneShotChannel(1)
        channel.close(cause)

        channel.poll() shouldBe null
        channel.size shouldBe 0
        channel.closeCause shouldBeSameInstanceAs cause
    }

    test("a Throwable element of a OneShotChannel is not a cause") {
        val channel = OneShotChannel<Throwable>(IllegalStateException("element"))

        channel.isClosed shouldBe false
        channel.closeCause shouldBe null
    }

    val operators = listOf<Pair<String, (ChannelReceiver<Int>) -> ChannelReceiver<Any>>>(
        "map" to { it.map { value -> value + 1 } },
        "mapNotNull" to { it.mapNotNull { value -> value } },
        "filter" to { it.filter { true } },
        "chain" to { it.map { value -> value + 1 }.filter { true }.mapNotNull { value -> value.toString() } },
    )
    operators.forEach { (name, wrap) ->
        test("$name returns its parent's cause") {
            val cause = IllegalStateException("failed")
            val channel = QueueChannel.spscUnbounded<Int>()
            val receiver = wrap(channel)
            receiver.closeCause shouldBe null

            channel.close(cause)
            receiver.closeCause shouldBeSameInstanceAs cause
        }
    }

    test("BroadcastChannel closes current and later subscribers with its cause") {
        val cause = IllegalStateException("failed")
        val channel = BroadcastChannel.mpscUnbounded<Int>()
        val before = List(2) { channel.subscribe() }
        channel.offer(1)

        channel.close(cause)
        channel.close(IllegalStateException("second"))
        val after = channel.subscribe()

        channel.closeCause shouldBeSameInstanceAs cause
        before.forEach {
            it.receive() shouldBe 1
            it.receive() shouldBe null
            it.closeCause shouldBeSameInstanceAs cause
        }
        after.isClosed shouldBe true
        after.closeCause shouldBeSameInstanceAs cause
    }

    test("BroadcastChannel closed normally gives its subscribers no cause") {
        val channel = BroadcastChannel.mpscUnbounded<Int>()
        val before = channel.subscribe()
        channel.close()

        channel.closeCause shouldBe null
        before.closeCause shouldBe null
        channel.subscribe().closeCause shouldBe null
    }

    test("a subscriber that closes its own receiver has no cause and affects nobody else") {
        val cause = IllegalStateException("failed")
        val channel = BroadcastChannel.mpscUnbounded<Int>()
        val leaving = channel.subscribe()
        val staying = channel.subscribe()

        leaving.close()
        channel.isClosed shouldBe false
        staying.isClosed shouldBe false

        channel.close(cause)
        leaving.closeCause shouldBe null
        staying.closeCause shouldBeSameInstanceAs cause
    }

    test("a subscriber racing with a close gets its cause") {
        val cause = IllegalStateException("failed")
        repeat(2_000) {
            val channel = BroadcastChannel.mpscUnbounded<Int>()
            val subscriber = async(Dispatchers.Default) { channel.subscribe() }
            val closer = async(Dispatchers.Default) { channel.close(cause) }
            awaitAll(subscriber, closer)

            subscriber.await().isClosed shouldBe true
            subscriber.await().closeCause shouldBeSameInstanceAs cause
        }
    }

    test("SubscriptionChannel operators return the parent's cause") {
        val cause = IllegalStateException("failed")
        val channel = BroadcastChannel.mpscUnbounded<Int>()
        val mapped = channel.map { it + 1 }.filter { true }.mapNotNull { it.toString() }
        val before = mapped.subscribe()

        channel.close(cause)

        before.closeCause shouldBeSameInstanceAs cause
        mapped.subscribe().closeCause shouldBeSameInstanceAs cause
    }

    test("asFlow emits the remaining elements and then throws the cause") {
        val cause = IllegalStateException("failed")
        val channel = QueueChannel.spscUnbounded<Int>()
        channel.offer(1)
        channel.offer(2)
        channel.close(cause)

        val elements = mutableListOf<Int>()
        val thrown = shouldThrow<IllegalStateException> { channel.asFlow().collect { elements.add(it) } }

        thrown.message shouldBe "failed"
        elements shouldBe listOf(1, 2)
    }

    test("asCoroutineReceiver delivers the remaining elements and then fails with the cause") {
        val channel = QueueChannel.spscUnbounded<Int>()
        channel.offer(1)
        channel.offer(2)
        channel.close(IllegalStateException("failed"))

        val elements = mutableListOf<Int>()
        val thrown = shouldThrow<IllegalStateException> {
            for (element in channel.asCoroutineReceiver()) elements.add(element)
        }

        thrown.message shouldBe "failed"
        elements shouldBe listOf(1, 2)
    }

    test("asFlow and asCoroutineReceiver complete normally without a cause") {
        QueueChannel.spscUnbounded<Int>().apply { close() }.asFlow().toList() shouldBe emptyList()
        QueueChannel.spscUnbounded<Int>().apply { close() }
            .asCoroutineReceiver().receiveCatching().exceptionOrNull() shouldBe null
    }

    test("a channel that only implements close() is closed without a cause") {
        val channel = CloseOnlyChannel()
        channel.close(IllegalStateException("dropped"))

        channel.isClosed shouldBe true
        channel.closeCause shouldBe null
    }
})

/** Implements only the members that have no default. */
private class CloseOnlyChannel : Channel<Int> {
    override val notificationHandle = NotificationHandle(this)
    override var isClosed = false
    override val size = 0

    override fun offer(element: Int) = false

    override fun poll(): Int? = null

    override fun close() {
        isClosed = true
    }
}
