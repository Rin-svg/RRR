package com.rrr.app.ui.control

import android.content.Context
import android.os.BatteryManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.Transport
import com.rrr.app.emulation.InputState
import com.rrr.app.emulation.MouseButton
import com.rrr.app.emulation.MouseEmulator
import com.rrr.app.emulation.MouseEvent
import com.rrr.app.ui.ControlSender
import com.rrr.app.ui.control.gamepad.rememberRrrHaptics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val MsCyan = Color(0xFF3FD2FF)
private val MsGreen = Color(0xFF34D885)
private val MsRed = Color(0xFFE05252)
private val MsTextMain = Color(0xFFEFF4FA)
private val MsTextDim = Color(0xFF8C9EB5)

/**
 * Full-screen dark-neon Precision Mouse screen matching Image 3:
 * - Wide top status pill with SOURIS / CLAVIER / MANETTE segmented switcher
 * - Left vertical PRÉC. & SUIV. side buttons
 * - Large central dotted Multitouch Trackpad with crosshair + right SCROLL rail
 * - Huge CLIC GAUCHE / tactile ridged MOLETTE wheel / CLIC DROIT row
 * - Chamfered bottom telemetry bar
 */
@Composable
fun MouseControl(
    transport: Transport,
    sender: ControlSender,
    mouseEmulator: MouseEmulator? = null,
    modifier: Modifier = Modifier,
    targetName: String = "PC Windows",
    mode: Mode = Mode.WIFI,
    latencyMs: Double? = null,
    connected: Boolean = true,
    reconnecting: Boolean = false,
    onSelectTab: (ControlTab) -> Unit = {},
    onDisconnect: () -> Unit = {},
    onToggleOrientation: (currentlyPortrait: Boolean) -> Unit = {},
) {
    val mouse = mouseEmulator ?: remember { MouseEmulator() }
    val context = LocalContext.current
    val haptics = rememberRrrHaptics()
    val layoutDir = LocalLayoutDirection.current

    var buttons by remember { mutableStateOf<Set<MouseButton>>(emptySet()) }
    var wheelScrolling by remember { mutableStateOf(false) }
    var battery by remember { mutableIntStateOf(-1) }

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

    fun send(event: MouseEvent) {
        val state = mouse.apply(event) as InputState.Mouse
        buttons = state.buttons
        sender.submit(state)
    }

    val cutout = WindowInsets.displayCutout.asPaddingValues()
    val padL = cutout.calculateLeftPadding(layoutDir).coerceAtLeast(14.dp)
    val padR = cutout.calculateRightPadding(layoutDir).coerceAtLeast(14.dp)
    val padTop = cutout.calculateTopPadding().coerceAtLeast(8.dp)
    val padBottom = cutout.calculateBottomPadding()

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

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0E131B), Color(0xFF0A0E14), Color(0xFF07090D))))
            .padding(start = padL, end = padR, top = padTop, bottom = padBottom),
    ) {
        val isPortrait = maxHeight > maxWidth
        val compact = maxHeight < 375.dp
        val btnRowH = when {
            isPortrait -> 108.dp
            compact -> 76.dp
            else -> 94.dp
        }

        val toggleOrientationButton: @Composable () -> Unit = {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF132635))
                    .border(1.dp, MsCyan.copy(alpha = 0.7f), RoundedCornerShape(50))
                    .clickable {
                        haptics.buttonPress()
                        onToggleOrientation(isPortrait)
                    }
                    .padding(horizontal = 8.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = if (isPortrait) "Paysage" else "Portrait",
                    color = MsCyan,
                    fontSize = if (compact) 7.5.sp else 8.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }

        if (isPortrait) {
            // ── Mise en page Portrait : grand pavé tactile au pouce + boutons en bas ──
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Top compact header (2 rows)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xFF1A202C), Color(0xFF11161F))))
                        .border(1.1.dp, Color(0xFF39485C), RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(cleanName, color = MsTextMain, fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                val dotCol = when {
                                    sender.isDemoMode -> Color(0xFFF5B84B)
                                    txPulse -> Color.White
                                    connected -> MsGreen
                                    else -> Color(0xFFF5B84B)
                                }
                                Box(Modifier.size(if (txPulse) 8.dp else 6.dp).clip(CircleShape).background(dotCol))
                                Text(
                                    "$modeLabel · $latencyText",
                                    color = if (sender.isDemoMode) Color(0xFFF5B84B) else MsGreen,
                                    fontSize = 8.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                )
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            toggleOrientationButton()
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Color(0xFF2B1418))
                                    .border(1.dp, MsRed.copy(alpha = 0.7f), RoundedCornerShape(50))
                                    .clickable { onDisconnect() }
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Box(Modifier.size(5.dp).clip(CircleShape).background(MsRed))
                                Text("OFF", color = MsRed, fontSize = 8.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFF0E131B))
                                .border(1.dp, Color(0xFF2D3A4D), RoundedCornerShape(50))
                                .padding(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            listOf(ControlTab.MOUSE, ControlTab.KEYBOARD, ControlTab.GAMEPAD).forEach { tab ->
                                val selected = tab == ControlTab.MOUSE
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(if (selected) Color(0xFF1A5272) else Color.Transparent)
                                        .border(if (selected) 1.dp else 0.dp, if (selected) MsCyan else Color.Transparent, RoundedCornerShape(50))
                                        .clickable {
                                            if (!selected) {
                                                haptics.buttonPress()
                                                onSelectTab(tab)
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        tab.label,
                                        color = if (selected) Color.White else MsTextDim,
                                        fontSize = 8.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                        Text("DPI 1200 · $batteryText", color = MsTextDim, fontSize = 8.sp)
                    }
                }

                // Compact side buttons bar (PRÉC. / SUIV.) so trackpad keeps full width
                Row(
                    modifier = Modifier.fillMaxWidth().height(40.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    SideMouseButton(
                        arrow = "←",
                        label = "PRÉC.",
                        pressed = MouseButton.BACK in buttons,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onPress = { send(MouseEvent.ButtonDown(MouseButton.BACK)) },
                        onRelease = { send(MouseEvent.ButtonUp(MouseButton.BACK)) },
                    )
                    SideMouseButton(
                        arrow = "→",
                        label = "SUIV.",
                        pressed = MouseButton.FORWARD in buttons,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onPress = { send(MouseEvent.ButtonDown(MouseButton.FORWARD)) },
                        onRelease = { send(MouseEvent.ButtonUp(MouseButton.FORWARD)) },
                    )
                }

                // Grand pavé tactile au pouce (sens relatif dx, dy et scroll 2 doigts inchangés)
                TouchpadSurface(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    showDots = true,
                    showCrosshair = true,
                    showScrollRail = true,
                    scrollRailWidth = 34.dp,
                    scrollModeHeld = wheelScrolling,
                    cornerRadius = 20.dp,
                    glowBorder = true,
                    onMove = { dx, dy -> send(MouseEvent.Move(dx, dy)) },
                    onLeftClick = {
                        send(MouseEvent.ButtonDown(MouseButton.LEFT))
                        send(MouseEvent.ButtonUp(MouseButton.LEFT))
                    },
                    onRightClick = {
                        send(MouseEvent.ButtonDown(MouseButton.RIGHT))
                        send(MouseEvent.ButtonUp(MouseButton.RIGHT))
                    },
                    onScroll = { steps -> send(MouseEvent.Scroll(steps)) },
                    onScrollHV = { v, h -> send(MouseEvent.Scroll(v, h)) },
                ) {
                    Text(
                        text = if (wheelScrolling) "MODE SCROLL ACTIF — glissez sur le pavé"
                        else "PAVÉ TACTILE · MULTITOUCH & GESTES",
                        color = if (wheelScrolling) MsCyan else MsTextDim.copy(alpha = 0.65f),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.6.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 10.dp),
                    )
                }

                // Rangée Clic gauche / Molette / Clic droit en bas
                Row(
                    modifier = Modifier.fillMaxWidth().height(btnRowH),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BigMouseButton(
                        label = "CLIC GAUCHE",
                        pressed = MouseButton.LEFT in buttons,
                        cyanGlow = true,
                        isLeft = true,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onPress = { send(MouseEvent.ButtonDown(MouseButton.LEFT)) },
                        onRelease = { send(MouseEvent.ButtonUp(MouseButton.LEFT)) },
                    )
                    ScrollWheelWidget(
                        active = wheelScrolling || MouseButton.MIDDLE in buttons,
                        modifier = Modifier.width(68.dp).fillMaxHeight(),
                        onScrollSteps = { steps -> send(MouseEvent.Scroll(steps)) },
                        onMiddleClick = {
                            send(MouseEvent.ButtonDown(MouseButton.MIDDLE))
                            send(MouseEvent.ButtonUp(MouseButton.MIDDLE))
                        },
                        onActiveChange = { wheelScrolling = it },
                    )
                    BigMouseButton(
                        label = "CLIC DROIT",
                        pressed = MouseButton.RIGHT in buttons,
                        cyanGlow = false,
                        isLeft = false,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                        onPress = { send(MouseEvent.ButtonDown(MouseButton.RIGHT)) },
                        onRelease = { send(MouseEvent.ButtonUp(MouseButton.RIGHT)) },
                    )
                }

                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                            .background(Color(0xFF141A24))
                            .border(1.dp, Color(0xFF2D394A), RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "1000 Hz · Latence: $latencyText · Portrait",
                            color = MsTextDim,
                            fontSize = 8.5.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                        )
                    }
                }
            }
        } else {

        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp)) {
            // ── Wide Top Status & Tab Switcher Pill ──────────────────────────
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth(0.84f)
                        .clip(RoundedCornerShape(18.dp))
                        .background(Brush.verticalGradient(listOf(Color(0xFF1A202C), Color(0xFF11161F))))
                        .border(1.1.dp, Color(0xFF39485C), RoundedCornerShape(18.dp))
                        .padding(horizontal = 16.dp, vertical = if (compact) 5.dp else 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    // Left: PC name + CONNECTED
                    Column {
                        Text(cleanName, color = MsTextMain, fontSize = if (compact) 12.sp else 13.5.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            val dotCol = when {
                                sender.isDemoMode -> Color(0xFFF5B84B)
                                txPulse -> Color.White
                                connected -> MsGreen
                                else -> Color(0xFFF5B84B)
                            }
                            Box(Modifier.size(if (txPulse) 8.dp else 6.dp).clip(CircleShape).background(dotCol))
                            Text(
                                when {
                                    sender.isDemoMode -> "APERÇU · PC NON CONNECTÉ"
                                    reconnecting -> "Reconnexion…"
                                    connected -> "CONNECTED"
                                    else -> "CONNECTING"
                                },
                                color = if (sender.isDemoMode || reconnecting) Color(0xFFF5B84B) else MsGreen,
                                fontSize = if (compact) 8.sp else 9.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    // Center: Mode telemetry
                    Text(
                        "$modeLabel · $linkLabel · $latencyText",
                        color = MsTextDim,
                        fontSize = if (compact) 9.sp else 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )

                    // Right: SOURIS | CLAVIER | MANETTE + DPI/Battery/Deconnexion
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFF0E131B))
                                .border(1.dp, Color(0xFF2D3A4D), RoundedCornerShape(50))
                                .padding(2.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            listOf(ControlTab.MOUSE, ControlTab.KEYBOARD, ControlTab.GAMEPAD).forEach { tab ->
                                val selected = tab == ControlTab.MOUSE
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .background(if (selected) Color(0xFF1A5272) else Color.Transparent)
                                        .border(if (selected) 1.dp else 0.dp, if (selected) MsCyan else Color.Transparent, RoundedCornerShape(50))
                                        .clickable {
                                            if (!selected) {
                                                haptics.buttonPress()
                                                onSelectTab(tab)
                                            }
                                        }
                                        .padding(horizontal = 9.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        tab.label,
                                        color = if (selected) Color.White else MsTextDim,
                                        fontSize = if (compact) 8.sp else 9.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            toggleOrientationButton()
                            Text("DPI 1200", color = MsTextDim, fontSize = 7.5.sp)
                            Text("Battery $batteryText", color = MsTextDim, fontSize = 7.5.sp)
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable { onDisconnect() }
                                    .padding(horizontal = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                Box(Modifier.size(5.dp).clip(CircleShape).background(MsRed))
                                Text("DECONNEXION", color = MsRed, fontSize = 7.5.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }

            // ── Middle Row: Side PRÉC./SUIV. Buttons + Dotted Trackpad ───────
            Row(
                modifier = Modifier.fillMaxWidth().weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Left vertical side buttons (Browser Back / Forward)
                Column(
                    modifier = Modifier.width(if (compact) 46.dp else 54.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    SideMouseButton(
                        arrow = "←",
                        label = "PRÉC.",
                        pressed = MouseButton.BACK in buttons,
                        modifier = Modifier.fillMaxWidth().height(if (compact) 62.dp else 72.dp),
                        onPress = { send(MouseEvent.ButtonDown(MouseButton.BACK)) },
                        onRelease = { send(MouseEvent.ButtonUp(MouseButton.BACK)) },
                    )
                    SideMouseButton(
                        arrow = "→",
                        label = "SUIV.",
                        pressed = MouseButton.FORWARD in buttons,
                        modifier = Modifier.fillMaxWidth().height(if (compact) 62.dp else 72.dp),
                        onPress = { send(MouseEvent.ButtonDown(MouseButton.FORWARD)) },
                        onRelease = { send(MouseEvent.ButtonUp(MouseButton.FORWARD)) },
                    )
                }

                // Huge central dotted multitouch trackpad with crosshair & right SCROLL rail
                TouchpadSurface(
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    showDots = true,
                    showCrosshair = true,
                    showScrollRail = true,
                    scrollRailWidth = if (compact) 30.dp else 36.dp,
                    scrollModeHeld = wheelScrolling,
                    cornerRadius = 18.dp,
                    glowBorder = true,
                    onMove = { dx, dy -> send(MouseEvent.Move(dx, dy)) },
                    onLeftClick = {
                        send(MouseEvent.ButtonDown(MouseButton.LEFT))
                        send(MouseEvent.ButtonUp(MouseButton.LEFT))
                    },
                    onRightClick = {
                        send(MouseEvent.ButtonDown(MouseButton.RIGHT))
                        send(MouseEvent.ButtonUp(MouseButton.RIGHT))
                    },
                    onScroll = { steps -> send(MouseEvent.Scroll(steps)) },
                    onScrollHV = { v, h -> send(MouseEvent.Scroll(v, h)) },
                ) {
                    Text(
                        text = if (wheelScrolling) "MODE SCROLL ACTIF — glissez sur le pavé"
                        else "PAVÉ TACTILE · MULTITOUCH & GESTES",
                        color = if (wheelScrolling) MsCyan else MsTextDim.copy(alpha = 0.65f),
                        fontSize = if (compact) 8.5.sp else 9.5.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = 0.7.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
                    )
                }

                // Subtle vertical SCROLL caption on right margin matching Image 3
                Box(
                    modifier = Modifier.width(if (compact) 14.dp else 18.dp).fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "S\nC\nR\nO\nL\nL",
                        color = MsTextDim.copy(alpha = 0.6f),
                        fontSize = 6.5.sp,
                        lineHeight = 8.sp,
                        textAlign = TextAlign.Center,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            // ── Bottom Action Row: CLIC GAUCHE / MOLETTE / CLIC DROIT ────────
            Row(
                modifier = Modifier.fillMaxWidth().height(btnRowH),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BigMouseButton(
                    label = "CLIC GAUCHE",
                    pressed = MouseButton.LEFT in buttons,
                    cyanGlow = true,
                    isLeft = true,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onPress = { send(MouseEvent.ButtonDown(MouseButton.LEFT)) },
                    onRelease = { send(MouseEvent.ButtonUp(MouseButton.LEFT)) },
                )

                // Tactile ridged scroll wheel MOLETTE (drag vertically to scroll, tap for middle click)
                ScrollWheelWidget(
                    active = wheelScrolling || MouseButton.MIDDLE in buttons,
                    modifier = Modifier.width(if (compact) 60.dp else 72.dp).fillMaxHeight(),
                    onScrollSteps = { steps -> send(MouseEvent.Scroll(steps)) },
                    onMiddleClick = {
                        send(MouseEvent.ButtonDown(MouseButton.MIDDLE))
                        send(MouseEvent.ButtonUp(MouseButton.MIDDLE))
                    },
                    onActiveChange = { wheelScrolling = it },
                )

                BigMouseButton(
                    label = "CLIC DROIT",
                    pressed = MouseButton.RIGHT in buttons,
                    cyanGlow = false,
                    isLeft = false,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    onPress = { send(MouseEvent.ButtonDown(MouseButton.RIGHT)) },
                    onRelease = { send(MouseEvent.ButtonUp(MouseButton.RIGHT)) },
                )
            }

            // ── Chamfered Bottom Telemetry Bar ───────────────────────────────
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                        .background(Color(0xFF141A24))
                        .border(1.dp, Color(0xFF2D394A), RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
                        .padding(horizontal = 24.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = "Taux de rapport: 1000 Hz  ·  Latence: $latencyText  ·  Mode Souris Précision",
                        color = MsTextDim,
                        fontSize = if (compact) 8.sp else 9.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                    )
                }
            }
        }
        }
    }
}

@Composable
private fun SideMouseButton(
    arrow: String,
    label: String,
    pressed: Boolean,
    modifier: Modifier = Modifier,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberRrrHaptics()
    val scale = remember { Animatable(1f) }
    val shape = RoundedCornerShape(16.dp)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    if (pressed) listOf(Color(0xFF1F5472), Color(0xFF123042))
                    else listOf(Color(0xFF202836), Color(0xFF131822)),
                ),
            )
            .border(1.2.dp, if (pressed) MsCyan else Color(0xFF3E5068), shape)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    haptics.buttonPress()
                    onPress()
                    scope.launch { scale.snapTo(0.87f) }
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
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(arrow, color = if (pressed) Color.White else MsCyan, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Text(label, color = if (pressed) Color.White else MsTextDim, fontSize = 7.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun BigMouseButton(
    label: String,
    pressed: Boolean,
    cyanGlow: Boolean,
    isLeft: Boolean,
    modifier: Modifier = Modifier,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberRrrHaptics()
    val density = LocalDensity.current.density
    val scale = remember { Animatable(1f) }
    val rotX = remember { Animatable(0f) }
    val rotY = remember { Animatable(0f) }
    val shape = RoundedCornerShape(22.dp)

    Box(
        modifier = modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
                rotationX = rotX.value
                rotationY = rotY.value
                cameraDistance = 12f * density
            }
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    if (pressed) listOf(Color(0xFF215270), Color(0xFF132D40))
                    else listOf(Color(0xFF242D3C), Color(0xFF161C27), Color(0xFF10151E)),
                ),
            )
            .border(
                width = if (pressed || cyanGlow) 1.6.dp else 1.2.dp,
                color = when {
                    pressed -> MsCyan
                    cyanGlow -> MsCyan.copy(alpha = 0.72f)
                    else -> Color(0xFF425269)
                },
                shape = shape,
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    val nx = ((down.position.x / size.width.coerceAtLeast(1)) - 0.5f) * 2f
                    val ny = ((down.position.y / size.height.coerceAtLeast(1)) - 0.5f) * 2f
                    haptics.buttonPress()
                    onPress()
                    scope.launch { scale.snapTo(0.87f) }
                    scope.launch { rotX.snapTo(-ny * 8f) }
                    scope.launch { rotY.snapTo(nx * 8f) }
                    do {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                    onRelease()
                    haptics.buttonRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 900f)) }
                    scope.launch { rotX.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 900f)) }
                    scope.launch { rotY.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 900f)) }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
            MiniMouseIcon(active = pressed || cyanGlow, leftFill = isLeft, rightFill = !isLeft)
            Text(
                text = label,
                color = if (pressed) Color.White else MsTextMain,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.8.sp,
            )
        }
    }
}

