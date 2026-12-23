package com.rrr.app.connection.protocol

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

class RfcommStreamChannel(
    private val input: InputStream,
    private val output: OutputStream,
    private val owner: Closeable? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : Closeable {
    private val writeLock = Any()

    suspend fun send(frame: RrrFrame) {
        val encoded = RrrFrameCodec.encodeRfcomm(frame)
        withContext(ioDispatcher) {
            synchronized(writeLock) {
                output.write(encoded)
                output.flush()
            }
        }
    }

    suspend fun receive(): RrrFrame = withContext(ioDispatcher) {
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
