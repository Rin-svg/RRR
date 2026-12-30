package com.rrr.app.ui.control

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.rrr.app.connection.audio.AudioProfile
import com.rrr.app.connection.audio.AudioSessionCredentials
import com.rrr.app.connection.audio.AudioState
import com.rrr.app.connection.audio.GameAudioReceiver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rrr.app.connection.audio.GamepadAudioPolicy
import com.rrr.app.connection.audio.MicAudioStreamer
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.Mode
import com.rrr.app.emulation.ArcadeStick
import com.rrr.app.emulation.GamepadButton
import com.rrr.app.emulation.GamepadEmulator
import com.rrr.app.emulation.GamepadEvent
import com.rrr.app.emulation.Stick
import com.rrr.app.ui.ArcadeProfile
import com.rrr.app.ui.ControlSender
import com.rrr.app.ui.PlayStationPcMode
import com.rrr.app.ui.control.gamepad.ArcadeRedirectTarget
import com.rrr.app.ui.control.gamepad.CometTrail
import com.rrr.app.ui.control.gamepad.ControlTransform
import com.rrr.app.ui.control.gamepad.GamepadControlId
import com.rrr.app.ui.control.gamepad.GamepadEditGestureState
import com.rrr.app.ui.control.gamepad.GamepadLayoutConfig
import com.rrr.app.ui.control.gamepad.GamepadPalette
import com.rrr.app.ui.control.gamepad.GamepadViewport
import com.rrr.app.ui.control.gamepad.GamepadVisualState
import com.rrr.app.ui.control.gamepad.HitZone
import com.rrr.app.ui.control.gamepad.SharedPrefsGamepadLayoutStore
import com.rrr.app.ui.control.gamepad.ShockwavePool
import com.rrr.app.ui.control.gamepad.SlideChord
import com.rrr.app.ui.control.gamepad.SlideChordState
import com.rrr.app.ui.control.gamepad.SlideGroup
import com.rrr.app.ui.control.gamepad.effectiveSlideThreshold
import com.rrr.app.ui.control.gamepad.applyLayoutToHitZones
import com.rrr.app.ui.control.gamepad.buildArcadeHitZones
import com.rrr.app.ui.control.gamepad.buildPlayStationHitZones
import com.rrr.app.ui.control.gamepad.buildVisualControlGeometries
import com.rrr.app.ui.control.gamepad.buildXboxHitZones
import com.rrr.app.ui.control.gamepad.drawArcadeGamepad
import com.rrr.app.ui.control.gamepad.drawDesignText
import com.rrr.app.ui.control.gamepad.drawPs4Gamepad
import com.rrr.app.ui.control.gamepad.drawPs5Gamepad
import com.rrr.app.ui.control.gamepad.drawXboxGamepad
import com.rrr.app.ui.control.gamepad.rememberRrrHaptics
import com.rrr.app.ui.control.gamepad.slideBit
import com.rrr.app.ui.control.gamepad.slideGroupOf
import com.rrr.app.ui.control.gamepad.transformedBoundsOf
import com.rrr.app.ui.control.gamepad.triggerProgress
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Durée d'affichage du notice éphémère (audio IP indisponible en Bluetooth). */
private const val AUDIO_NOTICE_DURATION_MILLIS = 2_500L

/**
 * Full-screen responsive dark-neon gamepad controller matching PS4 (DualShock 4),
 * PS5 (DualSense), and Xbox visual designs.
 *
 * Includes zero-latency multi-touch, shockwaves + 90ms core flash, touchpad comet ribbon,
 * rotating sweepGradient stick illumination, progressive analog triggers with warm charge bar,
 * global 1.5dp micro-recoil, micro-3D tilt spring rebound, and multi-level haptics — all
 * without expensive RenderEffect blur (60 fps safe on Android 13 Go / Tecno Pop 8).
 */
