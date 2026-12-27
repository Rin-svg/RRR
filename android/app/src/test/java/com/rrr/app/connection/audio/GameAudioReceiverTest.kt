package com.rrr.app.connection.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GameAudioReceiverTest {
    private fun framedPacket(seq: Int, fill: Byte): ByteArray {
        val packet = ByteArray(GameAudioReceiver.PACKET_BYTES) { fill }
        packet[0] = (seq and 0xff).toByte()
        packet[1] = ((seq shr 8) and 0xff).toByte()
        packet[2] = ((seq shr 16) and 0xff).toByte()
        packet[3] = ((seq shr 24) and 0xff).toByte()
        return packet
    }

    private fun constantFrame(value: Short): ByteArray {
        val frame = ByteArray(GameAudioReceiver.FRAME_BYTES)
        for (i in 0 until GameAudioReceiver.FRAME_SAMPLES) {
            frame[i * 2] = (value.toInt() and 0xff).toByte()
            frame[i * 2 + 1] = ((value.toInt() shr 8) and 0xff).toByte()
        }
        return frame
    }

    private fun readShort(buffer: ByteArray, byteIndex: Int): Short =
        ((buffer[byteIndex].toInt() and 0xff) or (buffer[byteIndex + 1].toInt() shl 8)).toShort()

    @Test
    fun constantsMatch48kHzLowLatencyProfile() {
        assertEquals(45802, GameAudioReceiver.DEFAULT_PORT)
        assertEquals(48_000, GameAudioReceiver.SAMPLE_RATE_HZ)
        assertEquals(480, GameAudioReceiver.FRAME_SAMPLES)
        assertEquals(960, GameAudioReceiver.FRAME_BYTES)
        assertEquals(964, GameAudioReceiver.PACKET_BYTES)
        assertEquals(960 * 8, GameAudioReceiver.PREFILL_MARGIN_BYTES) // 80 ms de marge
        assertEquals(960 * 6, GameAudioReceiver.JITTER_TARGET_BYTES) // 60 ms
        assertEquals(960 * 16, GameAudioReceiver.JITTER_MAX_BYTES) // 160 ms
        assertEquals(960 * 64, GameAudioReceiver.JITTER_CAPACITY_BYTES) // 640 ms
        assertEquals(120, GameAudioReceiver.FADE_SAMPLES) // 2,5 ms
        assertEquals(3840, GameAudioReceiver.LOW_SPEED_THRESHOLD_BYTES) // 40 ms
        assertEquals(7680, GameAudioReceiver.HIGH_SPEED_THRESHOLD_BYTES) // 80 ms
        assertEquals(4, GameAudioReceiver.TRACK_MIN_FRAMES)
        assertEquals(256 * 1024, GameAudioReceiver.SOCKET_RECEIVE_BUFFER_BYTES)
    }

    @Test
    fun speedRegulationFollowsBufferLevel() {
        assertEquals(0.99f, GameAudioReceiver.speedForBufferLevel(0), 1e-6f)
        assertEquals(0.99f, GameAudioReceiver.speedForBufferLevel(3839), 1e-6f)
        assertEquals(1.0f, GameAudioReceiver.speedForBufferLevel(3840), 1e-6f)
        assertEquals(1.0f, GameAudioReceiver.speedForBufferLevel(7680), 1e-6f)
        assertEquals(1.01f, GameAudioReceiver.speedForBufferLevel(7681), 1e-6f)
        assertEquals(1.01f, GameAudioReceiver.speedForBufferLevel(960 * 20), 1e-6f)
        assertTrue(GameAudioReceiver.SPEED_MIN <= 0.99f)
        assertTrue(GameAudioReceiver.SPEED_MAX >= 1.01f)
    }

    @Test
    fun ignoresLatePacketsAndFillsIsolatedGapWithFadeOut() {
        val frame = GameAudioReceiver.FRAME_BYTES
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = frame * 12,
            targetBytes = frame * 5,
            maxBytes = frame * 10,
        )
        val out = ByteArray(frame)
        val last = ByteArray(frame)

        buffer.writePacket(framedPacket(0, 0x11), GameAudioReceiver.PACKET_BYTES)
        buffer.writePacket(framedPacket(1, 0x22), GameAudioReceiver.PACKET_BYTES)
        // Paquet déjà lu (retardé/dupliqué) : ignoré.
        buffer.writePacket(framedPacket(0, 0x33), GameAudioReceiver.PACKET_BYTES)
        assertEquals(1L, buffer.outOfOrderPackets)
        assertEquals(2L, buffer.receivedPackets)

        // Paquet 2 perdu, paquet 3 reçu -> une trame de fondu sortant est insérée.
        buffer.writePacket(framedPacket(3, 0x44), GameAudioReceiver.PACKET_BYTES)
        assertEquals(1L, buffer.lostPackets)
        assertEquals(2L, buffer.lostOrOutOfOrderPackets()) // 1 perdu + 1 hors-ordre
        assertEquals(frame * 4, buffer.availableBytes())

        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(0x11.toByte(), out[0])
        System.arraycopy(out, 0, last, 0, frame)

        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(0x22.toByte(), out[0])
        System.arraycopy(out, 0, last, 0, frame)

        assertEquals(frame, buffer.readFrame(out, last))
        // Départ continu depuis le dernier échantillon, décroissance douce puis silence.
        assertEquals(0x2222.toShort(), readShort(out, 0))
        val lastFadeSample = readShort(out, (GameAudioReceiver.FADE_SAMPLES - 1) * 2)
        assertTrue(lastFadeSample > 0)
        assertTrue(lastFadeSample < 0x2222)
        assertEquals(0.toShort(), readShort(out, GameAudioReceiver.FADE_SAMPLES * 2))
        assertEquals(0.toShort(), GameAudioReceiver.lastSampleOf(out))
        System.arraycopy(out, 0, last, 0, frame)

        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(0x44.toByte(), out[0])
    }

    @Test
    fun catchUpCrossfadesInsteadOfHardCutAbove160ms() {
        val frame = GameAudioReceiver.FRAME_BYTES
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = frame * 32,
            targetBytes = frame * 7,
            maxBytes = frame * 16,
        )
        // 20 trames = 200 ms > 160 ms.
        for (i in 0 until 20) {
            buffer.write(constantFrame(((i + 1) * 1000).toShort()), frame)
        }
        val out = ByteArray(frame)
        val last = constantFrame(2000)

        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(1L, buffer.catchUpCount)
        // Rattrapage vers 70 ms : 13 trames sautées, lecture depuis la trame 14 (14000).
        val firstSample = readShort(out, 0).toInt()
        // Fondu enchaîné depuis 2000 vers 14000 : premier échantillon proche de 2100.
        assertTrue(firstSample in 2080..2120)
        assertEquals(14000.toShort(), readShort(out, GameAudioReceiver.FADE_SAMPLES * 2))
        assertEquals(14000.toShort(), GameAudioReceiver.lastSampleOf(out))
        assertEquals(frame * 6, buffer.availableBytes())

        // La trame suivante reprend sans fondu.
        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(15000.toShort(), readShort(out, 0))
    }

    @Test
    fun readCadenceRegulatesBufferByLinearResampling() {
        val frame = GameAudioReceiver.FRAME_BYTES
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = frame * 64,
            targetBytes = frame * 6,
            maxBytes = frame * 16,
        )
        // 10 trames = 100 ms : sous le seuil de rattrapage (160 ms), au-dessus du seuil bas.
        for (i in 0 until 10) {
            buffer.write(constantFrame(0x1000), frame)
        }
        val out = ByteArray(frame)
        val last = ByteArray(frame)

        // 0,99 : 480 échantillons produits, 475 consommés (480 × 0,99 = 475,2), reste 0,2.
        val beforeSlow = buffer.availableBytes()
        assertEquals(frame, buffer.readFrame(out, last, speed = 0.99f))
        assertEquals(beforeSlow - 475 * 2, buffer.availableBytes())
        // Signal constant : aucune coupure ni zéro parasite au passage de trame.
        for (i in 0 until GameAudioReceiver.FRAME_SAMPLES) {
            assertEquals(0x1000.toShort(), readShort(out, i * 2))
        }

        // 1,01 : 480 échantillons produits, 484 à 485 consommés (0,2 + 480 × 1,01 ≈ 485,0).
        val beforeFast = buffer.availableBytes()
        assertEquals(frame, buffer.readFrame(out, last, speed = 1.01f))
        val fastConsumed = (beforeFast - buffer.availableBytes()) / 2
        assertTrue(fastConsumed in 484..485)
        for (i in 0 until GameAudioReceiver.FRAME_SAMPLES) {
            assertEquals(0x1000.toShort(), readShort(out, i * 2))
        }

        // Vitesse nominale : 480 ou 481 consommés, aucun échantillon parasite.
        val beforeNominal = buffer.availableBytes()
        assertEquals(frame, buffer.readFrame(out, last, speed = 1.0f))
        val nominalConsumed = (beforeNominal - buffer.availableBytes()) / 2
        assertTrue(nominalConsumed in 480..481)
        for (i in 0 until GameAudioReceiver.FRAME_SAMPLES) {
            assertEquals(0x1000.toShort(), readShort(out, i * 2))
        }
    }

    @Test
    fun readFrameReturnsZeroUntilFrameIsComplete() {
        val frame = GameAudioReceiver.FRAME_BYTES
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = frame * 16,
            targetBytes = frame * 6,
            maxBytes = frame * 16,
        )
        val out = ByteArray(frame)
        val last = ByteArray(frame)
        // 478 échantillons : une trame nominale en demande 480.
        buffer.write(constantFrame(1000), frame - 4)
        assertEquals(0, buffer.readFrame(out, last))
        assertEquals(frame - 4, buffer.availableBytes())

        buffer.write(constantFrame(1000), 4) // 2 échantillons -> 480
        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(0, buffer.availableBytes())

        buffer.write(constantFrame(1000), frame - 2) // 479 < 480
        assertEquals(0, buffer.readFrame(out, last))
        buffer.write(constantFrame(1000), 2) // 480
        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(0, buffer.availableBytes())
    }

    @Test
    fun fadeOutFrameDecaysToZeroWithinFadeWindow() {
        val frame = ByteArray(GameAudioReceiver.FRAME_BYTES)
        GameAudioReceiver.writeFadeOutFrame(frame, 4000)
        assertEquals(4000.toShort(), readShort(frame, 0))
        val tail = readShort(frame, (GameAudioReceiver.FADE_SAMPLES - 1) * 2)
        assertTrue(tail > 0 && tail < 4000)
        assertEquals(0.toShort(), readShort(frame, GameAudioReceiver.FADE_SAMPLES * 2))
        assertEquals(0.toShort(), GameAudioReceiver.lastSampleOf(frame))
    }
}
