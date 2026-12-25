package com.rrr.app.emulation

import com.rrr.app.compatibility.Device

/**
 * Touches du clavier avec leur code d'usage HID (page 0x07).
 * Les modificateurs ont un usage 0 et un bit dans l'octet des modificateurs.
 */
enum class KeyboardKey(val usage: Int, val modifierBit: Int = 0) {
    LEFT_CTRL(0, 0x01),
    LEFT_SHIFT(0, 0x02),
    LEFT_ALT(0, 0x04),
    LEFT_GUI(0, 0x08),
    RIGHT_CTRL(0, 0x10),
    RIGHT_SHIFT(0, 0x20),
    RIGHT_ALT(0, 0x40),
    RIGHT_GUI(0, 0x80),

    A(0x04), B(0x05), C(0x06), D(0x07), E(0x08), F(0x09), G(0x0A), H(0x0B),
    I(0x0C), J(0x0D), K(0x0E), L(0x0F), M(0x10), N(0x11), O(0x12), P(0x13),
    Q(0x14), R(0x15), S(0x16), T(0x17), U(0x18), V(0x19), W(0x1A), X(0x1B),
    Y(0x1C), Z(0x1D),

    DIGIT_1(0x1E), DIGIT_2(0x1F), DIGIT_3(0x20), DIGIT_4(0x21), DIGIT_5(0x22),
    DIGIT_6(0x23), DIGIT_7(0x24), DIGIT_8(0x25), DIGIT_9(0x26), DIGIT_0(0x27),

    ENTER(0x28), ESC(0x29), BACKSPACE(0x2A), TAB(0x2B), SPACE(0x2C),
    MINUS(0x2D), EQUAL(0x2E), LEFT_BRACKET(0x2F), RIGHT_BRACKET(0x30),
    BACKSLASH(0x31), SEMICOLON(0x33), APOSTROPHE(0x34), GRAVE(0x35),
    COMMA(0x36), PERIOD(0x37), SLASH(0x38), CAPS_LOCK(0x39),

    INSERT(0x49), HOME(0x4A), PAGE_UP(0x4B), DELETE(0x4C), END(0x4D), PAGE_DOWN(0x4E),
    PRINT_SCREEN(0x46), SCROLL_LOCK(0x47), PAUSE(0x48), NUM_LOCK(0x53),
    NON_US_BACKSLASH(0x64),
    FN(0, 0),

    F1(0x3A), F2(0x3B), F3(0x3C), F4(0x3D), F5(0x3E), F6(0x3F),
    F7(0x40), F8(0x41), F9(0x42), F10(0x43), F11(0x44), F12(0x45),
    F13(0x68), F14(0x69), F15(0x6A), F16(0x6B), F17(0x6C), F18(0x6D),
    F19(0x6E), F20(0x6F), F21(0x70), F22(0x71), F23(0x72), F24(0x73),

    NUMPAD_DIVIDE(0x54), NUMPAD_MULTIPLY(0x55), NUMPAD_MINUS(0x56), NUMPAD_PLUS(0x57),
    NUMPAD_ENTER(0x58), NUMPAD_1(0x59), NUMPAD_2(0x5A), NUMPAD_3(0x5B),
    NUMPAD_4(0x5C), NUMPAD_5(0x5D), NUMPAD_6(0x5E), NUMPAD_7(0x5F),
    NUMPAD_8(0x60), NUMPAD_9(0x61), NUMPAD_0(0x62), NUMPAD_DOT(0x63),
    NUMPAD_EQUAL(0x67), APPLICATION(0x65),

    ARROW_RIGHT(0x4F), ARROW_LEFT(0x50), ARROW_DOWN(0x51), ARROW_UP(0x52);

    val isModifier: Boolean get() = modifierBit != 0
}

sealed interface KeyboardEvent {
    data class Press(val key: KeyboardKey) : KeyboardEvent
    data class Release(val key: KeyboardKey) : KeyboardEvent
    data object ReleaseAll : KeyboardEvent
}

/** Produit l'état clavier et le rapport HID BOOT (8 octets). */
class KeyboardEmulator : InputEmulator<KeyboardEvent> {

    override val device: Device = Device.KEYBOARD

    private val pressed = linkedSetOf<KeyboardKey>()

    override fun apply(event: KeyboardEvent): InputState {
        when (event) {
            is KeyboardEvent.Press -> pressed.add(event.key)
            is KeyboardEvent.Release -> pressed.remove(event.key)
            KeyboardEvent.ReleaseAll -> pressed.clear()
        }
        return InputState.Keyboard(pressed.toSet())
    }

    override fun releaseAll(): InputState {
        pressed.clear()
        return InputState.Keyboard()
    }

    /**
     * Rapport HID clavier BOOT : [modificateurs, 0, 6 codes d'usage].
     * Au-delà de 6 touches simultanées, le rapport signale un ErrorRollOver (0x01 partout).
     */
    fun toHidReport(state: InputState.Keyboard = InputState.Keyboard(pressed.toSet())): ByteArray {
        val report = ByteArray(REPORT_SIZE)
        var modifiers = 0
        val usages = ArrayList<Int>(MAX_KEYS)
        for (key in state.pressedKeys) {
            if (key.isModifier) modifiers = modifiers or key.modifierBit else usages.add(key.usage)
        }
        report[0] = modifiers.toByte()
        if (usages.size > MAX_KEYS) {
            for (i in 0 until MAX_KEYS) report[2 + i] = ERROR_ROLL_OVER.toByte()
        } else {
            usages.sort()
            usages.forEachIndexed { index, usage -> report[2 + index] = usage.toByte() }
        }
        return report
    }

    companion object {
        const val REPORT_SIZE = 8
        const val MAX_KEYS = 6
        const val ERROR_ROLL_OVER = 0x01
    }
}
