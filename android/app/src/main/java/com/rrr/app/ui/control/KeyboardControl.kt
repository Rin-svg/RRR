package com.rrr.app.ui.control

import android.content.Context
import android.os.BatteryManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.Transport
import com.rrr.app.emulation.InputState
import com.rrr.app.emulation.KeyboardEmulator
import com.rrr.app.emulation.KeyboardEvent
import com.rrr.app.emulation.KeyboardKey
import com.rrr.app.emulation.MouseButton
import com.rrr.app.emulation.MouseEmulator
import com.rrr.app.emulation.MouseEvent
import com.rrr.app.ui.ControlSender
import com.rrr.app.ui.control.gamepad.rememberRrrHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Disposition du clavier affiché. */
enum class KeyboardLayout(val label: String) { QWERTY("QWERTY"), AZERTY("AZERTY") }

private val KbCyan = Color(0xFF3FD2FF)
private val KbCyanGlow = Color(0xFF1F6E8C)
private val KbCyanAccent = Color(0xFF00E5FF)
private val KbGreen = Color(0xFF34D885)
private val KbRed = Color(0xFFE05252)
private val KbTextMain = Color(0xFFFFFFFF)
private val KbTextDim = Color(0xFF94A3B8)
private val KbKeyTop = Color(0xFF232B38)
private val KbKeyBot = Color(0xFF141922)
private val KbKeyBorder = Color(0xFF354255)
private val KbAccentTop = Color(0xFF1C3246)
private val KbAccentBot = Color(0xFF12202E)

private data class KeyCap(
    val label: String,
    val subLabel: String? = null,
    val altGrLabel: String? = null,
    val key: KeyboardKey,
    val weight: Float = 1f,
    val accent: Boolean = false,
    val isSpace: Boolean = false,
    val isStackedArrows: Boolean = false,
)

/**
 * Full-screen dark-neon mechanical Keyboard (QWERTY / AZERTY) + integrated dotted
 * Multitouch Trackpad with high-legibility legends for accessibility.
 */
