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
        assertEquals(960 * 6, GameAudioReceiver.PREFILL_MARGIN_BYTES) // 60 ms de marge
        assertEquals(960 * 6, GameAudioReceiver.JITTER_TARGET_BYTES) // 60 ms
        assertEquals(960 * 16, GameAudioReceiver.JITTER_MAX_BYTES) // 160 ms
        assertEquals(960 * 64, GameAudioReceiver.JITTER_CAPACITY_BYTES) // 640 ms
        assertEquals(120, GameAudioReceiver.FADE_SAMPLES) // 2,5 ms
        assertEquals(960 * 4, GameAudioReceiver.JITTER_LOW_WATER_BYTES) // 40 ms
        assertEquals(960 * 8, GameAudioReceiver.JITTER_HIGH_WATER_BYTES) // 80 ms
        assertEquals(25, GameAudioReceiver.MIN_CORRECTION_INTERVAL_FRAMES)
        assertEquals(4, GameAudioReceiver.TRACK_MIN_FRAMES)
        assertEquals(256 * 1024, GameAudioReceiver.SOCKET_RECEIVE_BUFFER_BYTES)
    }

    @Test
    fun ignoresLatePacketsAndFillsIsolatedGapWithFadeOut() {
        val frame = GameAudioReceiver.FRAME_BYTES
        // Seuils de dérive élargis : ce test ne porte que sur les paquets.
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = frame * 12,
            targetBytes = frame * 5,
            maxBytes = frame * 10,
            highWaterBytes = frame * 10,
            lowWaterBytes = 0,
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
    fun skipsOneWholeFrameWithCrossfadeAboveHighWatermark() {
        val frame = GameAudioReceiver.FRAME_BYTES
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = frame * 64,
            targetBytes = frame * 6,
            maxBytes = frame * 16,
        )
        // 9 trames = 90 ms > 80 ms : la première (1000) est sautée.
        for (i in 0 until 9) {
            buffer.write(constantFrame(((i + 1) * 1000).toShort()), frame)
        }
        val out = ByteArray(frame)
        val last = constantFrame(2000)

        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(1L, buffer.skipCount)
        // Trame 2000 lue sans rééchantillonnage : 480 échantillons identiques.
        for (i in 0 until GameAudioReceiver.FRAME_SAMPLES) {
            assertEquals(2000.toShort(), readShort(out, i * 2))
        }
        // 9 - 1 sautée - 1 lue = 7 trames (70 ms, dans la bande).
        assertEquals(frame * 7, buffer.availableBytes())

        // 70 ms : pas de nouveau saut, la trame suivante (3000) est lue telle quelle.
        System.arraycopy(out, 0, last, 0, frame)
        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(1L, buffer.skipCount)
        assertEquals(3000.toShort(), readShort(out, 0))
        assertEquals(3000.toShort(), readShort(out, frame - 2))
    }

    @Test
    fun repeatsOneFrameWithCrossfadeBelowLowWatermarkAndHonoursCooldown() {
        val frame = GameAudioReceiver.FRAME_BYTES
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = frame * 64,
            targetBytes = frame * 6,
            maxBytes = frame * 16,
        )
        // 3 trames = 30 ms < 40 ms.
        for (i in 0 until 3) {
            buffer.write(constantFrame(4000), frame)
        }
        val out = ByteArray(frame)
        val last = ByteArray(frame)

        assertEquals(frame, buffer.readFrame(out, last))
        // Après lecture il restait 20 ms : la trame lue est remise en tête pour être répétée.
        assertEquals(1L, buffer.repeatCount)
        assertEquals(frame * 3, buffer.availableBytes())
        for (i in 0 until GameAudioReceiver.FRAME_SAMPLES) {
            assertEquals(4000.toShort(), readShort(out, i * 2))
        }

        // Deuxième lecture : même trame, fondu court depuis la fin de la trame précédente.
        System.arraycopy(out, 0, last, 0, frame)
        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(1L, buffer.repeatCount)
        assertEquals(4000.toShort(), readShort(out, 0))
        assertEquals(4000.toShort(), readShort(out, GameAudioReceiver.FADE_SAMPLES * 2))
        assertEquals(frame * 2, buffer.availableBytes())

        // Cooldown : les lectures suivantes ne répètent plus, même si le niveau reste bas.
        System.arraycopy(out, 0, last, 0, frame)
        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(1L, buffer.repeatCount)
        System.arraycopy(out, 0, last, 0, frame)
        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(1L, buffer.repeatCount)
        assertEquals(0, buffer.availableBytes())
        assertEquals(0, buffer.readFrame(out, last))
    }

    @Test
    fun readFrameReturnsZeroUntilFrameIsComplete() {
        val frame = GameAudioReceiver.FRAME_BYTES
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = frame * 16,
            targetBytes = frame * 6,
            maxBytes = frame * 16,
            highWaterBytes = frame * 15,
            lowWaterBytes = 0,
        )
        val out = ByteArray(frame)
        val last = ByteArray(frame)
        // 478 échantillons : moins d'une trame complète, rien n'est consommé.
        buffer.write(constantFrame(1000), frame - 4)
        assertEquals(0, buffer.readFrame(out, last))
        assertEquals(frame - 4, buffer.availableBytes())

        buffer.write(constantFrame(1000), 4) // 2 échantillons -> 480
        assertEquals(frame, buffer.readFrame(out, last))
        assertEquals(0, buffer.availableBytes())

        buffer.write(constantFrame(1000), frame - 2) // 479 < 480
        assertEquals(0, buffer.readFrame(out, last))
        assertEquals(frame - 2, buffer.availableBytes())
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
