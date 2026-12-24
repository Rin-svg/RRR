package com.rrr.app.connection.protocol

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.math.BigInteger
import java.util.ArrayDeque

class RrrJpakeParticipantTest {
    @Test
    fun phoneSideMatchesSharedVector() {
        val vector = vector()
        val inputs = vector.getJSONObject("inputs")
        val messages = vector.getJSONObject("messages")
        val outputs = vector.getJSONObject("outputs")
        val phone = RrrJpakeParticipant(
            JpakeRole.PHONE,
            vector.getString("sessionIdHex").toLong(16),
            vector.getString("helloHex").decodeHex(),
            vector.getString("helloAckHex").decodeHex(),
            vector.getString("code").toCharArray(),
            scalarSource(inputs, "x1Hex", "x2Hex", "v1Hex", "v2Hex", "vAHex"),
        )

        try {
            val stage01 = phone.createStage01()
            val stage03 = phone.processStage02(messages.getString("pairStage02Hex").decodeHex())
            val stage04 = phone.createStage04()
            val keys = phone.verifyStage05(messages.getString("pairStage05Hex").decodeHex())

            assertEquals(messages.getString("pairStage01Hex"), stage01.toHex())
            assertEquals(messages.getString("pairStage03Hex"), stage03.toHex())
            assertEquals(messages.getString("pairStage04Hex"), stage04.toHex())
            assertKeys(outputs, keys)
        } finally {
            phone.close()
        }
    }

    @Test
    fun pcSideMatchesSharedVector() {
        val vector = vector()
        val inputs = vector.getJSONObject("inputs")
        val messages = vector.getJSONObject("messages")
        val outputs = vector.getJSONObject("outputs")
        val pc = RrrJpakeParticipant(
            JpakeRole.PC,
            vector.getString("sessionIdHex").toLong(16),
            vector.getString("helloHex").decodeHex(),
            vector.getString("helloAckHex").decodeHex(),
            vector.getString("code").toCharArray(),
            scalarSource(inputs, "x3Hex", "x4Hex", "v3Hex", "v4Hex", "vBHex"),
        )

        try {
            val stage02 = pc.processStage01AndCreateStage02(
                messages.getString("pairStage01Hex").decodeHex(),
            )
            pc.processStage03(messages.getString("pairStage03Hex").decodeHex())
            val stage05 = pc.verifyStage04AndCreateStage05(
                messages.getString("pairStage04Hex").decodeHex(),
            )

            assertEquals(messages.getString("pairStage02Hex"), stage02.toHex())
            assertEquals(messages.getString("pairStage05Hex"), stage05.toHex())
            assertKeys(outputs, pc.confirmedSessionKeys())
        } finally {
            pc.close()
        }
    }

    @Test
    fun wrongCodeAndTamperedProofAreRejected() {
        val vector = vector()
        val inputs = vector.getJSONObject("inputs")
        val messages = vector.getJSONObject("messages")
        val wrongCode = vector.getJSONObject("wrongCodeCase")
        val sessionId = vector.getString("sessionIdHex").toLong(16)
        val hello = vector.getString("helloHex").decodeHex()
        val helloAck = vector.getString("helloAckHex").decodeHex()

        val wrongPhone = RrrJpakeParticipant(
            JpakeRole.PHONE,
            sessionId,
            hello,
            helloAck,
            wrongCode.getString("code").toCharArray(),
            scalarSource(inputs, "x1Hex", "x2Hex", "v1Hex", "v2Hex", "vAHex"),
        )
        val pc = RrrJpakeParticipant(
            JpakeRole.PC,
            sessionId,
            hello,
            helloAck,
            vector.getString("code").toCharArray(),
            scalarSource(inputs, "x3Hex", "x4Hex", "v3Hex", "v4Hex", "vBHex"),
        )
        try {
            val stage01 = wrongPhone.createStage01()
            assertEquals(messages.getString("pairStage01Hex"), stage01.toHex())
            val stage02 = pc.processStage01AndCreateStage02(stage01)
            val stage03 = wrongPhone.processStage02(stage02)
            pc.processStage03(stage03)
            val wrongStage04 = wrongPhone.createStage04()

            assertThrows(SecurityException::class.java) {
                pc.verifyStage04AndCreateStage05(wrongStage04)
            }

            val tamperedProof = messages.getString("pairStage01Hex")
                .decodeHex()
                .apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() }
            val otherPc = RrrJpakeParticipant(
                JpakeRole.PC,
                sessionId,
                hello,
                helloAck,
                vector.getString("code").toCharArray(),
                scalarSource(inputs, "x3Hex", "x4Hex", "v3Hex", "v4Hex", "vBHex"),
            )
            try {
                assertThrows(SecurityException::class.java) {
                    otherPc.processStage01AndCreateStage02(tamperedProof)
                }
                val offCurvePoint = messages.getString("pairStage01Hex")
                    .decodeHex()
                    .apply { fill(0.toByte(), 19, 83) }
                assertThrows(RrrProtocolException::class.java) {
                    otherPc.processStage01AndCreateStage02(offCurvePoint)
                }
            } finally {
                otherPc.close()
            }
        } finally {
            wrongPhone.close()
            pc.close()
        }
    }

    private fun assertKeys(outputs: JSONObject, actual: RrrJpakeSessionKeys) {
        assertEquals(outputs.getString("sharedSecretXHex"), actual.sharedSecretX.toHex())
        assertEquals(outputs.getString("transcriptSha256Hex"), actual.transcriptHash.toHex())
        assertEquals(outputs.getString("prkHex"), actual.prk.toHex())
        assertEquals(outputs.getString("keyConfirmKeyHex"), actual.keyConfirmKey.toHex())
        assertEquals(outputs.getString("confirmPhoneHex"), actual.confirmPhone.toHex())
        assertEquals(outputs.getString("confirmPcHex"), actual.confirmPc.toHex())
        assertEquals(outputs.getString("pairingMasterHex"), actual.pairingMaster.toHex())
        assertEquals(outputs.getString("phoneToPcKeyHex"), actual.phoneToPcKey.toHex())
        assertEquals(outputs.getString("pcToPhoneKeyHex"), actual.pcToPhoneKey.toHex())
    }

    private fun scalarSource(inputs: JSONObject, vararg names: String): JpakeScalarSource {
        val values = ArrayDeque(names.map { BigInteger(inputs.getString(it), 16) })
        return JpakeScalarSource {
            check(values.isNotEmpty()) { "No deterministic J-PAKE scalar remains" }
            values.removeFirst()
        }
    }

    private fun vector(): JSONObject {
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

    private fun ByteArray.toHex(): String =
        joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
