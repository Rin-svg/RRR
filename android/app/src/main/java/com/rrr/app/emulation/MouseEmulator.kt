package com.rrr.app.emulation

import com.rrr.app.compatibility.Device

enum class MouseButton(val hidBit: Int) {
    LEFT(0x01),
    RIGHT(0x02),
    MIDDLE(0x04),
    BACK(0x08),
    FORWARD(0x10),
}

sealed interface MouseEvent {
    data class Move(val deltaX: Int, val deltaY: Int) : MouseEvent
    data class ButtonDown(val button: MouseButton) : MouseEvent
    data class ButtonUp(val button: MouseButton) : MouseEvent
    data class Scroll(val steps: Int, val horizontalSteps: Int = 0) : MouseEvent
    data object ReleaseAll : MouseEvent
}

/** Produit l'état souris (deltas + position cumulée) et le rapport HID souris (4 octets). */
class MouseEmulator : InputEmulator<MouseEvent> {

    override val device: Device = Device.MOUSE

    private val pressed = linkedSetOf<MouseButton>()
    private var cumulativeX = 0L
    private var cumulativeY = 0L
    private var cumulativeWheelVertical = 0L
    private var cumulativeWheelHorizontal = 0L
    private var state = InputState.Mouse()

    override fun apply(event: MouseEvent): InputState {
        state = when (event) {
            is MouseEvent.Move -> {
                cumulativeX += event.deltaX
                cumulativeY += event.deltaY
                snapshot(
                    buttons = pressed.toSet(),
                    deltaX = event.deltaX,
                    deltaY = event.deltaY,
                )
            }

            is MouseEvent.ButtonDown -> {
                pressed.add(event.button)
                snapshot(buttons = pressed.toSet())
            }

            is MouseEvent.ButtonUp -> {
                pressed.remove(event.button)
                snapshot(buttons = pressed.toSet())
            }

            is MouseEvent.Scroll -> {
                cumulativeWheelVertical += event.steps
                cumulativeWheelHorizontal += event.horizontalSteps
                snapshot(
                    buttons = pressed.toSet(),
                    wheel = event.steps,
                    horizontalWheel = event.horizontalSteps,
                )
            }
            MouseEvent.ReleaseAll -> {
                pressed.clear()
                snapshot(buttons = emptySet())
            }
        }
        return state
    }

    override fun releaseAll(): InputState {
        pressed.clear()
        state = snapshot(buttons = emptySet())
        return state
    }

    /** Rapport HID souris : [boutons, dx, dy, molette], chaque axe borné à [-127, 127]. */
    fun toHidReport(state: InputState.Mouse): ByteArray {
        var buttons = 0
        for (button in state.buttons) buttons = buttons or button.hidBit
        return byteArrayOf(
            buttons.toByte(),
            clampAxis(state.deltaX).toByte(),
            clampAxis(state.deltaY).toByte(),
            clampAxis(state.wheel).toByte(),
        )
    }

    private fun snapshot(
        buttons: Set<MouseButton>,
        deltaX: Int = 0,
        deltaY: Int = 0,
        wheel: Int = 0,
        horizontalWheel: Int = 0,
    ) = InputState.Mouse(
        buttons = buttons,
        deltaX = deltaX,
        deltaY = deltaY,
        wheel = wheel,
        horizontalWheel = horizontalWheel,
        cumulativeX = cumulativeX,
        cumulativeY = cumulativeY,
        cumulativeWheelVertical = cumulativeWheelVertical,
        cumulativeWheelHorizontal = cumulativeWheelHorizontal,
    )

    private fun clampAxis(value: Int): Int = value.coerceIn(-127, 127)
}
