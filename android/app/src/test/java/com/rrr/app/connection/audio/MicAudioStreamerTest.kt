package com.rrr.app.connection.audio

import org.junit.Assert.assertEquals
import org.junit.Test

class MicAudioStreamerTest {
    @Test
    fun frameSizeMatches20msAt16kHzMono16Bit() {
        assertEquals(45801, MicAudioStreamer.DEFAULT_PORT)
        assertEquals(16_000, MicAudioStreamer.SAMPLE_RATE_HZ)
        assertEquals(320, MicAudioStreamer.FRAME_SAMPLES)
        assertEquals(640, MicAudioStreamer.FRAME_BYTES)
    }

    @Test
    fun normalizesIpv4MappedAndScopedAddresses() {
        assertEquals("192.168.1.42", MicAudioStreamer.normalizeTargetAddress("  ::ffff:192.168.1.42  "))
        assertEquals("192.168.1.42", MicAudioStreamer.normalizeTargetAddress("::FFFF:192.168.1.42"))
        assertEquals("fe80::1", MicAudioStreamer.normalizeTargetAddress("fe80::1%wlan0"))
    }
}
