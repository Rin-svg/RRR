package com.rrr.app.connection.protocol

import com.rrr.app.connection.GamepadState
import com.rrr.app.connection.InputState
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.UnicodeTextState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Conflation : seule une répétition strictement identique fusionne ; tout état analogique
 * distinct de la manette (mouvement bref compris) et toute transition discrète (boutons,
 * D-Pad, touches) restent ordonnés. La souris ne fusionne que sur canal stream.
 */
class RrrInputConflationTest {

    // ----- Règle RrrInputConflation.coalescible -----

    @Test
    fun gamepadAnalogStatesCoalesceWhenButtonsAndDpadMatch() {
        // §3.3 : manette fusionnée si les boutons et le D-Pad sont identiques.
        assertTrue(
            RrrInputConflation.coalescible(
                gamepad(buttons = 1, leftX = 100),
                gamepad(buttons = 1, leftX = 900),
                streamChannel = true,
            ),
        )
        assertTrue(
            RrrInputConflation.coalescible(
                gamepad(buttons = 1, leftX = 100),
                gamepad(buttons = 1, leftX = 900),
                streamChannel = false,
            ),
        )
        assertTrue(
            RrrInputConflation.coalescible(
                gamepad(buttons = 0, leftX = 32767, leftY = 0),
                gamepad(buttons = 0, leftX = 0, leftY = -32767),
                streamChannel = false,
            ),
        )
        assertTrue(
            RrrInputConflation.coalescible(
                gamepad(leftTrigger = 0),
                gamepad(leftTrigger = 255),
                streamChannel = true,
            ),
        )
    }

    @Test
    fun identicalGamepadRepeatsCoalesceOnEveryChannel() {
        // Le renvoi périodique 50 ms du même état reste fusionné (aucune accumulation).
        assertTrue(
            RrrInputConflation.coalescible(
                gamepad(buttons = 1, leftX = 100, leftY = -200, leftTrigger = 128),
                gamepad(buttons = 1, leftX = 100, leftY = -200, leftTrigger = 128),
                streamChannel = true,
            ),
        )
        assertTrue(
            RrrInputConflation.coalescible(
                gamepad(buttons = 1, leftX = 100),
                gamepad(buttons = 1, leftX = 100),
                streamChannel = false,
            ),
        )
    }

    @Test
    fun gamepadButtonOrDpadChangeIsNeverCoalesced() {
        assertFalse(
            RrrInputConflation.coalescible(
                gamepad(buttons = 1, leftX = 100),
                gamepad(buttons = 0, leftX = 900),
                streamChannel = true,
            ),
        )
        assertFalse(
            RrrInputConflation.coalescible(
                gamepad(buttons = 0, dpad = 0, leftX = 100),
                gamepad(buttons = 0, dpad = 4, leftX = 900),
                streamChannel = true,
            ),
        )
    }

    @Test
    fun mouseMovementCoalescesOnlyOnStreamChannels() {
        val pending = MouseState(buttons = 0, x = 10, y = 10, wheelVertical = 0, wheelHorizontal = 0)
        val incoming = MouseState(buttons = 0, x = 90, y = 40, wheelVertical = 3, wheelHorizontal = 0)

        // RFCOMM : mouvements fusionnés (les X/Y sont des cumuls, le plus récent suffit).
        assertTrue(RrrInputConflation.coalescible(pending, incoming, streamChannel = true))
        // UDP : strictement inchangé, jamais de fusion de la souris.
        assertFalse(RrrInputConflation.coalescible(pending, incoming, streamChannel = false))
    }

    @Test
    fun mouseButtonChangeIsNeverCoalesced() {
        val pressed = MouseState(buttons = 1, x = 10, y = 10, wheelVertical = 0, wheelHorizontal = 0)
        val released = MouseState(buttons = 0, x = 20, y = 15, wheelVertical = 0, wheelHorizontal = 0)

        assertFalse(RrrInputConflation.coalescible(pressed, released, streamChannel = true))
        assertFalse(RrrInputConflation.coalescible(released, pressed, streamChannel = true))
    }

    @Test
    fun keyboardAndUnicodeStatesAreNeverCoalesced() {
        val keyDown = KeyboardState(0, listOf(0x04))
        val keyDownAgain = KeyboardState(0, listOf(0x04))
        val text = UnicodeTextState("a")
        val textAgain = UnicodeTextState("a")

        assertFalse(RrrInputConflation.coalescible(keyDown, keyDownAgain, streamChannel = true))
        assertFalse(RrrInputConflation.coalescible(keyDown, keyDownAgain, streamChannel = false))
        assertFalse(RrrInputConflation.coalescible(text, textAgain, streamChannel = true))
    }

    @Test
    fun statesOfDifferentTypesAreNeverCoalesced() {
        assertFalse(
            RrrInputConflation.coalescible(
                KeyboardState(0, listOf(0x04)),
                MouseState(0, 10, 10, 0, 0),
                streamChannel = true,
            ),
        )
        assertFalse(
            RrrInputConflation.coalescible(
                gamepad(buttons = 1),
                KeyboardState(0, listOf(0x04)),
                streamChannel = true,
            ),
        )
    }

