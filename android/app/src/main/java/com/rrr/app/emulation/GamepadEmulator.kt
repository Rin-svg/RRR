package com.rrr.app.emulation

import com.rrr.app.compatibility.Device
import kotlin.math.roundToInt

enum class GamepadButton {
    A, B, X, Y,
    LB, RB,
    LT, RT,
    LS, RS,
    BACK, START, GUIDE,
    DPAD_UP, DPAD_DOWN, DPAD_LEFT, DPAD_RIGHT,
    TOUCHPAD, MUTE, SHARE,
}

sealed interface GamepadEvent {
    data class ButtonDown(val button: GamepadButton) : GamepadEvent
    data class ButtonUp(val button: GamepadButton) : GamepadEvent
    data class LeftStick(val x: Float, val y: Float) : GamepadEvent
    data class RightStick(val x: Float, val y: Float) : GamepadEvent
    data class LeftTrigger(val value: Float) : GamepadEvent
    data class RightTrigger(val value: Float) : GamepadEvent
    data object ReleaseAll : GamepadEvent
}

/**
 * Produit l'état manette et le rapport HID du modèle choisi (Xbox 360, DualShock 4, DualSense).
 * Les rapports suivent les dispositions usuelles de Windows / hid-sony.
 * La manette arcade ([Device.ARCADE]) est exposée au PC comme le modèle de son profil
 * XBOX (Xbox 360 par défaut) ou PS4 (DualShock 4).
 */
