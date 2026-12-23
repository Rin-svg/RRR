package com.rrr.app.connection.protocol

import org.bouncycastle.crypto.agreement.ecjpake.ECJPAKECurves
import org.bouncycastle.crypto.agreement.ecjpake.ECJPAKEParticipant
import org.bouncycastle.crypto.agreement.ecjpake.ECJPAKERound1Payload
import org.bouncycastle.crypto.agreement.ecjpake.ECJPAKERound2Payload
import org.bouncycastle.crypto.agreement.ecjpake.ECJPAKEUtil
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.ECPoint
import org.bouncycastle.util.BigIntegers
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque

class JpakeVectorCompatibilityTest {
    @Test
    fun matchesBouncyCastle180ExchangeAndRrrKeyDerivation() {
        val vector = jpakeVector()
        val inputs = vector.getJSONObject("inputs")
        val curve = ECJPAKECurves.NIST_P256
        assertEquals("1.80", vector.getString("bouncyCastleVersion"))
        val phoneRandom = fixedRandom(inputs, "x1Hex", "x2Hex", "v1Hex", "v2Hex", "vAHex")
        val pcRandom = fixedRandom(inputs, "x3Hex", "x4Hex", "v3Hex", "v4Hex", "vBHex")
        val phone = participant(vector.getString("phoneParticipantId"), vector.getString("code"), phoneRandom)
        val pc = participant(vector.getString("pcParticipantId"), vector.getString("code"), pcRandom)

        assertEquals(
            vector.getString("orderHex"),
            curve.n.toFixedHex(),
        )
        assertEquals(
            inputs.getString("sHex"),
            ECJPAKEUtil.calculateS(curve.n, vector.getString("code").toCharArray()).toFixedHex(),
        )
        assertEquals(
            inputs.getString("x2sHex"),
            ECJPAKEUtil.calculateX2s(
                curve.n,
                inputs.getString("x2Hex").toBigInteger(16),
                ECJPAKEUtil.calculateS(curve.n, vector.getString("code").toCharArray()),
            ).toFixedHex(),
        )
        assertEquals(
            inputs.getString("x4sHex"),
            ECJPAKEUtil.calculateX2s(
                curve.n,
                inputs.getString("x4Hex").toBigInteger(16),
                ECJPAKEUtil.calculateS(curve.n, vector.getString("code").toCharArray()),
            ).toFixedHex(),
        )

        val phoneRound1 = phone.createRound1PayloadToSend()
        val pcRound1 = pc.createRound1PayloadToSend()
        pc.validateRound1PayloadReceived(phoneRound1)
        phone.validateRound1PayloadReceived(pcRound1)
        val phoneRound2 = phone.createRound2PayloadToSend()
        val pcRound2 = pc.createRound2PayloadToSend()
        pc.validateRound2PayloadReceived(phoneRound2)
        phone.validateRound2PayloadReceived(pcRound2)

        val messages = vector.getJSONObject("messages")
        val stage1 = encodePairFrame(
            vector,
            0uL,
            encodePhoneRound1(phoneRound1),
        )
        val stage2 = encodePairFrame(
            vector,
            0uL,
            encodePcRound1AndRound2(pcRound1, pcRound2),
        )
        val stage3 = encodePairFrame(
            vector,
            1uL,
            encodePhoneRound2(phoneRound2),
        )
        assertEquals(messages.getString("pairStage01Hex"), stage1.toHex())
        assertEquals(messages.getString("pairStage02Hex"), stage2.toHex())
        assertEquals(messages.getString("pairStage03Hex"), stage3.toHex())

        val key = phone.calculateKeyingMaterial().toFixedBytes()
        assertEquals(key.toHex(), pc.calculateKeyingMaterial().toFixedBytes().toHex())
        val transcript = vector.getString("helloHex").decodeHex() +
            vector.getString("helloAckHex").decodeHex() +
            stage1 + stage2 + stage3
        val transcriptHash = MessageDigest.getInstance("SHA-256").digest(transcript)
        val outputs = vector.getJSONObject("outputs")
        assertEquals(outputs.getString("transcriptSha256Hex"), transcriptHash.toHex())
        assertEquals(outputs.getString("sharedSecretXHex"), key.toHex())

        val prk = hkdfExtract(key, transcriptHash)
        assertEquals(outputs.getString("prkHex"), prk.toHex())
        val confirmKey = hkdfExpand(prk, "RRR/v1/key-confirm")
        assertEquals(outputs.getString("keyConfirmKeyHex"), confirmKey.toHex())
        val phoneConfirm = hmac(
            confirmKey,
            "RRR/v1/key-confirm/phone".toByteArray(Charsets.UTF_8) + transcriptHash,
        )
        val pcConfirm = hmac(
            confirmKey,
            "RRR/v1/key-confirm/pc".toByteArray(Charsets.UTF_8) + transcriptHash,
        )
        assertEquals(outputs.getString("confirmPhoneHex"), phoneConfirm.toHex())
        assertEquals(outputs.getString("confirmPcHex"), pcConfirm.toHex())
        assertEquals(
            outputs.getString("pairingMasterHex"),
            hkdfExpand(prk, "RRR/v1/pairing-master").toHex(),
        )
        assertEquals(
            outputs.getString("reconnectPasswordScalarHex"),
            ECJPAKEUtil.calculateS(
                curve.n,
                outputs.getString("pairingMasterHex").toCharArray(),
            ).toFixedHex(),
        )
        assertEquals(
            outputs.getString("phoneToPcKeyHex"),
            hkdfExpand(prk, "RRR/v1/aes-256-gcm/phone-to-pc").toHex(),
        )
        assertEquals(
            outputs.getString("pcToPhoneKeyHex"),
            hkdfExpand(prk, "RRR/v1/aes-256-gcm/pc-to-phone").toHex(),
        )

        assertEquals(
            messages.getString("pairStage04Hex"),
            encodePairFrame(vector, 2uL, byteArrayOf(4) + phoneConfirm).toHex(),
        )
        assertEquals(
            messages.getString("pairStage05Hex"),
            encodePairFrame(vector, 1uL, byteArrayOf(5) + pcConfirm).toHex(),
        )
        phoneRandom.assertExhausted()
        pcRandom.assertExhausted()
    }

