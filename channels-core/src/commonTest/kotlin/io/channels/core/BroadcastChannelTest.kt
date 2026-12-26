package io.channels.core

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

class BroadcastChannelTest : FunSpec({
    test("elements are broadcast to all subscribers") {
        val channel = BroadcastChannel.mpscBounded<String>(2)
        val receiver1 = channel.subscribe()
        val receiver2 = channel.subscribe()

        channel.offer("hello") shouldBe true
        channel.offer("world") shouldBe true

        receiver1.poll() shouldBe "hello"
        receiver1.poll() shouldBe "world"
        receiver2.poll() shouldBe "hello"
        receiver2.poll() shouldBe "world"
    }

    test("offer returns false when no subscribers") {
        val channel = BroadcastChannel.mpscBounded<String>(2)
        channel.offer("hello") shouldBe false
    }

    test("offer returns true if at least one subscriber accepts") {
        val channel = BroadcastChannel.mpscBounded<String>(1)
        val receiver1 = channel.subscribe()
        val receiver2 = channel.subscribe()

        channel.offer("hello") shouldBe true
        receiver1.poll() shouldBe "hello"

        // receiver2's queue is full, receiver1 is empty
        channel.offer("world") shouldBe true
        // both receivers are full
        channel.offer("full") shouldBe false

        receiver1.poll() shouldBe "world"
        receiver2.poll() shouldBe "hello"
    }

    test("closing broadcast channel closes all subscribers") {
        val channel = BroadcastChannel.mpscBounded<String>(2)
        val receiver1 = channel.subscribe()
        val receiver2 = channel.subscribe()

        channel.offer("hello")
        channel.close()

        receiver1.poll() shouldBe "hello"
        receiver1.poll() shouldBe null
        receiver2.poll() shouldBe "hello"
        receiver2.poll() shouldBe null

        receiver1.isClosed shouldBe true
        receiver2.isClosed shouldBe true
    }

    test("new subscribers after close are immediately closed") {
        val channel = BroadcastChannel.mpscBounded<String>(2)
        channel.close()

        val receiver = channel.subscribe()
        receiver.isClosed shouldBe true
        receiver.poll() shouldBe null
    }

    test("unsubscribe removes receiver") {
        val channel = BroadcastChannel.mpscBounded<String>(2)
        val receiver1 = channel.subscribe()
        val receiver2 = channel.subscribe()

        channel.size shouldBe 2

        receiver1.close()
        channel.size shouldBe 1

        channel.offer("hello") shouldBe true
        receiver1.poll() shouldBe null
        receiver2.poll() shouldBe "hello"
    }

    test("concurrent subscribe/unsubscribe is thread-safe") {
        val channel = BroadcastChannel.spscUnbounded<String>()
        val mutex = Mutex()
        val receivers = ArrayList<ChannelReceiver<String>>()
        val receiver = channel.subscribe()

        val subscriberThread = launch(Dispatchers.Default) {
            repeat(100) {
                mutex.withLock<Unit> { receivers.add(channel.subscribe()) }
                delay(1)
            }
        }

        val unsubscriberThread = launch(Dispatchers.Default) {
            while (subscriberThread.isActive) {
                mutex.withLock<Unit> { receivers.removeFirstOrNull()?.close() }
                delay(1)
            }
        }

        // Continuously offer while subscriptions change
        repeat(100) {
            channel.offer("msg$it")
            delay(1)
        }

        subscriberThread.join()
        unsubscriberThread.join()

        repeat(100) {
            receiver.poll() shouldBe "msg$it"
        }
    }

    test("close returns after concurrent subscribes and closes every subscriber") {
        repeat(200) {
            val channel = BroadcastChannel.mpscUnbounded<String>()
            val receivers = List(4) {
                async(Dispatchers.Default) { List(50) { channel.subscribe() } }
            }.awaitAll().flatten()

            closeWithTimeout(channel)

            receivers.count { !it.isClosed } shouldBe 0
            channel.size shouldBe 0
        }
    }

    test("close racing with concurrent subscribes closes every subscriber") {
        repeat(500) {
            val channel = BroadcastChannel.mpscUnbounded<String>()
            val subscribers = List(4) {
                async(Dispatchers.Default) { List(20) { channel.subscribe() } }
            }

            closeWithTimeout(channel)

            subscribers.awaitAll().flatten().count { !it.isClosed } shouldBe 0
            channel.size shouldBe 0
        }
    }

    test("unbounded channel accepts all offers for all subscribers") {
        val channel = BroadcastChannel.mpscUnbounded<String>()
        val receiver1 = channel.subscribe()
        val receiver2 = channel.subscribe()

        repeat(1000) {
            channel.offer("item$it") shouldBe true
        }

        repeat(1000) {
            receiver1.poll() shouldBe "item$it"
            receiver2.poll() shouldBe "item$it"
        }
    }
})

/** Closes [channel] outside the test's scope, so that a close that never returns fails the test instead of hanging it. */
private suspend fun closeWithTimeout(channel: BroadcastChannel<*>) {
    val closing = CoroutineScope(Dispatchers.Default).launch { channel.close() }
    withTimeout(5_000) { closing.join() }
}
