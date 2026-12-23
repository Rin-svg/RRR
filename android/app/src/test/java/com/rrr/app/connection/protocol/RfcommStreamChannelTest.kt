package com.rrr.app.connection.protocol

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean

class RfcommStreamChannelTest {
    @Test
    fun exchangesLengthPrefixedFramesInBothDirections() = runBlocking {
        val phoneToPcInput = PipedInputStream()
        val phoneToPcOutput = PipedOutputStream(phoneToPcInput)
        val pcToPhoneInput = PipedInputStream()
        val pcToPhoneOutput = PipedOutputStream(pcToPhoneInput)
        val phone = RfcommStreamChannel(pcToPhoneInput, phoneToPcOutput)
        val pc = RfcommStreamChannel(phoneToPcInput, pcToPhoneOutput)

        try {
            val hello = RrrFrame(
                RrrMessageType.HELLO,
                sessionId = 0,
                sequence = 0u,
                payload = byteArrayOf(1, 1),
            )
            phone.send(hello)
            assertEquals(hello, pc.receive())

            val ready = RrrFrame(
                RrrMessageType.READY,
                sessionId = 7,
                sequence = 0u,
                payload = byteArrayOf(),
            )
            pc.send(ready)
            assertEquals(ready, phone.receive())
        } finally {
            phone.close()
            pc.close()
        }
    }

    @Test
    fun rejectsTruncatedAndInvalidLengthPrefixes() {
        val truncatedPrefix = RfcommStreamChannel(
            ByteArrayInputStream(byteArrayOf(0)),
            ByteArrayOutputStream(),
        )
        assertThrows(EOFException::class.java) {
            runBlocking { truncatedPrefix.receive() }
        }
        truncatedPrefix.close()

        val zeroLength = RfcommStreamChannel(
            ByteArrayInputStream(byteArrayOf(0, 0)),
            ByteArrayOutputStream(),
        )
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { zeroLength.receive() }
        }
        zeroLength.close()
    }

    @Test
    fun timedOutReceiveClosesTheStreamToUnblockItsReader() {
        val input = PipedInputStream()
        val pipeOutput = PipedOutputStream(input)
        val output = ByteArrayOutputStream()
        val ownerClosed = AtomicBoolean(false)
        val channel = RfcommStreamChannel(
            input = input,
            output = output,
            owner = java.io.Closeable {
                ownerClosed.set(true)
                input.close()
                pipeOutput.close()
            },
        )

        assertThrows(SocketTimeoutException::class.java) {
            runBlocking { channel.receive(timeoutMillis = 20) }
        }
        assertEquals(true, ownerClosed.get())
    }
}