    @Test
    fun wrongPairingCodeProducesDifferentConfirmedKey() {
        val vector = jpakeVector()
        val wrongCode = vector.getJSONObject("wrongCodeCase")
        val inputs = vector.getJSONObject("inputs")
        val phone = participant(
            vector.getString("phoneParticipantId"),
            wrongCode.getString("code"),
            fixedRandom(inputs, "x1Hex", "x2Hex", "v1Hex", "v2Hex", "vAHex"),
        )
        val pc = participant(
            vector.getString("pcParticipantId"),
            vector.getString("code"),
            fixedRandom(inputs, "x3Hex", "x4Hex", "v3Hex", "v4Hex", "vBHex"),
        )
        val phoneRound1 = phone.createRound1PayloadToSend()
        val pcRound1 = pc.createRound1PayloadToSend()
        pc.validateRound1PayloadReceived(phoneRound1)
        phone.validateRound1PayloadReceived(pcRound1)
        val phoneRound2 = phone.createRound2PayloadToSend()
        val pcRound2 = pc.createRound2PayloadToSend()
        pc.validateRound2PayloadReceived(phoneRound2)
        phone.validateRound2PayloadReceived(pcRound2)

        val phoneKey = phone.calculateKeyingMaterial().toFixedBytes()
        val pcKey = pc.calculateKeyingMaterial().toFixedBytes()
        assertNotEquals(phoneKey.toHex(), pcKey.toHex())
        assertEquals(
            wrongCode.getString("sHex"),
            ECJPAKEUtil.calculateS(
                ECJPAKECurves.NIST_P256.n,
                wrongCode.getString("code").toCharArray(),
            ).toFixedHex(),
        )
        assertEquals("pc-rejects-confirmation", wrongCode.getString("expected"))
    }

    private fun participant(
        participantId: String,
        password: String,
        random: FixedSecureRandom,
    ) = ECJPAKEParticipant(
        participantId,
        password.toCharArray(),
        ECJPAKECurves.NIST_P256,
        SHA256Digest(),
        random,
    )

    private fun fixedRandom(inputs: JSONObject, vararg names: String) =
        FixedSecureRandom(names.map { inputs.getString(it).decodeHex() })