@Composable
fun KeyboardControl(
    transport: Transport,
    sender: ControlSender,
    mouseEmulator: MouseEmulator? = null,
    modifier: Modifier = Modifier,
    targetName: String = "PC Windows",
    mode: Mode = Mode.WIFI,
    latencyMs: Double? = null,
    connected: Boolean = true,
    onSelectTab: (ControlTab) -> Unit = {},
    onDisconnect: () -> Unit = {},
) {
    val keyboard = remember { KeyboardEmulator() }
    val mouse = mouseEmulator ?: remember { MouseEmulator() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptics = rememberRrrHaptics()
    val layoutDir = LocalLayoutDirection.current

    var pressedKeys by remember { mutableStateOf<Set<KeyboardKey>>(emptySet()) }
    var mouseButtons by remember { mutableStateOf<Set<MouseButton>>(emptySet()) }
    var layout by remember { mutableStateOf(KeyboardLayout.QWERTY) }
    var scrollHeld by remember { mutableStateOf(false) }
    var fnActive by remember { mutableStateOf(false) }
    var capsLocked by remember { mutableStateOf(false) }
    var oneShotShift by remember { mutableStateOf(false) }
    var battery by remember { mutableIntStateOf(-1) }

    // Suivi pour double-tap Shift et mode coup par coup (one-shot)
    var lastShiftTapTime by remember { mutableLongStateOf(0L) }
    var shiftHoldTime by remember { mutableLongStateOf(0L) }
    var shiftHoldHadOtherKeys by remember { mutableStateOf(false) }

    val txCount by sender.txCount.collectAsState()
    var txPulse by remember { mutableStateOf(false) }
    LaunchedEffect(txCount) {
        if (txCount > 0L) {
            txPulse = true
            delay(110)
            txPulse = false
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            if (bm != null) battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
            delay(3000)
        }
    }

    val cutout = WindowInsets.displayCutout.asPaddingValues()
    val padL = cutout.calculateLeftPadding(layoutDir).coerceAtLeast(8.dp)
    val padR = cutout.calculateRightPadding(layoutDir).coerceAtLeast(8.dp)

    fun resolveKey(key: KeyboardKey): KeyboardKey = if (!fnActive) key else when (key) {
        KeyboardKey.ARROW_LEFT -> KeyboardKey.HOME
        KeyboardKey.ARROW_RIGHT -> KeyboardKey.END
        KeyboardKey.ARROW_UP -> KeyboardKey.PAGE_UP
        KeyboardKey.ARROW_DOWN -> KeyboardKey.PAGE_DOWN
        KeyboardKey.DELETE -> KeyboardKey.INSERT
        else -> key
    }

    val activeKeyByLogical = remember { mutableMapOf<KeyboardKey, KeyboardKey>() }

    // État actif global des couches modificateurs
    val isShiftHeld = KeyboardKey.LEFT_SHIFT in pressedKeys || KeyboardKey.RIGHT_SHIFT in pressedKeys
    val isShiftActive = isShiftHeld || oneShotShift || capsLocked
    val isAltGrActive = KeyboardKey.RIGHT_ALT in pressedKeys ||
        (KeyboardKey.LEFT_CTRL in pressedKeys && KeyboardKey.LEFT_ALT in pressedKeys)

    fun keyDown(key: KeyboardKey) {
        if (key == KeyboardKey.FN) {
            fnActive = !fnActive
            return
        }
        if (key == KeyboardKey.CAPS_LOCK) {
            capsLocked = !capsLocked
            if (!capsLocked) oneShotShift = false
            return
        }

        if (key == KeyboardKey.LEFT_SHIFT || key == KeyboardKey.RIGHT_SHIFT) {
            shiftHoldTime = System.currentTimeMillis()
            shiftHoldHadOtherKeys = false
        } else {
            if (isShiftHeld) {
                shiftHoldHadOtherKeys = true
            }
        }

        val mapped = resolveKey(key)
        activeKeyByLogical[key] = mapped

        val finalEvents = mutableListOf<KeyboardEvent>()
        if (oneShotShift && key != KeyboardKey.LEFT_SHIFT && key != KeyboardKey.RIGHT_SHIFT) {
            finalEvents.add(KeyboardEvent.Press(KeyboardKey.LEFT_SHIFT))
        }
        finalEvents.add(KeyboardEvent.Press(mapped))

        var state: InputState.Keyboard = keyboard.apply(KeyboardEvent.Press(mapped)) as InputState.Keyboard
        for (ev in finalEvents) {
            state = keyboard.apply(ev) as InputState.Keyboard
        }
        pressedKeys = state.pressedKeys
        sender.submit(state)
    }

    fun keyUp(key: KeyboardKey) {
        if (key == KeyboardKey.FN) return
        if (key == KeyboardKey.CAPS_LOCK) return

        if (key == KeyboardKey.LEFT_SHIFT || key == KeyboardKey.RIGHT_SHIFT) {
            val duration = System.currentTimeMillis() - shiftHoldTime
            val now = System.currentTimeMillis()

            if (duration < 250L && !shiftHoldHadOtherKeys) {
                if (now - lastShiftTapTime < 300L) {
                    capsLocked = !capsLocked
                    oneShotShift = false
                } else {
                    oneShotShift = !oneShotShift
                }
                lastShiftTapTime = now
            }
        }

        val mapped = activeKeyByLogical.remove(key) ?: resolveKey(key)
        var state = keyboard.apply(KeyboardEvent.Release(mapped)) as InputState.Keyboard

        if (oneShotShift && key != KeyboardKey.LEFT_SHIFT && key != KeyboardKey.RIGHT_SHIFT) {
            state = keyboard.apply(KeyboardEvent.Release(KeyboardKey.LEFT_SHIFT)) as InputState.Keyboard
            oneShotShift = false
        }

        pressedKeys = state.pressedKeys
        sender.submit(state)
    }

    fun mouseEvent(event: MouseEvent) {
        val state = mouse.apply(event) as InputState.Mouse
        mouseButtons = state.buttons
        sender.submit(state)
    }

    val cleanName = targetName.substringBefore(" (").trim().ifEmpty { targetName }.take(14)
    val modeLabel = when (mode) {
        Mode.WIFI -> "Wi-Fi"
        Mode.BLUETOOTH -> "Bluetooth"
        Mode.USB -> "USB"
    }
    val linkLabel = when (mode) {
        Mode.WIFI -> "UDP"
        Mode.BLUETOOTH -> "RFCOMM"
        Mode.USB -> "USB"
    }
    val latencyText = latencyMs?.let { "${(it * 10).roundToInt() / 10.0} ms" } ?: "— ms"
    val batteryText = if (battery >= 0) "$battery%" else "—%"

    val rows = remember(layout) {
        if (layout == KeyboardLayout.AZERTY) azertyRows() else qwertyRows()
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0E1219), Color(0xFF0A0D13), Color(0xFF07090D))))
            .padding(start = padL, end = padR, top = 4.dp, bottom = 2.dp),
    ) {
        val compact = maxHeight < 375.dp
        // Tailles de polices augmentées pour une lisibilité maximale pour tous les utilisateurs
        val keyFont = if (compact) 14.5.sp else 17.5.sp
        val subFont = if (compact) 10.2.sp else 12.0.sp
        val rowGap = if (compact) 2.dp else 3.dp
        val topBarH = if (compact) 32.dp else 36.dp
        val btnRowH = if (compact) 26.dp else 30.dp

        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 3.dp)) {
            // ── Top Floating Status & QWERTY/AZERTY Switch ─────────────────────
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(topBarH)
                    .padding(bottom = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(50))
                        .background(Brush.verticalGradient(listOf(Color(0xFF1A202B), Color(0xFF11161F))))
                        .border(1.dp, Color(0xFF364254), RoundedCornerShape(50))
                        .padding(horizontal = 14.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Text(cleanName, color = KbTextMain, fontSize = if (compact) 11.sp else 12.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val dotCol = when {
                            sender.isDemoMode -> Color(0xFFF5B84B)
                            txPulse -> Color.White
                            connected -> KbGreen
                            else -> Color(0xFFF5B84B)
                        }
                        Box(Modifier.size(if (txPulse) 8.dp else 6.dp).clip(CircleShape).background(dotCol))
                        Text(
                            when {
                                sender.isDemoMode -> "APERÇU · DÉMO"
                                connected -> "CONNECTED"
                                else -> "CONNECTING"
                            },
                            color = if (sender.isDemoMode) Color(0xFFF5B84B) else KbGreen,
                            fontSize = if (compact) 8.5.sp else 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                    Box(Modifier.width(1.dp).height(15.dp).background(Color(0xFF303B4D)))
                    Text(
                        "$modeLabel · $linkLabel ($latencyText)",
                        color = KbTextDim,
                        fontSize = if (compact) 9.sp else 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    // Selecteur QWERTY / AZERTY
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFF0E131B))
                            .border(1.dp, Color(0xFF2D394A), RoundedCornerShape(50))
                            .padding(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        KeyboardLayout.entries.forEach { item ->
                            val selected = layout == item
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (selected) Color(0xFF174561) else Color.Transparent)
                                    .border(
                                        width = if (selected) 1.dp else 0.dp,
                                        color = if (selected) KbCyan else Color.Transparent,
                                        shape = RoundedCornerShape(50),
                                    )
                                    .clickable {
                                        haptics.buttonPress()
                                        layout = item
                                    }
                                    .padding(horizontal = 9.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = item.label,
                                    color = if (selected) Color.White else KbTextDim,
                                    fontSize = if (compact) 8.5.sp else 9.5.sp,
                                    lineHeight = if (compact) 9.5.sp else 10.5.sp,
                                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Bold,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Box(Modifier.width(1.dp).height(15.dp).background(Color(0xFF303B4D)))
                    Text(
                        "BATTERY $batteryText",
                        color = KbTextDim,
                        fontSize = if (compact) 8.5.sp else 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                    Text(
                        "SOURIS",
                        color = KbCyan,
                        fontSize = if (compact) 9.sp else 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onSelectTab(ControlTab.MOUSE) }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                    Text(
                        "MANETTE",
                        color = KbTextDim,
                        fontSize = if (compact) 9.sp else 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onSelectTab(ControlTab.GAMEPAD) }
                            .padding(horizontal = 6.dp, vertical = 3.dp),
                    )
                }
            }

            Spacer(Modifier.height(1.dp))

            // ── Clavier mécanique à 6 rangées avec grande lisibilité ─────────
            Column(
                modifier = Modifier.fillMaxWidth().weight(2.35f),
                verticalArrangement = Arrangement.spacedBy(rowGap),
            ) {
                rows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(rowGap),
                    ) {
                        row.forEach { cap ->
                            if (cap.isStackedArrows) {
                                Column(
                                    modifier = Modifier.weight(cap.weight * 1.15f).fillMaxHeight(),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    MechanicalKey(
                                        cap = KeyCap(
                                            label = if (fnActive) "PgUp" else "▲",
                                            key = if (fnActive) KeyboardKey.PAGE_UP else KeyboardKey.ARROW_UP,
                                        ),
                                        displayLabel = if (fnActive) "PgUp" else "▲",
                                        pressed = (if (fnActive) KeyboardKey.PAGE_UP else KeyboardKey.ARROW_UP) in pressedKeys,
                                        accent = fnActive,
                                        isShiftActive = isShiftActive,
                                        isAltGrActive = isAltGrActive,
                                        isCapsLocked = capsLocked,
                                        isOneShotShift = oneShotShift,
                                        fontSize = if (fnActive) (if (compact) 8.5.sp else 9.5.sp) else (if (compact) 11.sp else 13.sp),
                                        subFontSize = subFont,
                                        modifier = Modifier.fillMaxWidth().weight(1f),
                                        onPress = { keyDown(KeyboardKey.ARROW_UP) },
                                        onRelease = { keyUp(KeyboardKey.ARROW_UP) },
                                    )
                                    MechanicalKey(
                                        cap = KeyCap(
                                            label = if (fnActive) "PgDn" else "▼",
                                            key = if (fnActive) KeyboardKey.PAGE_DOWN else KeyboardKey.ARROW_DOWN,
                                        ),
                                        displayLabel = if (fnActive) "PgDn" else "▼",
                                        pressed = (if (fnActive) KeyboardKey.PAGE_DOWN else KeyboardKey.ARROW_DOWN) in pressedKeys,
                                        accent = fnActive,
                                        isShiftActive = isShiftActive,
                                        isAltGrActive = isAltGrActive,
                                        isCapsLocked = capsLocked,
                                        isOneShotShift = oneShotShift,
                                        fontSize = if (fnActive) (if (compact) 8.5.sp else 9.5.sp) else (if (compact) 11.sp else 13.sp),
                                        subFontSize = subFont,
                                        modifier = Modifier.fillMaxWidth().weight(1f),
                                        onPress = { keyDown(KeyboardKey.ARROW_DOWN) },
                                        onRelease = { keyUp(KeyboardKey.ARROW_DOWN) },
                                    )
                                }
                            } else {
                                val displayLabel = when {
                                    fnActive && cap.key == KeyboardKey.ARROW_LEFT -> "Home"
                                    fnActive && cap.key == KeyboardKey.ARROW_RIGHT -> "End"
                                    fnActive && cap.key == KeyboardKey.DELETE -> "Ins"
                                    else -> cap.label
                                }
                                val isModifierKey = cap.key in setOf(
                                    KeyboardKey.LEFT_SHIFT, KeyboardKey.RIGHT_SHIFT,
                                    KeyboardKey.CAPS_LOCK, KeyboardKey.LEFT_ALT,
                                    KeyboardKey.RIGHT_ALT, KeyboardKey.LEFT_CTRL,
                                    KeyboardKey.RIGHT_CTRL, KeyboardKey.FN, KeyboardKey.LEFT_GUI,
                                )
                                val isLatched =
                                    (cap.key == KeyboardKey.FN && fnActive) ||
                                    (cap.key == KeyboardKey.CAPS_LOCK && capsLocked) ||
                                    ((cap.key == KeyboardKey.LEFT_SHIFT || cap.key == KeyboardKey.RIGHT_SHIFT) && (isShiftHeld || oneShotShift || capsLocked)) ||
                                    ((cap.key == KeyboardKey.RIGHT_ALT) && isAltGrActive)

                                val mappedKey = resolveKey(cap.key)
                                MechanicalKey(
                                    cap = cap,
                                    displayLabel = displayLabel,
                                    pressed = isLatched || (!isModifierKey && mappedKey in pressedKeys),
                                    accent = cap.accent || isLatched,
                                    isShiftActive = isShiftActive,
                                    isAltGrActive = isAltGrActive,
                                    isCapsLocked = capsLocked,
                                    isOneShotShift = oneShotShift,
                                    fontSize = when {
                                        displayLabel == "◀" || displayLabel == "▶" -> if (compact) 12.sp else 14.sp
                                        displayLabel.startsWith("F") && displayLabel.length in 2..3 && displayLabel[1].isDigit() ->
                                            (keyFont.value * 0.88f).sp
                                        displayLabel.length > 3 -> (keyFont.value * 0.76f).sp
                                        displayLabel.length == 3 -> (keyFont.value * 0.84f).sp
                                        else -> keyFont
                                    },
                                    subFontSize = subFont,
                                    modifier = Modifier.weight(cap.weight).fillMaxHeight(),
                                    onPress = { keyDown(cap.key) },
                                    onRelease = { keyUp(cap.key) },
                                )
                            }
                        }
                    }
                }
            }

            // ── Pavé tactile multi-touch + Rail de défilement ────────────────
            TouchpadSurface(
                modifier = Modifier.fillMaxWidth().weight(0.80f),
                showDots = true,
                showScrollRail = true,
                scrollRailWidth = if (compact) 26.dp else 32.dp,
                scrollModeHeld = scrollHeld,
                cornerRadius = 10.dp,
                glowBorder = true,
                onMove = { dx, dy -> mouseEvent(MouseEvent.Move(dx, dy)) },
                onLeftClick = {
                    mouseEvent(MouseEvent.ButtonDown(MouseButton.LEFT))
                    mouseEvent(MouseEvent.ButtonUp(MouseButton.LEFT))
                },
                onRightClick = {
                    mouseEvent(MouseEvent.ButtonDown(MouseButton.RIGHT))
                    mouseEvent(MouseEvent.ButtonUp(MouseButton.RIGHT))
                },
                onScroll = { steps -> mouseEvent(MouseEvent.Scroll(steps)) },
                onScrollHV = { v, h -> mouseEvent(MouseEvent.Scroll(v, h)) },
            ) {
                Text(
                    text = if (scrollHeld) "MODE SCROLL ACTIF — glissez sur le pavé"
                    else if (layout == KeyboardLayout.AZERTY) "PAVÉ TACTILE MULTITOUCH (Tap : Clic, 2 doigts : Scroll)"
                    else "MULTITOUCH TRACKPAD (Tap to Click, Two-Finger Scroll)",
                    color = if (scrollHeld) KbCyan else KbTextDim.copy(alpha = 0.70f),
                    fontSize = if (compact) 8.sp else 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 3.dp),
                )
            }

            // ── Boutons de souris ───────────────────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth().height(btnRowH),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                MouseBarButton(
                    label = if (layout == KeyboardLayout.AZERTY) "CLIC GAUCHE" else "LEFT CLICK",
                    pressed = MouseButton.LEFT in mouseButtons,
                    highlight = true,
                    fontSize = if (compact) 9.5.sp else 10.5.sp,
                    modifier = Modifier.weight(1.25f).fillMaxHeight(),
                    onPress = { mouseEvent(MouseEvent.ButtonDown(MouseButton.LEFT)) },
                    onRelease = { mouseEvent(MouseEvent.ButtonUp(MouseButton.LEFT)) },
                )
                MiddleScrollPillButton(
                    label = if (layout == KeyboardLayout.AZERTY) "SCROLL" else "MIDDLE / SCROLL",
                    active = scrollHeld || MouseButton.MIDDLE in mouseButtons,
                    fontSize = if (compact) 9.sp else 10.sp,
                    modifier = Modifier.weight(0.9f).fillMaxHeight(),
                    onHoldStart = { scrollHeld = true },
                    onHoldEnd = { scrollHeld = false },
                    onTapMiddleClick = {
                        mouseEvent(MouseEvent.ButtonDown(MouseButton.MIDDLE))
                        mouseEvent(MouseEvent.ButtonUp(MouseButton.MIDDLE))
                    },
                )
                MouseBarButton(
                    label = if (layout == KeyboardLayout.AZERTY) "CLIC DROIT" else "RIGHT CLICK",
                    pressed = MouseButton.RIGHT in mouseButtons,
                    highlight = false,
                    fontSize = if (compact) 9.5.sp else 10.5.sp,
                    modifier = Modifier.weight(1.25f).fillMaxHeight(),
                    onPress = { mouseEvent(MouseEvent.ButtonDown(MouseButton.RIGHT)) },
                    onRelease = { mouseEvent(MouseEvent.ButtonUp(MouseButton.RIGHT)) },
                )
            }

            // ── Pied de page ────────────────────────────────────────────────
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val info = if (layout == KeyboardLayout.AZERTY) {
                    "$batteryText Battery · Trackpad Mode · Latency: $latencyText · "
                } else {
                    "INPUT: KEYBOARD & MOUSE · LOW LATENCY $latencyText · "
                }
                Text(info, color = KbTextDim, fontSize = if (compact) 8.sp else 9.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                Text(
                    text = if (layout == KeyboardLayout.AZERTY) "Déconnexion" else "DISCONNECT",
                    color = KbRed,
                    fontSize = if (compact) 8.sp else 9.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { onDisconnect() }
                        .padding(horizontal = 4.dp),
                )
            }
        }
    }
}

