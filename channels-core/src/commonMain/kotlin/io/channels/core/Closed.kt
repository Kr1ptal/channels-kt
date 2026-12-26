package io.channels.core

/** Terminal channel state. Holding the cause in the state itself publishes both atomically. */
internal class Closed(val cause: Throwable?)
