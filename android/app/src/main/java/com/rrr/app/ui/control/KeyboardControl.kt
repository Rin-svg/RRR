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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.Transport
import com.rrr.app.emulation.InputState
import com.rrr.app.emulation.KeyboardInputMode
import com.rrr.app.emulation.KeyboardKey
import com.rrr.app.emulation.KeyboardStateMachine
import com.rrr.app.emulation.MouseButton
import com.rrr.app.emulation.MouseEmulator
import com.rrr.app.emulation.MouseEvent
import com.rrr.app.emulation.shouldSendAsHid
import com.rrr.app.ui.ControlSender
import com.rrr.app.ui.control.gamepad.rememberRrrHaptics
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Disposition du clavier affiché. */
enum class KeyboardLayout(val label: String) { QWERTY("QWERTY"), AZERTY("AZERTY") }

private const val KEYBOARD_PREFS_NAME = "rrr_keyboard_prefs"
private const val KEY_LAYOUT_PREF = "layout"
private const val KEY_INPUT_MODE_PREF = "input_mode"

/** Répartition verticale entre le clavier et la zone trackpad + clics (défaut : 58 % / 42 %). */
enum class KeyboardBalance(
    val label: String,
    val keyboardWeight: Float,
    val padWeight: Float,
) {
    KEYBOARD("Clavier +", 0.66f, 0.34f),
    BALANCED("58 / 42", 0.58f, 0.42f),
    MOUSE("Souris +", 0.48f, 0.52f),
}

// Palette contrastée sur fond sombre.
private val KbCyan = Color(0xFF4DE2FF)
private val KbCyanGlow = Color(0xFF2C8FB0)
private val KbGreen = Color(0xFF5CE69A)
private val KbAmber = Color(0xFFFFD23F)
private val KbRed = Color(0xFFFF7084)
private val KbTextMain = Color(0xFFFFFFFF)
private val KbTextDim = Color(0xFFC8D8E8)
private val KbTextSecondary = Color(0xFF9EB4CC)
private val KbKeyTop = Color(0xFF16212E)
// Bordure cyan uniforme sur toutes les touches, comme sur la capture.
private val KbKeyBorder = Color(0xFF3EC9E8)
// Touches d'accent : même fond que les autres touches (visuel homogène de la capture).
private val KbAccentTop = Color(0xFF16212E)
private val KbPressedTop = Color(0xFF1A7095)

internal data class KeyCap(
    /** Légende / caractère principal (plan normal). */
    val label: String,
    /** Légende / caractère Shift (affiché en haut à droite). */
    val subLabel: String? = null,
    /** Légende / caractère Alt Gr (affiché en bas à droite). */
    val altGrLabel: String? = null,
    val key: KeyboardKey,
    val weight: Float = 1f,
    val accent: Boolean = false,
    val isSpace: Boolean = false,
    val isWindowsLogo: Boolean = false,
    /** Vrai si la touche produit un caractère imprimable envoyé en Unicode (KEYEVENTF_UNICODE). */
    val printable: Boolean = false,
    /**
     * Bascule locale de vue («123 » ↔ « ABC ») : aucune touche HID n'est envoyée,
     * c'est l'UI qui change de vue. Réservé au clavier portrait.
     */
    val viewToggle: Boolean = false,
)