/**
 * Touche mécanique à haute lisibilité pour l'accessibilité :
 * - Légendes agrandies et contrastées (#FFFFFF brillant vs #94A3B8 gris ardoise vs #00E5FF cyan néon)
 * - Agencement aéré (Shift en Haut-Gauche, Normal en Bas-Gauche, Alt Gr en Bas-Droite)
 * - Animation ultra-rapide (80 ms) des opacités et couleurs
 */
@Composable
private fun MechanicalKey(
    cap: KeyCap,
    displayLabel: String,
    pressed: Boolean,
    accent: Boolean,
    isShiftActive: Boolean,
    isAltGrActive: Boolean,
    isCapsLocked: Boolean,
    isOneShotShift: Boolean,
    fontSize: TextUnit,
    subFontSize: TextUnit,
    modifier: Modifier = Modifier,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberRrrHaptics()
    val scale = remember { Animatable(1f) }
    val rotX = remember { Animatable(0f) }
    val rotY = remember { Animatable(0f) }
    val density = LocalDensity.current.density
    val latestOnPress = rememberUpdatedState(onPress)
    val latestOnRelease = rememberUpdatedState(onRelease)
    val shape = RoundedCornerShape(6.dp)

    val hasMultiCaps = cap.subLabel != null || cap.altGrLabel != null

    // Palette haute lisibilité pour les yeux fatigués ou malvoyants
    val normalTargetColor = when {
        isAltGrActive -> Color(0x7394A3B8) // 0.45f opacité
        isShiftActive && cap.subLabel != null -> Color(0xB394A3B8) // 0.70f opacité
        else -> Color(0xFFFFFFFF) // 100% Blanc pur brillant
    }

    val shiftTargetColor = when {
        isAltGrActive -> Color(0x7394A3B8) // 0.45f opacité
        isShiftActive -> Color(0xFFFFFFFF) // 100% Blanc pur brillant
        else -> Color(0xCC94A3B8) // 0.80f opacité (Gris ardoise très lisible)
    }

    val altGrTargetColor = when {
        isAltGrActive -> KbCyanAccent // Cyan néon électrique (#00E5FF)
        else -> Color(0xCC94A3B8) // 0.80f opacité
    }

    // Animation 80ms réactive
    val normalColor by animateColorAsState(normalTargetColor, tween(80), label = "normalCol")
    val shiftColor by animateColorAsState(shiftTargetColor, tween(80), label = "shiftCol")
    val altGrColor by animateColorAsState(altGrTargetColor, tween(80), label = "altGrCol")

    val isModifierKey = cap.key in setOf(
        KeyboardKey.LEFT_SHIFT, KeyboardKey.RIGHT_SHIFT,
        KeyboardKey.CAPS_LOCK, KeyboardKey.LEFT_ALT,
        KeyboardKey.RIGHT_ALT, KeyboardKey.LEFT_CTRL,
        KeyboardKey.RIGHT_CTRL, KeyboardKey.FN, KeyboardKey.LEFT_GUI,
    )

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                rotationX = rotX.value
                rotationY = rotY.value
                cameraDistance = 10f * density
            }
            .clip(shape)
            .background(
                brush = Brush.verticalGradient(
                    colors = when {
                        pressed -> listOf(Color(0xFF285F80), Color(0xFF163549))
                        accent -> listOf(KbAccentTop, KbAccentBot)
                        else -> listOf(KbKeyTop, KbKeyBot)
                    },
                ),
            )
            .border(
                width = if (pressed || accent) 1.2.dp else 0.9.dp,
                color = when {
                    pressed -> KbCyan
                    accent -> KbCyan.copy(alpha = 0.65f)
                    else -> KbKeyBorder
                },
                shape = shape,
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val nx = ((down.position.x / size.width.coerceAtLeast(1)) - 0.5f) * 2f
                    val ny = ((down.position.y / size.height.coerceAtLeast(1)) - 0.5f) * 2f
                    val releaseAction = latestOnRelease.value
                    haptics.buttonPress()
                    latestOnPress.value()
                    scope.launch { scale.snapTo(0.86f) }
                    scope.launch { rotX.snapTo(-ny * 8f) }
                    scope.launch { rotY.snapTo(nx * 8f) }
                    try {
                        do {
                            val ev = awaitPointerEvent()
                            ev.changes.forEach { it.consume() }
                        } while (ev.changes.any { it.pressed })
                    } finally {
                        releaseAction()
                        haptics.buttonRelease()
                        scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 900f)) }
                        scope.launch { rotX.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 900f)) }
                        scope.launch { rotY.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 900f)) }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (cap.isSpace) {
            Canvas(Modifier.fillMaxSize()) {
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(Color.Transparent, KbCyan.copy(alpha = if (pressed) 0.95f else 0.65f), Color.Transparent),
                        startX = size.width * 0.16f,
                        endX = size.width * 0.84f,
                    ),
                    start = Offset(size.width * 0.16f, size.height - 2.dp.toPx()),
                    end = Offset(size.width * 0.84f, size.height - 2.dp.toPx()),
                    strokeWidth = if (pressed) 2.5.dp.toPx() else 1.8.dp.toPx(),
                )
            }
        }

        // Voyant LED témoin lumineux
        if ((cap.key == KeyboardKey.CAPS_LOCK && isCapsLocked) ||
            ((cap.key == KeyboardKey.LEFT_SHIFT || cap.key == KeyboardKey.RIGHT_SHIFT) && (isCapsLocked || isOneShotShift))
        ) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(3.dp)
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (isCapsLocked) KbCyan else KbCyanAccent),
            )
        }

        if (hasMultiCaps) {
            // Disposition multi-caractères avec lisibilité renforcée
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            ) {
                // Caractère secondaire (Shift - Haut Gauche)
                cap.subLabel?.let { sub ->
                    Text(
                        text = sub,
                        color = shiftColor,
                        fontSize = subFontSize,
                        fontWeight = if (isShiftActive && !isAltGrActive) FontWeight.ExtraBold else FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.TopStart),
                    )
                }

                // Caractère principal (Normal - Bas Gauche)
                Text(
                    text = displayLabel,
                    color = normalColor,
                    fontSize = (fontSize.value * 0.95f).sp,
                    fontWeight = if (!isShiftActive && !isAltGrActive) FontWeight.ExtraBold else FontWeight.Bold,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.BottomStart),
                )

                // Caractère tertiaire (Alt Gr - Bas Droite)
                cap.altGrLabel?.let { alt ->
                    Text(
                        text = alt,
                        color = altGrColor,
                        fontSize = subFontSize,
                        fontWeight = if (isAltGrActive) FontWeight.ExtraBold else FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.BottomEnd),
                    )
                }
            }
        } else {
            // Touche simple ou lettre unicamérale
            val isLetter = cap.label.length == 1 && cap.label[0].isLetter()
            val textToShow = if (isLetter && isShiftActive) displayLabel.uppercase() else displayLabel

            val singleKeyColor = when {
                pressed -> Color.White
                accent -> Color(0xFFE2F3FF)
                isModifierKey -> KbTextMain
                else -> normalColor
            }

            Text(
                text = textToShow,
                color = singleKeyColor,
                fontSize = fontSize,
                lineHeight = fontSize,
                fontWeight = if (accent || textToShow.length == 1) FontWeight.ExtraBold else FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Clip,
            )
        }
    }
}