@Composable
fun GamepadControl(
    device: Device,
    sender: ControlSender,
    targetName: String,
    mode: Mode,
    latencyMs: Double?,
    connected: Boolean,
    onOpenKeyboard: () -> Unit,
    onDisconnect: () -> Unit,
    modifier: Modifier = Modifier,
    reconnecting: Boolean = false,
    targetAddress: String? = null,
    audioCredentialsProvider: (() -> AudioSessionCredentials?)? = null,
    rumbleEventId: Int = 0,
    rumbleStrength: Float = 0f,
    arcadeProfile: ArcadeProfile = ArcadeProfile.XBOX,
    onArcadeProfileChange: (ArcadeProfile) -> Unit = {},
    onArcadeRedirect: (ArcadeRedirectTarget) -> Unit = {},
    playstationPcMode: PlayStationPcMode = PlayStationPcMode.PLAYSTATION,
    onPlaystationPcModeToggle: () -> Boolean = { false },
) {
    // La manette arcade est émulée selon son profil ; PS4/PS5 suivent le mode PC actif.
    val effectiveEmulatorProfile = when {
        device == Device.ARCADE -> arcadeProfile.toGamepadDevice()
        (device == Device.PS4 || device == Device.PS5) && playstationPcMode == PlayStationPcMode.XBOX -> Device.XBOX
        else -> device
    }
    val emulator = remember(device, arcadeProfile, playstationPcMode) {
        GamepadEmulator(device, effectiveEmulatorProfile)
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberRrrHaptics()

    var heldButtons by remember(device) { mutableStateOf(emptySet<GamepadButton>()) }
    var leftStickDrag by remember(device) { mutableStateOf(Offset.Zero) }
    var rightStickDrag by remember(device) { mutableStateOf(Offset.Zero) }
    var leftStickActive by remember(device) { mutableStateOf(false) }
    var rightStickActive by remember(device) { mutableStateOf(false) }
    var leftTrigger by remember(device) { mutableFloatStateOf(0f) }
    var rightTrigger by remember(device) { mutableFloatStateOf(0f) }
    var batteryPercent by remember { mutableIntStateOf(-1) }
    var isCharging by remember { mutableStateOf(false) }
    var keyboardPressed by remember { mutableStateOf(false) }
    var pcModePressed by remember { mutableStateOf(false) }
    var customizePressed by remember { mutableStateOf(false) }
    var disconnectPressed by remember { mutableStateOf(false) }
    var micActive by remember { mutableStateOf(false) }
    var gameAudioActive by remember { mutableStateOf(false) }
    // Croix virtuelle pilotée par le levier 8 directions du stick arcade.
    var arcadeDpadHeld by remember(device) { mutableStateOf(emptySet<GamepadButton>()) }

    val layoutStore = remember(context) { SharedPrefsGamepadLayoutStore(context) }
    var layoutConfig by remember(device) { mutableStateOf(layoutStore.load(device)) }
    val comfortStore = remember(context) { ComfortSettingsStore(context) }
    var comfortSettings by remember { mutableStateOf(comfortStore.load()) }
    var editMode by remember(device) { mutableStateOf(false) }
    var showComfortPanel by remember(device) { mutableStateOf(false) }
    var selectedControl by remember(device) { mutableStateOf<GamepadControlId?>(null) }

    // En Bluetooth, aucune route IP n'atteint le PC : les sockets UDP 45801/45802 ne sont
    // même pas créées, le clic se contente d'un message clair (voir GamepadAudioPolicy).
    val micStreamer = remember(targetAddress, sender.isDemoMode, mode) {
        if (mode != Mode.BLUETOOTH && !sender.isDemoMode && !targetAddress.isNullOrBlank()) {
            MicAudioStreamer(
                targetAddress = targetAddress,
                onError = { micActive = false },
                context = context.applicationContext,
                credentialsProvider = audioCredentialsProvider,
            )
        } else {
            null
        }
    }

    val audioProfile = if (mode == Mode.USB) AudioProfile.USB else AudioProfile.WIFI
    var resumeAudioOnForeground by remember { mutableStateOf(false) }

    // Notice éphémère affichée au clic audio ou lors d'un événement système (casque, focus, profil).
    var audioNotice by remember { mutableStateOf<String?>(null) }
    var audioNoticeId by remember { mutableLongStateOf(0L) }

    fun showAudioNotice(message: String) {
        audioNoticeId += 1
        val noticeId = audioNoticeId
        audioNotice = message
        scope.launch {
            delay(AUDIO_NOTICE_DURATION_MILLIS)
            if (audioNoticeId == noticeId) {
                audioNotice = null
            }
        }
    }

    val gameAudioReceiver = remember(targetAddress, sender.isDemoMode, mode, audioCredentialsProvider) {
        if (mode != Mode.BLUETOOTH && !sender.isDemoMode && !targetAddress.isNullOrBlank()) {
            GameAudioReceiver(
                targetAddress = targetAddress,
                profile = audioProfile,
                credentialsProvider = audioCredentialsProvider,
                onError = { msg ->
                    gameAudioActive = false
                    showAudioNotice(msg)
                },
                onStateChanged = { st, msg ->
                    if ((st == AudioState.PAUSED_NOISY || st == AudioState.PAUSED_FOCUS) && !msg.isNullOrBlank()) {
                        showAudioNotice(msg)
                    }
                },
                context = context.applicationContext,
            )
        } else {
            null
        }
    }

    fun startMicAsync() {
        val streamer = micStreamer ?: return
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val started = streamer.start()
            micActive = started
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted && micStreamer != null) {
            startMicAsync()
        } else {
            micActive = false
        }
    }

    fun toggleMic() {
        GamepadAudioPolicy.unavailableMessage(mode)?.let { message ->
            showAudioNotice(message)
            return
        }
        val streamer = micStreamer ?: return
        if (micActive) {
            micActive = false
            scope.launch(kotlinx.coroutines.Dispatchers.IO) { streamer.stop() }
            return
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            startMicAsync()
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    fun toggleGameAudio() {
        GamepadAudioPolicy.unavailableMessage(mode)?.let { message ->
            showAudioNotice(message)
            return
        }
        val receiver = gameAudioReceiver ?: return
        if (gameAudioActive) {
            gameAudioActive = false
            resumeAudioOnForeground = false
            scope.launch(kotlinx.coroutines.Dispatchers.IO) { receiver.stop() }
        } else {
            gameAudioActive = true
            val hint = if (mode == Mode.USB) {
                "Audio USB (stéréo 5 ms) — attention : le partage USB peut utiliser les données mobiles du PC."
            } else {
                "Audio Wi-Fi (stéréo 5 ms) — 5 GHz et PC en Ethernet recommandés."
            }
            showAudioNotice(hint)
            scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                if (!receiver.start()) {
                    gameAudioActive = false
                }
            }
        }
    }

    // §7.4 : arrêt propre en arrière-plan / écran éteint et reprise automatique au retour.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, gameAudioReceiver) {
        val observer = LifecycleEventObserver { _, event ->
            val receiver = gameAudioReceiver ?: return@LifecycleEventObserver
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    if (gameAudioActive) {
                        resumeAudioOnForeground = true
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) { receiver.stop() }
                    }
                }
                Lifecycle.Event.ON_START -> {
                    if (resumeAudioOnForeground && gameAudioActive && !receiver.isRunning) {
                        resumeAudioOnForeground = false
                        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            if (!receiver.start()) gameAudioActive = false
                        }
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(micStreamer, gameAudioReceiver) {
        onDispose {
            micStreamer?.close()
            gameAudioReceiver?.close()
            micActive = false
            gameAudioActive = false
            resumeAudioOnForeground = false
        }
    }

    val leftStickAnim = remember(device) { Animatable(Offset.Zero, Offset.VectorConverter) }
    val rightStickAnim = remember(device) { Animatable(Offset.Zero, Offset.VectorConverter) }

    // Global micro-recoil (max 1.5.dp for 55ms) on strong impact or incoming UDP rumble.
    val recoilOffset = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
    // Subtle micro-3D board tilt toward impact point (max 1.6 deg on full controller chassis).
    val tiltX = remember { Animatable(0f) }
    val tiltY = remember { Animatable(0f) }

    fun triggerRecoil(dirX: Float, dirY: Float, strength: Float = 1f) {
        val mag = strength.coerceIn(0.2f, 1f)
        scope.launch {
            recoilOffset.snapTo(Offset(dirX * 1.5f * mag, dirY * 1.5f * mag))
            recoilOffset.animateTo(Offset.Zero, spring(dampingRatio = 0.48f, stiffness = 900f))
        }
        scope.launch {
            tiltX.snapTo(-dirY * 1.4f * mag)
            tiltX.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 900f))
        }
        scope.launch {
            tiltY.snapTo(dirX * 1.4f * mag)
            tiltY.animateTo(0f, spring(dampingRatio = 0.48f, stiffness = 900f))
        }
    }

    // Hook for synchronized UDP force-feedback rumble from the Windows companion.
    LaunchedEffect(rumbleEventId) {
        if (rumbleEventId > 0 && rumbleStrength > 0.01f) {
            haptics.playRumble(rumbleStrength, durationMs = 55L)
            triggerRecoil(0f, 1f, rumbleStrength)
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            if (bm != null) {
                batteryPercent = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).coerceIn(0, 100)
                isCharging = bm.isCharging
            }
            delay(3000)
        }
    }

    val buttonCounts = remember(device) { mutableMapOf<GamepadButton, Int>() }

    fun send(event: GamepadEvent) {
        sender.submit(emulator.apply(event))
    }

    fun pressButton(button: GamepadButton) {
        val next = (buttonCounts[button] ?: 0) + 1
        buttonCounts[button] = next
        if (next == 1) {
            heldButtons = heldButtons + button
            if (button == GamepadButton.MUTE) {
                toggleMic()
            }
            send(GamepadEvent.ButtonDown(button))
        }
    }

    fun releaseButtonNow(button: GamepadButton) {
        if (button in heldButtons) {
            heldButtons = heldButtons - button
            send(GamepadEvent.ButtonUp(button))
        }
    }

    fun releaseButton(button: GamepadButton) {
        val current = buttonCounts[button] ?: 0
        if (current <= 1) {
            buttonCounts.remove(button)
            // Relâchement immédiat, identique aux autres boutons : aucune durée minimale
            // arbitraire et aucun événement retardé hors de l'ordre de la file.
            releaseButtonNow(button)
        } else {
            buttonCounts[button] = current - 1
        }
    }

    /** Le levier du stick ferme les microswitchs de la croix : un ou deux boutons DPAD à la fois. */
    fun updateArcadeDpad(direction: Stick) {
        val target = ArcadeStick.dpadButtons(ArcadeStick.dpad(direction))
        (arcadeDpadHeld - target).forEach { releaseButton(it) }
        (target - arcadeDpadHeld).forEach { pressButton(it) }
        arcadeDpadHeld = target
    }

    DisposableEffect(device) {
        onDispose {
            sender.submitSafetyRelease(emulator.releaseAll())
        }
    }

    val txCount by sender.txCount.collectAsState()
    var txPulse by remember { mutableStateOf(false) }
    LaunchedEffect(txCount) {
        if (txCount > 0L) {
            txPulse = true
            delay(110)
            txPulse = false
        }
    }

    val linkLabel = when (mode) {
        Mode.WIFI -> "UDP"
        Mode.BLUETOOTH -> "RFCOMM"
        Mode.USB -> "USB"
    }
    val modeLabel = when (mode) {
        Mode.WIFI -> "Wi-Fi"
        Mode.BLUETOOTH -> "Bluetooth"
        Mode.USB -> "USB"
    }
    val latencyText = latencyMs?.let { "${(it * 10).roundToInt() / 10.0} ms" } ?: "— ms"
    val cleanTargetName = targetName.substringBefore(" (").trim().ifEmpty { targetName }.take(14)

    val visualState = GamepadVisualState(
        device = device,
        heldButtons = heldButtons,
        leftStick = if (leftStickActive) leftStickDrag else leftStickAnim.value,
        rightStick = if (rightStickActive) rightStickDrag else rightStickAnim.value,
        leftTrigger = leftTrigger,
        rightTrigger = rightTrigger,
        targetName = cleanTargetName,
        modeLabel = modeLabel,
        linkLabel = linkLabel,
        latencyText = latencyText,
        connected = connected,
        reconnecting = reconnecting,
        batteryPercent = batteryPercent,
        isCharging = isCharging,
        isDemoMode = sender.isDemoMode,
        txPulse = txPulse,
        keyboardZonePressed = keyboardPressed,
        pcModeZonePressed = pcModePressed,
        customizeZonePressed = customizePressed,
        disconnectZonePressed = disconnectPressed,
        micActive = micActive,
        gameAudioActive = gameAudioActive,
        arcadeProfile = arcadeProfile,
        playstationPcMode = playstationPcMode,
    )

    GamepadSurface(
        state = visualState,
        mode = mode,
        notice = audioNotice,
        recoilDp = recoilOffset.value,
        chassisTiltX = tiltX.value,
        chassisTiltY = tiltY.value,
        layout = layoutConfig,
        comfortSettings = comfortSettings,
        showComfortPanel = showComfortPanel,
        editMode = editMode,
        selectedControl = selectedControl,
        modifier = modifier,
        onImpact = { dx, dy, strength -> triggerRecoil(dx, dy, strength) },
        onToggleEditMode = {
            val next = !editMode
            if (next) {
                buttonCounts.clear()
                heldButtons = emptySet()
                leftStickActive = false
                rightStickActive = false
                leftStickDrag = Offset.Zero
                rightStickDrag = Offset.Zero
                leftTrigger = 0f
                rightTrigger = 0f
                keyboardPressed = false
                customizePressed = false
                disconnectPressed = false
                sender.submit(emulator.releaseAll())
            } else {
                selectedControl = null
                showComfortPanel = false
                layoutStore.save(device, layoutConfig)
                comfortStore.save(comfortSettings)
            }
            editMode = next
        },
        onToggleComfortPanel = { showComfortPanel = !showComfortPanel },
        onUpdateComfortSettings = { updated ->
            comfortSettings = updated.normalized()
            comfortStore.save(comfortSettings)
        },
        onResetComfortSettings = {
            comfortSettings = comfortStore.reset()
        },
        onSelectControl = { selectedControl = it },
        onUpdateLayout = { updated, persist ->
            layoutConfig = updated
            if (persist) {
                layoutStore.save(device, updated)
            }
        },
        onResetLayout = {
            layoutConfig = GamepadLayoutConfig.EMPTY
            selectedControl = null
            layoutStore.reset(device)
        },
        onButtonDown = ::pressButton,
        onButtonUp = ::releaseButton,
        onStickChange = { isLeft, x, y, active ->
            // Chaque échantillon du stick part immédiatement, sans tampon qui écrase les
            // positions intermédiaires : un mouvement bref n'est jamais remplacé par le
            // centre ni par la position suivante.
            if (isLeft) {
                if (device == Device.ARCADE) {
                    updateArcadeDpad(if (active) Stick.of(x, y) else Stick.CENTER)
                }
                if (active) {
                    leftStickActive = true
                    leftStickDrag = Offset(x, y)
                    send(GamepadEvent.LeftStick(x, y))
                } else {
                    val last = leftStickDrag
                    leftStickActive = false
                    leftStickDrag = Offset.Zero
                    send(GamepadEvent.LeftStick(0f, 0f))
                    scope.launch {
                        leftStickAnim.snapTo(last)
                        leftStickAnim.animateTo(Offset.Zero, spring(dampingRatio = 0.48f, stiffness = 900f))
                    }
                }
            } else {
                if (active) {
                    rightStickActive = true
                    rightStickDrag = Offset(x, y)
                    send(GamepadEvent.RightStick(x, y))
                } else {
                    val last = rightStickDrag
                    rightStickActive = false
                    rightStickDrag = Offset.Zero
                    send(GamepadEvent.RightStick(0f, 0f))
                    scope.launch {
                        rightStickAnim.snapTo(last)
                        rightStickAnim.animateTo(Offset.Zero, spring(dampingRatio = 0.48f, stiffness = 900f))
                    }
                }
            }
        },
        onTriggerChange = { isLeft, value ->
            if (isLeft) {
                if (leftTrigger != value) {
                    leftTrigger = value
                    send(GamepadEvent.LeftTrigger(value))
                }
            } else {
                if (rightTrigger != value) {
                    rightTrigger = value
                    send(GamepadEvent.RightTrigger(value))
                }
            }
        },
        onKeyboardPressedChange = { keyboardPressed = it },
        onPcModePressedChange = { pcModePressed = it },
        onCustomizePressedChange = { customizePressed = it },
        onDisconnectPressedChange = { disconnectPressed = it },
        onOpenKeyboard = onOpenKeyboard,
        onTogglePcMode = {
            val next = playstationPcMode.toggled()
            if (onPlaystationPcModeToggle()) {
                showAudioNotice(next.noticeMessage)
            }
        },
        onDisconnect = onDisconnect,
        onToggleGameAudio = ::toggleGameAudio,
        onArcadeProfileToggle = { onArcadeProfileChange(arcadeProfile.toggled()) },
        onArcadeRedirect = onArcadeRedirect,
    )
}

