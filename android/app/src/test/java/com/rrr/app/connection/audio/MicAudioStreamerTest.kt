package com.rrr.app.connection.audio

import com.rrr.app.connection.protocol.RrrSessionCipher
import com.rrr.app.connection.protocol.SessionRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class MicAudioStreamerTest {
    @Test
    fun frameSizeMatches10msAt48kHzMono16Bit() {
        assertEquals(45801, MicAudioStreamer.DEFAULT_PORT)
        assertEquals(48_000, MicAudioStreamer.SAMPLE_RATE_HZ)
        assertEquals(480, MicAudioStreamer.FRAME_SAMPLES)
        assertEquals(960, MicAudioStreamer.FRAME_BYTES)
        assertEquals(4, MicAudioStreamer.SESSION_ID_BYTES)
        assertEquals(8, MicAudioStreamer.HEADER_BYTES)
        assertEquals(16, MicAudioStreamer.TAG_BYTES)
        assertEquals(984, MicAudioStreamer.PACKET_BYTES)
    }

    @Test
    fun writesLittleEndianSessionIdAndSequenceHeader() {
        val packet = ByteArray(MicAudioStreamer.PACKET_BYTES)
        MicAudioStreamer.writeHeader(packet, 0x11223344L, 0x01020304)
        assertEquals(0x44.toByte(), packet[0])
        assertEquals(0x33.toByte(), packet[1])
        assertEquals(0x22.toByte(), packet[2])
        assertEquals(0x11.toByte(), packet[3])
        assertEquals(0x04.toByte(), packet[4])
        assertEquals(0x03.toByte(), packet[5])
        assertEquals(0x02.toByte(), packet[6])
        assertEquals(0x01.toByte(), packet[7])
        assertEquals(0.toByte(), packet[8])
    }

    @Test
    fun tagCoversHeaderAndPcmAndDependsOnKey() {
        val key = ByteArray(32) { it.toByte() }
        val otherKey = ByteArray(32) { (it + 1).toByte() }
        val packet = ByteArray(MicAudioStreamer.PACKET_BYTES)
        MicAudioStreamer.writeHeader(packet, 7L, 3)
        MicAudioStreamer.processFrame(
            packet,
            FloatArray(MicAudioStreamer.FRAME_SAMPLES),
            MicAudioStreamer.MicSignalFilter(),
        )
        MicAudioStreamer.writeTag(packet, key)
        val tag = packet.copyOfRange(MicAudioStreamer.PACKET_BYTES - MicAudioStreamer.TAG_BYTES, MicAudioStreamer.PACKET_BYTES)
        assertTrue(tag.any { it != 0.toByte() })
        assertTrue(MicAudioStreamer.computeTag(key, packet).contentEquals(tag))
        assertFalse(MicAudioStreamer.computeTag(otherKey, packet).contentEquals(tag))

        val tampered = packet.copyOf()
        tampered[MicAudioStreamer.HEADER_BYTES + 10] = (tampered[MicAudioStreamer.HEADER_BYTES + 10].toInt() xor 1).toByte()
        assertFalse(MicAudioStreamer.computeTag(key, tampered).contentEquals(tag))
    }

    @Test
    fun micKeyIsDerivedSeparatelyFromGameAudioKey() {
        val prk = ByteArray(32) { (it * 3).toByte() }
        val phone = RrrSessionCipher.fromPrk(prk, 99L, SessionRole.PHONE)
        val pc = RrrSessionCipher.fromPrk(prk, 99L, SessionRole.PC)
        val micKey = phone.copyMicKey()
        assertTrue(micKey.contentEquals(pc.copyMicKey()))
        assertFalse(micKey.contentEquals(phone.copyAudioKey()))
        assertNotEquals(0, micKey.count { it != 0.toByte() })
        phone.close()
        pc.close()
    }

    @Test
    fun softClipLeavesQuietSignalAndLimitsLoudOne() {
        assertEquals(0.5f, MicAudioStreamer.softClip(0.5f), 1e-6f)
        val clipped = MicAudioStreamer.softClip(2f)
        assertTrue(clipped > 0.85f && clipped < 1f)
        val negative = MicAudioStreamer.softClip(-2f)
        assertTrue(negative < -0.85f && negative > -1f)
        assertTrue(MicAudioStreamer.softClip(4f) <= 1f)
        assertTrue(MicAudioStreamer.softClip(-4f) >= -1f)
    }

    @Test
    fun highPassRemovesDcOffsetOverFrames() {
        val sendBuffer = ByteArray(MicAudioStreamer.PACKET_BYTES)
        val samples = FloatArray(MicAudioStreamer.FRAME_SAMPLES)
        val filter = MicAudioStreamer.MicSignalFilter()
        fun fill(pcm: Short) {
            for (i in 0 until MicAudioStreamer.FRAME_SAMPLES) {
                val offset = MicAudioStreamer.HEADER_BYTES + i * 2
                sendBuffer[offset] = (pcm.toInt() and 0xff).toByte()
                sendBuffer[offset + 1] = ((pcm.toInt() shr 8) and 0xff).toByte()
            }
        }
        fun readSample(index: Int): Short {
            val offset = MicAudioStreamer.HEADER_BYTES + index * 2
            return ((sendBuffer[offset].toInt() and 0xff) or
                (sendBuffer[offset + 1].toInt() shl 8)).toShort()
        }

        fill(8000)
        MicAudioStreamer.processFrame(sendBuffer, samples, filter)
        val first = abs(readSample(0).toInt())
        fill(8000)
        MicAudioStreamer.processFrame(sendBuffer, samples, filter)
        MicAudioStreamer.processFrame(sendBuffer, samples, filter)
        val later = abs(readSample(MicAudioStreamer.FRAME_SAMPLES - 1).toInt())
        assertTrue(later < first)
    }

    @Test
    fun normalizesIpv4MappedAndScopedAddresses() {
        assertEquals("192.168.1.42", MicAudioStreamer.normalizeTargetAddress("  ::ffff:192.168.1.42  "))
        assertEquals("192.168.1.42", MicAudioStreamer.normalizeTargetAddress("::FFFF:192.168.1.42"))
        assertEquals("fe80::1", MicAudioStreamer.normalizeTargetAddress("fe80::1%wlan0"))
    }
}
