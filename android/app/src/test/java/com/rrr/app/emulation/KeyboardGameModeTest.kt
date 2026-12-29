package com.rrr.app.emulation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyboardGameModeTest {
    @Test
    fun shouldSendAsHid_gameModeAlwaysUsesHid() {
        assertTrue(shouldSendAsHid(KeyboardInputMode.GAME, printable = true, hasShortcutModifier = false))
        assertTrue(shouldSendAsHid(KeyboardInputMode.GAME, printable = true, hasShortcutModifier = true))
        assertTrue(shouldSendAsHid(KeyboardInputMode.GAME, printable = false, hasShortcutModifier = false))
    }

    @Test
    fun shouldSendAsHid_textModeUsesUnicodeForPlainPrintables() {
        assertFalse(shouldSendAsHid(KeyboardInputMode.TEXT, printable = true, hasShortcutModifier = false))
        assertTrue(shouldSendAsHid(KeyboardInputMode.TEXT, printable = true, hasShortcutModifier = true))
        assertTrue(shouldSendAsHid(KeyboardInputMode.TEXT, printable = false, hasShortcutModifier = false))
    }

    @Test
    fun azertyGameMode_holdingZ_keepsPhysicalWInState() {
        val machine = KeyboardStateMachine()
        // En AZERTY, la touche affichée « z » porte la position physique KeyboardKey.W (usage 0x1A).
        val afterPress = machine.press(KeyboardKey.W)
        assertTrue(KeyboardKey.W in afterPress.state.pressedKeys)
        assertEquals(0x1A, KeyboardKey.W.usage)

        // Alt Gr (Alt droit) est aussi envoyé en HID en mode jeu.
        val withAltGr = machine.press(KeyboardKey.RIGHT_ALT)
        assertTrue(KeyboardKey.W in withAltGr.state.pressedKeys)
        assertTrue(KeyboardKey.RIGHT_ALT in withAltGr.state.pressedKeys)

        val afterRelease = machine.release(KeyboardKey.W)
        assertFalse(KeyboardKey.W in afterRelease.state.pressedKeys)
        assertTrue(KeyboardKey.RIGHT_ALT in afterRelease.state.pressedKeys)
    }
}