@Composable
private fun GamepadSurface(
    state: GamepadVisualState,
    mode: Mode,
    notice: String? = null,
    recoilDp: Offset = Offset.Zero,
    chassisTiltX: Float = 0f,
    chassisTiltY: Float = 0f,
    layout: GamepadLayoutConfig = GamepadLayoutConfig.EMPTY,
    comfortSettings: ComfortSettings = ComfortSettings(),
    showComfortPanel: Boolean = false,
    editMode: Boolean = false,
    selectedControl: GamepadControlId? = null,
    modifier: Modifier = Modifier,
    onImpact: (dirX: Float, dirY: Float, strength: Float) -> Unit = { _, _, _ -> },
    onButtonDown: (GamepadButton) -> Unit = {},
    onButtonUp: (GamepadButton) -> Unit = {},
    onStickChange: (isLeft: Boolean, x: Float, y: Float, active: Boolean) -> Unit = { _, _, _, _ -> },
    onTriggerChange: (isLeft: Boolean, value: Float) -> Unit = { _, _ -> },
    onKeyboardPressedChange: (Boolean) -> Unit = {},
    onPcModePressedChange: (Boolean) -> Unit = {},
    onCustomizePressedChange: (Boolean) -> Unit = {},
    onDisconnectPressedChange: (Boolean) -> Unit = {},
    onOpenKeyboard: () -> Unit = {},
    onTogglePcMode: () -> Unit = {},
    onDisconnect: () -> Unit = {},
    onToggleGameAudio: () -> Unit = {},
    onToggleEditMode: () -> Unit = {},
    onToggleComfortPanel: () -> Unit = {},
    onUpdateComfortSettings: (ComfortSettings) -> Unit = {},
    onResetComfortSettings: () -> Unit = {},
    onSelectControl: (GamepadControlId?) -> Unit = {},
    onUpdateLayout: (GamepadLayoutConfig, persist: Boolean) -> Unit = { _, _ -> },
    onResetLayout: () -> Unit = {},
    onArcadeProfileToggle: () -> Unit = {},
    onArcadeRedirect: (ArcadeRedirectTarget) -> Unit = {},
) {
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val textMeasurer = rememberTextMeasurer()
    val haptics = rememberRrrHaptics()

    val cutoutPadding = WindowInsets.displayCutout.asPaddingValues()
    val safeLeftPx = with(density) { cutoutPadding.calculateLeftPadding(layoutDirection).toPx() }
    val safeRightPx = with(density) { cutoutPadding.calculateRightPadding(layoutDirection).toPx() }

    val shockwaves = remember { ShockwavePool() }
    val touchpadComet = remember { CometTrail() }
    var fxFrameTick by remember { mutableLongStateOf(0L) }
    var fxActive by remember { mutableStateOf(false) }

    // 60 fps frame driver — sleeps completely (0% CPU) when no shockwaves/comet are active
    // (L2/R2/LT/RT full-pull state is steady and never requires frame polling).
    LaunchedEffect(fxActive) {
        while (fxActive) {
            withFrameNanos {
                val now = SystemClock.uptimeMillis()
                fxFrameTick = now
                if (!shockwaves.hasActive(now) && !touchpadComet.hasActive(now)) {
                    fxActive = false
                }
            }
        }
    }

    val latestButtonDown = rememberUpdatedState(onButtonDown)
    val latestButtonUp = rememberUpdatedState(onButtonUp)
    val latestStickChange = rememberUpdatedState(onStickChange)
    val latestTrigger = rememberUpdatedState(onTriggerChange)
    val latestImpact = rememberUpdatedState(onImpact)
    val latestKbPressed = rememberUpdatedState(onKeyboardPressedChange)
    val latestPcModePressed = rememberUpdatedState(onPcModePressedChange)
    val latestCustPressed = rememberUpdatedState(onCustomizePressedChange)
    val latestDiscPressed = rememberUpdatedState(onDisconnectPressedChange)
    val latestOpenKb = rememberUpdatedState(onOpenKeyboard)
    val latestTogglePcMode = rememberUpdatedState(onTogglePcMode)
    val latestDisconnect = rememberUpdatedState(onDisconnect)
    val latestToggleGameAudio = rememberUpdatedState(onToggleGameAudio)
    val latestToggleEditMode = rememberUpdatedState(onToggleEditMode)
    val latestSelectControl = rememberUpdatedState(onSelectControl)
    val latestUpdateLayout = rememberUpdatedState(onUpdateLayout)
    val latestSelectedControl = rememberUpdatedState(selectedControl)
    val latestProfileToggle = rememberUpdatedState(onArcadeProfileToggle)
    val latestArcadeRedirect = rememberUpdatedState(onArcadeRedirect)
    val latestComfort = rememberUpdatedState(comfortSettings)

    // État de geste du mode Personnaliser, conservé entre les recompositions pour que
    // la sélection et le glissé à 1 doigt ne soient jamais interrompus.
    val editGesture = remember(state.device) { GamepadEditGestureState() }
    LaunchedEffect(selectedControl, editMode) {
        if (editGesture.selectedId != selectedControl) {
            editGesture.select(selectedControl)
        }
    }

    val profileAccent = when (state.device) {
        Device.XBOX -> GamepadPalette.XboxTeal
        Device.ARCADE -> GamepadPalette.ArcadeTeal
        Device.PS5 -> GamepadPalette.Ps5Blue
        else -> GamepadPalette.Ps4Cyan
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val recoilXPx = with(density) { recoilDp.x.dp.toPx() }
        val recoilYPx = with(density) { recoilDp.y.dp.toPx() }

        val viewport = remember(widthPx, heightPx, safeLeftPx, safeRightPx) {
            GamepadViewport.compute(widthPx, heightPx, safeLeftPx, safeRightPx)
        }
        val baseHitZones = remember(state.device, viewport) {
            when (state.device) {
                Device.XBOX -> buildXboxHitZones(viewport)
                Device.ARCADE -> buildArcadeHitZones()
                Device.PS5 -> buildPlayStationHitZones(viewport, isPs5 = true)
                else -> buildPlayStationHitZones(viewport, isPs5 = false)
            }
        }
        val controlGeometries = remember(state.device, viewport) {
            buildVisualControlGeometries(state.device, viewport)
        }
        val clampedLayout = remember(layout, controlGeometries, viewport) {
            layout.clampToViewport(controlGeometries, viewport)
        }
        val hitZones = remember(baseHitZones, controlGeometries, clampedLayout) {
            applyLayoutToHitZones(baseHitZones, controlGeometries, clampedLayout, state.device)
        }
        val latestHitZones = rememberUpdatedState(hitZones)
        val latestLayout = rememberUpdatedState(clampedLayout)

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = if (editMode) 0f else recoilXPx
                    translationY = if (editMode) 0f else recoilYPx
                    rotationX = if (editMode) 0f else chassisTiltX
                    rotationY = if (editMode) 0f else chassisTiltY
                    cameraDistance = 14f * density.density
                }
                .pointerInput(state.device, viewport, editMode, editGesture) {
                    if (editMode) {
                        val editPointers = LinkedHashMap<PointerId, Offset>()
                        var workingLayout = latestLayout.value

                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                if (editPointers.isEmpty()) workingLayout = latestLayout.value
                                val hadPointers = editPointers.isNotEmpty()
                                var firstDownPos: Offset? = null
                                for (change in event.changes) {
                                    val designPos = viewport.toDesign(change.position)
                                    if (change.pressed) {
                                        val isNew = change.id !in editPointers
                                        editPointers[change.id] = designPos
                                        change.consume()
                                        if (isNew && !hadPointers && firstDownPos == null) {
                                            firstDownPos = designPos
                                        }
                                    } else if (change.id in editPointers) {
                                        editPointers.remove(change.id)
                                        change.consume()
                                    }
                                }

                                if (firstDownPos != null) {
                                    val previousSelected = editGesture.selectedId
                                    val nextSelected = editGesture.onFirstPointerDown(
                                        designPos = firstDownPos,
                                        geometries = controlGeometries,
                                        layout = workingLayout,
                                    )
                                    if (nextSelected != previousSelected) {
                                        latestSelectControl.value(nextSelected)
                                        if (nextSelected != null) haptics.buttonPress()
                                    }
                                }

                                val updated = editGesture.onPointersUpdate(
                                    activePositions = editPointers.values.toList(),
                                    geometries = controlGeometries,
                                    layout = workingLayout,
                                    viewport = viewport,
                                )
                                if (updated != null) {
                                    workingLayout = updated
                                    latestUpdateLayout.value(updated, false)
                                } else if (editPointers.isEmpty() && editGesture.consumeDirty()) {
                                    latestUpdateLayout.value(workingLayout, true)
                                }
                            }
                        }
                    }

                    // Marges en unités design (1 dp = density px, 1 unité design = viewport.scale px).
                    val groupMargin = with(density) { 4.dp.toPx() } / viewport.scale
                    val palmMargin = with(density) { 14.dp.toPx() } / viewport.scale
                    val stickMaxOffset = with(density) { 18.dp.toPx() } / viewport.scale
                    val active = mutableMapOf<PointerId, ActiveTouch>()
                    awaitPointerEventScope {
                        while (true) {
                            val event = awaitPointerEvent()
                            val hitZonesNow = latestHitZones.value
                            val now = SystemClock.uptimeMillis()
                            event.changes.forEach { change ->
                                val designPos = viewport.toDesign(change.position)
                                if (change.pressed && change.id !in active) {
                                    val zone = SlideChord.claimZone(hitZonesNow, designPos, groupMargin)
                                    // Marge anti-paume : ne rejette que les contacts dans le vide
                                    // près du bord, jamais un appui réel sur Rond, Croix, Carré,
                                    // Triangle, une gâchette ou la barre inférieure.
                                    val firstContact = !change.previousPressed
                                    val inPalmMargin = firstContact && (
                                        designPos.x <= viewport.designMinX + palmMargin ||
                                            designPos.x >= viewport.designMaxX - palmMargin ||
                                            designPos.y >= viewport.designMaxY - palmMargin
                                        )
                                    when {
                                        inPalmMargin && zone == null -> {
                                            change.consume()
                                            active[change.id] = ActiveTouch.Rejected
                                        }
                                        zone == null -> Unit
                                        else -> {
                                            change.consume()
                                            val group = slideGroupOf(zone, state.device)
                                            if (group != null) {
                                                // ── Glissé multi-boutons cumulatif ──
                                                val chord = SlideChordState(group, zone)
                                                chord.begin(hitZonesNow)
                                                active[change.id] = ActiveTouch.Chord(chord)
                                                val zoneButton = when (zone) {
                                                    is HitZone.Button -> zone.button
                                                    is HitZone.RectButton -> zone.button
                                                    else -> null
                                                }
                                                when (group) {
                                                    SlideGroup.FACE, SlideGroup.MENU, SlideGroup.ARCADE -> {
                                                        if (zoneButton != null) {
                                                            chord.beginButton(zoneButton)
                                                            val accent = buttonAccent(zoneButton, state.device, profileAccent)
                                                            val center = when (zone) {
                                                                is HitZone.Button -> zone.center
                                                                else -> (zone as HitZone.RectButton).rect.center
                                                            }
                                                            val rad = when (zone) {
                                                                is HitZone.Button -> zone.radius * 0.90f
                                                                else -> minOf(
                                                                    (zone as HitZone.RectButton).rect.width,
                                                                    zone.rect.height,
                                                                ) * 0.56f
                                                            }
                                                            shockwaves.spawn(center, rad, accent, now)
                                                            fxActive = true
                                                            fxFrameTick = now
                                                            haptics.buttonPress()
                                                            val dirX = ((center.x - 500f) / 500f).coerceIn(-1f, 1f)
                                                            val dirY = ((center.y - 270f) / 270f).coerceIn(-1f, 1f)
                                                            latestImpact.value(dirX, dirY, 0.72f)
                                                            if (group == SlideGroup.ARCADE && isArcadeTrigger(zoneButton)) {
                                                                latestTrigger.value(zoneButton == GamepadButton.LT, 1f)
                                                            } else {
                                                                latestButtonDown.value(zoneButton)
                                                            }
                                                        }
                                                    }
                                                    SlideGroup.SHOULDER_LEFT, SlideGroup.SHOULDER_RIGHT -> {
                                                        when (zone) {
                                                            is HitZone.Trigger -> {
                                                                val progress = triggerProgress(designPos, zone.rect)
                                                                chord.beginTrigger(progress)
                                                                val rad = minOf(zone.rect.width, zone.rect.height) * 0.56f
                                                                shockwaves.spawn(zone.rect.center, rad, profileAccent, now)
                                                                fxActive = true
                                                                fxFrameTick = now
                                                                haptics.triggerRamp(progress)
                                                                latestImpact.value(
                                                                    if (zone.isLeft) -0.8f else 0.8f,
                                                                    -0.7f,
                                                                    0.45f + 0.55f * progress,
                                                                )
                                                                latestTrigger.value(zone.isLeft, progress)
                                                            }
                                                            is HitZone.RectButton -> {
                                                                if (zoneButton != null) {
                                                                    chord.beginButton(zoneButton)
                                                                    shockwaves.spawn(
                                                                        zone.rect.center,
                                                                        minOf(zone.rect.width, zone.rect.height) * 0.56f,
                                                                        profileAccent,
                                                                        now,
                                                                    )
                                                                    fxActive = true
                                                                    fxFrameTick = now
                                                                    haptics.shoulderPress()
                                                                    latestImpact.value(
                                                                        if (group == SlideGroup.SHOULDER_LEFT) -0.8f else 0.8f,
                                                                        -0.7f,
                                                                        0.6f,
                                                                    )
                                                                    latestButtonDown.value(zoneButton)
                                                                }
                                                            }
                                                            else -> Unit
                                                        }
                                                    }
                                                    SlideGroup.DPAD -> {
                                                        val dpadZone = zone as HitZone.Dpad
                                                        val mask = SlideChord.sectorMask(designPos, dpadZone)
                                                        chord.beginDpad(mask)
                                                        if (mask != 0) {
                                                            shockwaves.spawn(
                                                                designPos,
                                                                dpadZone.outerRadius * 0.30f,
                                                                profileAccent,
                                                                now,
                                                            )
                                                            fxActive = true
                                                            fxFrameTick = now
                                                            haptics.buttonPress()
                                                            latestImpact.value(
                                                                ((designPos.x - 500f) / 500f).coerceIn(-1f, 1f),
                                                                ((designPos.y - 270f) / 270f).coerceIn(-1f, 1f),
                                                                0.72f,
                                                            )
                                                            var m = mask
                                                            while (m != 0) {
                                                                val bit = m and -m
                                                                latestButtonDown.value(
                                                                    GamepadButton.entries[Integer.numberOfTrailingZeros(bit)],
                                                                )
                                                                m = m xor bit
                                                            }
                                                        }
                                                    }
                                                }
                                            } else {
                                                when (zone) {
                                                    is HitZone.Button -> {
                                                        val accent = buttonAccent(zone.button, state.device, profileAccent)
                                                        shockwaves.spawn(zone.center, zone.radius * 0.90f, accent, now)
                                                        fxActive = true
                                                        fxFrameTick = now
                                                        haptics.buttonPress()
                                                        val dirX = ((zone.center.x - 500f) / 500f).coerceIn(-1f, 1f)
                                                        val dirY = ((zone.center.y - 270f) / 270f).coerceIn(-1f, 1f)
                                                        latestImpact.value(dirX, dirY, 0.72f)
                                                        if (state.device == Device.ARCADE && isArcadeTrigger(zone.button)) {
                                                            latestTrigger.value(zone.button == GamepadButton.LT, 1f)
                                                        } else {
                                                            latestButtonDown.value(zone.button)
                                                        }
                                                        active[change.id] = ActiveTouch.Btn(zone.button)
                                                    }
                                                    is HitZone.RectButton -> {
                                                        val accent = buttonAccent(zone.button, state.device, profileAccent)
                                                        val isPad = zone.button == GamepadButton.TOUCHPAD
                                                        val rippleCenter = if (isPad) designPos else zone.rect.center
                                                        val rad = if (isPad) 24f else minOf(zone.rect.width, zone.rect.height) * 0.56f
                                                        shockwaves.spawn(rippleCenter, rad, accent, now)
                                                        fxActive = true
                                                        fxFrameTick = now
                                                        haptics.buttonPress()
                                                        if (isPad) {
                                                            touchpadComet.add(designPos, now)
                                                        }
                                                        latestButtonDown.value(zone.button)
                                                        active[change.id] = ActiveTouch.Btn(zone.button, isTouchpad = isPad)
                                                    }
                                                    is HitZone.Stick -> {
                                                        val anchor = if (state.device == Device.ARCADE) zone.center
                                                        else SlideChord.softStickAnchor(designPos, zone.center, stickMaxOffset)
                                                        val (rawX, rawY) = stickVector(designPos, zone, anchor, latestComfort.value)
                                                        val (sx, sy) = arcadeStick(state.device, rawX, rawY)
                                                        val mag = hypot(sx, sy)
                                                        shockwaves.spawn(zone.center, zone.radius * 0.60f, profileAccent, now)
                                                        fxActive = true
                                                        fxFrameTick = now
                                                        latestStickChange.value(zone.isLeft, sx, sy, true)
                                                        val exited = mag >= 0.08f
                                                        val hitEdge = mag >= 0.98f
                                                        if (hitEdge) haptics.stickEdgeHit()
                                                        else if (exited) haptics.stickDeadzoneExit()
                                                        active[change.id] = ActiveTouch.Stick(
                                                            zone = zone,
                                                            anchor = anchor,
                                                            travel = 0f,
                                                            lastPos = designPos,
                                                            deadzoneExited = exited,
                                                            edgeLatched = hitEdge,
                                                        )
                                                    }
                                                    is HitZone.OpenKeyboard -> {
                                                        haptics.buttonPress()
                                                        latestKbPressed.value(true)
                                                        active[change.id] = ActiveTouch.DockKeyboard(zone.rect)
                                                    }
                                                    is HitZone.TogglePcMode -> {
                                                        haptics.buttonPress()
                                                        latestPcModePressed.value(true)
                                                        active[change.id] = ActiveTouch.DockPcMode(zone.rect)
                                                    }
                                                    is HitZone.Customize -> {
                                                        haptics.buttonPress()
                                                        latestCustPressed.value(true)
                                                        active[change.id] = ActiveTouch.DockCustomize(zone.rect)
                                                    }
                                                    is HitZone.Disconnect -> {
                                                        haptics.buttonPress()
                                                        latestDiscPressed.value(true)
                                                        active[change.id] = ActiveTouch.DockDisconnect(zone.rect)
                                                    }
                                                    is HitZone.ToggleGameAudio -> {
                                                        haptics.buttonPress()
                                                        latestToggleGameAudio.value()
                                                        active[change.id] = ActiveTouch.AudioToggle
                                                    }
                                                    is HitZone.ToggleGameAudioRect -> {
                                                        haptics.buttonPress()
                                                        latestToggleGameAudio.value()
                                                        active[change.id] = ActiveTouch.AudioToggle
                                                    }
                                                    is HitZone.ToggleProfile -> {
                                                        haptics.buttonPress()
                                                        latestProfileToggle.value()
                                                        active[change.id] = ActiveTouch.AudioToggle
                                                    }
                                                    is HitZone.RedirectArcade -> {
                                                        haptics.buttonPress()
                                                        latestArcadeRedirect.value(zone.target)
                                                        active[change.id] = ActiveTouch.AudioToggle
                                                    }
                                                    else -> Unit
                                                }
                                            }
                                        }
                                    }
                                } else if (change.pressed && change.id in active) {
                                    change.consume()
                                    when (val t = active[change.id]) {
                                        is ActiveTouch.Btn -> {
                                            if (t.isTouchpad) {
                                                touchpadComet.add(designPos, now)
                                                fxActive = true
                                                fxFrameTick = now
                                            }
                                        }
                                        is ActiveTouch.Chord -> {
                                            val chord = t.state
                                            chord.move(
                                                designPos,
                                                hitZonesNow,
                                                effectiveSlideThreshold(latestComfort.value.slideThresholdScale),
                                            )
                                            // Retraits traités avant les ajouts : un glissement direct d'un
                                            // secteur du D-pad à un autre relâche l'ancien bouton avant
                                            // d'appuyer le nouveau, sans diagonale passagère.
                                            val removed = chord.removedMask
                                            if (removed != 0) {
                                                var m = removed
                                                while (m != 0) {
                                                    val bit = m and -m
                                                    val btn = GamepadButton.entries[Integer.numberOfTrailingZeros(bit)]
                                                    if (state.device == Device.ARCADE && isArcadeTrigger(btn)) {
                                                        latestTrigger.value(btn == GamepadButton.LT, 0f)
                                                    } else {
                                                        latestButtonUp.value(btn)
                                                    }
                                                    m = m xor bit
                                                }
                                                haptics.buttonRelease()
                                            }
                                            val added = chord.addedMask
                                            if (added != 0) {
                                                val firstBtn = GamepadButton.entries[Integer.numberOfTrailingZeros(added and -added)]
                                                val accent = buttonAccent(firstBtn, state.device, profileAccent)
                                                val rippleRadius = when (chord.group) {
                                                    SlideGroup.FACE -> 40f
                                                    SlideGroup.MENU -> 26f
                                                    SlideGroup.SHOULDER_LEFT, SlideGroup.SHOULDER_RIGHT -> 30f
                                                    SlideGroup.ARCADE -> 40f
                                                    SlideGroup.DPAD ->
                                                        (chord.claimed as HitZone.Dpad).outerRadius * 0.28f
                                                }
                                                shockwaves.spawn(designPos, rippleRadius, accent, now)
                                                fxActive = true
                                                fxFrameTick = now
                                                when (chord.group) {
                                                    SlideGroup.SHOULDER_LEFT, SlideGroup.SHOULDER_RIGHT ->
                                                        haptics.shoulderPress()
                                                    else -> haptics.buttonPress()
                                                }
                                                latestImpact.value(
                                                    ((designPos.x - 500f) / 500f).coerceIn(-1f, 1f),
                                                    ((designPos.y - 270f) / 270f).coerceIn(-1f, 1f),
                                                    0.72f,
                                                )
                                                var m = added
                                                while (m != 0) {
                                                    val bit = m and -m
                                                    val btn = GamepadButton.entries[Integer.numberOfTrailingZeros(bit)]
                                                    if (state.device == Device.ARCADE && isArcadeTrigger(btn)) {
                                                        latestTrigger.value(btn == GamepadButton.LT, 1f)
                                                    } else {
                                                        latestButtonDown.value(btn)
                                                    }
                                                    m = m xor bit
                                                }
                                            }
                                            if (chord.triggerChanged) {
                                                val isLeft = chord.group == SlideGroup.SHOULDER_LEFT
                                                val value = chord.triggerValue
                                                latestTrigger.value(isLeft, value)
                                                when {
                                                    chord.triggerEntered -> {
                                                        haptics.triggerSlideHit()
                                                        fxActive = true
                                                        fxFrameTick = now
                                                        latestImpact.value(if (isLeft) -0.8f else 0.8f, -0.7f, 1f)
                                                    }
                                                    chord.triggerExited -> haptics.buttonRelease()
                                                    else -> haptics.triggerRamp(value)
                                                }
                                            }
                                        }
                                        is ActiveTouch.Rejected -> Unit
                                        is ActiveTouch.Stick -> {
                                            val (rawX, rawY) = stickVector(designPos, t.zone, t.anchor, latestComfort.value)
                                            val (sx, sy) = arcadeStick(state.device, rawX, rawY)
                                            t.travel += (designPos - t.lastPos).getDistance()
                                            t.lastPos = designPos
                                            val mag = hypot(sx, sy)
                                            // Two-stage haptic detent: deadzone exit (0.08f) + outer ring (0.98f, re-armed < 0.90f)
                                            if (mag >= 0.08f && !t.deadzoneExited) {
                                                t.deadzoneExited = true
                                                haptics.stickDeadzoneExit()
                                            } else if (mag < 0.04f) {
                                                t.deadzoneExited = false
                                            }
                                            if (mag >= 0.98f && !t.edgeLatched) {
                                                t.edgeLatched = true
                                                haptics.stickEdgeHit()
                                                latestImpact.value(sx * 0.6f, sy * 0.6f, 0.45f)
                                            } else if (mag < 0.90f) {
                                                t.edgeLatched = false
                                            }
                                            latestStickChange.value(t.zone.isLeft, sx, sy, true)
                                        }
                                        is ActiveTouch.DockKeyboard -> {
                                            latestKbPressed.value(t.rect.contains(designPos))
                                        }
                                        is ActiveTouch.DockPcMode -> {
                                            latestPcModePressed.value(t.rect.contains(designPos))
                                        }
                                        is ActiveTouch.DockCustomize -> {
                                            latestCustPressed.value(t.rect.contains(designPos))
                                        }
                                        is ActiveTouch.DockDisconnect -> {
                                            latestDiscPressed.value(t.rect.contains(designPos))
                                        }
                                        ActiveTouch.AudioToggle -> Unit
                                        null -> Unit
                                    }
                                } else if (!change.pressed && change.id in active) {
                                    change.consume()
                                    when (val t = active.remove(change.id)) {
                                        is ActiveTouch.Btn -> {
                                            if (state.device == Device.ARCADE && isArcadeTrigger(t.button)) {
                                                latestTrigger.value(t.button == GamepadButton.LT, 0f)
                                            } else {
                                                latestButtonUp.value(t.button)
                                            }
                                            haptics.buttonRelease()
                                        }
                                        is ActiveTouch.Chord -> {
                                            val chord = t.state
                                            var m = chord.heldMask
                                            var any = false
                                            while (m != 0) {
                                                val bit = m and -m
                                                val btn = GamepadButton.entries[Integer.numberOfTrailingZeros(bit)]
                                                if (state.device == Device.ARCADE && isArcadeTrigger(btn)) {
                                                    latestTrigger.value(btn == GamepadButton.LT, 0f)
                                                } else {
                                                    latestButtonUp.value(btn)
                                                }
                                                m = m xor bit
                                                any = true
                                            }
                                            if (chord.triggerValue != 0f) {
                                                latestTrigger.value(chord.group == SlideGroup.SHOULDER_LEFT, 0f)
                                                any = true
                                            }
                                            if (any) haptics.buttonRelease()
                                        }
                                        ActiveTouch.Rejected -> Unit
                                        is ActiveTouch.Stick -> {
                                            // Aucun clic L3/R3/LS/RS au toucher des analogues :
                                            // seuls les boutons dédiés déclenchent ces clics.
                                            latestStickChange.value(t.zone.isLeft, 0f, 0f, false)
                                        }
                                        is ActiveTouch.DockKeyboard -> {
                                            latestKbPressed.value(false)
                                            if (t.rect.contains(designPos)) latestOpenKb.value()
                                        }
                                        is ActiveTouch.DockPcMode -> {
                                            latestPcModePressed.value(false)
                                            if (t.rect.contains(designPos)) latestTogglePcMode.value()
                                        }
                                        is ActiveTouch.DockCustomize -> {
                                            latestCustPressed.value(false)
                                            if (t.rect.contains(designPos)) latestToggleEditMode.value()
                                        }
                                        is ActiveTouch.DockDisconnect -> {
                                            latestDiscPressed.value(false)
                                            if (t.rect.contains(designPos)) latestDisconnect.value()
                                        }
                                        ActiveTouch.AudioToggle -> Unit
                                        null -> Unit
                                    }
                                }
                            }
                        }
                    }
                },
        ) {
            // Read frame tick so shockwaves & comet smoothly animate at 60 fps while active.
            val nowMs = fxFrameTick
            withTransform({
                translate(left = viewport.originX, top = viewport.originY)
                scale(scaleX = viewport.scale, scaleY = viewport.scale, pivot = Offset.Zero)
            }) {
                when (state.device) {
                    Device.XBOX -> drawXboxGamepad(viewport, state, textMeasurer, density, clampedLayout, controlGeometries)
                    Device.ARCADE -> drawArcadeGamepad(viewport, state, textMeasurer, density, clampedLayout, controlGeometries)
                    Device.PS5 -> drawPs5Gamepad(viewport, state, mode, textMeasurer, density, clampedLayout, controlGeometries)
                    else -> drawPs4Gamepad(viewport, state, mode, textMeasurer, density, clampedLayout, controlGeometries)
                }
                if (editMode) {
                    val dashed = PathEffect.dashPathEffect(floatArrayOf(8f, 6f), 0f)
                    for (id in GamepadControlId.entries) {
                        val rect = transformedBoundsOf(id, controlGeometries, clampedLayout) ?: continue
                        val isSelected = id == selectedControl
                        drawRoundRect(
                            color = if (isSelected) profileAccent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.04f),
                            topLeft = rect.topLeft,
                            size = rect.size,
                            cornerRadius = CornerRadius(14f),
                        )
                        drawRoundRect(
                            color = if (isSelected) profileAccent else Color.White.copy(alpha = 0.35f),
                            topLeft = rect.topLeft,
                            size = rect.size,
                            cornerRadius = CornerRadius(14f),
                            style = Stroke(width = if (isSelected) 2.6f else 1.4f, pathEffect = dashed),
                        )
                        if (isSelected) {
                            val handleR = 5.5f
                            listOf(rect.topLeft, rect.topRight, rect.bottomLeft, rect.bottomRight).forEach { corner ->
                                drawCircle(Color(0xFF0A0F16), handleR + 1.5f, corner)
                                drawCircle(profileAccent, handleR, corner)
                            }
                        }
                        val pct = (clampedLayout.transformOf(id).scale * 100f).roundToInt()
                        val badgeLabel = if (isSelected) "${id.label(state.device)} · ${pct}%" else id.label(state.device)
                        val labelY = (rect.top - 10f).coerceAtLeast(viewport.designMinY + 12f)
                        drawDesignText(
                            textMeasurer, density,
                            text = badgeLabel,
                            center = Offset(rect.center.x, labelY),
                            sizeUnits = if (isSelected) 11.5f else 9.5f,
                            color = if (isSelected) profileAccent else Color.White.copy(alpha = 0.72f),
                            weight = FontWeight.Bold,
                        )
                    }
                } else {
                    // Tactile comet ribbon across touchpad (zero-allocation ring buffer of 12 points / 240 ms)
                    touchpadComet.draw(this, profileAccent, maxStrokeWidth = 9f, nowMs = nowMs)
                    // Luminous shockwave rings + 90 ms white-tinted instant core flash
                    shockwaves.draw(this, nowMs = nowMs)
                }
            }
        }

        // Le bouton « Personnaliser » est désormais intégré directement dans la barre d'état du bas.
        if (editMode) {
            // Barre d'édition dédiée : sélection, curseur taille 0.70x..1.50x, Reset visible, OK
            val selectedScale = selectedControl?.let { clampedLayout.transformOf(it).scale } ?: 1f
            val pillShape = RoundedCornerShape(16.dp)
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp, start = 16.dp, end = 16.dp)
                    .clip(pillShape)
                    .background(Color(0xF0101620))
                    .border(1.2.dp, profileAccent.copy(alpha = 0.8f), pillShape)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = selectedControl?.let {
                        "${it.label(state.device)}  ${"%.2f".format(selectedScale)}x"
                    } ?: "Touchez une touche à déplacer",
                    color = Color.White,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
                if (selectedControl != null) {
                    val scaleStep = 0.05f
                    EditScaleStepButton(
                        label = "−",
                        accent = profileAccent,
                        contentDescription = "Réduire la taille de l'élément",
                        onClick = {
                            haptics.buttonPress()
                            onUpdateLayout(
                                latestLayout.value.adjustScale(selectedControl, -scaleStep, controlGeometries, viewport),
                                true,
                            )
                        },
                    )
                    Slider(
                        value = selectedScale,
                        onValueChange = { nextScale ->
                            val cur = latestLayout.value.transformOf(selectedControl)
                            val updated = latestLayout.value
                                .withTransform(selectedControl, cur.copy(scale = nextScale))
                                .clampToViewport(controlGeometries, viewport)
                            onUpdateLayout(updated, false)
                        },
                        onValueChangeFinished = {
                            onUpdateLayout(latestLayout.value, true)
                        },
                        valueRange = ControlTransform.MIN_SCALE..ControlTransform.MAX_SCALE,
                        modifier = Modifier
                            .width(120.dp)
                            .height(24.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = profileAccent,
                            activeTrackColor = profileAccent,
                            inactiveTrackColor = Color(0xFF334155),
                        ),
                    )
                    EditScaleStepButton(
                        label = "+",
                        accent = profileAccent,
                        contentDescription = "Agrandir la taille de l'élément",
                        onClick = {
                            haptics.buttonPress()
                            onUpdateLayout(
                                latestLayout.value.adjustScale(selectedControl, scaleStep, controlGeometries, viewport),
                                true,
                            )
                        },
                    )
                }
                Spacer(Modifier.width(2.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (showComfortPanel) Color(0xFF103042) else Color(0xFF16202C))
                        .border(1.2.dp, if (showComfortPanel) profileAccent else Color(0xFF475569), RoundedCornerShape(50))
                        .clickable {
                            haptics.buttonPress()
                            onToggleComfortPanel()
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "Confort",
                        color = if (showComfortPanel) profileAccent else Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xFF3A1A1F))
                        .border(1.2.dp, Color(0xFFFF6B6B), RoundedCornerShape(50))
                        .clickable {
                            haptics.buttonPress()
                            onResetLayout()
                        }
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "Reset",
                        color = Color(0xFFFF8A8A),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(profileAccent)
                        .clickable {
                            haptics.buttonPress()
                            onToggleEditMode()
                        }
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = "OK",
                        color = Color(0xFF071018),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }
            }

            if (showComfortPanel) {
                ComfortSettingsOverlay(
                    settings = comfortSettings,
                    accent = profileAccent,
                    onChange = onUpdateComfortSettings,
                    onReset = onResetComfortSettings,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 14.dp, start = 16.dp, end = 16.dp),
                )
            }
        }

        // Notice éphémère (auto-masquée par GamepadControl) : audio IP indisponible en BT.
        notice?.let { message ->
            Text(
                text = message,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 92.dp, start = 32.dp, end = 32.dp)
                    .background(Color(0xE6161B22), RoundedCornerShape(14.dp))
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                color = Color.White,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Bouton − / + de la barre d'édition pour ajuster la taille de l'élément sélectionné. */
@Composable
private fun EditScaleStepButton(
    label: String,
    accent: Color,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(50))
            .background(Color(0xFF1C2838))
            .border(1.2.dp, accent.copy(alpha = 0.85f), RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 14.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
    }
}

