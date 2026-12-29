package com.rrr.app.ui.control.gamepad

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import com.rrr.app.compatibility.Device
import com.rrr.app.emulation.GamepadButton
import com.rrr.app.ui.ArcadeProfile
import kotlin.math.min

/**
 * Virtual landscape design space matched closely to the reference controller renders.
 * All coordinates are scaled uniformly from available screen size (respecting display cutouts),
 * while [wingSpread] gently pushes the left/right control wings outward on wider 20:9+ displays
 * for natural thumb ergonomics without stretching circles or text.
 */
object GamepadDesign {
    const val BASE_WIDTH = 1000f
    const val BASE_HEIGHT = 540f
    const val MAX_WING_SPREAD = 68f
}

/**
 * Single source of truth for responsive screen-to-design coordinate mapping.
 */
data class GamepadViewport(
    val widthPx: Float,
    val heightPx: Float,
    val safeLeftPx: Float,
    val safeRightPx: Float,
    val scale: Float,
    val originX: Float,
    val originY: Float,
    val wingSpread: Float,
) {
    /** Shifts an x-coordinate left on wide screens when in the left wing, right when in the right wing. */
    fun leftWingX(x: Float): Float = x - wingSpread
    fun rightWingX(x: Float): Float = x + wingSpread

    /** Converts a screen pixel point to unshifted design coordinates (center-anchored). */
    fun toDesign(px: Offset): Offset = Offset((px.x - originX) / scale, (px.y - originY) / scale)

    /** Returns the visible screen-space design X bounds for edge-to-edge backgrounds & docks. */
    val designMinX: Float get() = -originX / scale
    val designMaxX: Float get() = (widthPx - originX) / scale
    val designMinY: Float get() = -originY / scale
    val designMaxY: Float get() = (heightPx - originY) / scale

    companion object {
        fun compute(
            widthPx: Float,
            heightPx: Float,
            safeLeftPx: Float,
            safeRightPx: Float,
        ): GamepadViewport {
            val availW = (widthPx - safeLeftPx - safeRightPx).coerceAtLeast(1f)
            val availH = heightPx.coerceAtLeast(1f)
            val scale = min(availW / GamepadDesign.BASE_WIDTH, availH / GamepadDesign.BASE_HEIGHT)
            val originX = safeLeftPx + (availW - GamepadDesign.BASE_WIDTH * scale) * 0.5f
            val originY = (availH - GamepadDesign.BASE_HEIGHT * scale) * 0.5f

            val extraHalfUnits = ((availW / scale) - GamepadDesign.BASE_WIDTH) * 0.5f
            val wingSpread = (extraHalfUnits * 0.55f).coerceIn(0f, GamepadDesign.MAX_WING_SPREAD)

            return GamepadViewport(
                widthPx = widthPx,
                heightPx = heightPx,
                safeLeftPx = safeLeftPx,
                safeRightPx = safeRightPx,
                scale = scale,
                originX = originX,
                originY = originY,
                wingSpread = wingSpread,
            )
        }
    }
}

/**
 * Snapshot of live visual & telemetry state drawn by the controller renderers.
 */
data class GamepadVisualState(
    val device: Device,
    val heldButtons: Set<GamepadButton>,
    val leftStick: Offset,
    val rightStick: Offset,
    val leftTrigger: Float,
    val rightTrigger: Float,
    val targetName: String,
    val modeLabel: String,
    val linkLabel: String,
    val latencyText: String,
    val connected: Boolean,
    val batteryPercent: Int,
    val isCharging: Boolean,
    val isDemoMode: Boolean = false,
    val reconnecting: Boolean = false,
    val txPulse: Boolean = false,
    val keyboardZonePressed: Boolean = false,
    val pcModeZonePressed: Boolean = false,
    val customizeZonePressed: Boolean = false,
    val disconnectZonePressed: Boolean = false,
    val micActive: Boolean = false,
    val gameAudioActive: Boolean = false,
    val arcadeProfile: ArcadeProfile = ArcadeProfile.XBOX,
    val playstationPcMode: com.rrr.app.ui.PlayStationPcMode = com.rrr.app.ui.PlayStationPcMode.PLAYSTATION,
)

/**
 * Interactive hit zone returned by each controller layout so rendering and multi-touch
 * hit-testing always stay 100% synchronized at any screen aspect ratio.
 */
sealed interface HitZone {
    val priority: Int

    data class Button(
        val button: GamepadButton,
        val center: Offset,
        val radius: Float,
        override val priority: Int = 10,
    ) : HitZone

