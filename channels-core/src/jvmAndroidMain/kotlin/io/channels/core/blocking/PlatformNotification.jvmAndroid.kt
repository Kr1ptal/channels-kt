package io.channels.core.blocking

import io.channels.core.ChannelState
import kotlinx.atomicfu.atomic
import java.util.concurrent.locks.LockSupport

/** JVM/Android state shared by all blocking waits on one notification handle. */
actual abstract class PlatformNotification protected actual constructor(actual val channelState: ChannelState) {
    // Spin, yield, and sleep waiters only watch the version; a parking waiter also registers its thread to be woken.
    private val stateVersion = atomic(0)
    private val parkedThread = atomic<Thread?>(null)

    protected actual fun signalPlatformStateChange() {
        stateVersion.incrementAndGet()

        // Incremented before reading the waiter, which registers before re-checking the version: no lost wake-up.
        val parked = parkedThread.value
        if (parked != null) LockSupport.unpark(parked)
    }

    /** Wait with a lock-free busy spin for data, closure, or a state-change signal. */
    fun waitWithBusySpin() {
        val startVersion = stateVersion.value
        while (
            channelState.isEmpty &&
            !channelState.isClosed &&
            stateVersion.value == startVersion
        ) {
            PlatformWaitStrategy.onSpinWait()
        }
    }

    /** Wait by yielding the current thread between state checks. */
    fun waitWithYield() {
        val startVersion = stateVersion.value
        while (
            channelState.isEmpty &&
            !channelState.isClosed &&
            stateVersion.value == startVersion
        ) {
            PlatformWaitStrategy.yieldThread()
        }
    }

    /**
     * Park until data, closure, or a state-change signal, allocating nothing. Only one thread may park on a handle at
     * a time, as a receiver has a single consumer; a second one fails with [IllegalStateException].
     */
    fun waitWithParking() {
        val startVersion = stateVersion.value
        if (!channelState.isEmpty || channelState.isClosed) return

        val current = Thread.currentThread()
        check(parkedThread.compareAndSet(null, current)) {
            "Only one parked receiver is supported per notification handle"
        }
        try {
            while (
                channelState.isEmpty &&
                !channelState.isClosed &&
                stateVersion.value == startVersion
            ) {
                if (Thread.interrupted()) throw InterruptedException()
                LockSupport.park(this)
            }
        } finally {
            parkedThread.compareAndSet(current, null)
        }
    }

    /** Wait by sleeping for [sleepNanos] between state checks. */
    fun waitWithSleep(sleepNanos: Long) {
        val startVersion = stateVersion.value
        while (
            channelState.isEmpty &&
            !channelState.isClosed &&
            stateVersion.value == startVersion
        ) {
            PlatformWaitStrategy.sleepNanos(sleepNanos)
        }
    }
}
