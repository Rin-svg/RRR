package com.rrr.app.connection.audio

import com.rrr.app.connection.protocol.RrrSessionCipher
import com.rrr.app.connection.protocol.SessionRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class GameAudioReceiverTest {
    private fun stereoSinePcm(seq: Int, freqL: Double = 440.0, freqR: Double = 660.0, amp: Double = 8000.0): ByteArray {
        val pcm = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val n = GameAudioReceiver.FRAME_SAMPLES_PER_CHANNEL
        for (i in 0 until n) {
            val idx = seq.toLong() * n + i
            val l = (amp * sin(2.0 * Math.PI * freqL * idx / GameAudioReceiver.SAMPLE_RATE_HZ)).toInt()
            val r = (amp * sin(2.0 * Math.PI * freqR * idx / GameAudioReceiver.SAMPLE_RATE_HZ)).toInt()
            writeShortLe(pcm, i * 4, l)
            writeShortLe(pcm, i * 4 + 2, r)
        }
        return pcm
    }

    private fun filledPcm(value: Byte): ByteArray = ByteArray(GameAudioReceiver.FRAME_BYTES) { value }

    private fun readShort(buffer: ByteArray, byteIndex: Int): Short =
        ((buffer[byteIndex].toInt() and 0xff) or (buffer[byteIndex + 1].toInt() shl 8)).toShort()

    private fun writeShortLe(dst: ByteArray, offset: Int, value: Int) {
        dst[offset] = (value and 0xff).toByte()
        dst[offset + 1] = ((value shr 8) and 0xff).toByte()
    }

    @Test
    fun protocolV2ConstantsAndSizesMatchSpec() {
        assertEquals(45802, GameAudioReceiver.DEFAULT_PORT)
        assertEquals(48_000, GameAudioProtocol.SAMPLE_RATE_HZ)
        assertEquals(2, GameAudioProtocol.CHANNELS_STEREO)
        assertEquals(5, GameAudioProtocol.FRAME_DURATION_MS)
        assertEquals(240, GameAudioProtocol.FRAME_SAMPLES_PER_CHANNEL)
        assertEquals(960, GameAudioProtocol.FRAME_PCM_BYTES)
        assertEquals(18, GameAudioProtocol.HEADER_BYTES)
        assertEquals(16, GameAudioProtocol.TAG_BYTES)
        assertEquals(994, GameAudioProtocol.AUDIO_PACKET_BYTES)
        assertEquals(34, GameAudioProtocol.SILENCE_PACKET_BYTES)
        assertEquals(1_400, GameAudioProtocol.MAX_PACKET_BYTES)

        assertEquals(8, AudioProfile.USB.initialTargetFrames) // 40 ms
        assertEquals(4, AudioProfile.USB.minTargetFrames) // 20 ms
        assertEquals(20, AudioProfile.USB.maxTargetFrames) // 100 ms
        assertEquals(14, AudioProfile.WIFI.initialTargetFrames) // 70 ms
        assertEquals(8, AudioProfile.WIFI.minTargetFrames) // 40 ms
        assertEquals(36, AudioProfile.WIFI.maxTargetFrames) // 180 ms
    }

    @Test
    fun aesGcmV2SealsOpensAndRejectsTamperingAndWrongSession() {
        val prk = ByteArray(32) { (it + 1).toByte() }
        val cipher = RrrSessionCipher.fromPrk(prk, sessionId = 42L, role = SessionRole.PHONE)
        val audioKey = cipher.copyAudioKey()
        cipher.close()
        assertEquals(32, audioKey.size)
        // Clé copiée reste utilisable après fermeture du cipher parent.
        val pcm = stereoSinePcm(7)
        val packet = ByteArray(GameAudioProtocol.AUDIO_PACKET_BYTES)
        val sealedLen = GameAudioProtocol.sealPacket(
            key = audioKey,
            sessionId = 42L,
            type = GameAudioProtocol.TYPE_AUDIO,
            flags = GameAudioProtocol.FLAG_START,
            sequence = 7,
            timestampSamples = 7 * 240,
            plaintext = pcm,
            fromPhone = false,
            output = packet,
        )
        assertEquals(994, sealedLen)

        val out = ByteArray(GameAudioProtocol.FRAME_PCM_BYTES)
        val opened = GameAudioProtocol.openPacket(audioKey, 42L, packet, sealedLen, fromPhone = false, plaintextOut = out)
        assertNotNull(opened)
        assertEquals(GameAudioProtocol.TYPE_AUDIO, opened!!.first.type)
        assertEquals(7, opened.first.sequence)
        assertEquals(GameAudioProtocol.FRAME_PCM_BYTES, opened.second)
        assertTrue(pcm.contentEquals(out))

        // Mauvaise direction -> nonce différent -> rejeté !
        assertNull(GameAudioProtocol.openPacket(audioKey, 42L, packet, sealedLen, fromPhone = true, plaintextOut = out))
        // Mauvaise session -> rejeté !
        assertNull(GameAudioProtocol.openPacket(audioKey, 99L, packet, sealedLen, fromPhone = false, plaintextOut = out))
        // Paquet falsifié (1 bit dans l'AAD ou le payload) -> rejeté !
        val tampered = packet.copyOf()
        tampered[25] = (tampered[25].toInt() xor 0x01).toByte()
        assertNull(GameAudioProtocol.openPacket(audioKey, 42L, tampered, sealedLen, fromPhone = false, plaintextOut = out))
        val badAad = packet.copyOf()
        badAad[3] = (badAad[3].toInt() xor 0x02).toByte()
        assertNull(GameAudioProtocol.openPacket(audioKey, 42L, badAad, sealedLen, fromPhone = false, plaintextOut = out))

        // Version inconnue détectée proprement.
        val wrongVer = byteArrayOf(GameAudioProtocol.SIGNATURE, 0x99.toByte(), 0, 0)
        assertTrue(GameAudioProtocol.hasKnownMagicButWrongVersion(wrongVer, wrongVer.size))

        // Marqueur silence chiffré = 34 octets.
        val silencePkt = ByteArray(GameAudioProtocol.SILENCE_PACKET_BYTES)
        val silLen = GameAudioProtocol.sealPacket(
            key = audioKey,
            sessionId = 42L,
            type = GameAudioProtocol.TYPE_SILENCE,
            flags = 0,
            sequence = 8,
            timestampSamples = 8 * 240,
            plaintext = ByteArray(0),
            fromPhone = false,
            output = silencePkt,
        )
        assertEquals(34, silLen)
        val silOpened = GameAudioProtocol.openPacket(audioKey, 42L, silencePkt, silLen, fromPhone = false, plaintextOut = out)
        assertNotNull(silOpened)
        assertEquals(GameAudioProtocol.TYPE_SILENCE, silOpened!!.first.type)
        assertEquals(0, silOpened.second)
    }

    @Test
    fun reordersDuplicateAndRecoversRedundancyInStereo() {
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.FRAME_BYTES * 64,
            targetBytes = GameAudioReceiver.FRAME_BYTES * 6,
            maxBytes = GameAudioReceiver.FRAME_BYTES * 24,
            adaptiveTargetEnabled = false,
            startupPhaseMs = 0,
        )
        val out = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val last = ByteArray(GameAudioReceiver.FRAME_BYTES)

        val seqs = listOf(0, 2, 1, 4, 3, 5)
        for (seq in seqs) {
            buffer.writePcmFrame(seq, filledPcm((0x10 + seq).toByte()), GameAudioReceiver.FRAME_BYTES, seq * 5L)
        }
        // Doublon normal du paquet 2.
        buffer.writePcmFrame(2, filledPcm(0x77), GameAudioReceiver.FRAME_BYTES, 30L)
        assertEquals(0L, buffer.lostPackets)
        assertEquals(1L, buffer.outOfOrderPackets)

        // Paquet 6 perdu mais récupéré via copie redondante !
        buffer.writePcmFrame(6, filledPcm(0x16), GameAudioReceiver.FRAME_BYTES, 35L, isRedundancy = true)
        assertEquals(1L, buffer.redundancyRecovered)

        for (expectedSeq in 0..6) {
            assertTrue("trame $expectedSeq", buffer.readFrame(out, last))
            assertEquals((0x10 + expectedSeq).toByte(), out[GameAudioReceiver.FADE_SAMPLES * 4])
            System.arraycopy(out, 0, last, 0, out.size)
        }
        assertEquals(0L, buffer.lostPackets)
        assertEquals(0L, buffer.concealedFrames)
    }

    @Test
    fun silenceMarkersKeepStreamContinuousWithoutUnderrun() {
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.FRAME_BYTES * 64,
            targetBytes = GameAudioReceiver.FRAME_BYTES * 6,
            maxBytes = GameAudioReceiver.FRAME_BYTES * 24,
            adaptiveTargetEnabled = false,
            startupPhaseMs = 0,
        )
        val empty = ByteArray(0)
        val out = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val last = ByteArray(GameAudioReceiver.FRAME_BYTES)

        for (seq in 0 until 20) {
            val isSil = seq in 6..13
            buffer.writePcmFrame(
                seq = seq,
                pcm = if (isSil) empty else stereoSinePcm(seq),
                length = if (isSil) 0 else GameAudioReceiver.FRAME_BYTES,
                arrivalTimeMs = seq * 5L,
                isSilence = isSil,
            )
        }
        assertEquals(8L, buffer.silenceFrames)
        repeat(14) {
            assertTrue(buffer.readFrame(out, last))
            System.arraycopy(out, 0, last, 0, out.size)
        }
        assertEquals(0L, buffer.underrunCount)
        assertEquals(0L, buffer.lostPackets)
    }

    @Test
    fun sequenceWrapAroundUint32IsSeamless() {
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.FRAME_BYTES * 64,
            targetBytes = GameAudioReceiver.FRAME_BYTES * 4,
            maxBytes = GameAudioReceiver.FRAME_BYTES * 20,
            adaptiveTargetEnabled = false,
            startupPhaseMs = 0,
        )
        val out = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val last = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val seqs = listOf(-3, -2, -1, 0, 1, 2)
        for ((i, seq) in seqs.withIndex()) {
            buffer.writePcmFrame(seq, filledPcm((0x20 + i).toByte()), GameAudioReceiver.FRAME_BYTES, i * 5L)
        }
        for (i in seqs.indices) {
            assertTrue(buffer.readFrame(out, last))
            assertEquals((0x20 + i).toByte(), out[GameAudioReceiver.FADE_SAMPLES * 4])
            System.arraycopy(out, 0, last, 0, out.size)
        }
        buffer.writePcmFrame(-4, filledPcm(0x55), GameAudioReceiver.FRAME_BYTES, 100L)
        assertEquals(1L, buffer.outOfOrderPackets)
        assertEquals(0L, buffer.lostPackets)
    }

    @Test
    fun underrunEnforcesRePrefillHysteresis() {
        val targetFrames = 6
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.FRAME_BYTES * 64,
            targetBytes = GameAudioReceiver.FRAME_BYTES * targetFrames,
            maxBytes = GameAudioReceiver.FRAME_BYTES * 24,
            adaptiveTargetEnabled = false,
            startupPhaseMs = 0,
            maxRebufferWaitFrames = 100,
        )
        val out = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val last = ByteArray(GameAudioReceiver.FRAME_BYTES)

        for (seq in 0 until targetFrames) {
            buffer.writePcmFrame(seq, stereoSinePcm(seq), GameAudioReceiver.FRAME_BYTES, seq * 5L)
        }
        repeat(targetFrames) {
            assertTrue(buffer.readFrame(out, last))
            System.arraycopy(out, 0, last, 0, out.size)
        }
        assertFalse(buffer.readFrame(out, last))
        assertTrue(buffer.isPrefilling())
        assertEquals(1L, buffer.underrunCount)

        for (seq in targetFrames until targetFrames + targetFrames - 1) {
            buffer.writePcmFrame(seq, stereoSinePcm(seq), GameAudioReceiver.FRAME_BYTES, seq * 5L)
            assertFalse(buffer.readFrame(out, last))
            assertTrue(buffer.isPrefilling())
        }
        buffer.writePcmFrame(targetFrames * 2 - 1, stereoSinePcm(targetFrames * 2 - 1), GameAudioReceiver.FRAME_BYTES, 100L)
        assertTrue(buffer.readFrame(out, last, resumeFade = true))
        assertFalse(buffer.isPrefilling())
    }

    @Test
    fun burstyLinkWithTroughsAtZeroDoesNotSaturatePositiveDriftAndStabilisesUnderruns() {
        // Rafales de 30 trames (150 ms) livrées d'un coup toutes les 150 ms, décalées de
        // 10 ms au départ : niveau moyen ~75 ms, creux à 0 ms entre deux rafales.
        val profile = AudioProfile.WIFI
        val burstFrames = 30
        val burstPeriodMs = 150.0
        val durationSeconds = 20
        val ticks = durationSeconds * 200
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.JITTER_CAPACITY_BYTES,
            targetBytes = profile.initialTargetFrames * GameAudioReceiver.FRAME_BYTES,
            maxBytes = profile.maxFrames * GameAudioReceiver.FRAME_BYTES,
            minTargetFrames = profile.minTargetFrames,
            maxTargetFrames = profile.maxTargetFrames,
            startupPhaseMs = 0,
        )
        val pcm = stereoSinePcm(0, freqL = 440.0, freqR = 440.0)
        val out = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val lastOut = ByteArray(GameAudioReceiver.FRAME_BYTES)
        var nextSeq = 0
        var nextBurstMs = 10.0
        var maxPositivePpm = 0
        var sumLevelFrames = 0L
        var levelSamples = 0L
        var minLevelFrames = Int.MAX_VALUE
        var underrunsAtHalf = 0L
        val halfTick = ticks / 2

        for (tick in 0 until ticks) {
            val nowMs = tick * 5.0
            if (nowMs >= nextBurstMs) {
                for (i in 0 until burstFrames) {
                    buffer.writePcmFrame(nextSeq, pcm, pcm.size, nextBurstMs.toLong())
                    nextSeq++
                }
                nextBurstMs += burstPeriodMs
            }
            val played = buffer.readFrame(out, lastOut)
            if (buffer.currentDriftPpm > maxPositivePpm) maxPositivePpm = buffer.currentDriftPpm
            val levelFrames = buffer.availableFrames()
            sumLevelFrames += levelFrames
            levelSamples++
            if (levelFrames < minLevelFrames) minLevelFrames = levelFrames
            if (played) System.arraycopy(out, 0, lastOut, 0, out.size)
            if (tick == halfTick) underrunsAtHalf = buffer.underrunCount
        }
        val avgLevelMs = sumLevelFrames * GameAudioReceiver.FRAME_DURATION_MS.toDouble() / levelSamples
        println(
            "rafales 150ms: niveau moyen=${avgLevelMs.toInt()}ms creux=${minLevelFrames * 5}ms " +
                "ratioPosMax=$maxPositivePpm ppm under=$underrunsAtHalf/${buffer.underrunCount} tgt=${buffer.targetBufferMs()}ms",
        )
        assertEquals("creux à 0 ms", 0, minLevelFrames)
        assertTrue("niveau moyen=${avgLevelMs.toInt()} ms", avgLevelMs in 55.0..120.0)
        assertTrue("ratio saturé à +5000 ppm ($maxPositivePpm)", maxPositivePpm < 5000)
        assertTrue("au moins un underrun initial attendu", underrunsAtHalf >= 1)
        assertEquals("les underruns doivent se stabiliser", underrunsAtHalf, buffer.underrunCount)
    }

    @Test
    fun stereoPlcConcealsShortLossWithoutClickOrDeadHole() {
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.FRAME_BYTES * 64,
            targetBytes = GameAudioReceiver.FRAME_BYTES * 10,
            maxBytes = GameAudioReceiver.FRAME_BYTES * 30,
            adaptiveTargetEnabled = false,
            startupPhaseMs = 0,
        )
        val out = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val last = ByteArray(GameAudioReceiver.FRAME_BYTES)

        for (seq in 0..16) {
            if (seq == 10 || seq == 11) continue // 10 ms de perte stéréo
            buffer.writePcmFrame(seq, stereoSinePcm(seq, freqL = 440.0, freqR = 440.0), GameAudioReceiver.FRAME_BYTES, seq * 5L)
        }
        var maxJump = 0
        var prevL = 0
        var hasPrev = false
        var concealedRms = 0.0
        for (i in 0..14) {
            assertTrue(buffer.readFrame(out, last))
            var sq = 0.0
            for (f in 0 until GameAudioReceiver.FRAME_SAMPLES_PER_CHANNEL) {
                val l = readShort(out, f * 4).toInt()
                if (hasPrev) maxJump = maxOf(maxJump, abs(l - prevL))
                prevL = l
                hasPrev = true
                sq += l.toDouble() * l
            }
            if (i == 10) concealedRms = sqrt(sq / GameAudioReceiver.FRAME_SAMPLES_PER_CHANNEL)
            System.arraycopy(out, 0, last, 0, out.size)
        }
        assertEquals(2L, buffer.lostPackets)
        assertEquals(2L, buffer.concealedFrames)
        assertTrue("PLC stéréo énergie=$concealedRms", concealedRms > 3000.0)
        assertTrue("PLC stéréo sans clic maxJump=$maxJump", maxJump < 1200)
    }

    @Test
    fun stereoRateConverterResamples48kTo44100Cleanly() {
        val conv = GameAudioReceiver.StereoRateConverter(48_000, 44_100)
        val dst = ByteArray(1024)
        var totalFrames = 0
        for (seq in 0 until 20) {
            val written = conv.convert(stereoSinePcm(seq), GameAudioReceiver.FRAME_BYTES, dst)
            assertTrue(written > 0 && written % 4 == 0)
            totalFrames += written / 4
        }
        // 20 trames × 5 ms = 100 ms -> ~4410 échantillons stéréo à 44,1 kHz.
        assertTrue("attendu ~4410 frames, obtenu $totalFrames", totalFrames in 4390..4430)
    }

    private data class SimResult(
        val underruns: Long,
        val catchUps: Long,
        val lost: Long,
        val ooo: Long,
        val concealed: Long,
        val maxJump: Int,
        val rms: Double,
        val finalDriftPpm: Int,
        val finalTargetMs: Int,
    )

    private fun simulateStereo(
        profile: AudioProfile = AudioProfile.WIFI,
        durationSeconds: Int = 60,
        drift: Double = 0.0,
        jitterMs: Double = 0.0,
        spikeMs: Double = 0.0,
        spikeEvery: Int = 0,
        dropPercent: Double = 0.0,
        outageAtSec: Int = -1,
        outageDurationSec: Int = 0,
        seed: Long = 11L,
    ): SimResult {
        val ticks = durationSeconds * 200 // 5 ms / tick
        val buffer = GameAudioReceiver.AdaptiveJitterBuffer(
            capacityBytes = GameAudioReceiver.JITTER_CAPACITY_BYTES,
            targetBytes = profile.initialTargetFrames * GameAudioReceiver.FRAME_BYTES,
            maxBytes = profile.maxFrames * GameAudioReceiver.FRAME_BYTES,
            minTargetFrames = profile.minTargetFrames,
            maxTargetFrames = profile.maxTargetFrames,
            startupPhaseMs = 0,
        )
        val rng = java.util.Random(seed)
        val periodMs = 5.0 / (1.0 + drift)
        val trackCapacity = 12 // 60 ms
        val prefill = trackCapacity + profile.initialTargetFrames
        val pcmZero = stereoSinePcm(0, freqL = 440.0, freqR = 440.0)
        // Génération rapide pour l'endurance 2 h (réutilise un sinus précalculé à phase exacte).
        val sinTable = ShortArray(48_000) {
            (8000.0 * sin(2.0 * Math.PI * 440.0 * it / 48_000.0)).toInt().toShort()
        }
        val reusablePcm = ByteArray(GameAudioReceiver.FRAME_BYTES)
        fun fillSine(seq: Int) {
            val base = ((seq.toLong() * 240L) % 48_000L).toInt()
            for (i in 0 until 240) {
                val s = sinTable[(base + i) % 48_000].toInt()
                writeShortLe(reusablePcm, i * 4, s)
                writeShortLe(reusablePcm, i * 4 + 2, s)
            }
        }

        // Streaming sans allouer un tableau géant pour les simulations de 2 h !
        val out = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val lastOut = ByteArray(GameAudioReceiver.FRAME_BYTES)
        val trackQueue = ArrayDeque<ByteArray>(trackCapacity + 1)
        val framePool = Array(trackCapacity + 2) { ByteArray(GameAudioReceiver.FRAME_BYTES) }
        var poolIdx = 0
        var nextSeq = 0
        var nextArrivalMs = 0.0
        var previousArrivalMs = 0.0
        val pending = java.util.PriorityQueue<Pair<Double, Int>>(compareBy { it.first })

        fun enqueueNext() {
            val seq = nextSeq++
            val tSec = seq / 200
            val inOutage = outageAtSec >= 0 && tSec >= outageAtSec && tSec < outageAtSec + outageDurationSec
            var delay = if (jitterMs > 0) rng.nextDouble() * jitterMs else 0.0
            if (spikeEvery > 0 && seq % spikeEvery in 1..4) delay += spikeMs
            val arrival = maxOf(previousArrivalMs, seq * periodMs + delay)
            previousArrivalMs = arrival
            nextArrivalMs = (seq + 1) * periodMs
            if (!inOutage && (dropPercent <= 0.0 || rng.nextDouble() * 100.0 >= dropPercent)) {
                pending.add(arrival to seq)
            }
        }

        while (buffer.availableFrames() < prefill) {
            enqueueNext()
            while (pending.isNotEmpty() && pending.peek()!!.first <= nextArrivalMs + jitterMs + 5.0) {
                val (arr, seq) = pending.poll()!!
                fillSine(seq)
                buffer.writePcmFrame(seq, reusablePcm, reusablePcm.size, arr.toLong())
            }
        }

        val startTime = previousArrivalMs
        var inUnderrun = false
        var trackUnderruns = 0L
        fun fillTrack() {
            while (trackQueue.size < trackCapacity) {
                val slot = framePool[poolIdx % framePool.size]
                if (!buffer.readFrame(slot, lastOut, resumeFade = inUnderrun)) break
                poolIdx++
                inUnderrun = false
                trackQueue.addLast(slot)
                System.arraycopy(slot, 0, lastOut, 0, slot.size)
            }
        }
        fillTrack()

        var prevL = 0
        var hasPrev = false
        var maxJump = 0
        var sumSq = 0.0
        var count = 0L
        for (k in 0 until ticks) {
            val nowMs = startTime + k * 5.0
            while (nextArrivalMs <= nowMs + 50.0) enqueueNext()
            while (pending.isNotEmpty() && pending.peek()!!.first <= nowMs) {
                val (arr, seq) = pending.poll()!!
                fillSine(seq)
                buffer.writePcmFrame(seq, reusablePcm, reusablePcm.size, arr.toLong())
            }
            val played = if (trackQueue.isEmpty()) {
                if (!inUnderrun) {
                    trackUnderruns++
                    inUnderrun = true
                }
                GameAudioReceiver.writeFadeOutFrameStereo(out, lastOut, GameAudioReceiver.FADE_SAMPLES)
                System.arraycopy(out, 0, lastOut, 0, out.size)
                out
            } else {
                trackQueue.removeFirst()
            }
            for (i in 0 until 240) {
                val l = readShort(played, i * 4).toInt()
                if (hasPrev) maxJump = maxOf(maxJump, abs(l - prevL))
                prevL = l
                hasPrev = true
                sumSq += l.toDouble() * l
                count++
            }
            fillTrack()
        }
        assertTrue(pcmZero.isNotEmpty())
        return SimResult(
            underruns = trackUnderruns,
            catchUps = buffer.catchUpCount,
            lost = buffer.lostPackets,
            ooo = buffer.outOfOrderPackets,
            concealed = buffer.concealedFrames,
            maxJump = maxJump,
            rms = sqrt(sumSq / count),
            finalDriftPpm = buffer.currentDriftPpm,
            finalTargetMs = buffer.targetBufferMs(),
        )
    }

    @Test
    fun enduranceTwoHoursClockDriftPlusAndMinus500ppm() {
        val fast = simulateStereo(AudioProfile.WIFI, durationSeconds = 7200, drift = 0.0005, jitterMs = 2.0)
        println("2h +500ppm: underruns=${fast.underruns} catchUps=${fast.catchUps} maxJump=${fast.maxJump} drift=${fast.finalDriftPpm}ppm tgt=${fast.finalTargetMs}ms")
        assertEquals(0L, fast.underruns)
        assertEquals(0L, fast.catchUps)
        assertTrue("2h +500ppm maxJump=${fast.maxJump}", fast.maxJump < 900)

        val slow = simulateStereo(AudioProfile.WIFI, durationSeconds = 7200, drift = -0.0005, jitterMs = 2.0)
        println("2h -500ppm: underruns=${slow.underruns} catchUps=${slow.catchUps} maxJump=${slow.maxJump} drift=${slow.finalDriftPpm}ppm tgt=${slow.finalTargetMs}ms")
        assertEquals(0L, slow.underruns)
        assertEquals(0L, slow.catchUps)
        assertTrue("2h -500ppm maxJump=${slow.maxJump}", slow.maxJump < 900)
    }

    @Test
    fun packetLosses1_3_5PercentAndOutageRecovery() {
        for (pct in listOf(1.0, 3.0, 5.0)) {
            val r = simulateStereo(AudioProfile.WIFI, durationSeconds = 30, jitterMs = 10.0, dropPercent = pct)
            println("perte $pct%: underruns=${r.underruns} lost=${r.lost} plc=${r.concealed} maxJump=${r.maxJump} rms=${r.rms.toInt()}")
            assertTrue("rms $pct% = ${r.rms}", r.rms > 4000.0)
            assertTrue("maxJump $pct% = ${r.maxJump}", r.maxJump < 2500)
        }
        val outage = simulateStereo(AudioProfile.WIFI, durationSeconds = 20, jitterMs = 5.0, outageAtSec = 6, outageDurationSec = 5)
        println("coupure 5s: underruns=${outage.underruns} lost=${outage.lost} maxJump=${outage.maxJump} rms=${outage.rms.toInt()}")
        assertTrue("reprise après coupure 5 s", outage.underruns >= 1 && outage.rms > 3500.0)
    }

    @Test
    fun usbAndWifiProfilesMeetLatencyAndContinuityTargets() {
        val usb = simulateStereo(AudioProfile.USB, durationSeconds = 30, jitterMs = 3.0)
        println("USB 30s: underruns=${usb.underruns} catchUps=${usb.catchUps} maxJump=${usb.maxJump} tgt=${usb.finalTargetMs}ms")
        assertEquals(0L, usb.underruns)
        assertEquals(0L, usb.catchUps)
        assertTrue("USB tgt=${usb.finalTargetMs}ms", usb.finalTargetMs in 20..100)

        val wifi = simulateStereo(AudioProfile.WIFI, durationSeconds = 30, jitterMs = 15.0, spikeMs = 60.0, spikeEvery = 800)
        println("Wi-Fi 30s + blocage 60ms: underruns=${wifi.underruns} catchUps=${wifi.catchUps} maxJump=${wifi.maxJump} tgt=${wifi.finalTargetMs}ms")
        assertEquals(0L, wifi.underruns)
        assertEquals(0L, wifi.catchUps)
        assertTrue("Wi-Fi tgt=${wifi.finalTargetMs}ms", wifi.finalTargetMs in 40..180)
    }

    @Test
    fun rapidStartStop50TimesNeverLeaksOrThrows() {
        repeat(50) {
            val receiver = GameAudioReceiver(
                targetAddress = "127.0.0.1",
                profile = if (it % 2 == 0) AudioProfile.WIFI else AudioProfile.USB,
                credentialsProvider = { null },
            )
            assertFalse(receiver.start()) // refuse proprement sans session sécurisée
            receiver.stop()
            receiver.close()
            assertTrue(receiver.formatDiagnosticsReport().contains("Rapport audio RRR"))
        }
    }

    @Test
    fun speakerProtectionCutsBassAndKeepsSpeech() {
        val prot = GameAudioReceiver.SpeakerProtection(GameAudioReceiver.SAMPLE_RATE_HZ)

        fun rmsOf(buffer: ByteArray): Double {
            var sum = 0.0
            val frames = buffer.size / 4
            for (i in 0 until frames) {
                val l = readShort(buffer, i * 4).toDouble()
                val r = readShort(buffer, i * 4 + 2).toDouble()
                sum += l * l + r * r
            }
            return sqrt(sum / (2 * frames))
        }

        fun sineFrame(freqHz: Double, amp: Double): ByteArray {
            val pcm = ByteArray(GameAudioReceiver.FRAME_BYTES)
            for (i in 0 until GameAudioReceiver.FRAME_SAMPLES_PER_CHANNEL) {
                val v = (amp * sin(2.0 * Math.PI * freqHz * i / GameAudioReceiver.SAMPLE_RATE_HZ)).toInt()
                writeShortLe(pcm, i * 4, v)
                writeShortLe(pcm, i * 4 + 2, v)
            }
            return pcm
        }

        // Chaque trame est un flux neuf (une seule passe dans le filtre par trame, comme en réel).
        fun chain(freqHz: Double, amp: Double): Pair<Double, Double> {
            val input = sineFrame(freqHz, amp)
            val inputRms = rmsOf(input)
            var output = input
            repeat(20) {
                output = sineFrame(freqHz, amp)
                prot.process(output, output.size)
            }
            return inputRms to rmsOf(output)
        }

        val (bassIn, bassOut) = chain(60.0, 12_000.0)
        assertTrue("graves 60 Hz: entree=$bassIn sortie=$bassOut", bassOut < bassIn * 0.3)

        prot.reset()
        val (speechIn, speechOut) = chain(1_000.0, 8_000.0)
        val ratio = speechOut / speechIn
        assertTrue("parole 1 kHz: ratio=$ratio", ratio in 0.60..0.80)
    }

    @Test
    fun speakerProtectionStaysInPcmRangeOnFullScale() {
        val prot = GameAudioReceiver.SpeakerProtection(GameAudioReceiver.SAMPLE_RATE_HZ)
        var loud = ByteArray(GameAudioReceiver.FRAME_BYTES)
        repeat(10) {
            for (i in 0 until GameAudioReceiver.FRAME_SAMPLES_PER_CHANNEL) {
                val v = (32_600.0 * sin(2.0 * Math.PI * 440.0 * i / GameAudioReceiver.SAMPLE_RATE_HZ)).toInt()
                writeShortLe(loud, i * 4, v)
                writeShortLe(loud, i * 4 + 2, v)
            }
            prot.process(loud, loud.size)
        }
        var maxAbs = 0
        for (i in 0 until loud.size / 2) {
            val s = readShort(loud, i * 2).toInt()
            assertTrue("echantillon $i hors plage: $s", s in -32768..32767)
            maxAbs = maxOf(maxAbs, abs(s))
        }
        assertTrue("creteau=$maxAbs", maxAbs <= 32_700)
    }
}