    // ----- Sommation exacte des déplacements souris (RrrInputConflation.merge) -----

    @Test
    fun mouseMergeKeepsTheLatestCumulativeWithTheExactTotalMovement() {
        val origin = MouseState(0, 0, 0, 0, 0)
        val first = MouseState(0, 37, -12, 3, 0)
        val second = MouseState(0, 51, -30, 5, 2)

        val merged = RrrInputConflation.merge(first, second, streamChannel = true)

        // Les champs sont des cumuls depuis OPEN : le cumul le plus récent contient déjà la
        // somme exacte de tous les deltas — ni perte, ni doublon (additionner les deux
        // cumuls littéralement donnerait ~2× de vitesse).
        assertEquals(second, merged)
        assertEquals(51 - origin.x, merged.x - origin.x)
        assertEquals(-30 - origin.y, merged.y - origin.y)
        assertEquals(5 - origin.wheelVertical, merged.wheelVertical - origin.wheelVertical)
        assertEquals(2 - origin.wheelHorizontal, merged.wheelHorizontal - origin.wheelHorizontal)
    }

    @Test
    fun mouseMergeSaturatesByWrapAroundWithinProtocolBounds() {
        val nearMax = MouseState(0, Int.MAX_VALUE - 5, Int.MIN_VALUE + 5, 0, 0)
        val wrapped = MouseState(0, Int.MIN_VALUE + 2, Int.MAX_VALUE - 3, 0, 0)

        val merged = RrrInputConflation.merge(nearMax, wrapped, streamChannel = true)

        assertEquals(wrapped, merged)
        assertTrue(merged.x in Int.MIN_VALUE..Int.MAX_VALUE)
        assertTrue(merged.y in Int.MIN_VALUE..Int.MAX_VALUE)
        // Repli modulo 2^32 du codec (bornes Int32) : +8 pixels au-delà de Int.MAX_VALUE
        // retombent proprement à Int.MIN_VALUE + 2.
        val deltaX = (merged.x.toLong() - (Int.MAX_VALUE - 5)) and 0xffff_ffffL
        assertEquals(8L, deltaX)
    }

    @Test
    fun mouseMergeNeverCrossesAButtonChange() {
        val released = MouseState(0, 10, 10, 0, 0)
        val pressed = MouseState(1, 20, 15, 0, 0)

        // Appui ou relâchement : jamais fusionné, les deux états doivent être conservés.
        assertThrows(IllegalArgumentException::class.java) {
            RrrInputConflation.merge(released, pressed, streamChannel = true)
        }
        // UDP (Wi-Fi/USB) : la souris ne fusionne jamais non plus.
        assertThrows(IllegalArgumentException::class.java) {
            RrrInputConflation.merge(released, MouseState(0, 15, 12, 0, 0), streamChannel = false)
        }
    }

    @Test
    fun mouseBurstOnStreamConservesTheExactTotalMovement() {
        val session = activeSession(streamChannel = true)
        session.enqueueInput(MouseState(0, 0, 0, 0, 0))
        session.enqueueInput(MouseState(0, 37, -12, 3, 0))
        session.enqueueInput(MouseState(0, 51, -30, 5, 2))

        val drained = drain(session)

        assertEquals(1, drained.size)
        val merged = drained.single() as MouseState
        assertEquals(51, merged.x)
        assertEquals(-30, merged.y)
        assertEquals(5, merged.wheelVertical)
        assertEquals(2, merged.wheelHorizontal)
    }

    // ----- Règle requiresHold (métronome d'état) -----

    @Test
    fun neutralStatesRequireNoHold() {
        assertFalse(requiresHold(gamepad(buttons = 0, dpad = 0, leftX = 0)))
        assertFalse(requiresHold(MouseState(0, 0, 0, 0, 0)))
        assertFalse(requiresHold(KeyboardState(0, emptyList())))
        assertFalse(requiresHold(UnicodeTextState("hello")))
    }

    @Test
    fun heldInputsRequireHold() {
        assertTrue(requiresHold(gamepad(buttons = 1)))
        assertTrue(requiresHold(gamepad(dpad = 4)))
        assertTrue(requiresHold(gamepad(leftX = 12_000)))
        assertTrue(requiresHold(gamepad(rightTrigger = 255)))
        assertTrue(requiresHold(MouseState(buttons = 1, x = 0, y = 0, wheelVertical = 0, wheelHorizontal = 0)))
        assertTrue(requiresHold(KeyboardState(0, listOf(0x04))))
        assertTrue(requiresHold(KeyboardState(modifiers = 2, usages = emptyList())))
    }

    // ----- File ActiveSession (conflation en tête + suivi des appuis) -----