    private fun encodePhoneRound1(payload: ECJPAKERound1Payload): ByteArray =
        ByteArrayOutputStream().apply {
            write(1)
            write(payload.gx1.getEncoded(false))
            writeProof(
                payload.knowledgeProofForX1.getV(),
                payload.knowledgeProofForX1.getr(),
            )
            write(payload.gx2.getEncoded(false))
            writeProof(
                payload.knowledgeProofForX2.getV(),
                payload.knowledgeProofForX2.getr(),
            )
        }.toByteArray()

    private fun encodePcRound1AndRound2(
        round1: ECJPAKERound1Payload,
        round2: ECJPAKERound2Payload,
    ): ByteArray = ByteArrayOutputStream().apply {
        write(2)
        write(round1.gx1.getEncoded(false))
        writeProof(
            round1.knowledgeProofForX1.getV(),
            round1.knowledgeProofForX1.getr(),
        )
        write(round1.gx2.getEncoded(false))
        writeProof(
            round1.knowledgeProofForX2.getV(),
            round1.knowledgeProofForX2.getr(),
        )
        write(round2.a.getEncoded(false))
        writeProof(
            round2.knowledgeProofForX2s.getV(),
            round2.knowledgeProofForX2s.getr(),
        )
    }.toByteArray()

    private fun encodePhoneRound2(payload: ECJPAKERound2Payload): ByteArray =
        ByteArrayOutputStream().apply {
            write(3)
            write(payload.a.getEncoded(false))
            writeProof(
                payload.knowledgeProofForX2s.getV(),
                payload.knowledgeProofForX2s.getr(),
            )
        }.toByteArray()

    private fun ByteArrayOutputStream.writeProof(point: ECPoint, scalar: BigInteger) {
        write(point.getEncoded(false))
        write(scalar.toFixedBytes())
    }

    private fun encodePairFrame(vector: JSONObject, sequence: ULong, payload: ByteArray): ByteArray =
        RrrFrameCodec.encodeUdp(
            RrrFrame(
                RrrMessageType.PAIR,
                vector.getString("sessionIdHex").decodeUnsignedInt(),
                sequence,
                payload,
            ),
        )

    private fun hkdfExtract(inputKey: ByteArray, salt: ByteArray): ByteArray =
        hmac(salt, inputKey)

    private fun hkdfExpand(prk: ByteArray, info: String): ByteArray {
        val generator = HKDFBytesGenerator(SHA256Digest())
        generator.init(HKDFParameters.skipExtractParameters(prk, info.toByteArray(Charsets.UTF_8)))
        return ByteArray(32).also { generator.generateBytes(it, 0, it.size) }
    }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray {
        val mac = HMac(SHA256Digest())
        mac.init(KeyParameter(key))
        mac.update(data, 0, data.size)
        return ByteArray(mac.macSize).also { mac.doFinal(it, 0) }
    }

    private fun jpakeVector(): JSONObject {
        val input = requireNotNull(javaClass.classLoader?.getResourceAsStream("jpake-v1.json"))
        val vectors = JSONObject(input.bufferedReader().use { it.readText() }).getJSONArray("vectors")
        return (0 until vectors.length())
            .map { vectors.getJSONObject(it) }
            .first { it.getString("name") == "jpake-p256-new-pairing" }
    }

    private fun String.decodeHex(): ByteArray {
        require(length % 2 == 0)
        return chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    private fun String.decodeUnsignedInt(): Long =
        decodeHex().fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 0xff) }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private fun BigInteger.toFixedBytes(): ByteArray = BigIntegers.asUnsignedByteArray(32, this)

    private fun BigInteger.toFixedHex(): String = toFixedBytes().toHex()

    private class FixedSecureRandom(values: List<ByteArray>) : SecureRandom() {
        private val remaining = ArrayDeque(values)

        override fun nextBytes(bytes: ByteArray) {
            val next = remaining.removeFirst()
            check(next.size == bytes.size) {
                "Expected ${bytes.size} deterministic random bytes, got ${next.size}"
            }
            next.copyInto(bytes)
        }

        fun assertExhausted() {
            assertTrue(remaining.isEmpty())
        }
    }
}
