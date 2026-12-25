package com.rrr.app.connection.protocol

import org.bouncycastle.crypto.agreement.ecjpake.ECJPAKECurves
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.ECPoint
import org.bouncycastle.util.BigIntegers
import org.bouncycastle.util.Arrays as BouncyArrays
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom

internal enum class JpakeRole {
    PHONE,
    PC,
}

internal fun interface JpakeScalarSource {
    fun nextScalar(): BigInteger
}

internal class SecureJpakeScalarSource(
    private val secureRandom: SecureRandom = SecureRandom(),
) : JpakeScalarSource {
    override fun nextScalar(): BigInteger =
        BigIntegers.createRandomInRange(
            BigInteger.ONE,
            ECJPAKECurves.NIST_P256.n.subtract(BigInteger.ONE),
            secureRandom,
        )
}

internal class RrrJpakeSessionKeys(
    val sharedSecretX: ByteArray,
    val transcriptHash: ByteArray,
    val prk: ByteArray,
    val keyConfirmKey: ByteArray,
    val confirmPhone: ByteArray,
    val confirmPc: ByteArray,
    val pairingMaster: ByteArray,
    val phoneToPcKey: ByteArray,
    val pcToPhoneKey: ByteArray,
) : AutoCloseable {
    override fun close() {
        sharedSecretX.fill(0)
        transcriptHash.fill(0)
        prk.fill(0)
        keyConfirmKey.fill(0)
        confirmPhone.fill(0)
        confirmPc.fill(0)
        pairingMaster.fill(0)
        phoneToPcKey.fill(0)
        pcToPhoneKey.fill(0)
    }
}