private sealed interface ActiveTouch {
    data class Btn(val button: GamepadButton, val isTouchpad: Boolean = false) : ActiveTouch
    data class Chord(val state: SlideChordState) : ActiveTouch
    data object Rejected : ActiveTouch
    data class Stick(
        val zone: HitZone.Stick,
        val anchor: Offset,
        var travel: Float,
        var lastPos: Offset,
        var deadzoneExited: Boolean,
        var edgeLatched: Boolean,
    ) : ActiveTouch
    data class DockKeyboard(val rect: Rect) : ActiveTouch
    data class DockPcMode(val rect: Rect) : ActiveTouch
    data class DockCustomize(val rect: Rect) : ActiveTouch
    data class DockDisconnect(val rect: Rect) : ActiveTouch
    data object AudioToggle : ActiveTouch
}

private fun isArcadeTrigger(button: GamepadButton): Boolean =
    button == GamepadButton.LT || button == GamepadButton.RT

/** Le levier du stick arcade est numérique (8 directions) ; les manettes gardent leurs sticks analogiques. */
private fun arcadeStick(device: Device, x: Float, y: Float): Pair<Float, Float> =
    if (device == Device.ARCADE) ArcadeStick.hold(x, y).let { it.x to it.y } else x to y

private fun buttonAccent(button: GamepadButton, device: Device, fallback: Color): Color {
    if (device == Device.ARCADE) {
        return when (button) {
            GamepadButton.X -> GamepadPalette.ArcadeX
            GamepadButton.Y -> GamepadPalette.ArcadeY
            GamepadButton.A -> GamepadPalette.ArcadeA
            GamepadButton.B -> GamepadPalette.ArcadeB
            GamepadButton.LB -> GamepadPalette.ArcadeLB
            GamepadButton.RB -> GamepadPalette.ArcadeRB
            GamepadButton.LT -> GamepadPalette.ArcadeLT
            GamepadButton.RT -> GamepadPalette.ArcadeRT
            GamepadButton.BACK, GamepadButton.START -> GamepadPalette.ArcadeTeal
            else -> fallback
        }
    }
    return if (device == Device.XBOX) {
        when (button) {
            GamepadButton.Y -> GamepadPalette.XboxY
            GamepadButton.B -> GamepadPalette.XboxB
            GamepadButton.A -> GamepadPalette.XboxA
            GamepadButton.X -> GamepadPalette.XboxX
            GamepadButton.GUIDE -> GamepadPalette.XboxGreen
            else -> fallback
        }
    } else {
        when (button) {
            GamepadButton.Y -> GamepadPalette.PsTriangle
            GamepadButton.B -> GamepadPalette.PsCircle
            GamepadButton.A -> GamepadPalette.PsCross
            GamepadButton.X -> GamepadPalette.PsSquare
            else -> fallback
        }
    }
}

