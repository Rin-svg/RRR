package com.rrr.app.connection.protocol

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.io.IOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class RfcommStreamChannel(
    private val input: InputStream,
    private val output: OutputStream,
    private val owner: Closeable? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : RrrFrameChannel {
    override val supportsDatagramRetransmission: Boolean = false

    private val writeLock = Any()

    override suspend fun send(frame: RrrFrame) {
        val encoded = RrrFrameCodec.encodeRfcomm(frame)
        runInterruptible(ioDispatcher) {
            synchronized(writeLock) {
                output.write(encoded)
                output.flush()
            }
        }
    }

    override suspend fun receive(timeoutMillis: Int?): RrrFrame {
        require(timeoutMillis == null || timeoutMillis > 0) {
            "Receive timeout must be positive"
        }
        if (timeoutMillis == null) {
            return readFrame()
        }

        val timedOut = AtomicBoolean(false)
        val timeoutCloser = CoroutineScope(currentCoroutineContext() + Dispatchers.IO).launch {
            delay(timeoutMillis.toLong())
            timedOut.set(true)
            close()
        }
        try {
            return readFrame()
        } catch (exception: IOException) {
            if (timedOut.get()) {
                throw SocketTimeoutException("RFCOMM receive timed out").also {
                    it.initCause(exception)
                }
            }
            throw exception
        } finally {
            timeoutCloser.cancelAndJoin()
        }
    }

    private suspend fun readFrame(): RrrFrame = runInterruptible(ioDispatcher) {
        val high = input.readRequiredByte()
        val low = input.readRequiredByte()
        val messageSize = (high shl 8) or low
        if (messageSize !in RrrFrameCodec.HEADER_SIZE..RrrFrameCodec.MAX_MESSAGE_SIZE) {
            throw RrrProtocolException("Invalid RFCOMM message length")
        }

        val encoded = ByteArray(messageSize)
        input.readFully(encoded)
        RrrFrameCodec.decodeUdp(encoded)
    }

    override fun close() {
        if (owner != null) {
            owner.close()
            return
        }
        try {
            input.close()
        } finally {
            output.close()
        }
    }

    private fun InputStream.readRequiredByte(): Int {
        val value = read()
        if (value < 0) {
            throw EOFException("RFCOMM stream ended before the next frame")
        }
        return value
    }

    private fun InputStream.readFully(destination: ByteArray) {
        var offset = 0
        while (offset < destination.size) {
            val count = read(destination, offset, destination.size - offset)
            if (count < 0) {
                throw EOFException("RFCOMM stream ended in the middle of a frame")
            }
            if (count == 0) {
                val value = readRequiredByte()
                destination[offset] = value.toByte()
                offset++
            } else {
                offset += count
            }
        }
    }
}