/**
 * Écran Clavier + Souris :
 * - 58 % clavier proportionnel (AZERTY / QWERTY authentiques, injection Unicode exacte),
 * - 42 % trackpad haute fréquence (~120 Hz) + croix directionnelle + boutons de souris,
 * - Couche Fn dédiée pour F1–F12, Inser, Début, Fin, Pg↑, Pg↓, Impr écran sans déformer la grille.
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
    reconnecting: Boolean = false,
    onSelectTab: (ControlTab) -> Unit = {},
    onDisconnect: () -> Unit = {},
    onToggleOrientation: (currentlyPortrait: Boolean) -> Unit = {},
) {
    val machine = remember { KeyboardStateMachine() }
    val scope = rememberCoroutineScope()
    var machineResult by remember { mutableStateOf(machine.releaseAll()) }
    var pulseJob by remember { mutableStateOf<Job?>(null) }
    val mouse = mouseEmulator ?: remember { MouseEmulator() }
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptics = rememberRrrHaptics()
    val layoutDir = LocalLayoutDirection.current

    val kbPrefs = remember(context) {
        context.getSharedPreferences(KEYBOARD_PREFS_NAME, Context.MODE_PRIVATE)
    }
    var pressedKeys by remember { mutableStateOf<Set<KeyboardKey>>(emptySet()) }
    var mouseButtons by remember { mutableStateOf<Set<MouseButton>>(emptySet()) }
    var layout by remember {
        mutableStateOf(
            runCatching {
                KeyboardLayout.valueOf(
                    kbPrefs.getString(KEY_LAYOUT_PREF, KeyboardLayout.AZERTY.name)
                        ?: KeyboardLayout.AZERTY.name,
                )
            }.getOrDefault(KeyboardLayout.AZERTY),
        )
    }
    var inputMode by remember {
        mutableStateOf(
            runCatching {
                KeyboardInputMode.valueOf(
                    kbPrefs.getString(KEY_INPUT_MODE_PREF, KeyboardInputMode.GAME.name)
                        ?: KeyboardInputMode.GAME.name,
                )
            }.getOrDefault(KeyboardInputMode.GAME),
        )
    }
    var balance by remember { mutableStateOf(KeyboardBalance.BALANCED) }
    var scrollHeld by remember { mutableStateOf(false) }
    var largeFonts by remember { mutableStateOf(false) }
    var highContrast by remember { mutableStateOf(false) }
    var showOptions by remember { mutableStateOf(false) }
    var battery by remember { mutableIntStateOf(-1) }
    var altGrLatched by remember { mutableStateOf(false) }
    var altGrHeld by remember { mutableStateOf(false) }
    var altGrDownAt by remember { mutableStateOf(0L) }
    /** Vue du clavier portrait : false = lettres (défaut), true = symboles «123 ». */
    var symbolsMode by remember { mutableStateOf(false) }

    fun setLayoutPersisted(next: KeyboardLayout) {
        layout = next
        kbPrefs.edit().putString(KEY_LAYOUT_PREF, next.name).apply()
    }

    fun setInputModePersisted(next: KeyboardInputMode) {
        if (next == inputMode) return
        // §4.6 : tout relâcher au changement de mode pour éviter toute touche bloquée.
        pulseJob?.cancel()
        altGrHeld = false
        altGrLatched = false
        val released = machine.releaseAll()
        machineResult = released
        pressedKeys = released.state.pressedKeys
        sender.submitSafetyRelease(released.state)
        inputMode = next
        kbPrefs.edit().putString(KEY_INPUT_MODE_PREF, next.name).apply()
    }

    LaunchedEffect(Unit) {
        while (true) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            if (bm != null) battery = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
            delay(3000)
        }
    }

    DisposableEffect(machine) {
        onDispose {
            pulseJob?.cancel()
            sender.submitSafetyRelease(machine.releaseAll().state)
        }
    }

    fun publish(result: KeyboardStateMachine.Result) {
        machineResult = result
        pressedKeys = result.state.pressedKeys
        sender.submit(result.state)
        if (result.emitCapsLockTap) {
            pulseJob?.cancel()
            pulseJob = scope.launch {
                delay(KeyboardStateMachine.CAPS_LOCK_PULSE_MS)
                publish(machine.finishCapsLockTap())
            }
        }
    }

    val capsLocked = machineResult.capsLocked
    val oneShotShift = machineResult.oneShotShift
    val fnActive = machineResult.fnActive
    val isShiftHeld = machine.isShiftHeld
    val shiftPlane = isShiftHeld || oneShotShift
    val isAltGrActive = altGrHeld || altGrLatched || KeyboardKey.RIGHT_ALT in pressedKeys
    val uppercaseLetters = capsLocked xor shiftPlane
    val hasShortcutModifier =
        KeyboardKey.LEFT_CTRL in pressedKeys ||
            KeyboardKey.RIGHT_CTRL in pressedKeys ||
            KeyboardKey.LEFT_ALT in pressedKeys ||
            KeyboardKey.LEFT_GUI in pressedKeys ||
            KeyboardKey.RIGHT_GUI in pressedKeys

    fun resolvePrintableChar(cap: KeyCap): String {
        if (isAltGrActive && cap.altGrLabel != null) return cap.altGrLabel
        val isSingleLetter = cap.label.length == 1 && cap.label[0].isLetter()
        if (isSingleLetter) {
            return if (uppercaseLetters) cap.label.uppercase() else cap.label.lowercase()
        }
        return if (shiftPlane && cap.subLabel != null) cap.subLabel else cap.label
    }

    fun keyDown(cap: KeyCap) {
        val key = cap.key
        if (key == KeyboardKey.FN) {
            publish(machine.press(key))
            return
        }
        // Mode jeu (§4.6) : toute touche passe en HID (Alt Gr = Alt droit compris), jamais en Unicode.
        if (inputMode == KeyboardInputMode.GAME) {
            publish(machine.press(key))
            return
        }
        // Mode texte : Alt Gr momentané ou verrou one-shot pour le plan 3 Unicode.
        if (key == KeyboardKey.RIGHT_ALT) {
            altGrDownAt = System.currentTimeMillis()
            altGrHeld = true
            return
        }
        // Caractère imprimable sans raccourci système (Ctrl / Alt gauche / Win) -> injection Unicode exacte.
        if (!shouldSendAsHid(inputMode, cap.printable, hasShortcutModifier)) {
            val ch = resolvePrintableChar(cap)
            val wasFn = machine.isFnActive
            if (oneShotShift && !isShiftHeld) {
                machineResult = machine.releaseAll().also {
                    pressedKeys = it.state.pressedKeys
                }
                if (wasFn) {
                    machineResult = machine.press(KeyboardKey.FN)
                }
            }
            sender.submitUnicode(ch)
            if (altGrLatched) altGrLatched = false
            return
        }
        // Raccourcis système (Ctrl+C, Ctrl+Z, Alt+Tab, Win+R) et touches non imprimables -> HID / VK.
        publish(machine.press(key))
    }

    fun keyUp(cap: KeyCap) {
        val key = cap.key
        if (inputMode == KeyboardInputMode.GAME) {
            publish(machine.release(key))
            return
        }
        if (key == KeyboardKey.RIGHT_ALT) {
            val heldMs = System.currentTimeMillis() - altGrDownAt
            altGrHeld = false
            if (heldMs in 0..KeyboardStateMachine.SHORT_TAP_MS) {
                altGrLatched = !altGrLatched
            }
            return
        }
        if (!shouldSendAsHid(inputMode, cap.printable, hasShortcutModifier)) {
            return
        }
        publish(machine.release(key))
    }

    fun rawKeyDown(key: KeyboardKey) = publish(machine.press(key))
    fun rawKeyUp(key: KeyboardKey) = publish(machine.release(key))

    fun mouseEvent(event: MouseEvent) {
        val state = mouse.apply(event) as InputState.Mouse
        mouseButtons = state.buttons
        sender.submit(state)
    }

    val cleanName = targetName.substringBefore(" (").trim().ifEmpty { targetName }.take(20)
    val modeLabel = when (mode) {
        Mode.WIFI -> "Wi-Fi"
        Mode.BLUETOOTH -> "Bluetooth"
        Mode.USB -> "USB"
    }
    val latencyText = latencyMs?.let { "${(it * 10).roundToInt() / 10.0} ms" } ?: "—"
    val batteryText = if (battery >= 0) "$battery%" else "—%"

    val mainRows = remember(layout) {
        if (layout == KeyboardLayout.AZERTY) azertyMainRows() else qwertyMainRows()
    }
    val fnRows = remember(layout) {
        if (layout == KeyboardLayout.AZERTY) azertyFnRows() else qwertyFnRows()
    }
    val visibleRows = if (fnActive) fnRows else mainRows
    // Portrait : deux vues seulement — lettres (défaut) et «123 » (symboles).
    val portraitRows = remember(layout, symbolsMode) {
        if (symbolsMode) portraitSymbolRows() else portraitLetterRows(layout)
    }

    val cutout = WindowInsets.displayCutout.asPaddingValues()
    val padL = cutout.calculateLeftPadding(layoutDir).coerceAtLeast(8.dp)
    val padR = cutout.calculateRightPadding(layoutDir).coerceAtLeast(8.dp)
    val padTop = cutout.calculateTopPadding().coerceAtLeast(4.dp)
    val padBottom = cutout.calculateBottomPadding().coerceAtLeast(4.dp)

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Color(0xFF0C121A), Color(0xFF080C12))))
            .padding(start = padL, end = padR, top = padTop, bottom = padBottom),
    ) {
        val isPortrait = maxHeight > maxWidth
        val compact = maxHeight < 340.dp
        // Gabarit Gboard : 4.dp entre touches, 6.dp entre rangées (portrait).
        val keyGap = if (isPortrait) PORTRAIT_KEY_GAP_DP.dp else 4.dp
        val rowGap = if (isPortrait) PORTRAIT_ROW_GAP_DP.dp else keyGap
        val baseFont = if (compact) 15.sp else 17.sp
        val keyFont = if (largeFonts) (baseFont.value + 2.5f).sp else baseFont
        // Portrait : lettres/chiffres/icônes à 18.sp (20.sp en police agrandie).
        val portraitFont = if (largeFonts) 20.sp else 18.sp
        val barH = if (compact) 30.dp else 34.dp
        val btnRowH = when {
            // Boutons de souris : 40 dp de haut (reste confortable au pouce).
            isPortrait -> 40.dp
            compact -> 29.dp
            else -> 33.dp
        }
        val crossWidth = if (compact) 104.dp else 122.dp
        val effectiveKbWeight = balance.keyboardWeight
        val effectivePadWeight = balance.padWeight

        val statusDotCol = when {
            sender.isDemoMode -> KbAmber
            connected -> KbGreen
            else -> KbAmber
        }
        val statusText = when {
            sender.isDemoMode -> "APERÇU"
            reconnecting -> "RECONNEXION…"
            connected -> "CONNECTÉ"
            else -> "CONNEXION…"
        }
        val statusTextColor = if (connected && !sender.isDemoMode && !reconnecting) KbGreen else KbAmber

        val inputModeToggle: @Composable () -> Unit = {
            AccessToggle(
                label = inputMode.label,
                description = if (inputMode == KeyboardInputMode.GAME) {
                    "Mode jeu actif (touches HID maintenables). Toucher pour passer en mode texte."
                } else {
                    "Mode texte actif (caractères Unicode). Toucher pour passer en mode jeu."
                },
                active = inputMode == KeyboardInputMode.GAME,
                modifier = Modifier.height(if (isPortrait) 23.dp else 26.dp),
                onClick = {
                    haptics.buttonPress()
                    setInputModePersisted(
                        if (inputMode == KeyboardInputMode.GAME) KeyboardInputMode.TEXT
                        else KeyboardInputMode.GAME,
                    )
                },
            )
        }

        val layoutSelector: @Composable () -> Unit = {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .background(Color(0xFF0A1018))
                    .border(1.dp, Color(0xFF4A6078), RoundedCornerShape(7.dp))
                    .padding(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                KeyboardLayout.entries.forEach { item ->
                    val selected = layout == item
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(if (selected) Color(0xFF1C5F7E) else Color.Transparent)
                            .clickable {
                                haptics.buttonPress()
                                setLayoutPersisted(item)
                            }
                            .padding(horizontal = if (isPortrait) 6.dp else 8.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = item.label,
                            color = if (selected) Color.White else KbTextDim,
                            fontSize = if (isPortrait) 9.sp else 10.sp,
                            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // ── Barre du haut responsive (2 lignes compactes en portrait) ──────
            val barShape = RoundedCornerShape(9.dp)
            if (isPortrait) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(barShape)
                        .background(if (highContrast) Color.Black else Color(0xFF121A24))
                        .border(1.dp, if (highContrast) Color.White else Color(0xFF3E5268), barShape)
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(Modifier.size(8.dp).clip(CircleShape).background(statusDotCol))
                        Text(
                            statusText,
                            color = statusTextColor,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                        TargetNameWithTxPulse(
                            sender = sender,
                            cleanName = cleanName,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            "✕",
                            color = KbRed,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.ExtraBold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onDisconnect)
                                .padding(horizontal = 5.dp, vertical = 1.dp)
                                .semantics { contentDescription = "Déconnexion" },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            "$modeLabel · $latencyText",
                            color = KbTextDim,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                        Spacer(Modifier.weight(1f))
                        inputModeToggle()
                        layoutSelector()
                        AccessToggle(
                            label = "Paysage",
                            description = "Basculer entre mode Portrait et Paysage",
                            active = true,
                            modifier = Modifier.height(23.dp),
                            onClick = { onToggleOrientation(isPortrait) },
                        )
                        AccessToggle(
                            label = "A+",
                            description = "Options d'accessibilité et répartition écran",
                            active = showOptions,
                            modifier = Modifier.height(23.dp),
                            onClick = { showOptions = !showOptions },
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(barH)
                        .clip(barShape)
                        .background(if (highContrast) Color.Black else Color(0xFF121A24))
                        .border(1.dp, if (highContrast) Color.White else Color(0xFF3E5268), barShape)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(statusDotCol))
                    Text(
                        statusText,
                        color = statusTextColor,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                    TargetNameWithTxPulse(
                        sender = sender,
                        cleanName = cleanName,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "$modeLabel · $latencyText",
                        color = KbTextDim,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                    inputModeToggle()
                    layoutSelector()
                    AccessToggle(
                        label = "Portrait",
                        description = "Basculer entre mode Portrait et Paysage",
                        active = false,
                        modifier = Modifier.height(26.dp),
                        onClick = { onToggleOrientation(isPortrait) },
                    )
                    AccessToggle(
                        label = "A+",
                        description = "Options d'accessibilité et répartition écran",
                        active = showOptions,
                        modifier = Modifier.height(26.dp),
                        onClick = { showOptions = !showOptions },
                    )
                    Text(
                        "✕",
                        color = KbRed,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onDisconnect)
                            .padding(horizontal = 5.dp, vertical = 2.dp)
                            .semantics { contentDescription = "Déconnexion" },
                    )
                }
            }

            // ── Tiroir d'options (masqué par défaut) ───────────────────────────
            if (showOptions) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (highContrast) Color.Black else Color(0xFF14202C))
                        .border(1.dp, if (highContrast) Color.White else KbCyan.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Répartition :", color = KbTextDim, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    KeyboardBalance.entries.forEach { item ->
                        AccessToggle(
                            label = item.label,
                            description = "Répartition clavier / pavé : ${item.label}",
                            active = balance == item,
                            modifier = Modifier.height(24.dp),
                            onClick = { balance = item },
                        )
                    }
                    AccessToggle(
                        label = "AA",
                        description = "Police agrandie",
                        active = largeFonts,
                        modifier = Modifier.height(24.dp),
                        onClick = { largeFonts = !largeFonts },
                    )
                    AccessToggle(
                        label = "Contraste",
                        description = "Contraste élevé",
                        active = highContrast,
                        modifier = Modifier.height(24.dp),
                        onClick = { highContrast = !highContrast },
                    )
                    Spacer(Modifier.weight(1f))
                    Text("Bat. $batteryText", color = KbTextDim, fontSize = 9.5.sp, maxLines = 1)
                    Text(
                        "Souris",
                        color = KbCyan,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.clickable { onSelectTab(ControlTab.MOUSE) }.padding(horizontal = 4.dp),
                    )
                    Text(
                        "Manette",
                        color = KbTextDim,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.clickable { onSelectTab(ControlTab.GAMEPAD) }.padding(horizontal = 4.dp),
                    )
                }
            }

            val renderKey: @Composable (KeyCap, Modifier, TextUnit) -> Unit =
                { cap, keyMod, keyFontOverride ->
                // Bascule locale 123 ↔ ABC : aucun envoi HID (voir cap.viewToggle).
                val isViewToggle = cap.viewToggle
                val isModifierKey = cap.key.isModifier || cap.key == KeyboardKey.FN
                val isLatched = !isViewToggle && (
                    (cap.key == KeyboardKey.FN && fnActive) ||
                        (cap.key == KeyboardKey.CAPS_LOCK && capsLocked) ||
                        ((cap.key == KeyboardKey.LEFT_SHIFT || cap.key == KeyboardKey.RIGHT_SHIFT) &&
                            (isShiftHeld || oneShotShift)) ||
                        (cap.key == KeyboardKey.RIGHT_ALT && isAltGrActive)
                )

                val primaryText = when {
                    cap.isSpace -> cap.label
                    cap.printable && cap.label.length == 1 && cap.label[0].isLetter() ->
                        if (uppercaseLetters) cap.label.uppercase() else cap.label.lowercase()
                    cap.printable && isAltGrActive && cap.altGrLabel != null -> cap.altGrLabel
                    cap.printable && shiftPlane && cap.subLabel != null -> cap.subLabel
                    else -> cap.label
                }
                val topRightText = if (cap.printable && !isLetterKey(cap)) {
                    if (shiftPlane && cap.subLabel != null) cap.label else cap.subLabel
                } else {
                    null
                }
                val bottomRightText = if (cap.printable) cap.altGrLabel else null

                val keyHighlightTint = if (isViewToggle) null else when {
                    cap.key == KeyboardKey.FN && fnActive -> KbCyan
                    cap.key == KeyboardKey.CAPS_LOCK && capsLocked -> KbAmber
                    (cap.key == KeyboardKey.LEFT_SHIFT || cap.key == KeyboardKey.RIGHT_SHIFT) &&
                        (isShiftHeld || oneShotShift) -> KbAmber
                    cap.key == KeyboardKey.RIGHT_ALT && isAltGrActive -> KbCyan
                    else -> null
                }

                MechanicalKey(
                    primary = primaryText,
                    // Portrait (gabarit Gboard) : un seul glyphe centré, jamais de légende
                    // secondaire ni de « … ».
                    shiftLegend = if (isPortrait) null else topRightText,
                    altGrLegend = if (isPortrait) null else bottomRightText,
                    isSpace = cap.isSpace,
                    isWindowsLogo = cap.isWindowsLogo,
                    pressed = !isViewToggle &&
                        (isLatched || (!isModifierKey && cap.key in pressedKeys)),
                    accent = cap.accent || isLatched,
                    planeTint = keyHighlightTint,
                    highContrast = highContrast,
                    fontSize = keyFontOverride,
                    dense = isPortrait,
                    modifier = keyMod,
                    description = when {
                        isViewToggle -> if (cap.label == "123") "Panneau symboles" else "Panneau lettres"
                        cap.isWindowsLogo -> "Touche Windows"
                        cap.isSpace -> if (layout == KeyboardLayout.AZERTY) "Espace" else "Space"
                        else -> primaryText
                    },
                    // La bascule de vue se fait au relâchement : la rangée change de contenu
                    // sans interrompre le geste en cours.
                    onPress = { if (!isViewToggle) keyDown(cap) },
                    onRelease = { if (isViewToggle) symbolsMode = !symbolsMode else keyUp(cap) },
                )
            }

            val keyboardBlock: @Composable (Modifier) -> Unit = { kbMod ->
                Column(
                    modifier = kbMod,
                    verticalArrangement = Arrangement.spacedBy(rowGap),
                ) {
                    if (isPortrait) {
                        // Portrait (gabarit Gboard) : bord à bord, sans défilement
                        // horizontal — 5 rangées de 46 dp empilées, touches réparties
                        // par poids, la pulpe du pouce ne rate jamais la voisine.
                        portraitRows.forEach { row ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(PORTRAIT_ROW_HEIGHT_DP.dp),
                                horizontalArrangement = Arrangement.spacedBy(keyGap),
                            ) {
                                row.forEach { cap ->
                                    renderKey(
                                        cap,
                                        Modifier.weight(cap.weight).fillMaxHeight(),
                                        portraitFont,
                                    )
                                }
                            }
                        }
                    } else {
                        visibleRows.forEach { row ->
                            Row(
                                modifier = Modifier.fillMaxWidth().weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(keyGap),
                            ) {
                                row.forEach { cap ->
                                    renderKey(
                                        cap,
                                        Modifier.weight(cap.weight).fillMaxHeight(),
                                        keyFont,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val touchpadBlock: @Composable (Modifier) -> Unit = { padMod ->
                Column(
                    modifier = padMod,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        TouchpadSurface(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            showDots = true,
                            showCrosshair = true,
                            showScrollRail = true,
                            scrollRailWidth = if (compact) 28.dp else 34.dp,
                            scrollModeHeld = scrollHeld,
                            cornerRadius = if (isPortrait) 16.dp else 10.dp,
                            glowBorder = true,
                            moveScalePxPerDp = 2.0f,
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
                                text = if (scrollHeld) "MODE DÉFILEMENT — glissez sur le pavé"
                                else if (layout == KeyboardLayout.AZERTY) "PAVÉ TACTILE · 1 doigt : curseur · 2 doigts : défilement"
                                else "TRACKPAD · 1 finger: move · 2 fingers: scroll",
                                color = if (scrollHeld) KbCyan else KbTextDim,
                                fontSize = if (compact) 9.sp else 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 6.dp),
                            )
                        }
                        if (!isPortrait) {
                            DirectionalCross(
                                modifier = Modifier.width(crossWidth).fillMaxHeight(),
                                fnActive = fnActive,
                                highContrast = highContrast,
                                pressedKeys = pressedKeys,
                                onPress = { rawKeyDown(it) },
                                onRelease = { rawKeyUp(it) },
                            )
                        }
                    }

                    // ── Boutons de souris ──────────────────────────────────────────
                    Row(
                        modifier = Modifier.fillMaxWidth().height(btnRowH),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        MouseBarButton(
                            label = if (layout == KeyboardLayout.AZERTY) "CLIC GAUCHE" else "LEFT CLICK",
                            pressed = MouseButton.LEFT in mouseButtons,
                            highlight = true,
                            highContrast = highContrast,
                            fontSize = if (isPortrait) 10.sp else 10.5.sp,
                            modifier = Modifier.weight(1.2f).fillMaxHeight(),
                            onPress = { mouseEvent(MouseEvent.ButtonDown(MouseButton.LEFT)) },
                            onRelease = { mouseEvent(MouseEvent.ButtonUp(MouseButton.LEFT)) },
                        )
                        MiddleScrollPillButton(
                            label = "SCROLL",
                            active = scrollHeld || MouseButton.MIDDLE in mouseButtons,
                            highContrast = highContrast,
                            fontSize = if (isPortrait) 9.5.sp else 10.5.sp,
                            modifier = Modifier.weight(0.85f).fillMaxHeight(),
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
                            highContrast = highContrast,
                            fontSize = if (isPortrait) 10.sp else 10.5.sp,
                            modifier = Modifier.weight(1.2f).fillMaxHeight(),
                            onPress = { mouseEvent(MouseEvent.ButtonDown(MouseButton.RIGHT)) },
                            onRelease = { mouseEvent(MouseEvent.ButtonUp(MouseButton.RIGHT)) },
                        )
                    }
                }
            }

            if (isPortrait) {
                // Gabarit Gboard : tout l'espace vertical restant va au pavé tactile
                // (weight(1f)) ; le clavier est en bas, bloc continu à hauteur intrinsèque.
                touchpadBlock(Modifier.fillMaxWidth().weight(1f))
                // Filet de séparation entre les boutons de souris et le clavier (capture).
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PORTRAIT_BOARD_PADDING_DP.dp)
                        .height(1.dp)
                        .background(Color(0xFF2A3B4E)),
                )
                keyboardBlock(
                    Modifier.fillMaxWidth().padding(horizontal = PORTRAIT_BOARD_PADDING_DP.dp),
                )
            } else {
                keyboardBlock(Modifier.fillMaxWidth().weight(effectiveKbWeight))
                touchpadBlock(Modifier.fillMaxWidth().weight(effectivePadWeight))
            }
        }
    }
}