private fun stickVector(
    p: Offset,
    zone: HitZone.Stick,
    anchor: Offset = zone.center,
    comfort: ComfortSettings = ComfortSettings(),
): Pair<Float, Float> {
    val maxR = (zone.radius * 0.62f * comfort.stickTravelScale).coerceAtLeast(1f)
    val dx = p.x - anchor.x
    val dy = p.y - anchor.y
    val dist = hypot(dx, dy)
    val clamped = if (dist > maxR) maxR / dist else 1f
    val rawX = ((dx * clamped) / maxR).coerceIn(-1f, 1f)
    val rawY = ((dy * clamped) / maxR).coerceIn(-1f, 1f) // +y is DOWN in InputState & RRR protocol
    val rawMag = hypot(rawX, rawY).coerceIn(0f, 1f)
    val curvedMag = applyStickResponseCurve(rawMag, comfort.deadzone, comfort.curveExponent)
    val scale = if (rawMag > 0f) curvedMag / rawMag else 0f
    return (rawX * scale).coerceIn(-1f, 1f) to (rawY * scale).coerceIn(-1f, 1f)
}

@Composable
private fun ComfortSettingsOverlay(
    settings: ComfortSettings,
    accent: Color,
    onChange: (ComfortSettings) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .clip(shape)
            .background(Color(0xF0101620))
            .border(1.1.dp, accent.copy(alpha = 0.7f), shape)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ComfortSliderItem("Zone morte", "${(settings.deadzone * 100).roundToInt()}%", settings.deadzone, 0f..ComfortSettings.MAX_DEADZONE, accent) {
            onChange(settings.copy(deadzone = it))
        }
        ComfortSliderItem("Courbe", "${"%.1f".format(settings.curveExponent)}", settings.curveExponent, ComfortSettings.MIN_CURVE_EXPONENT..ComfortSettings.MAX_CURVE_EXPONENT, accent) {
            onChange(settings.copy(curveExponent = it))
        }
        ComfortSliderItem("Course", "${(settings.stickTravelScale * 100).roundToInt()}%", settings.stickTravelScale, ComfortSettings.MIN_STICK_TRAVEL_SCALE..ComfortSettings.MAX_STICK_TRAVEL_SCALE, accent) {
            onChange(settings.copy(stickTravelScale = it))
        }
        ComfortSliderItem("Boutons", "${(settings.buttonSizeScale * 100).roundToInt()}%", settings.buttonSizeScale, ComfortSettings.MIN_BUTTON_SIZE_SCALE..ComfortSettings.MAX_BUTTON_SIZE_SCALE, accent) {
            onChange(settings.copy(buttonSizeScale = it))
        }
        ComfortSliderItem(
            "Glissé",
            "${(effectiveSlideThreshold(settings.slideThresholdScale) * 100).roundToInt()}%",
            settings.slideThresholdScale,
            ComfortSettings.MIN_SLIDE_THRESHOLD_SCALE..ComfortSettings.MAX_SLIDE_THRESHOLD_SCALE,
            accent,
        ) {
            onChange(settings.copy(slideThresholdScale = it))
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color(0xFF1F2937))
                .border(1.dp, accent.copy(alpha = 0.6f), RoundedCornerShape(50))
                .clickable(onClick = onReset)
                .padding(horizontal = 10.dp, vertical = 4.dp),
        ) {
            Text("Défaut", color = accent, fontSize = 10.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

@Composable
private fun ComfortSliderItem(
    label: String,
    valueText: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    accent: Color,
    onValueChange: (Float) -> Unit,
) {
    androidx.compose.foundation.layout.Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text("$label $valueText", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            modifier = Modifier.width(84.dp).height(20.dp),
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = Color(0xFF334155),
            ),
        )
    }
}

