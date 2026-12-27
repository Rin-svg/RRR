package com.rrr.app.connection.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

        assertTrue(buffer.readFrame(out, last))
        assertEquals(0x11.toByte(), out[0])
        System.arraycopy(out, 0, last, 0, frame)

        assertTrue(buffer.readFrame(out, last))
        assertEquals(0x22.toByte(), out[0])
        System.arraycopy(out, 0, last, 0, frame)

        assertTrue(buffer.readFrame(out, last))
        // Départ continu depuis le dernier échantillon, décroissance douce puis silence.
        assertEquals(0x2222.toShort(), readShort(out, 0))
        val lastFadeSample = readShort(out, (GameAudioReceiver.FADE_SAMPLES - 1) * 2)
        assertTrue(lastFadeSample > 0)
        assertTrue(lastFadeSample < 0x2222)
        assertEquals(0.toShort(), readShort(out, GameAudioReceiver.FADE_SAMPLES * 2))
        assertEquals(0.toShort(), GameAudioReceiver.lastSampleOf(out))
        System.arraycopy(out, 0, last, 0, frame)

        assertTrue(buffer.readFrame(out, last))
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

        assertTrue(buffer.readFrame(out, last))
        assertEquals(1L, buffer.catchUpCount)
        // Rattrapage vers 70 ms : 13 trames sautées, lecture depuis la trame 14 (14000).
        val firstSample = readShort(out, 0).toInt()
        // Fondu enchaîné depuis 2000 vers 14000 : premier échantillon proche de 2100.
        assertTrue(firstSample in 2080..2120)
        assertEquals(14000.toShort(), readShort(out, GameAudioReceiver.FADE_SAMPLES * 2))
        assertEquals(14000.toShort(), GameAudioReceiver.lastSampleOf(out))
        assertEquals(frame * 6, buffer.availableBytes())

        // La trame suivante reprend sans fondu.
        assertTrue(buffer.readFrame(out, last))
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

        assertTrue(buffer.readFrame(out, last))
        assertEquals(1L, buffer.catchUpCount)
        // Trame 2000 lue sans rééchantillonnage : 480 échantillons identiques.
        for (i in 0 until GameAudioReceiver.FRAME_SAMPLES) {
            assertEquals(2000.toShort(), readShort(out, i * 2))
        }
        // 9 - 1 sautée - 1 lue = 7 trames (70 ms, dans la bande).
        assertEquals(frame * 7, buffer.availableBytes())

        // 70 ms : pas de nouveau saut, la trame suivante (3000) est lue telle quelle.
        System.arraycopy(out, 0, last, 0, frame)
        assertTrue(buffer.readFrame(out, last))
        assertEquals(1L, buffer.catchUpCount)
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

        assertTrue(buffer.readFrame(out, last))
        // Après lecture il restait 20 ms : la trame lue est remise en tête pour être répétée.
        assertEquals(1L, buffer.repeatCount)
        assertEquals(frame * 3, buffer.availableBytes())
        for (i in 0 until GameAudioReceiver.FRAME_SAMPLES) {
            assertEquals(4000.toShort(), readShort(out, i * 2))
        }

        // Deuxième lecture : même trame, fondu court depuis la fin de la trame précédente.
        System.arraycopy(out, 0, last, 0, frame)
        assertTrue(buffer.readFrame(out, last))
        assertEquals(1L, buffer.repeatCount)
        assertEquals(4000.toShort(), readShort(out, 0))
        assertEquals(4000.toShort(), readShort(out, GameAudioReceiver.FADE_SAMPLES * 2))
        assertEquals(frame * 2, buffer.availableBytes())

        // Cooldown : les lectures suivantes ne répètent plus, même si le niveau reste bas.
        System.arraycopy(out, 0, last, 0, frame)
        assertTrue(buffer.readFrame(out, last))
        assertEquals(1L, buffer.repeatCount)
        System.arraycopy(out, 0, last, 0, frame)
        assertTrue(buffer.readFrame(out, last))
        assertEquals(1L, buffer.repeatCount)
        assertEquals(0, buffer.availableBytes())
        assertFalse(buffer.readFrame(out, last))
    }

    @Test
    fun readFrameReturnsFalseUntilFrameIsComplete() {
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
        assertFalse(buffer.readFrame(out, last))
        assertEquals(frame - 4, buffer.availableBytes())

        buffer.write(constantFrame(1000), 4) // 2 échantillons -> 480
        assertTrue(buffer.readFrame(out, last))
        assertEquals(0, buffer.availableBytes())

        buffer.write(constantFrame(1000), frame - 2) // 479 < 480
        assertFalse(buffer.readFrame(out, last))
        assertEquals(frame - 2, buffer.availableBytes())
        buffer.write(constantFrame(1000), 2) // 480
        assertTrue(buffer.readFrame(out, last))
        assertEquals(0, buffer.availableBytes())
    }

    private data class PlaybackSim(
        val catchUp: Long,
        val repeats: Long,
        val underruns: Long,
        val lostOrOutOfOrder: Long,
        val maxJump: Int,
        val rms: Double,
        val maxSilentRun: Int,
    )

    private fun sinePacket(seq: Int): ByteArray {
        val packet = ByteArray(GameAudioReceiver.PACKET_BYTES)
        packet[0] = (seq and 0xff).toByte()
        packet[1] = ((seq shr 8) and 0xff).toByte()
        packet[2] = ((seq shr 16) and 0xff).toByte()
        packet[3] = ((seq shr 24) and 0xff).toByte()
        for (i in 0 until GameAudioReceiver.FRAME_SAMPLES) {
            val index = seq.toLong() * GameAudioReceiver.FRAME_SAMPLES + i
            val angle = 2.0 * Math.PI * 440.0 * index / GameAudioReceiver.SAMPLE_RATE_HZ
            val value = (8000.0 * Math.sin(angle)).toInt()
            val offset = GameAudioReceiver.PACKET_HEADER_BYTES + i * 2
            packet[offset] = (value and 0xff).toByte()
            packet[offset + 1] = ((value shr 8) and 0xff).toByte()
        }
        return packet
    }

    /**
     * Simule 60 s de lecture (6000 trames de 10 ms) d'un sinus 440 Hz.
     * - [drift] : écart d'horloge du PC par rapport au téléphone (0.005 = +0,5 %, le PC envoie plus vite).
     * - [jitterMs] : gigue uniforme 0..jitterMs ; toutes les [spikeEvery] trames, 3 trames subissent
     *   [spikeMs] de retard en plus. L'ordre des paquets est conservé (file FIFO).
     * Modèle : tampon de gigue réel + AudioTrack simulé de TRACK_MIN_FRAMES trames, pré-rempli comme dans le code.
     */
    private fun simulate60s(
        drift: Double,
        jitterMs: Double,
        spikeMs: Double = 0.0,
        spikeEvery: Int = 0,
        seed: Long = 7L,
    ): PlaybackSim {
        val frameBytes = GameAudioReceiver.FRAME_BYTES
        val frameSamples = GameAudioReceiver.FRAME_SAMPLES
        val ticks = 6000 // 60 s à 10 ms par trame
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.JITTER_CAPACITY_BYTES,
            targetBytes = GameAudioReceiver.JITTER_TARGET_BYTES,
            maxBytes = GameAudioReceiver.JITTER_MAX_BYTES,
        )
        val rng = java.util.Random(seed)
        val periodMs = GameAudioReceiver.FRAME_DURATION_MS.toDouble() / (1.0 + drift)
        val packetCount = 6600
        val arrivals = DoubleArray(packetCount)
        var previousArrival = Double.NEGATIVE_INFINITY
        for (seq in 0 until packetCount) {
            var delay = rng.nextDouble() * jitterMs
            if (spikeEvery > 0 && seq % spikeEvery in 1..3) delay += spikeMs
            val arrival = maxOf(previousArrival, seq * periodMs + delay)
            arrivals[seq] = arrival
            previousArrival = arrival
        }
        var nextSeq = 0
        fun deliverUntil(timeMs: Double) {
            while (nextSeq < packetCount && arrivals[nextSeq] <= timeMs) {
                buffer.writePacket(sinePacket(nextSeq), GameAudioReceiver.PACKET_BYTES)
                nextSeq++
            }
        }

        // Pré-remplissage du thread de lecture : capacité AudioTrack + cible de 60 ms.
        val prefillBytes = frameBytes * GameAudioReceiver.TRACK_MIN_FRAMES + GameAudioReceiver.JITTER_TARGET_BYTES
        while (buffer.availableBytes() < prefillBytes && nextSeq < packetCount) {
            buffer.writePacket(sinePacket(nextSeq), GameAudioReceiver.PACKET_BYTES)
            nextSeq++
        }
        val startTimeMs = arrivals[nextSeq - 1]

        val trackCapacity = GameAudioReceiver.TRACK_MIN_FRAMES
        val track = ArrayDeque<ByteArray>(trackCapacity + 1)
        val out = ByteArray(frameBytes)
        val lastOut = ByteArray(frameBytes)
        var inUnderrun = false
        var underruns = 0L
        fun fillTrack() {
            while (track.size < trackCapacity) {
                if (buffer.readFrame(out, lastOut, resumeFade = inUnderrun)) {
                    inUnderrun = false
                } else {
                    if (!inUnderrun) {
                        buffer.recordUnderrun()
                        underruns++
                        inUnderrun = true
                    }
                    GameAudioReceiver.writeFadeOutFrame(
                        out,
                        GameAudioReceiver.lastSampleOf(lastOut),
                        GameAudioReceiver.FADE_SAMPLES,
                    )
                }
                track.addLast(out.copyOf())
                System.arraycopy(out, 0, lastOut, 0, frameBytes)
            }
        }
        fillTrack()

        var previousSample = 0
        var hasPrevious = false
        var maxJump = 0
        var sumSquares = 0.0
        var sampleCount = 0L
        var silentRun = 0
        var maxSilentRun = 0
        for (k in 0 until ticks) {
            deliverUntil(startTimeMs + k * GameAudioReceiver.FRAME_DURATION_MS.toDouble())
            val played = track.removeFirst()
            for (i in 0 until frameSamples) {
                val sample = readShort(played, i * 2).toInt()
                if (hasPrevious) maxJump = maxOf(maxJump, Math.abs(sample - previousSample))
                previousSample = sample
                hasPrevious = true
                sumSquares += sample.toDouble() * sample
                sampleCount++
                if (sample == 0) {
                    silentRun++
                    maxSilentRun = maxOf(maxSilentRun, silentRun)
                } else {
                    silentRun = 0
                }
            }
            fillTrack()
        }
        return PlaybackSim(
            catchUp = buffer.catchUpCount,
            repeats = buffer.repeatCount,
            underruns = underruns,
            lostOrOutOfOrder = buffer.lostOrOutOfOrderPackets(),
            maxJump = maxJump,
            rms = Math.sqrt(sumSquares / sampleCount),
            maxSilentRun = maxSilentRun,
        )
    }

    private fun assertContinuous(label: String, r: PlaybackSim) {
        val details = "$label : catchUp=${r.catchUp} repeats=${r.repeats} underruns=${r.underruns} " +
            "loss=${r.lostOrOutOfOrder} maxJump=${r.maxJump} rms=${r.rms} silent=${r.maxSilentRun}"
        println(details)
        assertEquals("$details (underruns)", 0L, r.underruns)
        assertEquals("$details (pertes)", 0L, r.lostOrOutOfOrder)
        // Un zéro isolé = passage par zéro du sinus ; une vraie coupure dure au moins une trame (480 zéros).
        assertTrue("$details (silence prolongé)", r.maxSilentRun < 10)
        assertTrue("$details (saut d'échantillon)", r.maxJump < 1000)
        assertTrue("$details (niveau RMS)", r.rms > 5000.0)
    }

    @Test
    fun networkJitterOver60sCausesNoUnderrunAndKeepsSignalContinuous() {
        // Gigue 0-20 ms + rafales de +25 ms toutes les 4 s, sans dérive d'horloge.
        val r = simulate60s(drift = 0.0, jitterMs = 20.0, spikeMs = 25.0, spikeEvery = 400)
        assertContinuous("gigue seule", r)
        assertTrue("gigue seule : corrections=${r.catchUp + r.repeats}", r.catchUp + r.repeats <= 30)
    }

    @Test
    fun fastSenderClockSkipsFramesAndKeepsSignalContinuous() {
        // Le PC envoie 0,5 % plus vite : ~30 trames d'excédent sur 60 s.
        val r = simulate60s(drift = 0.005, jitterMs = 10.0)
        assertContinuous("PC rapide +0,5 %", r)
        val net = r.catchUp - r.repeats
        assertTrue("PC rapide : sauts net=$net (sauts=${r.catchUp}, répétitions=${r.repeats})", net in 18..45)
    }

    @Test
    fun slowSenderClockRepeatsFramesAndKeepsSignalContinuous() {
        // Le PC envoie 0,5 % moins vite : ~30 trames manquantes sur 60 s.
        val r = simulate60s(drift = -0.005, jitterMs = 10.0)
        assertContinuous("PC lent -0,5 %", r)
        val net = r.repeats - r.catchUp
        assertTrue("PC lent : répétitions nettes=$net (sauts=${r.catchUp}, répétitions=${r.repeats})", net in 12..45)
    }

    @Test
    fun jitterAndClockDriftTogetherKeepSignalContinuous() {
        // Gigue 0-15 ms + rafales de +20 ms toutes les 4 s et PC 0,4 % plus vite.
        val r = simulate60s(drift = 0.004, jitterMs = 15.0, spikeMs = 20.0, spikeEvery = 400)
        assertContinuous("gigue + dérive +0,4 %", r)
        val net = r.catchUp - r.repeats
        assertTrue("gigue + dérive : sauts net=$net (sauts=${r.catchUp}, répétitions=${r.repeats})", net in 10..40)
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