private fun isLetterKey(cap: KeyCap): Boolean =
    cap.label.length == 1 && cap.label[0].isLetter()

/**
 * Feuille isolée pour l'indicateur réseau txPulse afin que les ~60 touches
 * ne se recomposent pas lorsque txCount change.
 */
@Composable
private fun TargetNameWithTxPulse(
    sender: ControlSender,
    cleanName: String,
    modifier: Modifier = Modifier,
) {
    val txCount by sender.txCount.collectAsState()
    var txPulse by remember { mutableStateOf(false) }
    LaunchedEffect(txCount) {
        if (txCount > 0L) {
            txPulse = true
            delay(110)
            txPulse = false
        }
    }
    Text(
        text = if (txPulse) "$cleanName •" else cleanName,
        color = KbTextMain,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun AccessToggle(
    label: String,
    description: String,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(7.dp))
            .background(if (active) Color(0xFF1C5F7E) else Color(0xFF121A24))
            .border(1.dp, if (active) KbCyan else Color(0xFF4A6078), RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (active) Color.White else KbTextDim,
            fontSize = 10.sp,
            fontWeight = if (active) FontWeight.ExtraBold else FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.semantics { contentDescription = description },
        )
    }
}

/**
 * Touche mécanique proportionnelle :
 * - coins arrondis 7.dp, contentPadding min 4.dp horizontal / 3.dp vertical,
 * - légende principale centrée, Shift en haut à droite, Alt Gr en bas à droite,
 * - vrai logo Windows vectoriel (4 carrés symétriques, espacement 1.5.dp).
 *
 * En portrait (`dense`, gabarit Gboard) : un seul glyphe centré à 18.sp pour les
 * lettres/chiffres/icônes, 11.5–12.sp pour les modificateurs courts, `softWrap = false`
 * et `overflow = Clip` — jamais de « … ».
 */