@Composable
internal fun MouseBarButton(
    label: String,
    pressed: Boolean,
    highlight: Boolean,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberRrrHaptics()
    val scale = remember { Animatable(1f) }
    val shape = RoundedCornerShape(8.dp)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    if (pressed) listOf(Color(0xFF214D69), Color(0xFF132D3F))
                    else listOf(Color(0xFF1E2633), Color(0xFF121720)),
                ),
            )
            .border(
                width = if (pressed) 1.3.dp else 1.dp,
                color = when {
                    pressed -> KbCyan
                    highlight -> KbCyanGlow.copy(alpha = 0.7f)
                    else -> KbKeyBorder
                },
                shape = shape,
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    haptics.buttonPress()
                    onPress()
                    scope.launch { scale.snapTo(0.91f) }
                    do {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                    onRelease()
                    haptics.buttonRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 900f)) }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (highlight || pressed) {
            Canvas(Modifier.fillMaxSize()) {
                drawLine(
                    brush = Brush.horizontalGradient(listOf(Color.Transparent, KbCyan.copy(alpha = if (pressed) 1f else 0.75f), Color.Transparent)),
                    start = Offset(size.width * 0.22f, size.height - 1.5.dp.toPx()),
                    end = Offset(size.width * 0.78f, size.height - 1.5.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            MiniMouseIcon(pressed || highlight, leftFill = label.contains("LEFT") || label.contains("GAUCHE"), rightFill = label.contains("RIGHT") || label.contains("DROIT"))
            Text(label, color = if (pressed) Color.White else KbTextMain, fontSize = fontSize, fontWeight = FontWeight.ExtraBold, maxLines = 1)
        }
    }
}

@Composable
private fun MiddleScrollPillButton(
    label: String,
    active: Boolean,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    onHoldStart: () -> Unit,
    onHoldEnd: () -> Unit,
    onTapMiddleClick: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberRrrHaptics()
    val scale = remember { Animatable(1f) }
    val shape = RoundedCornerShape(50)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    if (active) listOf(Color(0xFF1F5472), Color(0xFF133346))
                    else listOf(Color(0xFF202836), Color(0xFF131822)),
                ),
            )
            .border(1.1.dp, if (active) KbCyan else Color(0xFF3E4E65), shape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downTime = System.currentTimeMillis()
                    down.consume()
                    haptics.buttonPress()
                    onHoldStart()
                    scope.launch { scale.snapTo(0.91f) }
                    do {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                    val heldMs = System.currentTimeMillis() - downTime
                    onHoldEnd()
                    if (heldMs < 240L) {
                        onTapMiddleClick()
                    }
                    haptics.buttonRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 900f)) }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            MiniMouseIcon(active, leftFill = false, rightFill = false, middleFill = true)
            Text(label, color = if (active) Color.White else KbTextMain, fontSize = fontSize, fontWeight = FontWeight.ExtraBold, maxLines = 1)
        }
    }
}