    @Test
    fun gamepadBurstCoalescesConsecutiveAnalogMovesWithSameButtons() {
        val session = activeSession(streamChannel = true)
        session.enqueueInput(gamepad(buttons = 0, leftX = 0))
        session.enqueueInput(gamepad(buttons = 1, leftX = 100))
        session.enqueueInput(gamepad(buttons = 1, leftX = 500))
        session.enqueueInput(gamepad(buttons = 1, leftX = 500))
        session.enqueueInput(gamepad(buttons = 1, leftX = 900))
        session.enqueueInput(gamepad(buttons = 0, leftX = 950))

        val drained = drain(session)

        // §3.3 : les mouvements analogiques consécutifs à boutons/D-Pad identiques fusionnent,
        // les transitions discrètes restent dans leur ordre exact.
        assertEquals(
            listOf(
                gamepad(buttons = 0, leftX = 0),
                gamepad(buttons = 1, leftX = 900),
                gamepad(buttons = 0, leftX = 950),
            ),
            drained,
        )
    }

    @Test
    fun gamepadAnalogSequenceCoalescesToLatestWhenButtonsAndDpadUnchanged() {
        val session = activeSession(streamChannel = false)
        val sequence = listOf(
            gamepad(leftX = 32767, leftY = 0),     // Droite
            gamepad(leftX = 0, leftY = -32767),    // Haut
            gamepad(leftX = -32767, leftY = 0),    // Gauche
            gamepad(leftX = 0, leftY = 0),         // Centre
        )
        sequence.forEach(session::enqueueInput)

        assertEquals(listOf(sequence.last()), drain(session))
    }

    @Test
    fun keyboardTransitionsAreNeverMerged() {
        val session = activeSession(streamChannel = true)
        val down = KeyboardState(0, listOf(0x04))
        val up = KeyboardState(0, emptyList())
        // Appui, relâchement, nouvel appui : chaque transition reste à sa place exacte
        // (le rejet des doublons consécutifs est le travail de RrrSessionTransport.send).
        session.enqueueInput(down)
        session.enqueueInput(up)
        session.enqueueInput(down)

        assertEquals(listOf(down, up, down), drain(session))
    }

    @Test
    fun mouseMovementsMergeOnStreamButNotOnDatagramChannels() {
        val first = MouseState(0, 10, 10, 0, 0)
        val second = MouseState(0, 40, 25, 1, 0)
        val third = MouseState(0, 80, 60, 2, 0)

        val stream = activeSession(streamChannel = true)
        stream.enqueueInput(first)
        stream.enqueueInput(second)
        stream.enqueueInput(third)
        assertEquals(listOf(third), drain(stream))

        val datagram = activeSession(streamChannel = false)
        datagram.enqueueInput(first)
        datagram.enqueueInput(second)
        datagram.enqueueInput(third)
        assertEquals(listOf(first, second, third), drain(datagram))
    }

    @Test
    fun holdsInputFollowsPressAndReleasePerType() {
        val session = activeSession(streamChannel = true)
        assertFalse(session.holdsInput())

        session.enqueueInput(gamepad(buttons = 1))
        assertTrue(session.holdsInput())

        // Un appui souris distinct ne libère pas la manette.
        session.enqueueInput(MouseState(1, 0, 0, 0, 0))
        assertTrue(session.holdsInput())

        session.enqueueInput(gamepad(buttons = 0, dpad = 0, leftX = 0, leftY = 0, rightX = 0, rightY = 0))
        assertTrue(session.holdsInput())

        session.enqueueInput(MouseState(0, 0, 0, 0, 0))
        assertFalse(session.holdsInput())

        session.enqueueInput(KeyboardState(0, listOf(0x04)))
        assertTrue(session.holdsInput())
        session.enqueueInput(KeyboardState(0, emptyList()))
        assertFalse(session.holdsInput())
    }

    private fun activeSession(streamChannel: Boolean) = RrrSessionTransport.ActiveSession(
        established = EstablishedRrrSession(
            channel = FakeChannel(streamChannel),
            cipher = RrrSessionCipher.fromPrk(ByteArray(32) { it.toByte() }, 0x1234L, SessionRole.PHONE),
        ),
        readyFrame = byteArrayOf(),
    )

    private fun drain(session: RrrSessionTransport.ActiveSession): List<InputState> {
        val drained = mutableListOf<InputState>()
        while (true) {
            drained += session.pollInput() ?: break
        }
        return drained
    }

    private fun gamepad(
        buttons: Int = 0,
        dpad: Int = 0,
        leftX: Short = 0,
        leftY: Short = 0,
        rightX: Short = 0,
        rightY: Short = 0,
        leftTrigger: Int = 0,
        rightTrigger: Int = 0,
    ) = GamepadState(buttons, dpad, leftX, leftY, rightX, rightY, leftTrigger, rightTrigger)

    /** Canal factice : seul le flag de rétransposition intéresse la conflation. */
    private class FakeChannel(
        streamChannel: Boolean,
    ) : RrrFrameChannel {
        // RFCOMM (stream) : pas de rétransmission de datagramme — c'est le signal utilisé
        // par ActiveSession et heartbeatLoop pour reconnaître le canal Bluetooth.
        override val supportsDatagramRetransmission: Boolean = !streamChannel
        override suspend fun send(frame: RrrFrame) = Unit

        override suspend fun receive(timeoutMillis: Int?): RrrFrame =
            throw UnsupportedOperationException("no receive in conflation tests")

        override fun close() = Unit
    }
}