private fun sampleState(device: Device) = GamepadVisualState(
    device = device,
    heldButtons = emptySet(),
    leftStick = Offset.Zero,
    rightStick = Offset.Zero,
    leftTrigger = 0f,
    rightTrigger = 0f,
    targetName = "PC Windows",
    modeLabel = "Wi-Fi",
    linkLabel = "UDP",
    latencyText = when (device) {
        Device.PS4 -> "3 ms"
        Device.PS5 -> "2.4 ms"
        else -> "2 ms"
    },
    connected = true,
    batteryPercent = 88,
    isCharging = false,
)

@Preview(name = "PS4 Controller (Phone)", widthDp = 844, heightDp = 390)
@Composable
private fun PreviewPs4Phone() {
    GamepadSurface(state = sampleState(Device.PS4), mode = Mode.WIFI)
}

@Preview(name = "PS5 Controller (Phone)", widthDp = 844, heightDp = 390)
@Composable
private fun PreviewPs5Phone() {
    GamepadSurface(state = sampleState(Device.PS5), mode = Mode.WIFI)
}

@Preview(name = "Xbox Controller (Phone)", widthDp = 844, heightDp = 390)
@Composable
private fun PreviewXboxPhone() {
    GamepadSurface(state = sampleState(Device.XBOX), mode = Mode.WIFI)
}

@Preview(name = "Manette arcade (Phone)", widthDp = 844, heightDp = 390)
@Composable
private fun PreviewArcadePhone() {
    GamepadSurface(state = sampleState(Device.ARCADE), mode = Mode.WIFI)
}