@Composable
private fun MechanicalKey(
    primary: String,
    shiftLegend: String?,
    altGrLegend: String?,
    pressed: Boolean,
    accent: Boolean,
    planeTint: Color?,
    highContrast: Boolean,
    fontSize: TextUnit,
    isSpace: Boolean = false,
    isWindowsLogo: Boolean = false,
    dense: Boolean = false,
    modifier: Modifier = Modifier,
    description: String,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberRrrHaptics()
    val scale = remember { Animatable(1f) }
    val latestOnPress = rememberUpdatedState(onPress)
    val latestOnRelease = rememberUpdatedState(onRelease)
    val shape = RoundedCornerShape(7.dp)
    val bg = when {
        highContrast && pressed -> Color(0xFF00425C)
        highContrast -> Color.Black
        pressed -> KbPressedTop
        accent -> KbAccentTop
        else -> KbKeyTop
    }
    val borderColor = when {
        highContrast && pressed -> KbAmber
        highContrast -> Color.White
        pressed -> KbCyan
        planeTint != null -> planeTint
        // Touche d'accent : même bordure cyan que les autres (homogénéité de la capture).
        else -> KbKeyBorder
    }

    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(shape)
            .background(bg)
            .border(
                width = if (highContrast || pressed || planeTint != null) 1.5.dp else 1.dp,
                color = borderColor,
                shape = shape,
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    haptics.buttonPress()
                    latestOnPress.value()
                    scope.launch { scale.snapTo(0.94f) }
                    do {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                    latestOnRelease.value()
                    haptics.buttonRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 1100f)) }
                }
            }
            // Marge intérieure : le texte ne colle jamais au bord de la touche.
            .padding(horizontal = if (dense) 3.dp else 4.dp, vertical = 3.dp)
            .semantics { contentDescription = description },
    ) {
        when {
            isWindowsLogo -> {
                WindowsLogoIcon(
                    color = if (pressed || planeTint != null) KbCyan else KbTextMain,
                    modifier = Modifier.size(if (dense) 15.dp else 14.dp).align(Alignment.Center),
                )
            }

            isSpace -> {
                Canvas(Modifier.fillMaxSize()) {
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                KbCyan.copy(alpha = if (pressed) 1f else 0.55f),
                                Color.Transparent,
                            ),
                            startX = size.width * 0.16f,
                            endX = size.width * 0.84f,
                        ),
                        start = Offset(size.width * 0.16f, size.height - 1.dp.toPx()),
                        end = Offset(size.width * 0.84f, size.height - 1.dp.toPx()),
                        strokeWidth = if (pressed) 2.5.dp.toPx() else 1.6.dp.toPx(),
                    )
                }
                Text(
                    text = primary,
                    color = KbTextDim,
                    // Portrait (gabarit Gboard) : « Espace » à 11.5.sp comme les
                    // autres modificateurs courts.
                    fontSize = if (dense) (fontSize.value - 6.5f).sp else (fontSize.value * 0.62f).coerceAtLeast(9f).sp,
                    fontWeight = if (dense) FontWeight.Medium else FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.align(Alignment.Center),
                )
            }

            else -> {
                // Légende secondaire Shift (haut à droite)
                if (!shiftLegend.isNullOrEmpty()) {
                    Text(
                        text = shiftLegend,
                        color = KbTextSecondary,
                        fontSize = if (dense) (fontSize.value * 0.52f).coerceIn(7f, 9.5f).sp else 8.5.sp,
                        lineHeight = if (dense) (fontSize.value * 0.56f).coerceIn(7f, 10f).sp else 9.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier.align(Alignment.TopEnd).padding(end = 1.dp),
                    )
                }
                // Légende secondaire Alt Gr (bas à droite)
                if (!altGrLegend.isNullOrEmpty()) {
                    Text(
                        text = altGrLegend,
                        color = KbCyan.copy(alpha = 0.88f),
                        fontSize = if (dense) (fontSize.value * 0.48f).coerceIn(6.5f, 9f).sp else 8.sp,
                        lineHeight = if (dense) (fontSize.value * 0.52f).coerceIn(7f, 9.5f).sp else 8.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(end = 1.dp),
                    )
                }

                val hasSecondary = !shiftLegend.isNullOrEmpty() || !altGrLegend.isNullOrEmpty()
                val mainFontSize = when {
                    // Portrait (gabarit Gboard) : glyphe unique (lettre, chiffre, ponctuation
                    // ou icône ⇧ ⌫ ↵ ▲ ◀ ▼ ▶) = fontSize (18.sp) ; modificateurs courts
                    // = 12.sp (≤ 4 caractères) ou 11.5.sp (« Espace », « AltGr »).
                    dense && primary.length == 1 -> fontSize
                    dense && primary.length <= 4 -> (fontSize.value - 6f).sp
                    dense -> (fontSize.value - 6.5f).sp
                    primary.length <= 1 -> fontSize
                    primary.length == 2 -> (fontSize.value * 0.82f).coerceAtLeast(10f).sp
                    primary.length <= 4 -> (fontSize.value * 0.64f).coerceAtLeast(9f).sp
                    primary.length <= 6 -> (fontSize.value * 0.56f).coerceAtLeast(8.5f).sp
                    else -> (fontSize.value * 0.5f).coerceAtLeast(8f).sp
                }
                Text(
                    text = primary,
                    color = if (highContrast || pressed || planeTint != null || accent) Color.White else KbTextMain,
                    fontSize = mainFontSize,
                    lineHeight = mainFontSize,
                    fontWeight = when {
                        dense -> FontWeight.Medium
                        primary.length == 1 || pressed -> FontWeight.Bold
                        else -> FontWeight.SemiBold
                    },
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = !dense,
                    overflow = if (dense) TextOverflow.Clip else TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(end = if (hasSecondary) (if (dense) 2.dp else 6.dp) else 0.dp),
                )
            }
        }
    }
}

/** Logo Windows vectoriel : 4 carrés symétriques avec espacement fin de 1.5.dp. */
@Composable
private fun WindowsLogoIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val gap = 1.5.dp.toPx()
        val cellW = (size.width - gap) / 2f
        val cellH = (size.height - gap) / 2f
        val r = CornerRadius(1.dp.toPx(), 1.dp.toPx())
        drawRoundRect(color, Offset(0f, 0f), Size(cellW, cellH), r)
        drawRoundRect(color, Offset(cellW + gap, 0f), Size(cellW, cellH), r)
        drawRoundRect(color, Offset(0f, cellH + gap), Size(cellW, cellH), r)
        drawRoundRect(color, Offset(cellW + gap, cellH + gap), Size(cellW, cellH), r)
    }
}

