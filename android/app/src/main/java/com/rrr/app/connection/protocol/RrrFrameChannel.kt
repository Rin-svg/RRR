package com.rrr.app.connection.protocol

import java.io.Closeable

interface RrrFrameChannel : Closeable {
    /** True when a cached datagram control frame can be retried byte-for-byte. */
    val supportsDatagramRetransmission: Boolean

    suspend fun send(frame: RrrFrame)

    suspend fun receive(timeoutMillis: Int? = null): RrrFrame
}