class GamepadEmulator(
    override val device: Device,
    private val profile: Device = if (device == Device.ARCADE) Device.XBOX else device,
) : InputEmulator<GamepadEvent> {

    init {
        require(device == Device.XBOX || device == Device.ARCADE || device == Device.PS4 || device == Device.PS5) {
            "Manette non prise en charge : $device"
        }
        require(profile == Device.XBOX || profile == Device.PS4 || profile == Device.PS5) {
            "Profil de manette non pris en charge : $profile"
        }
    }

    private val pressed = linkedSetOf<GamepadButton>()
    private var leftStick = Stick.CENTER
    private var rightStick = Stick.CENTER
    private var leftTrigger = 0f
    private var rightTrigger = 0f
    private var ps5Sequence = 0
    private var state = InputState.Gamepad()

    override fun apply(event: GamepadEvent): InputState {
        when (event) {
            is GamepadEvent.ButtonDown -> pressed.add(event.button)
            is GamepadEvent.ButtonUp -> pressed.remove(event.button)
            is GamepadEvent.LeftStick -> leftStick = Stick.of(event.x, event.y)
            is GamepadEvent.RightStick -> rightStick = Stick.of(event.x, event.y)
            is GamepadEvent.LeftTrigger -> leftTrigger = event.value.coerceIn(0f, 1f)
            is GamepadEvent.RightTrigger -> rightTrigger = event.value.coerceIn(0f, 1f)
            GamepadEvent.ReleaseAll -> reset()
        }
        state = InputState.Gamepad(
            buttons = pressed.toSet(),
            leftStick = leftStick,
            rightStick = rightStick,
            leftTrigger = leftTrigger,
            rightTrigger = rightTrigger,
        )
        return state
    }

    override fun releaseAll(): InputState {
        reset()
        state = InputState.Gamepad()
        return state
    }

    fun toHidReport(state: InputState.Gamepad = this.state): ByteArray = when (profile) {
        Device.XBOX -> xboxReport(state)
        Device.PS4 -> playstationReport(state, dualSense = false)
        Device.PS5 -> playstationReport(state, dualSense = true)
        else -> error("Manette non prise en charge : $device")
    }

    private fun reset() {
        pressed.clear()
        leftStick = Stick.CENTER
        rightStick = Stick.CENTER
        leftTrigger = 0f
        rightTrigger = 0f
    }

    // --- Xbox 360 : 20 octets ---
    private fun xboxReport(state: InputState.Gamepad): ByteArray {
        val report = ByteArray(20)
        val b = state.buttons
        report[0] = 0x00
        report[1] = 0x14

        var lo = 0
        if (GamepadButton.A in b) lo = lo or 0x01
        if (GamepadButton.B in b) lo = lo or 0x02
        if (GamepadButton.X in b) lo = lo or 0x04
        if (GamepadButton.Y in b) lo = lo or 0x08
        if (GamepadButton.LB in b) lo = lo or 0x10
        if (GamepadButton.RB in b) lo = lo or 0x20
        if (GamepadButton.BACK in b) lo = lo or 0x40
        if (GamepadButton.START in b) lo = lo or 0x80

        var hi = 0
        if (GamepadButton.GUIDE in b) hi = hi or 0x01
        if (GamepadButton.LS in b) hi = hi or 0x02
        if (GamepadButton.RS in b) hi = hi or 0x04
        if (GamepadButton.DPAD_UP in b) hi = hi or 0x08
        if (GamepadButton.DPAD_DOWN in b) hi = hi or 0x10
        if (GamepadButton.DPAD_LEFT in b) hi = hi or 0x20
        if (GamepadButton.DPAD_RIGHT in b) hi = hi or 0x40

        report[2] = lo.toByte()
        report[3] = hi.toByte()
        report[4] = (state.leftTrigger * 255f).roundToInt().toByte()
        report[5] = (state.rightTrigger * 255f).roundToInt().toByte()
        putShortLE(report, 6, stickToSigned16(state.leftStick.x))
        putShortLE(report, 8, stickToSigned16(-state.leftStick.y))
        putShortLE(report, 10, stickToSigned16(state.rightStick.x))
        putShortLE(report, 12, stickToSigned16(-state.rightStick.y))
        return report
    }

    // --- DualShock 4 / DualSense : rapport USB 0x01 sur 64 octets ---
    private fun playstationReport(state: InputState.Gamepad, dualSense: Boolean): ByteArray {
        val report = ByteArray(64)
        report[0] = 0x01
        report[1] = toPsAxis(state.leftStick.x)
        report[2] = toPsAxis(state.leftStick.y)
        report[3] = toPsAxis(state.rightStick.x)
        report[4] = toPsAxis(state.rightStick.y)

        val b0 = hat(state.buttons) or faceButtons(state.buttons)
        var b1 = 0
        if (GamepadButton.LB in state.buttons) b1 = b1 or 0x01
        if (GamepadButton.RB in state.buttons) b1 = b1 or 0x02
        if (state.leftTrigger > 0f) b1 = b1 or 0x04
        if (state.rightTrigger > 0f) b1 = b1 or 0x08
        if (GamepadButton.BACK in state.buttons) b1 = b1 or 0x10
        if (GamepadButton.START in state.buttons) b1 = b1 or 0x20
        if (GamepadButton.LS in state.buttons) b1 = b1 or 0x40
        if (GamepadButton.RS in state.buttons) b1 = b1 or 0x80
        val l2 = (state.leftTrigger * 255f).roundToInt()
        val r2 = (state.rightTrigger * 255f).roundToInt()

        var b2 = 0
        if (GamepadButton.GUIDE in state.buttons) b2 = b2 or 0x01
        if (GamepadButton.TOUCHPAD in state.buttons) b2 = b2 or 0x02
        if (GamepadButton.MUTE in state.buttons) b2 = b2 or 0x04

        if (dualSense) {
            report[5] = l2.toByte()
            report[6] = r2.toByte()
            report[7] = (ps5Sequence++ and 0xFF).toByte()
            report[8] = b0.toByte()
            report[9] = b1.toByte()
            report[10] = b2.toByte()
        } else {
            report[5] = b0.toByte()
            report[6] = b1.toByte()
            report[7] = b2.toByte()
            report[8] = l2.toByte()
            report[9] = r2.toByte()
        }
        return report
    }

    /** Croix basse dans le quartet bas : 8 = relâchée, puis sens horaire (0 = haut). */
    private fun hat(buttons: Set<GamepadButton>): Int {
        val up = GamepadButton.DPAD_UP in buttons
        val down = GamepadButton.DPAD_DOWN in buttons
        val left = GamepadButton.DPAD_LEFT in buttons
        val right = GamepadButton.DPAD_RIGHT in buttons
        return when {
            up && right -> 1
            right && !down -> 2
            down && right -> 3
            down && !left -> 4
            down && left -> 5
            left && !up -> 6
            up && left -> 7
            up -> 0
            else -> 8
        }
    }

    private fun faceButtons(buttons: Set<GamepadButton>): Int {
        var bits = 0
        if (GamepadButton.X in buttons) bits = bits or 0x10
        if (GamepadButton.A in buttons) bits = bits or 0x20
        if (GamepadButton.B in buttons) bits = bits or 0x40
        if (GamepadButton.Y in buttons) bits = bits or 0x80
        return bits
    }

    private fun stickToSigned16(value: Float): Int = (value.coerceIn(-1f, 1f) * 32767f).roundToInt()

    private fun toPsAxis(value: Float): Byte =
        (((value.coerceIn(-1f, 1f) + 1f) / 2f) * 255f).roundToInt().coerceIn(0, 255).toByte()

    private fun putShortLE(report: ByteArray, index: Int, value: Int) {
        report[index] = (value and 0xFF).toByte()
        report[index + 1] = ((value shr 8) and 0xFF).toByte()
    }
}
