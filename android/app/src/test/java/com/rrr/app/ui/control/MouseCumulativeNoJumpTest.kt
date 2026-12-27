package com.rrr.app.ui.control

import com.rrr.app.connection.Device
import com.rrr.app.connection.MouseState
import com.rrr.app.connection.protocol.RrrStateCodec
import com.rrr.app.emulation.InputState
import com.rrr.app.emulation.MouseEmulator
import com.rrr.app.emulation.MouseEvent
import com.rrr.app.ui.ControlSender
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Chaîne souris complète (émulateur -> codec) : les cumuls ne subissent ni double addition,
 * ni inversion de signe ; le delta entre deux trames est exactement le mouvement du doigt.
 */
class MouseCumulativeNoJumpTest {

    @Test
    fun cumulativeMouseCountersRoundTripAndDeltasMatchFingerMovesExactly() {
        val emulator = MouseEmulator()
        val moves = listOf(
            MouseEvent.Move(deltaX = 7, deltaY = -4),
            MouseEvent.Move(deltaX = -2, deltaY = 11),
            MouseEvent.Move(deltaX = 15, deltaY = 3),
            MouseEvent.Move(deltaX = -20, deltaY = -9),
        )

        var previousX = 0
        var previousY = 0
        for ((index, move) in moves.withIndex()) {
            val state = emulator.apply(move) as InputState.Mouse
            val connection = ControlSender.toConnection(state) as MouseState
            val encoded = RrrStateCodec.encode(Device.MOUSE, connection)
            val decoded = RrrStateCodec.decode(Device.MOUSE, encoded) as MouseState

            val dx = decoded.x - previousX
            val dy = decoded.y - previousY
            if (index == 0) {
                // Première trame : référence seulement (le PC resynchronise sans sauter).
                assertEquals(move.deltaX, decoded.x)
                assertEquals(move.deltaY, decoded.y)
            } else {
                assertEquals("trame $index dx", move.deltaX, dx)
                assertEquals("trame $index dy", move.deltaY, dy)
            }
            previousX = decoded.x
            previousY = decoded.y
        }
    }

    @Test
    fun negativeCumulativeCoordinatesKeepTheirSignThroughTheCodec() {
        val emulator = MouseEmulator()
        val state = emulator.apply(MouseEvent.Move(deltaX = -33, deltaY = 12)) as InputState.Mouse
        val connection = ControlSender.toConnection(state) as MouseState
        val decoded = RrrStateCodec.decode(
            Device.MOUSE,
            RrrStateCodec.encode(Device.MOUSE, connection),
        ) as MouseState
        assertEquals(-33, decoded.x)
        assertEquals(12, decoded.y)
    }
}