private enum class ArrowDirection { UP, DOWN, LEFT, RIGHT }

/** Croix directionnelle en flèches : 4 touches + moyeu central. */
@Composable
private fun DirectionalCross(
    fnActive: Boolean,
    highContrast: Boolean,
    pressedKeys: Set<KeyboardKey>,
    modifier: Modifier = Modifier,
    onPress: (KeyboardKey) -> Unit,
    onRelease: (KeyboardKey) -> Unit,
) {
    val upKey = if (fnActive) KeyboardKey.PAGE_UP else KeyboardKey.ARROW_UP
    val downKey = if (fnActive) KeyboardKey.PAGE_DOWN else KeyboardKey.ARROW_DOWN
    val leftKey = if (fnActive) KeyboardKey.HOME else KeyboardKey.ARROW_LEFT
    val rightKey = if (fnActive) KeyboardKey.END else KeyboardKey.ARROW_RIGHT

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(if (highContrast) Color.Black else Color(0xFF101824))
            .border(1.1.dp, if (highContrast) Color.White else KbCyanGlow, RoundedCornerShape(10.dp))
            .padding(3.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val cell: @Composable (ArrowDirection?, KeyboardKey?, String) -> Unit = { dir, key, desc ->
            if (dir == null || key == null) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    if (desc.isNotEmpty()) {
                        Canvas(Modifier.size(10.dp)) {
                            drawCircle(color = KbKeyBorder.copy(alpha = 0.7f), radius = size.minDimension * 0.38f)
                        }
                    }
                }
            } else {
                ArrowCell(
                    direction = dir,
                    active = fnActive,
                    pressed = key in pressedKeys,
                    highContrast = highContrast,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    description = desc,
                    onPress = { onPress(key) },
                    onRelease = { onRelease(key) },
                )
            }
        }

        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            cell(null, null, "")
            cell(ArrowDirection.UP, upKey, if (fnActive) "Page précédente" else "Haut")
            cell(null, null, "")
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            cell(ArrowDirection.LEFT, leftKey, if (fnActive) "Début" else "Gauche")
            cell(null, null, "Centre")
            cell(ArrowDirection.RIGHT, rightKey, if (fnActive) "Fin" else "Droite")
        }
        Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            cell(null, null, "")
            cell(ArrowDirection.DOWN, downKey, if (fnActive) "Page suivante" else "Bas")
            cell(null, null, "")
        }
    }
}

