package com.rrr.app.connection.protocol

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RrrSessionCipherTest {
    @Test
    fun matchesSharedDirectionalKeyAndGcmVector() {
        val vector = cryptoVector()
        val phone = RrrSessionCipher.fromPrk(
            vector.getString("prkHex").decodeHex(),
            vector.getString("sessionIdHex").decodeUnsignedInt(),
            SessionRole.PHONE,
        )
        phone.use {
            val sealed = it.seal(
                RrrMessageType.OPEN,
                vector.getString("plaintextHex").decodeHex(),
            )
            val header = RrrFrameCodec.encodeUdp(sealed).copyOf(RrrFrameCodec.HEADER_SIZE)

            assertEquals(0uL, sealed.sequence)
            assertEquals(
                vector.getString("sequenceZeroAadHeaderHex").decodeHex().toList(),
                header.toList(),
            )
            assertEquals(
                vector.getString("sequenceZeroCiphertextAndTagHex").decodeHex().toList(),
                sealed.payload.toList(),
            )
        }
    }

    @Test
    fun decryptsOnlyOnceAndDoesNotAdvanceOnInvalidTag() {
        val vector = cryptoVector()
        val prk = vector.getString("prkHex").decodeHex()
        val sessionId = vector.getString("sessionIdHex").decodeUnsignedInt()
        val phone = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE)
        val pc = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
        val original = phone.seal(RrrMessageType.OPEN, byteArrayOf(0x10))
        val tampered = original.copy(payload = original.payload.copyOf().apply {
            this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte()
        })

        assertThrows(SecurityException::class.java) { pc.open(tampered) }
        assertEquals(listOf(0x10.toByte()), pc.open(original).toList())
        assertThrows(SecurityException::class.java) { pc.open(original) }

        phone.close()
        pc.close()
    }

    @Test
    fun duplicateFramesCanBeIgnoredWithoutAdvancingSequence() {
        val vector = cryptoVector()
        val prk = vector.getString("prkHex").decodeHex()
        val sessionId = vector.getString("sessionIdHex").decodeUnsignedInt()
        val phone = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE)
        val pc = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
        val first = phone.seal(RrrMessageType.OPEN, byteArrayOf(1))
        val second = phone.seal(RrrMessageType.STATE, byteArrayOf(2))

        assertEquals(listOf(1.toByte()), pc.open(first).toList())
        assertEquals(null, pc.openIfFresh(first))
        assertEquals(listOf(2.toByte()), pc.openIfFresh(second)?.toList())

        phone.close()
        pc.close()
    }

    @Test
    fun usesIndependentKeysAndCountersForEachDirection() {
        val vector = cryptoVector()
        val prk = vector.getString("prkHex").decodeHex()
        val sessionId = vector.getString("sessionIdHex").decodeUnsignedInt()
        val phone = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE)
        val pc = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PC)
        val phoneToPc = phone.seal(RrrMessageType.OPEN, byteArrayOf(1))
        val pcToPhone = pc.seal(RrrMessageType.READY, byteArrayOf(2))

        assertEquals(0uL, phoneToPc.sequence)
        assertEquals(0uL, pcToPhone.sequence)
        assertEquals(listOf(1.toByte()), pc.open(phoneToPc).toList())
        assertEquals(listOf(2.toByte()), phone.open(pcToPhone).toList())

        phone.close()
        pc.close()
    }

    @Test
    fun rejectsUnprotectedTypesAndInvalidSessionIds() {
        val vector = cryptoVector()
        val prk = vector.getString("prkHex").decodeHex()
        val sessionId = vector.getString("sessionIdHex").decodeUnsignedInt()

        val phone = RrrSessionCipher.fromPrk(prk, sessionId, SessionRole.PHONE)
        phone.use {
            assertThrows(IllegalArgumentException::class.java) {
                it.seal(RrrMessageType.HELLO, byteArrayOf())
            }
            assertThrows(IllegalArgumentException::class.java) {
                it.seal(RrrMessageType.READY, byteArrayOf())
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            RrrSessionCipher.fromPrk(prk, 0, SessionRole.PHONE)
        }
    }

    private fun cryptoVector(): JSONObject {
        val input = requireNotNull(javaClass.classLoader?.getResourceAsStream("crypto-v1.json"))
        val vectors = JSONObject(input.bufferedReader().use { it.readText() }).getJSONArray("vectors")
        return (0 until vectors.length())
            .map { vectors.getJSONObject(it) }
            .first { it.getString("name") == "rrr-session-keys-and-open-aead" }
    }

    private fun String.decodeHex(): ByteArray {
        require(length % 2 == 0)
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    private fun String.decodeUnsignedInt(): Long =
        decodeHex().fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 0xff) }
}