internal class RrrJpakeParticipant(
    private val role: JpakeRole,
    private val sessionId: Long,
    helloFrame: ByteArray,
    helloAckFrame: ByteArray,
    password: CharArray,
    private val scalarSource: JpakeScalarSource = SecureJpakeScalarSource(),
) : AutoCloseable {
    private enum class Step {
        INITIAL,
        PHONE_STAGE_01_SENT,
        PHONE_STAGE_03_SENT,
        PHONE_STAGE_04_SENT,
        PC_STAGE_01_PROCESSED,
        PC_STAGE_03_PROCESSED,
        COMPLETED,
    }

    private val helloBytes = helloFrame.copyOf()
    private val helloAckBytes = helloAckFrame.copyOf()
    private var secret = try {
        deriveSecretScalar(password)
    } finally {
        password.fill('\u0000')
    }
    private var step = Step.INITIAL
    private var x2 = BigInteger.ZERO
    private var x4 = BigInteger.ZERO
    private var g1: ECPoint? = null
    private var g2: ECPoint? = null
    private var g3: ECPoint? = null
    private var g4: ECPoint? = null
    private var frame01: ByteArray? = null
    private var frame02: ByteArray? = null
    private var frame03: ByteArray? = null
    private var keys: RrrJpakeSessionKeys? = null
    private var closed = false

    init {
        require(sessionId in 1..UINT32_MAX) { "Session ID must be a nonzero unsigned 32-bit value" }
        require(password.isNotEmpty()) { "J-PAKE password must not be empty" }
        validateFrame(helloBytes, RrrMessageType.HELLO, 0, 0uL)
        validateFrame(helloAckBytes, RrrMessageType.HELLO_ACK, sessionId, 0uL)
    }

    fun createStage01(): ByteArray {
        checkRole(JpakeRole.PHONE)
        checkStep(Step.INITIAL)

        val x1 = scalarSource.nextScalar()
        x2 = scalarSource.nextScalar()
        val v1 = scalarSource.nextScalar()
        val v2 = scalarSource.nextScalar()
        val ownId = PHONE_PARTICIPANT_ID
        val g1Local = multiply(GENERATOR, x1)
        val g2Local = multiply(GENERATOR, x2)
        val proof1 = SchnorrProof.create(GENERATOR, g1Local, x1, v1, ownId)
        val proof2 = SchnorrProof.create(GENERATOR, g2Local, x2, v2, ownId)

        g1 = g1Local
        g2 = g2Local
        val content = encodeContent(
            encodePoint(g1Local),
            encodePoint(proof1.v),
            encodeScalar(proof1.r),
            encodePoint(g2Local),
            encodePoint(proof2.v),
            encodeScalar(proof2.r),
        )
        check(content.size == STAGE_01_CONTENT_SIZE) { "Invalid PAIR stage 0x01 size" }
        return buildFrame(STAGE_01, 0uL, content).also {
            frame01 = it.copyOf()
            step = Step.PHONE_STAGE_01_SENT
        }
    }

    fun processStage02(encodedFrame: ByteArray): ByteArray {
        checkRole(JpakeRole.PHONE)
        checkStep(Step.PHONE_STAGE_01_SENT)
        val payload = pairPayload(encodedFrame, sequence = 0uL)
        requireStage(payload, STAGE_02, STAGE_02_CONTENT_SIZE)

        val reader = PayloadReader(payload, 1)
        val g3Local = reader.readPoint()
        val v3 = reader.readPoint()
        val r3 = reader.readScalar()
        val g4Local = reader.readPoint()
        val v4 = reader.readPoint()
        val r4 = reader.readScalar()
        val b = reader.readPoint()
        val vB = reader.readPoint()
        val rB = reader.readScalar()
        reader.requireFinished()

        SchnorrProof.verifyOrThrow(GENERATOR, g3Local, v3, r3, PC_PARTICIPANT_ID)
        SchnorrProof.verifyOrThrow(GENERATOR, g4Local, v4, r4, PC_PARTICIPANT_ID)
        val genA = addPoints(checkNotNull(g1), g3Local, g4Local)
        val genB = addPoints(checkNotNull(g1), checkNotNull(g2), g3Local)
        SchnorrProof.verifyOrThrow(genB, b, vB, rB, PC_PARTICIPANT_ID)

        val x2s = x2.multiply(secret).mod(ORDER)
        val a = multiply(genA, x2s)
        val proofA = SchnorrProof.create(
            genA,
            a,
            x2s,
            scalarSource.nextScalar(),
            PHONE_PARTICIPANT_ID,
        )
        val sharedPoint = multiply(subtract(b, multiply(g4Local, x2s)), x2)
        val sharedX = encodeXCoordinate(sharedPoint)

        val content = encodeContent(
            encodePoint(a),
            encodePoint(proofA.v),
            encodeScalar(proofA.r),
        )
        check(content.size == STAGE_03_CONTENT_SIZE) { "Invalid PAIR stage 0x03 size" }
        val frame03 = buildFrame(STAGE_03, 1uL, content)

        g3 = g3Local
        g4 = g4Local
        frame02 = encodedFrame.copyOf()
        this.frame03 = frame03
        try {
            keys = deriveKeys(sharedX)
        } finally {
            sharedX.fill(0)
        }
        step = Step.PHONE_STAGE_03_SENT
        return frame03.copyOf()
    }

    fun createStage04(): ByteArray {
        checkRole(JpakeRole.PHONE)
        checkStep(Step.PHONE_STAGE_03_SENT)
        val frame04 = buildFrame(STAGE_04, 2uL, checkNotNull(keys).confirmPhone)
        step = Step.PHONE_STAGE_04_SENT
        return frame04
    }

    fun verifyStage05(encodedFrame: ByteArray): RrrJpakeSessionKeys {
        checkRole(JpakeRole.PHONE)
        checkStep(Step.PHONE_STAGE_04_SENT)
        val payload = pairPayload(encodedFrame, sequence = 1uL)
        requireStage(payload, STAGE_05, CONFIRMATION_SIZE)
        if (!BouncyArrays.constantTimeAreEqual(payload.copyOfRange(1, payload.size), checkNotNull(keys).confirmPc)) {
            throw SecurityException("RRR key confirmation failed")
        }
        step = Step.COMPLETED
        return checkNotNull(keys)
    }

    fun processStage01AndCreateStage02(encodedFrame: ByteArray): ByteArray {
        checkRole(JpakeRole.PC)
        checkStep(Step.INITIAL)
        val payload = pairPayload(encodedFrame, sequence = 0uL)
        requireStage(payload, STAGE_01, STAGE_01_CONTENT_SIZE)

        val reader = PayloadReader(payload, 1)
        val g1Local = reader.readPoint()
        val v1 = reader.readPoint()
        val r1 = reader.readScalar()
        val g2Local = reader.readPoint()
        val v2 = reader.readPoint()
        val r2 = reader.readScalar()
        reader.requireFinished()
        SchnorrProof.verifyOrThrow(GENERATOR, g1Local, v1, r1, PHONE_PARTICIPANT_ID)
        SchnorrProof.verifyOrThrow(GENERATOR, g2Local, v2, r2, PHONE_PARTICIPANT_ID)

        val x3 = scalarSource.nextScalar()
        x4 = scalarSource.nextScalar()
        val g3Local = multiply(GENERATOR, x3)
        val g4Local = multiply(GENERATOR, x4)
        val proof3 = SchnorrProof.create(
            GENERATOR,
            g3Local,
            x3,
            scalarSource.nextScalar(),
            PC_PARTICIPANT_ID,
        )
        val proof4 = SchnorrProof.create(
            GENERATOR,
            g4Local,
            x4,
            scalarSource.nextScalar(),
            PC_PARTICIPANT_ID,
        )

        val genB = addPoints(g1Local, g2Local, g3Local)
        val x4s = x4.multiply(secret).mod(ORDER)
        val b = multiply(genB, x4s)
        val proofB = SchnorrProof.create(
            genB,
            b,
            x4s,
            scalarSource.nextScalar(),
            PC_PARTICIPANT_ID,
        )
        val content = encodeContent(
            encodePoint(g3Local),
            encodePoint(proof3.v),
            encodeScalar(proof3.r),
            encodePoint(g4Local),
            encodePoint(proof4.v),
            encodeScalar(proof4.r),
            encodePoint(b),
            encodePoint(proofB.v),
            encodeScalar(proofB.r),
        )
        check(content.size == STAGE_02_CONTENT_SIZE) { "Invalid PAIR stage 0x02 size" }
        val frame02 = buildFrame(STAGE_02, 0uL, content)

        g1 = g1Local
        g2 = g2Local
        g3 = g3Local
        g4 = g4Local
        frame01 = encodedFrame.copyOf()
        this.frame02 = frame02
        step = Step.PC_STAGE_01_PROCESSED
        return frame02.copyOf()
    }

    fun processStage03(encodedFrame: ByteArray) {
        checkRole(JpakeRole.PC)
        checkStep(Step.PC_STAGE_01_PROCESSED)
        val payload = pairPayload(encodedFrame, sequence = 1uL)
        requireStage(payload, STAGE_03, STAGE_03_CONTENT_SIZE)

        val reader = PayloadReader(payload, 1)
        val a = reader.readPoint()
        val vA = reader.readPoint()
        val rA = reader.readScalar()
        reader.requireFinished()
        val genA = addPoints(checkNotNull(g1), checkNotNull(g3), checkNotNull(g4))
        SchnorrProof.verifyOrThrow(genA, a, vA, rA, PHONE_PARTICIPANT_ID)

        val x4s = x4.multiply(secret).mod(ORDER)
        val sharedPoint = multiply(subtract(a, multiply(checkNotNull(g2), x4s)), x4)
        val sharedX = encodeXCoordinate(sharedPoint)
        frame03 = encodedFrame.copyOf()
        try {
            keys = deriveKeys(sharedX)
        } finally {
            sharedX.fill(0)
        }
        step = Step.PC_STAGE_03_PROCESSED
    }

    fun verifyStage04AndCreateStage05(encodedFrame: ByteArray): ByteArray {
        checkRole(JpakeRole.PC)
        checkStep(Step.PC_STAGE_03_PROCESSED)
        val payload = pairPayload(encodedFrame, sequence = 2uL)
        requireStage(payload, STAGE_04, CONFIRMATION_SIZE)
        if (!BouncyArrays.constantTimeAreEqual(payload.copyOfRange(1, payload.size), checkNotNull(keys).confirmPhone)) {
            throw SecurityException("RRR key confirmation failed")
        }

        val frame05 = buildFrame(STAGE_05, 1uL, checkNotNull(keys).confirmPc)
        step = Step.COMPLETED
        return frame05
    }

    fun confirmedSessionKeys(): RrrJpakeSessionKeys {
        checkStep(Step.COMPLETED)
        return checkNotNull(keys)
    }

    override fun close() {
        if (!closed) {
            keys?.close()
            secret = BigInteger.ZERO
            x2 = BigInteger.ZERO
            x4 = BigInteger.ZERO
            g1 = null
            g2 = null
            g3 = null
            g4 = null
            helloBytes.fill(0)
            helloAckBytes.fill(0)
            frame01?.fill(0)
            frame02?.fill(0)
            frame03?.fill(0)
            closed = true
        }
    }

    private fun deriveKeys(sharedX: ByteArray): RrrJpakeSessionKeys {
        val transcript = encodeContent(
            helloBytes,
            helloAckBytes,
            checkNotNull(frame01),
            checkNotNull(frame02),
            checkNotNull(frame03),
        )
        val transcriptHash = sha256(transcript)
        transcript.fill(0)
        val prk = hmacSha256(transcriptHash, sharedX)
        val confirmKey = hkdfExpand(prk, "RRR/v1/key-confirm")
        val confirmPhone = hmacSha256(
            confirmKey,
            encodeContent("RRR/v1/key-confirm/phone".toByteArray(Charsets.UTF_8), transcriptHash),
        )
        val confirmPc = hmacSha256(
            confirmKey,
            encodeContent("RRR/v1/key-confirm/pc".toByteArray(Charsets.UTF_8), transcriptHash),
        )
        return RrrJpakeSessionKeys(
            sharedSecretX = sharedX.copyOf(),
            transcriptHash = transcriptHash,
            prk = prk,
            keyConfirmKey = confirmKey,
            confirmPhone = confirmPhone,
            confirmPc = confirmPc,
            pairingMaster = hkdfExpand(prk, "RRR/v1/pairing-master"),
            phoneToPcKey = hkdfExpand(prk, "RRR/v1/aes-256-gcm/phone-to-pc"),
            pcToPhoneKey = hkdfExpand(prk, "RRR/v1/aes-256-gcm/pc-to-phone"),
        )
    }

    private fun pairPayload(encodedFrame: ByteArray, sequence: ULong): ByteArray {
        val frame = RrrFrameCodec.decodeUdp(encodedFrame)
        if (
            frame.type != RrrMessageType.PAIR ||
            frame.sessionId != sessionId ||
            frame.sequence != sequence
        ) {
            throw RrrProtocolException(
                "Unexpected PAIR frame: type=${frame.type}, session ID=${frame.sessionId} " +
                    "(expected $sessionId), sequence=${frame.sequence} (expected $sequence)",
            )
        }
        return frame.payload
    }

    private fun buildFrame(stage: Byte, sequence: ULong, content: ByteArray): ByteArray =
        RrrFrameCodec.encodeUdp(
            RrrFrame(
                RrrMessageType.PAIR,
                sessionId,
                sequence,
                byteArrayOf(stage) + content,
            ),
        )

    private fun checkRole(expected: JpakeRole) {
        check(!closed) { "J-PAKE participant is closed" }
        check(role == expected) { "Unexpected J-PAKE role for this step" }
    }

    private fun checkStep(expected: Step) {
        check(!closed) { "J-PAKE participant is closed" }
        check(step == expected) { "Unexpected J-PAKE step order" }
    }

    private class PayloadReader(
        private val payload: ByteArray,
        offset: Int,
    ) {
        private var offset = offset

        fun readPoint(): ECPoint {
            requireRemaining(POINT_SIZE)
            val encoded = payload.copyOfRange(offset, offset + POINT_SIZE)
            offset += POINT_SIZE
            return decodePoint(encoded)
        }

        fun readScalar(): BigInteger {
            requireRemaining(SCALAR_SIZE)
            val encoded = payload.copyOfRange(offset, offset + SCALAR_SIZE)
            offset += SCALAR_SIZE
            return decodeScalar(encoded)
        }

        fun requireFinished() {
            if (offset != payload.size) {
                throw RrrProtocolException("Unexpected trailing PAIR data")
            }
        }

        private fun requireRemaining(size: Int) {
            if (payload.size - offset < size) {
                throw RrrProtocolException("Truncated PAIR payload")
            }
        }
    }

    private data class SchnorrProof(
        val v: ECPoint,
        val r: BigInteger,
    ) {
        companion object {
            fun create(
                basePoint: ECPoint,
                publicPoint: ECPoint,
                secret: BigInteger,
                nonce: BigInteger,
                userId: String,
            ): SchnorrProof {
                val base = basePoint.normalize()
                val public = publicPoint.normalize()
                val v = multiply(base, nonce)
                val challenge = challenge(base, v, public, userId)
                val r = nonce.subtract(secret.multiply(challenge)).mod(ORDER)
                val proof = SchnorrProof(v, r)
                if (!proof.verify(base, public, userId)) {
                    throw SecurityException("Could not create a valid Schnorr proof")
                }
                return proof
            }

            fun verifyOrThrow(
                basePoint: ECPoint,
                publicPoint: ECPoint,
                vPoint: ECPoint,
                r: BigInteger,
                userId: String,
            ) {
                val proof = SchnorrProof(vPoint, r)
                if (!proof.verify(basePoint, publicPoint, userId)) {
                    throw SecurityException("Invalid J-PAKE Schnorr proof")
                }
            }

            private fun SchnorrProof.verify(
                basePoint: ECPoint,
                publicPoint: ECPoint,
                userId: String,
            ): Boolean {
                if (
                    basePoint.isInfinity || publicPoint.isInfinity || v.isInfinity ||
                    !basePoint.isValid || !publicPoint.isValid || !v.isValid ||
                    r.signum() <= 0 || r >= ORDER
                ) {
                    return false
                }
                val h = challenge(basePoint, v, publicPoint, userId)
                return multiply(basePoint, r)
                    .add(multiply(publicPoint, h))
                    .normalize() == v.normalize()
            }

            private fun challenge(
                basePoint: ECPoint,
                vPoint: ECPoint,
                publicPoint: ECPoint,
                userId: String,
            ): BigInteger {
                val userBytes = userId.toByteArray(Charsets.UTF_8)
                val input = encodeContent(
                    encodeLengthPrefixed(basePoint.normalize().getEncoded(true)),
                    encodeLengthPrefixed(vPoint.normalize().getEncoded(true)),
                    encodeLengthPrefixed(publicPoint.normalize().getEncoded(true)),
                    encodeLengthPrefixed(userBytes),
                )
                val digest = sha256(input)
                input.fill(0)
                return BigInteger(digest).mod(ORDER).also { digest.fill(0) }
            }
        }
    }

    companion object {
        const val PHONE_PARTICIPANT_ID = "RRR-phone-v1"
        const val PC_PARTICIPANT_ID = "RRR-pc-v1"
        private const val POINT_SIZE = 65
        private const val SCALAR_SIZE = 32
        private const val STAGE_01_CONTENT_SIZE = 324
        private const val STAGE_02_CONTENT_SIZE = 486
        private const val STAGE_03_CONTENT_SIZE = 162
        private const val CONFIRMATION_SIZE = 32
        private const val STAGE_01: Byte = 0x01
        private const val STAGE_02: Byte = 0x02
        private const val STAGE_03: Byte = 0x03
        private const val STAGE_04: Byte = 0x04
        private const val STAGE_05: Byte = 0x05
        private const val UINT32_MAX = 0xffff_ffffL
        private val CURVE_SPEC = ECJPAKECurves.NIST_P256
        private val CURVE = CURVE_SPEC.curve
        private val GENERATOR = CURVE_SPEC.g.normalize()
        private val ORDER = CURVE_SPEC.n

        private fun validateFrame(
            encodedFrame: ByteArray,
            type: RrrMessageType,
            sessionId: Long,
            sequence: ULong,
        ) {
            val frame = RrrFrameCodec.decodeUdp(encodedFrame)
            if (frame.type != type || frame.sessionId != sessionId || frame.sequence != sequence) {
                throw RrrProtocolException("Unexpected J-PAKE transcript frame")
            }
        }

        private fun deriveSecretScalar(password: CharArray): BigInteger {
            require(password.isNotEmpty()) { "J-PAKE password must not be empty" }
            require(password.all { it.code in 0x01..0x7f }) {
                "J-PAKE password must contain nonzero ASCII characters only"
            }
            val encoded = ByteArray(password.size) { password[it].code.toByte() }
            return try {
                BigInteger(1, encoded).mod(ORDER).also {
                    if (it.signum() == 0) {
                        throw SecurityException("J-PAKE password scalar is zero")
                    }
                }
            } finally {
                encoded.fill(0)
            }
        }

        private fun requireStage(payload: ByteArray, stage: Byte, contentSize: Int) {
            if (payload.size != contentSize + 1 || payload[0] != stage) {
                throw RrrProtocolException("Invalid J-PAKE stage 0x${stage.toInt().toString(16)}")
            }
        }

        private fun encodePoint(point: ECPoint): ByteArray {
            val normalized = point.normalize()
            if (normalized.isInfinity || !normalized.isValid) {
                throw SecurityException("Invalid P-256 point")
            }
            return normalized.getEncoded(false).also {
                if (it.size != POINT_SIZE || it[0] != 0x04.toByte()) {
                    throw RrrProtocolException("Invalid uncompressed P-256 point encoding")
                }
            }
        }

        private fun decodePoint(encoded: ByteArray): ECPoint {
            if (encoded.size != POINT_SIZE || encoded[0] != 0x04.toByte()) {
                throw RrrProtocolException("Invalid uncompressed P-256 point encoding")
            }
            val point = try {
                CURVE.decodePoint(encoded).normalize()
            } catch (exception: IllegalArgumentException) {
                throw RrrProtocolException("Invalid P-256 point encoding")
            }
            if (point.isInfinity || !point.isValid || !encodePoint(point).contentEquals(encoded)) {
                throw SecurityException("Invalid P-256 point")
            }
            return point
        }

        private fun encodeScalar(scalar: BigInteger): ByteArray {
            if (scalar.signum() <= 0 || scalar >= ORDER) {
                throw SecurityException("Invalid P-256 scalar")
            }
            return BigIntegers.asUnsignedByteArray(SCALAR_SIZE, scalar)
        }

        private fun decodeScalar(encoded: ByteArray): BigInteger {
            if (encoded.size != SCALAR_SIZE) {
                throw RrrProtocolException("Invalid J-PAKE scalar length")
            }
            val scalar = BigInteger(1, encoded)
            if (scalar.signum() <= 0 || scalar >= ORDER) {
                throw SecurityException("Invalid J-PAKE scalar")
            }
            return scalar
        }

        private fun encodeXCoordinate(point: ECPoint): ByteArray =
            encodePoint(point).copyOfRange(1, 33)

        private fun addPoints(vararg points: ECPoint): ECPoint {
            require(points.isNotEmpty())
            var sum = points.first()
            for (index in 1 until points.size) {
                sum = sum.add(points[index])
            }
            return sum.normalize().also {
                if (it.isInfinity || !it.isValid) {
                    throw SecurityException("Invalid J-PAKE point sum")
                }
            }
        }

        private fun subtract(left: ECPoint, right: ECPoint): ECPoint =
            left.subtract(right).normalize().also {
                if (it.isInfinity || !it.isValid) {
                    throw SecurityException("Invalid J-PAKE point difference")
                }
            }

        private fun multiply(point: ECPoint, scalar: BigInteger): ECPoint =
            point.multiply(scalar).normalize().also {
                if (it.isInfinity || !it.isValid) {
                    throw SecurityException("Invalid J-PAKE point multiplication")
                }
            }

        private fun encodeLengthPrefixed(value: ByteArray): ByteArray =
            ByteBuffer.allocate(Int.SIZE_BYTES + value.size)
                .order(ByteOrder.BIG_ENDIAN)
                .putInt(value.size)
                .put(value)
                .array()

        private fun encodeContent(vararg parts: ByteArray): ByteArray {
            val length = parts.sumOf(ByteArray::size)
            val output = ByteArrayOutputStream(length)
            parts.forEach { output.write(it) }
            return output.toByteArray()
        }

        private fun sha256(input: ByteArray): ByteArray {
            val digest = SHA256Digest()
            digest.update(input, 0, input.size)
            return ByteArray(digest.digestSize).also { digest.doFinal(it, 0) }
        }

        private fun hmacSha256(key: ByteArray, input: ByteArray): ByteArray {
            val hmac = HMac(SHA256Digest())
            hmac.init(KeyParameter(key))
            hmac.update(input, 0, input.size)
            return ByteArray(hmac.macSize).also { hmac.doFinal(it, 0) }
        }

        private fun hkdfExpand(prk: ByteArray, info: String): ByteArray {
            val generator = HKDFBytesGenerator(SHA256Digest())
            generator.init(
                HKDFParameters.skipExtractParameters(prk, info.toByteArray(Charsets.UTF_8)),
            )
            return ByteArray(KEY_SIZE).also { generator.generateBytes(it, 0, it.size) }
        }

        private const val KEY_SIZE = 32
    }
}