@Composable
private fun ScrollWheelWidget(
    active: Boolean,
    modifier: Modifier = Modifier,
    onScrollSteps: (Int) -> Unit,
    onMiddleClick: () -> Unit,
    onActiveChange: (Boolean) -> Unit,
) {
    val haptics = rememberRrrHaptics()
    var ridgeOffset by remember { mutableFloatStateOf(0f) }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .weight(1f)
                .pointerInput(Unit) {
                    val stepPx = 14.dp.toPx()
                    awaitPointerEventScope {
                        while (true) {
                            val firstEv = awaitPointerEvent()
                            val down = firstEv.changes.firstOrNull { it.pressed } ?: continue
                            val downTime = System.currentTimeMillis()
                            var lastY = down.position.y
                            var travel = 0f
                            var accum = 0f
                            haptics.buttonPress()
                            onActiveChange(true)
                            down.consume()

                            while (true) {
                                val ev = awaitPointerEvent()
                                val p = ev.changes.firstOrNull { it.id == down.id } ?: break
                                if (!p.pressed) break
                                val dy = p.position.y - lastY
                                lastY = p.position.y
                                travel += kotlin.math.abs(dy)
                                ridgeOffset = (ridgeOffset + dy * 0.6f) % 10f
                                accum += dy
                                var steps = 0
                                while (accum >= stepPx) { steps -= 1; accum -= stepPx }
                                while (accum <= -stepPx) { steps += 1; accum += stepPx }
                                if (steps != 0) {
                                    onScrollSteps(steps)
                                    haptics.scrollDetent()
                                }
                                p.consume()
                            }
                            onActiveChange(false)
                            if (travel < 10.dp.toPx() && (System.currentTimeMillis() - downTime) < 250L) {
                                onMiddleClick()
                            }
                            haptics.buttonRelease()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val w = 24.dp.toPx()
                val h = (size.height - 8.dp.toPx()).coerceAtLeast(36.dp.toPx())
                val left = (size.width - w) * 0.5f - 6.dp.toPx()
                val top = (size.height - h) * 0.5f

                // Wheel housing shadow
                drawRoundRect(
                    color = Color(0xFF0A0D13),
                    topLeft = Offset(left - 3.dp.toPx(), top - 3.dp.toPx()),
                    size = Size(w + 6.dp.toPx(), h + 6.dp.toPx()),
                    cornerRadius = CornerRadius(12.dp.toPx()),
                )
                // Metallic wheel body
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(Color(0xFF0F141D), Color(0xFF283446), Color(0xFF0F141D))),
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(10.dp.toPx()),
                )
                drawRoundRect(
                    color = if (active) MsCyan else Color(0xFF475870),
                    topLeft = Offset(left, top),
                    size = Size(w, h),
                    cornerRadius = CornerRadius(10.dp.toPx()),
                    style = Stroke(1.3.dp.toPx()),
                )

                // Horizontal ridges scrolling visually with finger drag
                val spacing = 5.5.dp.toPx()
                var ry = top + 6.dp.toPx() + (ridgeOffset % spacing)
                val centerY = top + h * 0.5f
                while (ry < top + h - 5.dp.toPx()) {
                    val isCenter = kotlin.math.abs(ry - centerY) < 3.dp.toPx()
                    drawLine(
                        color = if (isCenter) MsCyan else Color(0xFF6B7F9B).copy(alpha = 0.55f),
                        start = Offset(left + 4.dp.toPx(), ry),
                        end = Offset(left + w - 4.dp.toPx(), ry),
                        strokeWidth = if (isCenter) 2.2.dp.toPx() else 1.2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                    ry += spacing
                }

                // Side up/down chevrons
                val ax = left + w + 10.dp.toPx()
                val chev = 3.5.dp.toPx()
                val cCol = if (active) MsCyan else MsTextDim
                drawPath(
                    Path().apply {
                        moveTo(ax - chev, centerY - 7.dp.toPx())
                        lineTo(ax, centerY - 11.dp.toPx())
                        lineTo(ax + chev, centerY - 7.dp.toPx())
                    },
                    cCol,
                    style = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
                drawPath(
                    Path().apply {
                        moveTo(ax - chev, centerY + 7.dp.toPx())
                        lineTo(ax, centerY + 11.dp.toPx())
                        lineTo(ax + chev, centerY + 7.dp.toPx())
                    },
                    cCol,
                    style = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
        Text(
            "MOLETTE",
            color = if (active) MsCyan else MsTextDim,
            fontSize = 7.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
        )
    }
}
