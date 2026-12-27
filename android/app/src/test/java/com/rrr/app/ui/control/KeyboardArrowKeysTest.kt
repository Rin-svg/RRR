package com.rrr.app.ui.control

import com.rrr.app.connection.Device
import com.rrr.app.connection.KeyboardState
import com.rrr.app.connection.protocol.RrrStateCodec
import com.rrr.app.emulation.KeyboardKey
import com.rrr.app.emulation.KeyboardStateMachine
import com.rrr.app.ui.ControlSender
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Les 4 flèches du bloc directionnel envoient les keycodes HID flèches vers Windows. */
class KeyboardArrowKeysTest {

    @Test
    fun arrowKeysEncodeToStandardHidUsagesAndReleaseCleanly() {
        assertEquals(0x52, KeyboardKey.ARROW_UP.usage)
        assertEquals(0x51, KeyboardKey.ARROW_DOWN.usage)
        assertEquals(0x50, KeyboardKey.ARROW_LEFT.usage)
        assertEquals(0x4F, KeyboardKey.ARROW_RIGHT.usage)

        val expected = mapOf(
            KeyboardKey.ARROW_UP to 0x52,
            KeyboardKey.ARROW_DOWN to 0x51,
            KeyboardKey.ARROW_LEFT to 0x50,
            KeyboardKey.ARROW_RIGHT to 0x4F,
        )
        for ((key, usage) in expected) {
            val machine = KeyboardStateMachine()
            machine.releaseAll()
            val pressed = machine.press(key).state
            assertTrue("$key doit être enfoncée", key in pressed.pressedKeys)

            val connection = ControlSender.toConnection(pressed) as KeyboardState
            assertEquals(listOf(usage), connection.usages)
            val encoded = RrrStateCodec.encode(Device.KEYBOARD, connection)
            assertEquals(connection, RrrStateCodec.decode(Device.KEYBOARD, encoded))

            val released = machine.release(key).state
            assertFalse("$key doit être relâchée", key in released.pressedKeys)
            assertEquals(emptyList<Int>(), (ControlSender.toConnection(released) as KeyboardState).usages)
        }
    }

    @Test
    fun fnLayerMapsArrowsToNavigationKeys() {
        val machine = KeyboardStateMachine()
        machine.releaseAll()
        machine.press(KeyboardKey.FN)
        assertEquals(KeyboardKey.PAGE_UP, machine.resolve(KeyboardKey.ARROW_UP))
        assertEquals(KeyboardKey.PAGE_DOWN, machine.resolve(KeyboardKey.ARROW_DOWN))
        assertEquals(KeyboardKey.HOME, machine.resolve(KeyboardKey.ARROW_LEFT))
        assertEquals(KeyboardKey.END, machine.resolve(KeyboardKey.ARROW_RIGHT))
    }
}