    data class RectButton(
        val button: GamepadButton,
        val rect: Rect,
        override val priority: Int = 10,
    ) : HitZone

    data class Trigger(
        val isLeft: Boolean,
        val rect: Rect,
        override val priority: Int = 12,
    ) : HitZone

    data class Stick(
        val isLeft: Boolean,
        val center: Offset,
        val radius: Float,
        override val priority: Int = 15,
    ) : HitZone

    data class Dpad(
        val center: Offset,
        val outerRadius: Float,
        val deadRadius: Float,
        override val priority: Int = 14,
    ) : HitZone

    data class OpenKeyboard(
        val rect: Rect,
        override val priority: Int = 20,
    ) : HitZone

    data class Customize(
        val rect: Rect,
        override val priority: Int = 20,
    ) : HitZone

    /** Bascule « Mode PC : PlayStation » ↔ « Mode PC : Xbox » sur les écrans PS4 et PS5. */
    data class TogglePcMode(
        val rect: Rect,
        override val priority: Int = 25,
    ) : HitZone

    data class Disconnect(
        val rect: Rect,
        override val priority: Int = 20,
    ) : HitZone

    data class ToggleGameAudio(
        val center: Offset,
        val radius: Float,
        override val priority: Int = 22,
    ) : HitZone

    /** Capsule AUDIO du stick arcade (rectangle du bandeau haut). */
    data class ToggleGameAudioRect(
        val rect: Rect,
        override val priority: Int = 22,
    ) : HitZone

    /** Ancienne capsule XBOX / PS4 (conservée pour compatibilité). */
    data class ToggleProfile(
        val rect: Rect,
        override val priority: Int = 22,
    ) : HitZone

    /** Bouton de redirection directe du bandeau arcade (PS4, PS5, Clavier / Souris). */
    data class RedirectArcade(
        val target: ArcadeRedirectTarget,
        val rect: Rect,
        override val priority: Int = 22,
    ) : HitZone
}

/** Écrans accessibles directement depuis le bandeau du stick arcade. */
enum class ArcadeRedirectTarget {
    PS4,
    PS5,
    DESKTOP,
}

/**
 * Shared dark obsidian, neon glow, and metallic color tokens matched to the 3 reference renders.
 */
object GamepadPalette {
    // Shared PlayStation face button neon colors
    val PsTriangle = Color(0xFF42E89B)
    val PsCircle = Color(0xFFFF4D58)
    val PsCross = Color(0xFF4E8CFF)
    val PsSquare = Color(0xFFEE5BE3)

    // Xbox face button neon colors
    val XboxY = Color(0xFFFFCF40)
    val XboxB = Color(0xFFFF4D4D)
    val XboxA = Color(0xFF4EE47C)
    val XboxX = Color(0xFF3DA8FF)

    // Accents
    val Ps4Cyan = Color(0xFF48D5F2)
    val Ps4Blue = Color(0xFF3B82FF)
    val Ps4BadgeTop = Color(0xFF1F77FF)
    val Ps4BadgeBottom = Color(0xFF1152C8)

    val Ps5Ice = Color(0xFFDCEBFF)
    val Ps5Blue = Color(0xFF4BA6FF)
    val Ps5CyanDot = Color(0xFF69E6FF)

    val XboxGreen = Color(0xFF4AE88E)
    val XboxTeal = Color(0xFF38D4B8)
    val XboxRing = Color(0xFF62C8B8)

    // Manette arcade (stick) : accent teal et anneaux des 8 boutons
    val ArcadeTeal = Color(0xFF2EC4B6)
    val ArcadeX = Color(0xFF3B9EFF)
    val ArcadeY = Color(0xFFFFB52E)
    val ArcadeRB = Color(0xFFA56BFF)
    val ArcadeLB = Color(0xFF22C7B3)
    val ArcadeA = Color(0xFF35D961)
    val ArcadeB = Color(0xFFFF4545)
    val ArcadeRT = Color(0xFFFF8A2A)
    val ArcadeLT = Color(0xFF37B8FF)

    // Status & text
    val StatusConnected = Color(0xFF34D885)
    val StatusConnecting = Color(0xFFF5B84B)
    val TextPrimary = Color(0xFFF0F4F9)
    val TextSecondary = Color(0xFF94A3B4)
    val TextMuted = Color(0xFF6E7D90)
    val DisconnectRed = Color(0xFFE05252)
    val DisconnectBorder = Color(0xFF7D2E33)
    val DisconnectBg = Color(0xFF231317)
}