@Composable
private fun ArrowCell(
    direction: ArrowDirection,
    active: Boolean,
    pressed: Boolean,
    highContrast: Boolean,
    solidTriangle: Boolean = false,
    glyphSize: TextUnit = 17.sp,
    modifier: Modifier = Modifier,
    description: String,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberRrrHaptics()
    val scale = remember { Animatable(1f) }
    val shape = RoundedCornerShape(7.dp)
    val tint = if (active) KbAmber else KbCyan

    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(shape)
            .background(
                when {
                    highContrast && pressed -> Color(0xFF00425C)
                    highContrast -> Color.Black
                    pressed -> KbPressedTop
                    else -> KbKeyTop
                },
            )
            .border(
                width = if (highContrast || pressed) 1.5.dp else 1.dp,
                color = when {
                    highContrast -> Color.White
                    pressed -> tint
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
                    scope.launch { scale.snapTo(0.94f) }
                    do {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                    onRelease()
                    haptics.buttonRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 1100f)) }
                }
            }
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (solidTriangle) {
            // Portrait : glyphe centré 17.sp, jamais étiré.
            val glyphColor = when {
                highContrast -> Color.White
                pressed || active -> tint
                else -> KbTextMain
            }
            Text(
                text = when (direction) {
                    ArrowDirection.UP -> "▲"
                    ArrowDirection.DOWN -> "▼"
                    ArrowDirection.LEFT -> "◀"
                    ArrowDirection.RIGHT -> "▶"
                },
                color = glyphColor,
                fontSize = glyphSize,
                lineHeight = glyphSize,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip,
                textAlign = TextAlign.Center,
            )
            return@Box
        }
        Canvas(Modifier.fillMaxSize(0.55f)) {
            val w = size.width
            val h = size.height
            val path = if (solidTriangle) {
                Path().apply {
                    when (direction) {
                        ArrowDirection.UP -> {
                            moveTo(w * 0.5f, h * 0.06f)
                            lineTo(w * 0.94f, h * 0.84f)
                            lineTo(w * 0.06f, h * 0.84f)
                        }
                        ArrowDirection.DOWN -> {
                            moveTo(w * 0.5f, h * 0.94f)
                            lineTo(w * 0.06f, h * 0.16f)
                            lineTo(w * 0.94f, h * 0.16f)
                        }
                        ArrowDirection.LEFT -> {
                            moveTo(w * 0.06f, h * 0.5f)
                            lineTo(w * 0.84f, h * 0.06f)
                            lineTo(w * 0.84f, h * 0.94f)
                        }
                        ArrowDirection.RIGHT -> {
                            moveTo(w * 0.94f, h * 0.5f)
                            lineTo(w * 0.16f, h * 0.06f)
                            lineTo(w * 0.16f, h * 0.94f)
                        }
                    }
                    close()
                }
            } else {
                Path().apply {
                    when (direction) {
                        ArrowDirection.UP -> {
                            moveTo(w * 0.5f, 0f)
                            lineTo(w, h * 0.78f)
                            lineTo(w * 0.5f, h * 0.54f)
                            lineTo(0f, h * 0.78f)
                        }
                        ArrowDirection.DOWN -> {
                            moveTo(w * 0.5f, h)
                            lineTo(0f, h * 0.22f)
                            lineTo(w * 0.5f, h * 0.46f)
                            lineTo(w, h * 0.22f)
                        }
                        ArrowDirection.LEFT -> {
                            moveTo(0f, h * 0.5f)
                            lineTo(w * 0.78f, 0f)
                            lineTo(w * 0.54f, h * 0.5f)
                            lineTo(w * 0.78f, h)
                        }
                        ArrowDirection.RIGHT -> {
                            moveTo(w, h * 0.5f)
                            lineTo(w * 0.22f, h)
                            lineTo(w * 0.46f, h * 0.5f)
                            lineTo(w * 0.22f, 0f)
                        }
                    }
                    close()
                }
            }
            val col = when {
                highContrast -> Color.White
                pressed || active -> tint
                else -> KbTextMain
            }
            drawPath(path, col)
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Clavier portrait — gabarit Gboard : bord à bord, sans défilement horizontal.
// ─────────────────────────────────────────────────────────────────────────────

/** Hauteur d'une rangée du clavier portrait, en dp (gabarit Gboard : 46 dp sous le pouce). */
internal const val PORTRAIT_ROW_HEIGHT_DP = 46f

/** Écart horizontal entre deux touches portrait, en dp (gabarit Gboard). */
internal const val PORTRAIT_KEY_GAP_DP = 4

/** Écart vertical entre deux rangées portrait, en dp (gabarit Gboard). */
internal const val PORTRAIT_ROW_GAP_DP = 6

/** Padding latéral du bloc clavier portrait, en dp (appliqué de chaque côté). */
internal const val PORTRAIT_BOARD_PADDING_DP = 3

/**
 * Vue « lettres » du clavier portrait (gabarit Gboard) — 5 rangées de 46 dp :
 *  1. chiffres 1…0      : 10 touches à 1 unité,
 *  2. lettres du haut   : 10 touches à 1 unité (QWERTY : q…p),
 *  3. lettres du milieu : 10 touches à 1 unité (QWERTY : a…l + apostrophe),
 *  4. ⇧ (1.35) + lettres (1f) + ▲ (1f, calée à droite) + ⌫ (1.45),
 *  5. 123 (1.35) + Ctrl (1.15) + Espace (2.8) + ◀ ▼ ▶ (1f) + ↵ (1.45).
 *
 * Les keycodes HID sont exactement ceux des dispositions AZERTY / QWERTY existantes.
 */
internal fun portraitLetterRows(layout: KeyboardLayout): List<List<KeyCap>> {
    val digitRow = listOf(
        KeyCap("1", key = KeyboardKey.DIGIT_1, printable = true),
        KeyCap("2", altGrLabel = "~", key = KeyboardKey.DIGIT_2, printable = true),
        KeyCap("3", altGrLabel = "#", key = KeyboardKey.DIGIT_3, printable = true),
        KeyCap("4", altGrLabel = "{", key = KeyboardKey.DIGIT_4, printable = true),
        KeyCap("5", altGrLabel = "[", key = KeyboardKey.DIGIT_5, printable = true),
        KeyCap("6", altGrLabel = "|", key = KeyboardKey.DIGIT_6, printable = true),
        KeyCap("7", altGrLabel = "`", key = KeyboardKey.DIGIT_7, printable = true),
        KeyCap("8", altGrLabel = "\\", key = KeyboardKey.DIGIT_8, printable = true),
        KeyCap("9", altGrLabel = "^", key = KeyboardKey.DIGIT_9, printable = true),
        KeyCap("0", altGrLabel = "@", key = KeyboardKey.DIGIT_0, printable = true),
    )
    val topRow = if (layout == KeyboardLayout.AZERTY) {
        listOf(
            KeyCap("a", key = KeyboardKey.Q, printable = true),
            KeyCap("z", key = KeyboardKey.W, printable = true),
            KeyCap("e", altGrLabel = "€", key = KeyboardKey.E, printable = true),
            KeyCap("r", key = KeyboardKey.R, printable = true),
            KeyCap("t", key = KeyboardKey.T, printable = true),
            KeyCap("y", key = KeyboardKey.Y, printable = true),
            KeyCap("u", key = KeyboardKey.U, printable = true),
            KeyCap("i", key = KeyboardKey.I, printable = true),
            KeyCap("o", key = KeyboardKey.O, printable = true),
            KeyCap("p", key = KeyboardKey.P, printable = true),
        )
    } else {
        listOf(
            KeyCap("q", key = KeyboardKey.Q, printable = true),
            KeyCap("w", key = KeyboardKey.W, printable = true),
            KeyCap("e", altGrLabel = "€", key = KeyboardKey.E, printable = true),
            KeyCap("r", key = KeyboardKey.R, printable = true),
            KeyCap("t", key = KeyboardKey.T, printable = true),
            KeyCap("y", key = KeyboardKey.Y, printable = true),
            KeyCap("u", key = KeyboardKey.U, printable = true),
            KeyCap("i", key = KeyboardKey.I, printable = true),
            KeyCap("o", key = KeyboardKey.O, printable = true),
            KeyCap("p", key = KeyboardKey.P, printable = true),
        )
    }
    val midRow = if (layout == KeyboardLayout.AZERTY) {
        listOf(
            KeyCap("q", key = KeyboardKey.A, printable = true),
            KeyCap("s", key = KeyboardKey.S, printable = true),
            KeyCap("d", key = KeyboardKey.D, printable = true),
            KeyCap("f", key = KeyboardKey.F, printable = true),
            KeyCap("g", key = KeyboardKey.G, printable = true),
            KeyCap("h", key = KeyboardKey.H, printable = true),
            KeyCap("j", key = KeyboardKey.J, printable = true),
            KeyCap("k", key = KeyboardKey.K, printable = true),
            KeyCap("l", key = KeyboardKey.L, printable = true),
            KeyCap("m", key = KeyboardKey.SEMICOLON, printable = true),
        )
    } else {
        listOf(
            KeyCap("a", key = KeyboardKey.A, printable = true),
            KeyCap("s", key = KeyboardKey.S, printable = true),
            KeyCap("d", key = KeyboardKey.D, printable = true),
            KeyCap("f", key = KeyboardKey.F, printable = true),
            KeyCap("g", key = KeyboardKey.G, printable = true),
            KeyCap("h", key = KeyboardKey.H, printable = true),
            KeyCap("j", key = KeyboardKey.J, printable = true),
            KeyCap("k", key = KeyboardKey.K, printable = true),
            KeyCap("l", key = KeyboardKey.L, printable = true),
            KeyCap("'", key = KeyboardKey.APOSTROPHE, printable = true),
        )
    }
    val bottomLetters = if (layout == KeyboardLayout.AZERTY) {
        listOf(
            KeyCap("w", key = KeyboardKey.Z, printable = true),
            KeyCap("x", key = KeyboardKey.X, printable = true),
            KeyCap("c", key = KeyboardKey.C, printable = true),
            KeyCap("v", key = KeyboardKey.V, printable = true),
            KeyCap("b", key = KeyboardKey.B, printable = true),
            KeyCap("n", key = KeyboardKey.N, printable = true),
        )
    } else {
        listOf(
            KeyCap("z", key = KeyboardKey.Z, printable = true),
            KeyCap("x", key = KeyboardKey.X, printable = true),
            KeyCap("c", key = KeyboardKey.C, printable = true),
            KeyCap("v", key = KeyboardKey.V, printable = true),
            KeyCap("b", key = KeyboardKey.B, printable = true),
            KeyCap("n", key = KeyboardKey.N, printable = true),
            KeyCap("m", key = KeyboardKey.M, printable = true),
        )
    }
    return listOf(
        digitRow,
        topRow,
        midRow,
        listOf(
            KeyCap("⇧", key = KeyboardKey.LEFT_SHIFT, weight = 1.35f, accent = true),
        ) + bottomLetters + listOf(
            KeyCap("▲", key = KeyboardKey.ARROW_UP, weight = 1f, accent = true),
            KeyCap("⌫", key = KeyboardKey.BACKSPACE, weight = 1.45f, accent = true),
        ),
        listOf(
            KeyCap("123", key = KeyboardKey.FN, weight = 1.35f, accent = true, viewToggle = true),
            KeyCap("Ctrl", key = KeyboardKey.LEFT_CTRL, weight = 1.15f, accent = true),
            KeyCap("Espace", key = KeyboardKey.SPACE, weight = 2.8f, isSpace = true),
            KeyCap("◀", key = KeyboardKey.ARROW_LEFT, weight = 1f, accent = true),
            KeyCap("▼", key = KeyboardKey.ARROW_DOWN, weight = 1f, accent = true),
            KeyCap("▶", key = KeyboardKey.ARROW_RIGHT, weight = 1f, accent = true),
            KeyCap("↵", key = KeyboardKey.ENTER, weight = 1.45f, accent = true),
        ),
    )
}

/**
 * Vue «123 » du clavier portrait — même hauteur (46 dp) et même style que la vue
 * lettres : les 8 modificateurs sur la 1re rangée, la ponctuation AZERTY (mêmes
 * keycodes HID) sur les 3 rangées suivantes, et le bouton ABC (bas gauche) qui
 * ramène à la vue lettres.
 */
internal fun portraitSymbolRows(): List<List<KeyCap>> = listOf(
    listOf(
        KeyCap("Tab", key = KeyboardKey.TAB, weight = 1.15f, accent = true),
        KeyCap("Caps", key = KeyboardKey.CAPS_LOCK, weight = 1.2f, accent = true),
        KeyCap("Win", key = KeyboardKey.LEFT_GUI, weight = 1.05f, accent = true, isWindowsLogo = true),
        KeyCap("Alt", key = KeyboardKey.LEFT_ALT, weight = 1.05f, accent = true),
        KeyCap("AltGr", key = KeyboardKey.RIGHT_ALT, weight = 1.35f, accent = true),
        KeyCap("Fn", key = KeyboardKey.FN, weight = 0.95f, accent = true),
        KeyCap("Esc", key = KeyboardKey.ESC, weight = 1f, accent = true),
        KeyCap("Del", key = KeyboardKey.DELETE, weight = 1f, accent = true),
    ),
    listOf(
        KeyCap("&", key = KeyboardKey.DIGIT_1, printable = true),
        KeyCap("é", key = KeyboardKey.DIGIT_2, printable = true),
        KeyCap("\"", key = KeyboardKey.DIGIT_3, printable = true),
        KeyCap("'", key = KeyboardKey.DIGIT_4, printable = true),
        KeyCap("(", key = KeyboardKey.DIGIT_5, printable = true),
        KeyCap("-", key = KeyboardKey.DIGIT_6, printable = true),
        KeyCap("è", key = KeyboardKey.DIGIT_7, printable = true),
    ),
    listOf(
        KeyCap("_", key = KeyboardKey.DIGIT_8, printable = true),
        KeyCap("ç", key = KeyboardKey.DIGIT_9, printable = true),
        KeyCap("à", key = KeyboardKey.DIGIT_0, printable = true),
        KeyCap(")", key = KeyboardKey.MINUS, printable = true),
        KeyCap("=", key = KeyboardKey.EQUAL, printable = true),
        KeyCap("^", key = KeyboardKey.LEFT_BRACKET, printable = true),
        KeyCap("$", key = KeyboardKey.RIGHT_BRACKET, printable = true),
    ),
    listOf(
        KeyCap("ABC", key = KeyboardKey.FN, weight = 1.3f, accent = true, viewToggle = true),
        KeyCap("ù", key = KeyboardKey.APOSTROPHE, printable = true),
        KeyCap("*", key = KeyboardKey.BACKSLASH, printable = true),
        KeyCap(",", key = KeyboardKey.M, printable = true),
        KeyCap(";", key = KeyboardKey.COMMA, printable = true),
        KeyCap(":", key = KeyboardKey.PERIOD, printable = true),
        KeyCap("!", key = KeyboardKey.SLASH, printable = true),
        KeyCap("?", key = KeyboardKey.SLASH, printable = true),
    ),
)

@Composable
internal fun MouseBarButton(
    label: String,
    pressed: Boolean,
    highlight: Boolean,
    highContrast: Boolean,
    fontSize: TextUnit,
    modifier: Modifier = Modifier,
    onPress: () -> Unit,
    onRelease: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val haptics = rememberRrrHaptics()
    val scale = remember { Animatable(1f) }
    val shape = RoundedCornerShape(7.dp)

    Box(
        modifier = modifier
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(shape)
            .background(
                when {
                    highContrast && pressed -> Color(0xFF00425C)
                    highContrast -> Color.Black
                    pressed -> KbPressedTop
                    else -> KbKeyTop
                },
            )
            .border(
                width = if (highContrast || pressed) 1.5.dp else 1.dp,
                color = when {
                    highContrast && pressed -> KbAmber
                    highContrast -> Color.White
                    pressed -> KbCyan
                    highlight -> KbCyanGlow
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
                    scope.launch { scale.snapTo(0.95f) }
                    do {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                    onRelease()
                    haptics.buttonRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 1100f)) }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            MiniMouseIcon(pressed || highlight, leftFill = label.contains("LEFT") || label.contains("GAUCHE"), rightFill = label.contains("RIGHT") || label.contains("DROIT"))
            Text(
                label,
                color = Color.White,
                fontSize = fontSize,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun MiddleScrollPillButton(
    label: String,
    active: Boolean,
    highContrast: Boolean,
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
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .clip(shape)
            .background(
                when {
                    highContrast && active -> Color(0xFF00425C)
                    highContrast -> Color.Black
                    active -> KbPressedTop
                    else -> KbKeyTop
                },
            )
            .border(
                width = if (highContrast || active) 1.5.dp else 1.dp,
                if (highContrast && active) KbAmber else if (highContrast) Color.White else if (active) KbCyan else KbKeyBorder,
                shape,
            )
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val downTime = System.currentTimeMillis()
                    down.consume()
                    haptics.buttonPress()
                    onHoldStart()
                    scope.launch { scale.snapTo(0.95f) }
                    do {
                        val ev = awaitPointerEvent()
                        ev.changes.forEach { it.consume() }
                    } while (ev.changes.any { it.pressed })
                    val heldMs = System.currentTimeMillis() - downTime
                    onHoldEnd()
                    if (heldMs < 240L) onTapMiddleClick()
                    haptics.buttonRelease()
                    scope.launch { scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 1100f)) }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            MiniMouseIcon(active, leftFill = false, rightFill = false, middleFill = true)
            Text(label, color = Color.White, fontSize = fontSize, fontWeight = FontWeight.ExtraBold, maxLines = 1)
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
    Canvas(Modifier.size(width = 10.dp, height = 14.dp)) {
        drawRoundRect(col, Offset.Zero, size, CornerRadius(size.width * 0.5f), style = Stroke(1.2.dp.toPx()))
        drawLine(col, Offset(0f, size.height * 0.42f), Offset(size.width, size.height * 0.42f), 1.dp.toPx())
        drawLine(col, Offset(size.width * 0.5f, 0f), Offset(size.width * 0.5f, size.height * 0.42f), 1.dp.toPx())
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
// Dispositions authentiques (5 rangées principales + couche Fn dédiée).
// Poids : standard = 1f, Retour = 1.8f, Tab = 1.4f, Verr Maj = 1.6f,
// Entrée = 2.0f, Maj gauche = 2.1f, Maj droite = 2.3f, Espace = 5.5f.
// ─────────────────────────────────────────────────────────────────────────────

private fun azertyMainRows(): List<List<KeyCap>> = listOf(
    listOf(
        KeyCap("&", "1", key = KeyboardKey.DIGIT_1, printable = true),
        KeyCap("é", "2", "~", key = KeyboardKey.DIGIT_2, printable = true),
        KeyCap("\"", "3", "#", key = KeyboardKey.DIGIT_3, printable = true),
        KeyCap("'", "4", "{", key = KeyboardKey.DIGIT_4, printable = true),
        KeyCap("(", "5", "[", key = KeyboardKey.DIGIT_5, printable = true),
        KeyCap("-", "6", "|", key = KeyboardKey.DIGIT_6, printable = true),
        KeyCap("è", "7", "`", key = KeyboardKey.DIGIT_7, printable = true),
        KeyCap("_", "8", "\\", key = KeyboardKey.DIGIT_8, printable = true),
        KeyCap("ç", "9", "^", key = KeyboardKey.DIGIT_9, printable = true),
        KeyCap("à", "0", "@", key = KeyboardKey.DIGIT_0, printable = true),
        KeyCap(")", "°", "]", key = KeyboardKey.MINUS, printable = true),
        KeyCap("=", "+", "}", key = KeyboardKey.EQUAL, printable = true),
        KeyCap("⌫", key = KeyboardKey.BACKSPACE, weight = 1.8f, accent = true),
    ),
    listOf(
        KeyCap("Tab", key = KeyboardKey.TAB, weight = 1.4f, accent = true),
        KeyCap("a", "A", key = KeyboardKey.Q, printable = true),
        KeyCap("z", "Z", key = KeyboardKey.W, printable = true),
        KeyCap("e", "E", "€", key = KeyboardKey.E, printable = true),
        KeyCap("r", "R", key = KeyboardKey.R, printable = true),
        KeyCap("t", "T", key = KeyboardKey.T, printable = true),
        KeyCap("y", "Y", key = KeyboardKey.Y, printable = true),
        KeyCap("u", "U", key = KeyboardKey.U, printable = true),
        KeyCap("i", "I", key = KeyboardKey.I, printable = true),
        KeyCap("o", "O", key = KeyboardKey.O, printable = true),
        KeyCap("p", "P", key = KeyboardKey.P, printable = true),
        KeyCap("^", "¨", key = KeyboardKey.LEFT_BRACKET, printable = true),
        KeyCap("$", "£", "¤", key = KeyboardKey.RIGHT_BRACKET, printable = true),
        KeyCap("£", key = KeyboardKey.NON_US_BACKSLASH, printable = true),
    ),
    listOf(
        KeyCap("Verr Maj", key = KeyboardKey.CAPS_LOCK, weight = 1.6f, accent = true),
        KeyCap("q", "Q", key = KeyboardKey.A, printable = true),
        KeyCap("s", "S", key = KeyboardKey.S, printable = true),
        KeyCap("d", "D", key = KeyboardKey.D, printable = true),
        KeyCap("f", "F", key = KeyboardKey.F, printable = true),
        KeyCap("g", "G", key = KeyboardKey.G, printable = true),
        KeyCap("h", "H", key = KeyboardKey.H, printable = true),
        KeyCap("j", "J", key = KeyboardKey.J, printable = true),
        KeyCap("k", "K", key = KeyboardKey.K, printable = true),
        KeyCap("l", "L", key = KeyboardKey.L, printable = true),
        KeyCap("m", "M", key = KeyboardKey.SEMICOLON, printable = true),
        KeyCap("ù", "%", key = KeyboardKey.APOSTROPHE, printable = true),
        KeyCap("*", "µ", key = KeyboardKey.BACKSLASH, printable = true),
        KeyCap("Entrée", key = KeyboardKey.ENTER, weight = 2.0f, accent = true),
    ),
    listOf(
        KeyCap("Maj", key = KeyboardKey.LEFT_SHIFT, weight = 2.1f, accent = true),
        KeyCap("w", "W", key = KeyboardKey.Z, printable = true),
        KeyCap("x", "X", key = KeyboardKey.X, printable = true),
        KeyCap("c", "C", key = KeyboardKey.C, printable = true),
        KeyCap("v", "V", key = KeyboardKey.V, printable = true),
        KeyCap("b", "B", key = KeyboardKey.B, printable = true),
        KeyCap("n", "N", key = KeyboardKey.N, printable = true),
        KeyCap(",", "?", key = KeyboardKey.M, printable = true),
        KeyCap(";", ".", key = KeyboardKey.COMMA, printable = true),
        KeyCap(":", "/", key = KeyboardKey.PERIOD, printable = true),
        KeyCap("!", "§", key = KeyboardKey.SLASH, printable = true),
        KeyCap("Maj", key = KeyboardKey.RIGHT_SHIFT, weight = 2.3f, accent = true),
    ),
    listOf(
        KeyCap("Ctrl", key = KeyboardKey.LEFT_CTRL, weight = 1.25f, accent = true),
        KeyCap("Win", key = KeyboardKey.LEFT_GUI, weight = 1.15f, accent = true, isWindowsLogo = true),
        KeyCap("Alt", key = KeyboardKey.LEFT_ALT, weight = 1.15f, accent = true),
        KeyCap("Espace", key = KeyboardKey.SPACE, weight = 5.5f, isSpace = true),
        KeyCap("Alt Gr", key = KeyboardKey.RIGHT_ALT, weight = 1.3f, accent = true),
        KeyCap("Fn", key = KeyboardKey.FN, weight = 1.0f, accent = true),
        KeyCap("Échap", key = KeyboardKey.ESC, weight = 1.2f, accent = true),
        KeyCap("Suppr", key = KeyboardKey.DELETE, weight = 1.2f, accent = true),
    ),
)

private fun qwertyMainRows(): List<List<KeyCap>> = listOf(
    listOf(
        KeyCap("1", "!", key = KeyboardKey.DIGIT_1, printable = true),
        KeyCap("2", "@", key = KeyboardKey.DIGIT_2, printable = true),
        KeyCap("3", "#", key = KeyboardKey.DIGIT_3, printable = true),
        KeyCap("4", "$", key = KeyboardKey.DIGIT_4, printable = true),
        KeyCap("5", "%", key = KeyboardKey.DIGIT_5, printable = true),
        KeyCap("6", "^", key = KeyboardKey.DIGIT_6, printable = true),
        KeyCap("7", "&", key = KeyboardKey.DIGIT_7, printable = true),
        KeyCap("8", "*", key = KeyboardKey.DIGIT_8, printable = true),
        KeyCap("9", "(", key = KeyboardKey.DIGIT_9, printable = true),
        KeyCap("0", ")", key = KeyboardKey.DIGIT_0, printable = true),
        KeyCap("-", "_", key = KeyboardKey.MINUS, printable = true),
        KeyCap("=", "+", key = KeyboardKey.EQUAL, printable = true),
        KeyCap("⌫", key = KeyboardKey.BACKSPACE, weight = 1.8f, accent = true),
    ),
    listOf(
        KeyCap("Tab", key = KeyboardKey.TAB, weight = 1.4f, accent = true),
        KeyCap("q", "Q", key = KeyboardKey.Q, printable = true),
        KeyCap("w", "W", key = KeyboardKey.W, printable = true),
        KeyCap("e", "E", key = KeyboardKey.E, printable = true),
        KeyCap("r", "R", key = KeyboardKey.R, printable = true),
        KeyCap("t", "T", key = KeyboardKey.T, printable = true),
        KeyCap("y", "Y", key = KeyboardKey.Y, printable = true),
        KeyCap("u", "U", key = KeyboardKey.U, printable = true),
        KeyCap("i", "I", key = KeyboardKey.I, printable = true),
        KeyCap("o", "O", key = KeyboardKey.O, printable = true),
        KeyCap("p", "P", key = KeyboardKey.P, printable = true),
        KeyCap("[", "{", key = KeyboardKey.LEFT_BRACKET, printable = true),
        KeyCap("]", "}", key = KeyboardKey.RIGHT_BRACKET, printable = true),
        KeyCap("\\", "|", key = KeyboardKey.BACKSLASH, printable = true),
    ),
    listOf(
        KeyCap("Caps Lock", key = KeyboardKey.CAPS_LOCK, weight = 1.6f, accent = true),
        KeyCap("a", "A", key = KeyboardKey.A, printable = true),
        KeyCap("s", "S", key = KeyboardKey.S, printable = true),
        KeyCap("d", "D", key = KeyboardKey.D, printable = true),
        KeyCap("f", "F", key = KeyboardKey.F, printable = true),
        KeyCap("g", "G", key = KeyboardKey.G, printable = true),
        KeyCap("h", "H", key = KeyboardKey.H, printable = true),
        KeyCap("j", "J", key = KeyboardKey.J, printable = true),
        KeyCap("k", "K", key = KeyboardKey.K, printable = true),
        KeyCap("l", "L", key = KeyboardKey.L, printable = true),
        KeyCap(";", ":", key = KeyboardKey.SEMICOLON, printable = true),
        KeyCap("'", "\"", key = KeyboardKey.APOSTROPHE, printable = true),
        KeyCap("Enter", key = KeyboardKey.ENTER, weight = 2.0f, accent = true),
    ),
    listOf(
        KeyCap("Shift", key = KeyboardKey.LEFT_SHIFT, weight = 2.1f, accent = true),
        KeyCap("z", "Z", key = KeyboardKey.Z, printable = true),
        KeyCap("x", "X", key = KeyboardKey.X, printable = true),
        KeyCap("c", "C", key = KeyboardKey.C, printable = true),
        KeyCap("v", "V", key = KeyboardKey.V, printable = true),
        KeyCap("b", "B", key = KeyboardKey.B, printable = true),
        KeyCap("n", "N", key = KeyboardKey.N, printable = true),
        KeyCap("m", "M", key = KeyboardKey.M, printable = true),
        KeyCap(",", "<", key = KeyboardKey.COMMA, printable = true),
        KeyCap(".", ">", key = KeyboardKey.PERIOD, printable = true),
        KeyCap("/", "?", key = KeyboardKey.SLASH, printable = true),
        KeyCap("Shift", key = KeyboardKey.RIGHT_SHIFT, weight = 2.3f, accent = true),
    ),
    listOf(
        KeyCap("Ctrl", key = KeyboardKey.LEFT_CTRL, weight = 1.25f, accent = true),
        KeyCap("Win", key = KeyboardKey.LEFT_GUI, weight = 1.15f, accent = true, isWindowsLogo = true),
        KeyCap("Alt", key = KeyboardKey.LEFT_ALT, weight = 1.15f, accent = true),
        KeyCap("Space", key = KeyboardKey.SPACE, weight = 5.5f, isSpace = true),
        KeyCap("Alt Gr", key = KeyboardKey.RIGHT_ALT, weight = 1.3f, accent = true),
        KeyCap("Fn", key = KeyboardKey.FN, weight = 1.0f, accent = true),
        KeyCap("Esc", key = KeyboardKey.ESC, weight = 1.2f, accent = true),
        KeyCap("Del", key = KeyboardKey.DELETE, weight = 1.2f, accent = true),
    ),
)

private fun azertyFnRows(): List<List<KeyCap>> {
    val base = azertyMainRows()
    return listOf(
        listOf(
            KeyCap("F1", key = KeyboardKey.F1), KeyCap("F2", key = KeyboardKey.F2),
            KeyCap("F3", key = KeyboardKey.F3), KeyCap("F4", key = KeyboardKey.F4),
            KeyCap("F5", key = KeyboardKey.F5), KeyCap("F6", key = KeyboardKey.F6),
            KeyCap("F7", key = KeyboardKey.F7), KeyCap("F8", key = KeyboardKey.F8),
            KeyCap("F9", key = KeyboardKey.F9), KeyCap("F10", key = KeyboardKey.F10),
            KeyCap("F11", key = KeyboardKey.F11), KeyCap("F12", key = KeyboardKey.F12),
            KeyCap("⌫", key = KeyboardKey.BACKSPACE, weight = 1.8f, accent = true),
        ),
        listOf(
            KeyCap("²", "~", key = KeyboardKey.GRAVE, printable = true),
            KeyCap("<", ">", key = KeyboardKey.NON_US_BACKSLASH, printable = true),
            KeyCap("Inser", key = KeyboardKey.INSERT, weight = 1.2f),
            KeyCap("Début", key = KeyboardKey.HOME, weight = 1.2f),
            KeyCap("Fin", key = KeyboardKey.END, weight = 1.1f),
            KeyCap("Pg↑", key = KeyboardKey.PAGE_UP, weight = 1.1f),
            KeyCap("Pg↓", key = KeyboardKey.PAGE_DOWN, weight = 1.1f),
            KeyCap("Impr", key = KeyboardKey.PRINT_SCREEN, weight = 1.2f),
            KeyCap("Pause", key = KeyboardKey.PAUSE, weight = 1.2f),
            KeyCap("Arrêt", key = KeyboardKey.SCROLL_LOCK, weight = 1.2f),
            KeyCap("VNum", key = KeyboardKey.NUM_LOCK, weight = 1.2f),
            KeyCap("Menu", key = KeyboardKey.APPLICATION, weight = 1.2f),
        ),
        base[2],
        base[3],
        base[4],
    )
}

private fun qwertyFnRows(): List<List<KeyCap>> {
    val base = qwertyMainRows()
    return listOf(
        listOf(
            KeyCap("F1", key = KeyboardKey.F1), KeyCap("F2", key = KeyboardKey.F2),
            KeyCap("F3", key = KeyboardKey.F3), KeyCap("F4", key = KeyboardKey.F4),
            KeyCap("F5", key = KeyboardKey.F5), KeyCap("F6", key = KeyboardKey.F6),
            KeyCap("F7", key = KeyboardKey.F7), KeyCap("F8", key = KeyboardKey.F8),
            KeyCap("F9", key = KeyboardKey.F9), KeyCap("F10", key = KeyboardKey.F10),
            KeyCap("F11", key = KeyboardKey.F11), KeyCap("F12", key = KeyboardKey.F12),
            KeyCap("⌫", key = KeyboardKey.BACKSPACE, weight = 1.8f, accent = true),
        ),
        listOf(
            KeyCap("`", "~", key = KeyboardKey.GRAVE, printable = true),
            KeyCap("Ins", key = KeyboardKey.INSERT, weight = 1.2f),
            KeyCap("Home", key = KeyboardKey.HOME, weight = 1.2f),
            KeyCap("End", key = KeyboardKey.END, weight = 1.1f),
            KeyCap("Pg↑", key = KeyboardKey.PAGE_UP, weight = 1.1f),
            KeyCap("Pg↓", key = KeyboardKey.PAGE_DOWN, weight = 1.1f),
            KeyCap("PrtSc", key = KeyboardKey.PRINT_SCREEN, weight = 1.2f),
            KeyCap("Pause", key = KeyboardKey.PAUSE, weight = 1.2f),
            KeyCap("ScrLk", key = KeyboardKey.SCROLL_LOCK, weight = 1.2f),
            KeyCap("Num", key = KeyboardKey.NUM_LOCK, weight = 1.2f),
            KeyCap("Menu", key = KeyboardKey.APPLICATION, weight = 1.2f),
        ),
        base[2],
        base[3],
        base[4],
    )
}