@Composable
internal fun MiniMouseIcon(
    active: Boolean,
    leftFill: Boolean,
    rightFill: Boolean,
    middleFill: Boolean = false,
) {
    val col = if (active) KbCyan else KbTextDim
    Canvas(Modifier.size(width = 9.dp, height = 13.dp)) {
        drawRoundRect(col, Offset.Zero, size, CornerRadius(size.width * 0.5f), style = Stroke(1.1.dp.toPx()))
        drawLine(col, Offset(0f, size.height * 0.42f), Offset(size.width, size.height * 0.42f), 0.9.dp.toPx())
        drawLine(col, Offset(size.width * 0.5f, 0f), Offset(size.width * 0.5f, size.height * 0.42f), 0.9.dp.toPx())
        if (leftFill) {
            drawRoundRect(col, Offset(1.dp.toPx(), 1.dp.toPx()), Size(size.width * 0.5f - 1.dp.toPx(), size.height * 0.34f), CornerRadius(3.dp.toPx()))
        }
        if (rightFill) {
            drawRoundRect(col, Offset(size.width * 0.5f, 1.dp.toPx()), Size(size.width * 0.5f - 1.dp.toPx(), size.height * 0.34f), CornerRadius(3.dp.toPx()))
        }
        if (middleFill) {
            drawRoundRect(col, Offset(size.width * 0.38f, size.height * 0.14f), Size(size.width * 0.24f, size.height * 0.24f), CornerRadius(1.dp.toPx()))
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Dispositions QWERTY & AZERTY avec lisibilité renforcée pour l'accessibilité
// ─────────────────────────────────────────────────────────────────────────────

private fun qwertyRows(): List<List<KeyCap>> = listOf(
    listOf(
        KeyCap("Esc", key = KeyboardKey.ESC, weight = 1.05f, accent = true),
        KeyCap("F1", key = KeyboardKey.F1), KeyCap("F2", key = KeyboardKey.F2),
        KeyCap("F3", key = KeyboardKey.F3), KeyCap("F4", key = KeyboardKey.F4),
        KeyCap("F5", key = KeyboardKey.F5), KeyCap("F6", key = KeyboardKey.F6),
        KeyCap("F7", key = KeyboardKey.F7), KeyCap("F8", key = KeyboardKey.F8),
        KeyCap("F9", key = KeyboardKey.F9), KeyCap("F10", key = KeyboardKey.F10),
        KeyCap("F11", key = KeyboardKey.F11), KeyCap("F12", key = KeyboardKey.F12),
        KeyCap("PrtSc", key = KeyboardKey.PRINT_SCREEN, weight = 1.15f),
        KeyCap("Del", key = KeyboardKey.DELETE, weight = 1.0f),
    ),
    listOf(
        KeyCap("`", "~", key = KeyboardKey.GRAVE),
        KeyCap("1", "!", key = KeyboardKey.DIGIT_1), KeyCap("2", "@", key = KeyboardKey.DIGIT_2),
        KeyCap("3", "#", key = KeyboardKey.DIGIT_3), KeyCap("4", "$", key = KeyboardKey.DIGIT_4),
        KeyCap("5", "%", key = KeyboardKey.DIGIT_5), KeyCap("6", "^", key = KeyboardKey.DIGIT_6),
        KeyCap("7", "&", key = KeyboardKey.DIGIT_7), KeyCap("8", "*", key = KeyboardKey.DIGIT_8),
        KeyCap("9", "(", key = KeyboardKey.DIGIT_9), KeyCap("0", ")", key = KeyboardKey.DIGIT_0),
        KeyCap("-", "_", key = KeyboardKey.MINUS), KeyCap("=", "+", key = KeyboardKey.EQUAL),
        KeyCap("← Backspace", key = KeyboardKey.BACKSPACE, weight = 2.0f),
    ),
    listOf(
        KeyCap("Tab", key = KeyboardKey.TAB, weight = 1.45f),
        KeyCap("q", "Q", key = KeyboardKey.Q), KeyCap("w", "W", key = KeyboardKey.W), KeyCap("e", "E", key = KeyboardKey.E),
        KeyCap("r", "R", key = KeyboardKey.R), KeyCap("t", "T", key = KeyboardKey.T), KeyCap("y", "Y", key = KeyboardKey.Y),
        KeyCap("u", "U", key = KeyboardKey.U), KeyCap("i", "I", key = KeyboardKey.I), KeyCap("o", "O", key = KeyboardKey.O),
        KeyCap("p", "P", key = KeyboardKey.P),
        KeyCap("[", "{", key = KeyboardKey.LEFT_BRACKET), KeyCap("]", "}", key = KeyboardKey.RIGHT_BRACKET),
        KeyCap("\\", "|", key = KeyboardKey.BACKSLASH, weight = 1.55f),
    ),
    listOf(
        KeyCap("Caps", key = KeyboardKey.CAPS_LOCK, weight = 1.75f),
        KeyCap("a", "A", key = KeyboardKey.A), KeyCap("s", "S", key = KeyboardKey.S), KeyCap("d", "D", key = KeyboardKey.D),
        KeyCap("f", "F", key = KeyboardKey.F), KeyCap("g", "G", key = KeyboardKey.G), KeyCap("h", "H", key = KeyboardKey.H),
        KeyCap("j", "J", key = KeyboardKey.J), KeyCap("k", "K", key = KeyboardKey.K), KeyCap("l", "L", key = KeyboardKey.L),
        KeyCap(";", ":", key = KeyboardKey.SEMICOLON), KeyCap("'", "\"", key = KeyboardKey.APOSTROPHE),
        KeyCap("↵ Enter", key = KeyboardKey.ENTER, weight = 2.25f, accent = true),
    ),
    listOf(
        KeyCap("⇧ Shift", key = KeyboardKey.LEFT_SHIFT, weight = 2.2f, accent = true),
        KeyCap("z", "Z", key = KeyboardKey.Z), KeyCap("x", "X", key = KeyboardKey.X), KeyCap("c", "C", key = KeyboardKey.C),
        KeyCap("v", "V", key = KeyboardKey.V), KeyCap("b", "B", key = KeyboardKey.B), KeyCap("n", "N", key = KeyboardKey.N),
        KeyCap("m", "M", key = KeyboardKey.M),
        KeyCap(",", "<", key = KeyboardKey.COMMA), KeyCap(".", ">", key = KeyboardKey.PERIOD),
        KeyCap("/", "?", key = KeyboardKey.SLASH),
        KeyCap("⇧ Shift", key = KeyboardKey.RIGHT_SHIFT, weight = 2.8f, accent = true),
    ),
    listOf(
        KeyCap("Ctrl", key = KeyboardKey.LEFT_CTRL, weight = 1.25f, accent = true),
        KeyCap("Win", key = KeyboardKey.LEFT_GUI, weight = 1.2f, accent = true),
        KeyCap("Alt", key = KeyboardKey.LEFT_ALT, weight = 1.2f, accent = true),
        KeyCap("", key = KeyboardKey.SPACE, weight = 5.4f, isSpace = true),
        KeyCap("Alt", key = KeyboardKey.RIGHT_ALT, weight = 1.1f),
        KeyCap("Fn", key = KeyboardKey.FN, weight = 1.0f),
        KeyCap("Ctrl", key = KeyboardKey.RIGHT_CTRL, weight = 1.1f),
        KeyCap("◀", key = KeyboardKey.ARROW_LEFT, weight = 0.9f),
        KeyCap("", key = KeyboardKey.ARROW_UP, weight = 0.9f, isStackedArrows = true),
        KeyCap("▶", key = KeyboardKey.ARROW_RIGHT, weight = 0.9f),
    ),
)

private fun azertyRows(): List<List<KeyCap>> = listOf(
    listOf(
        KeyCap("Esc", key = KeyboardKey.ESC, weight = 1.05f, accent = true),
        KeyCap("F1", key = KeyboardKey.F1), KeyCap("F2", key = KeyboardKey.F2),
        KeyCap("F3", key = KeyboardKey.F3), KeyCap("F4", key = KeyboardKey.F4),
        KeyCap("F5", key = KeyboardKey.F5), KeyCap("F6", key = KeyboardKey.F6),
        KeyCap("F7", key = KeyboardKey.F7), KeyCap("F8", key = KeyboardKey.F8),
        KeyCap("F9", key = KeyboardKey.F9), KeyCap("F10", key = KeyboardKey.F10),
        KeyCap("F11", key = KeyboardKey.F11), KeyCap("F12", key = KeyboardKey.F12),
        KeyCap("Suppr", key = KeyboardKey.DELETE, weight = 1.15f),
        KeyCap("PrtSc", key = KeyboardKey.PRINT_SCREEN, weight = 1.0f),
    ),
    listOf(
        KeyCap("²", key = KeyboardKey.GRAVE),
        KeyCap("&", "1", key = KeyboardKey.DIGIT_1),
        KeyCap("é", "2", "~", KeyboardKey.DIGIT_2),
        KeyCap("\"", "3", "#", KeyboardKey.DIGIT_3),
        KeyCap("'", "4", "{", KeyboardKey.DIGIT_4),
        KeyCap("(", "5", "[", KeyboardKey.DIGIT_5),
        KeyCap("-", "6", "|", KeyboardKey.DIGIT_6),
        KeyCap("è", "7", "`", KeyboardKey.DIGIT_7),
        KeyCap("_", "8", "\\", KeyboardKey.DIGIT_8),
        KeyCap("ç", "9", "^", KeyboardKey.DIGIT_9),
        KeyCap("à", "0", "@", KeyboardKey.DIGIT_0),
        KeyCap(")", "°", "]", KeyboardKey.MINUS),
        KeyCap("=", "+", "}", KeyboardKey.EQUAL),
        KeyCap("⊗ Retour", key = KeyboardKey.BACKSPACE, weight = 2.0f),
    ),
    listOf(
        KeyCap("Tab ⇥", key = KeyboardKey.TAB, weight = 1.45f),
        KeyCap("a", "A", key = KeyboardKey.Q), KeyCap("z", "Z", key = KeyboardKey.W),
        KeyCap("e", "E", "€", KeyboardKey.E),
        KeyCap("r", "R", key = KeyboardKey.R), KeyCap("t", "T", key = KeyboardKey.T), KeyCap("y", "Y", key = KeyboardKey.Y),
        KeyCap("u", "U", key = KeyboardKey.U), KeyCap("i", "I", key = KeyboardKey.I), KeyCap("o", "O", key = KeyboardKey.O),
        KeyCap("p", "P", key = KeyboardKey.P),
        KeyCap("^", "¨", key = KeyboardKey.LEFT_BRACKET),
        KeyCap("$", "£", "¤", KeyboardKey.RIGHT_BRACKET),
        KeyCap("↵ Entrée", key = KeyboardKey.ENTER, weight = 1.55f, accent = true),
    ),
    listOf(
        KeyCap("Verr Maj", key = KeyboardKey.CAPS_LOCK, weight = 1.75f),
        KeyCap("q", "Q", key = KeyboardKey.A), KeyCap("s", "S", key = KeyboardKey.S), KeyCap("d", "D", key = KeyboardKey.D),
        KeyCap("f", "F", key = KeyboardKey.F), KeyCap("g", "G", key = KeyboardKey.G), KeyCap("h", "H", key = KeyboardKey.H),
        KeyCap("j", "J", key = KeyboardKey.J), KeyCap("k", "K", key = KeyboardKey.K), KeyCap("l", "L", key = KeyboardKey.L),
        KeyCap("m", "M", key = KeyboardKey.SEMICOLON),
        KeyCap("ù", "%", key = KeyboardKey.APOSTROPHE),
        KeyCap("*", "µ", key = KeyboardKey.BACKSLASH, weight = 1.25f),
        KeyCap("↵", key = KeyboardKey.ENTER, weight = 1.0f, accent = true),
    ),
    listOf(
        KeyCap("⇧ Shift", key = KeyboardKey.LEFT_SHIFT, weight = 1.55f, accent = true),
        KeyCap("<", ">", key = KeyboardKey.NON_US_BACKSLASH),
        KeyCap("w", "W", key = KeyboardKey.Z), KeyCap("x", "X", key = KeyboardKey.X), KeyCap("c", "C", key = KeyboardKey.C),
        KeyCap("v", "V", key = KeyboardKey.V), KeyCap("b", "B", key = KeyboardKey.B), KeyCap("n", "N", key = KeyboardKey.N),
        KeyCap(",", "?", key = KeyboardKey.M), KeyCap(";", ".", key = KeyboardKey.COMMA),
        KeyCap(":", "/", key = KeyboardKey.PERIOD), KeyCap("!", "§", key = KeyboardKey.SLASH),
        KeyCap("⇧ Shift", key = KeyboardKey.RIGHT_SHIFT, weight = 2.45f, accent = true),
    ),
    listOf(
        KeyCap("Ctrl", key = KeyboardKey.LEFT_CTRL, weight = 1.25f),
        KeyCap("⊞ Win", key = KeyboardKey.LEFT_GUI, weight = 1.2f),
        KeyCap("Alt", key = KeyboardKey.LEFT_ALT, weight = 1.2f),
        KeyCap("ESPACE", key = KeyboardKey.SPACE, weight = 5.4f, isSpace = true),
        KeyCap("Alt Gr", key = KeyboardKey.RIGHT_ALT, weight = 1.15f),
        KeyCap("FN", key = KeyboardKey.FN, weight = 1.0f, accent = true),
        KeyCap("Ctrl", key = KeyboardKey.RIGHT_CTRL, weight = 1.1f),
        KeyCap("◀", key = KeyboardKey.ARROW_LEFT, weight = 0.9f),
        KeyCap("", key = KeyboardKey.ARROW_UP, weight = 0.9f, isStackedArrows = true),
        KeyCap("▶", key = KeyboardKey.ARROW_RIGHT, weight = 0.9f),
    ),
)
