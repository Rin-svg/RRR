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
        assertEquals(8, GameAudioReceiver.TRACK_MIN_FRAMES)
        assertEquals(256 * 1024, GameAudioReceiver.SOCKET_RECEIVE_BUFFER_BYTES)
        assertEquals(5_000L, GameAudioReceiver.STARTUP_PHASE_MS)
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
        // Reprise en fondu court depuis le silence de la trame de fondu : pas de saut sec.
        val resumeStart = readShort(out, 0).toInt()
        assertTrue("reprise en fondu : premier échantillon=$resumeStart", resumeStart in 0..200)
        assertEquals(0x44.toByte(), out[GameAudioReceiver.FADE_SAMPLES * 2])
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
            startupPhaseMs = 0,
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
        spikeAtSeq: Int = -1,
        trackCapacityFrames: Int = GameAudioReceiver.TRACK_MIN_FRAMES,
        dropSeqs: Set<Int> = emptySet(),
        reorderSeqs: Set<Int> = emptySet(),
        seed: Long = 7L,
    ): PlaybackSim {
        val frameBytes = GameAudioReceiver.FRAME_BYTES
        val frameSamples = GameAudioReceiver.FRAME_SAMPLES
        val ticks = 6000 // 60 s à 10 ms par trame
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.JITTER_CAPACITY_BYTES,
            targetBytes = GameAudioReceiver.JITTER_TARGET_BYTES,
            maxBytes = GameAudioReceiver.JITTER_MAX_BYTES,
            startupPhaseMs = 0,
        )
        val rng = java.util.Random(seed)
        val periodMs = GameAudioReceiver.FRAME_DURATION_MS.toDouble() / (1.0 + drift)
        val packetCount = 6600
        val arrivals = DoubleArray(packetCount)
        var previousArrival = Double.NEGATIVE_INFINITY
        for (seq in 0 until packetCount) {
            var delay = rng.nextDouble() * jitterMs
            if (spikeEvery > 0 && seq % spikeEvery in 1..3) delay += spikeMs
            if (spikeAtSeq >= 0 && seq in spikeAtSeq..(spikeAtSeq + 2)) delay += spikeMs
            val arrival = maxOf(previousArrival, seq * periodMs + delay)
            arrivals[seq] = arrival
            previousArrival = arrival
        }
        // Réordonnancement : le paquet seq arrive juste après le paquet seq+1.
        for (seq in reorderSeqs) {
            if (seq + 1 < packetCount) arrivals[seq] = maxOf(arrivals[seq], arrivals[seq + 1] + 0.5)
        }
        // Les paquets perdus ne sont jamais livrés ; les autres arrivent dans l'ordre des arrivées.
        val order = (0 until packetCount).filter { it !in dropSeqs }.sortedBy { arrivals[it] }
        var next = 0
        fun deliverUntil(timeMs: Double) {
            while (next < order.size && arrivals[order[next]] <= timeMs) {
                buffer.writePacket(sinePacket(order[next++]), GameAudioReceiver.PACKET_BYTES)
            }
        }

        // Pré-remplissage du thread de lecture : capacité AudioTrack + cible de 60 ms.
        val prefillBytes = frameBytes * trackCapacityFrames + GameAudioReceiver.JITTER_TARGET_BYTES
        while (buffer.availableBytes() < prefillBytes && next < order.size) {
            buffer.writePacket(sinePacket(order[next++]), GameAudioReceiver.PACKET_BYTES)
        }
        val startTimeMs = arrivals[order[next - 1]]

        val trackCapacity = trackCapacityFrames
        val track = ArrayDeque<ByteArray>(trackCapacity + 1)
        val out = ByteArray(frameBytes)
        val lastOut = ByteArray(frameBytes)
        var inUnderrun = false
        var underruns = 0L
        var needResumeFade = false
        // Ne met en file que des trames réelles ; en cas de manque, la lecture voit la file vide.
        fun fillTrack() {
            while (track.size < trackCapacity) {
                if (!buffer.readFrame(out, lastOut, resumeFade = inUnderrun || needResumeFade)) {
                    needResumeFade = true
                    break
                }
                needResumeFade = false
                inUnderrun = false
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
        val played = ByteArray(frameBytes)
        for (k in 0 until ticks) {
            deliverUntil(startTimeMs + k * GameAudioReceiver.FRAME_DURATION_MS.toDouble())
            if (track.isEmpty()) {
                if (!inUnderrun) {
                    buffer.recordUnderrun()
                    underruns++
                    inUnderrun = true
                }
                // Tampon vide : fondu sortant vers le silence depuis le dernier échantillon joué.
                GameAudioReceiver.writeFadeOutFrame(
                    played,
                    if (hasPrevious) previousSample.toShort() else 0,
                    GameAudioReceiver.FADE_SAMPLES,
                )
                // La reprise en fondu partira du silence de cette trame de fondu.
                System.arraycopy(played, 0, lastOut, 0, frameBytes)
            } else {
                System.arraycopy(track.removeFirst(), 0, played, 0, frameBytes)
            }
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

    private fun assertContinuous(label: String, r: PlaybackSim, maxSilentRunLimit: Int = 9) {
        val details = "$label : catchUp=${r.catchUp} repeats=${r.repeats} underruns=${r.underruns} " +
            "loss=${r.lostOrOutOfOrder} maxJump=${r.maxJump} rms=${r.rms} silent=${r.maxSilentRun}"
        println(details)
        assertTrue("$details (underruns)", r.underruns <= 5) // un gros trou réseau peut vider le tampon
        assertTrue("$details (saut d'échantillon)", r.maxJump < 1000)
        assertTrue("$details (niveau RMS)", r.rms > 5000.0)
        // Un zéro isolé = passage par zéro du sinus ; un fondu comblant un paquet perdu dure 10 ms (360 zéros).
        assertTrue("$details (silence prolongé)", r.maxSilentRun <= maxSilentRunLimit)
    }

    @Test
    fun networkJitterOver60sCausesNoUnderrunAndKeepsSignalContinuous() {
        // Gigue 0-20 ms + rafales de +25 ms toutes les 4 s, sans dérive d'horloge.
        val r = simulate60s(drift = 0.0, jitterMs = 20.0, spikeMs = 25.0, spikeEvery = 400)
        assertContinuous("gigue seule", r)
        assertEquals(0L, r.underruns)
        assertEquals(0L, r.lostOrOutOfOrder)
        assertTrue("gigue seule : corrections=${r.catchUp + r.repeats}", r.catchUp + r.repeats <= 30)
    }

    @Test
    fun fastSenderClockSkipsFramesAndKeepsSignalContinuous() {
        // Le PC envoie 0,5 % plus vite : ~30 trames d'excédent sur 60 s.
        val r = simulate60s(drift = 0.005, jitterMs = 10.0)
        assertContinuous("PC rapide +0,5 %", r)
        assertEquals(0L, r.underruns)
        assertEquals(0L, r.lostOrOutOfOrder)
        val net = r.catchUp - r.repeats
        assertTrue("PC rapide : sauts net=$net (sauts=${r.catchUp}, répétitions=${r.repeats})", net in 18..45)
    }

    @Test
    fun slowSenderClockRepeatsFramesAndKeepsSignalContinuous() {
        // Le PC envoie 0,5 % moins vite : ~30 trames manquantes sur 60 s.
        val r = simulate60s(drift = -0.005, jitterMs = 10.0)
        assertContinuous("PC lent -0,5 %", r)
        assertEquals(0L, r.underruns)
        assertEquals(0L, r.lostOrOutOfOrder)
        val net = r.repeats - r.catchUp
        assertTrue("PC lent : répétitions nettes=$net (sauts=${r.catchUp}, répétitions=${r.repeats})", net in 12..45)
    }

    @Test
    fun jitterAndClockDriftTogetherKeepSignalContinuous() {
        // Gigue 0-15 ms + rafales de +20 ms toutes les 4 s et PC 0,4 % plus vite.
        val r = simulate60s(drift = 0.004, jitterMs = 15.0, spikeMs = 20.0, spikeEvery = 400)
        assertContinuous("gigue + dérive +0,4 %", r)
        assertEquals(0L, r.underruns)
        assertEquals(0L, r.lostOrOutOfOrder)
        val net = r.catchUp - r.repeats
        assertTrue("gigue + dérive : sauts net=$net (sauts=${r.catchUp}, répétitions=${r.repeats})", net in 10..40)
    }

    @Test
    fun isolatedPacketLossesAreFilledWithFadesWithoutUnderrun() {
        // 1 paquet perdu toutes les 100 trames (1 % de perte, pertes isolées).
        val drops = (100 until 6000 step 100).toSet()
        val r = simulate60s(drift = 0.0, jitterMs = 10.0, dropSeqs = drops)
        assertContinuous("pertes isolées 1 %", r, maxSilentRunLimit = 400)
        assertEquals(0L, r.underruns)
        assertEquals(drops.size.toLong(), r.lostOrOutOfOrder)
    }

    @Test
    fun reorderedPacketsAreRejectedAndSignalStaysContinuous() {
        // 11 paires inversées : le paquet N arrive juste après N+1.
        val reordered = (500 until 6000 step 500).toSet()
        val r = simulate60s(drift = 0.0, jitterMs = 10.0, reorderSeqs = reordered)
        assertContinuous("réordonnancement", r, maxSilentRunLimit = 400)
        assertEquals(0L, r.underruns)
        // Chaque paire : 1 perdu (trou comblé) + 1 hors-ordre (paquet en retard ignoré).
        assertEquals(reordered.size.toLong() * 2, r.lostOrOutOfOrder)
    }

    @Test
    fun longBurstLossCausesUnderrunButFadesKeepSignalContinuous() {
        // Trou de 12 paquets consécutifs (120 ms) : au-delà du comblement (2 trames).
        val r = simulate60s(drift = 0.0, jitterMs = 10.0, dropSeqs = (3000..3011).toSet(), trackCapacityFrames = 4)
        assertContinuous("trou de 120 ms", r, maxSilentRunLimit = 3000)
        assertEquals(12L, r.lostOrOutOfOrder)
        assertTrue("trou de 120 ms : underruns=${r.underruns}", r.underruns >= 1)
    }

    @Test
    fun largerAudioTrackBufferAbsorbsLongJitterSpike() {
        // Pic de 110 ms sur 3 paquets (sans autre gigue) : le tampon total (gigue 60 ms + AudioTrack) décide.
        // 4 trames AudioTrack = 100 ms de marge (insuffisant) ; 8 trames = 140 ms (suffisant).
        val small = simulate60s(
            drift = 0.0, jitterMs = 0.0, spikeMs = 110.0, spikeAtSeq = 3000,
            trackCapacityFrames = 4,
        )
        assertContinuous("AudioTrack 4 trames + pic 110 ms", small, maxSilentRunLimit = 3000)
        assertTrue("AudioTrack 4 trames : underruns=${small.underruns}", small.underruns >= 1)

        val large = simulate60s(
            drift = 0.0, jitterMs = 0.0, spikeMs = 110.0, spikeAtSeq = 3000,
            trackCapacityFrames = 8,
        )
        assertContinuous("AudioTrack 8 trames + pic 110 ms", large)
        assertEquals(0L, large.underruns)
        assertEquals(0L, large.lostOrOutOfOrder)
    }

    @Test
    fun fixedRatePlaybackWithoutCorrectionIsBitExact() {
        val frame = GameAudioReceiver.FRAME_BYTES
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.JITTER_CAPACITY_BYTES,
            targetBytes = GameAudioReceiver.JITTER_TARGET_BYTES,
            maxBytes = GameAudioReceiver.JITTER_MAX_BYTES,
        )
        val out = ByteArray(frame)
        val last = ByteArray(frame)
        val frames = 300
        // Niveau constant à 6 trames (60 ms) : dans la bande 40-80 ms, aucune correction.
        for (seq in 0 until 6) {
            buffer.writePacket(sinePacket(seq), GameAudioReceiver.PACKET_BYTES)
        }
        for (seq in 0 until frames) {
            val expected = sinePacket(seq)
            buffer.writePacket(sinePacket(seq + 6), GameAudioReceiver.PACKET_BYTES)
            assertTrue(buffer.readFrame(out, last))
            for (i in 0 until frame) {
                assertEquals(
                    "échantillon $i de la trame $seq",
                    expected[GameAudioReceiver.PACKET_HEADER_BYTES + i],
                    out[i],
                )
            }
            System.arraycopy(out, 0, last, 0, frame)
        }
        assertEquals(0L, buffer.catchUpCount)
        assertEquals(0L, buffer.repeatCount)
        assertEquals(0L, buffer.underrunCount)
        assertEquals(0L, buffer.lostOrOutOfOrderPackets())
        assertEquals((frames + 6).toLong(), buffer.receivedPackets)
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
