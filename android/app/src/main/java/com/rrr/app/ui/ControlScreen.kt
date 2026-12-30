package com.rrr.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.net.wifi.WifiManager
import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.RrrErrorCode
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
import com.rrr.app.connection.protocol.RrrSessionTransport
import com.rrr.app.emulation.InputState
import com.rrr.app.emulation.MouseEmulator
import com.rrr.app.ui.components.NeonBackground
import com.rrr.app.ui.control.ControlTab
import com.rrr.app.ui.control.GamepadControl
import com.rrr.app.ui.control.KeyboardControl
import com.rrr.app.ui.control.MouseControl
import com.rrr.app.ui.control.gamepad.ArcadeRedirectTarget
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrRed
import com.rrr.app.ui.theme.RrrText
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Intervalle du battement de vie de l'interface envoyé au transport (§7.3). */
private const val UI_HEARTBEAT_INTERVAL_MS = 100L

/**
 * Règle d'orientation pure : les manettes restent verrouillées en paysage,
 * tandis que les écrans clavier et souris autorisent Portrait et Paysage (avec bascule manuelle).
 */
object ControlOrientationPolicy {
    fun desiredOrientation(
        activeTab: ControlTab,
        forcedOrientation: Int? = null,
    ): Int = when (activeTab) {
        ControlTab.MOUSE, ControlTab.KEYBOARD ->
            forcedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        ControlTab.GAMEPAD -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    fun toggleOrientation(currentlyPortrait: Boolean): Int =
        if (currentlyPortrait) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT

    fun toggleMouseOrientation(currentlyPortrait: Boolean): Int =
        toggleOrientation(currentlyPortrait)
}

/**
 * Full-screen control host switching smoothly between Manette, Clavier, and Souris
 * with choreographed 200ms FastOutSlowInEasing + scaleIn(0.94f) transitions.
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
fun ControlScreen(
    initialDevice: Device,
    gamepadDevice: Device,
    mode: Mode,
    target: Target,
    transport: Transport,
    latencyMs: Double?,
    onSwitchDevice: (Device) -> Unit,
    onDisconnect: () -> Unit,
    onReconnect: () -> Unit = {},
    onUseXboxFallback: (() -> Unit)? = null,
    arcadeProfile: ArcadeProfile = ArcadeProfile.XBOX,
    onArcadeProfileChange: (ArcadeProfile) -> Unit = {},
    playstationPcMode: PlayStationPcMode = PlayStationPcMode.PLAYSTATION,
    switchingPcMode: Boolean = false,
    onPlaystationPcModeToggle: () -> Boolean = { false },
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val windowInfo = LocalWindowInfo.current
    val scope = rememberCoroutineScope()
    val sender = remember(transport) { ControlSender(transport, scope) }
    val mouseEmulator = remember(transport) { MouseEmulator() }
    val rrrTransport = transport as? RrrSessionTransport
    DisposableEffect(sender) {
        onDispose { sender.close() }
    }

    val connectionState by transport.state.collectAsState()
    val connected = connectionState is ConnectionState.Connected
    val reconnecting = connectionState is ConnectionState.Reconnecting
    val errorState = connectionState as? ConnectionState.Error

    var activeTab by remember { mutableStateOf(initialDevice.toControlTab()) }
    var desktopForcedOrientation by remember { mutableStateOf<Int?>(null) }

    fun releaseNeutralImmediately() {
        val neutral: InputState = when (activeTab) {
            ControlTab.GAMEPAD -> InputState.Gamepad()
            ControlTab.KEYBOARD -> InputState.Keyboard(emptySet())
            ControlTab.MOUSE -> mouseEmulator.releaseAll()
        }
        sender.submitSafetyRelease(neutral)
        rrrTransport?.sendSafetyNeutralImmediate()
    }

    // §7.3 : battement de vie de l'interface toutes les 100 ms.
    LaunchedEffect(sender, rrrTransport) {
        launch { sender.resendLoop() }
        if (rrrTransport != null) {
            while (isActive) {
                rrrTransport.reportUiHeartbeat()
                delay(UI_HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    // §7.3 : envoyer le neutre immédiatement à ON_PAUSE.
    DisposableEffect(lifecycleOwner, transport) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                releaseNeutralImmediately()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // §7.3 : envoyer le neutre immédiatement à la perte de focus fenêtre.
    LaunchedEffect(windowInfo.isWindowFocused) {
        if (!windowInfo.isWindowFocused) {
            releaseNeutralImmediately()
        }
    }

    // §7.3 : garder l'écran allumé pendant toute la session de contrôle et restaurer à la sortie.
    DisposableEffect(view) {
        val previousKeepScreenOn = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previousKeepScreenOn }
    }

    // §7.3 : WifiLock faible latence pendant toute la session (modèle GameAudioReceiver, audio intact).
    DisposableEffect(context, mode) {
        val lock = if (mode != Mode.BLUETOOTH) acquireControlWifiLock(context) else null
        onDispose { releaseControlWifiLock(lock) }
    }

    fun selectTab(tab: ControlTab) {
        val sessionIsGamepad = initialDevice in setOf(Device.XBOX, Device.ARCADE, Device.PS4, Device.PS5)
        if (tab == ControlTab.GAMEPAD) {
            desktopForcedOrientation = null
        }
        when {
            tab == ControlTab.GAMEPAD && !sessionIsGamepad -> onSwitchDevice(gamepadDevice)
            tab != ControlTab.GAMEPAD && sessionIsGamepad -> onSwitchDevice(Device.KEYBOARD)
            else -> activeTab = tab
        }
    }

    val handleDisconnect: () -> Unit = {
        releaseNeutralImmediately()
        scope.launch {
            transport.disconnect()
            onDisconnect()
        }
    }

    ManageControlOrientation(
        activeTab = activeTab,
        forcedOrientation = desktopForcedOrientation,
    )

    NeonBackground {
        Box(Modifier.fillMaxSize()) {
            AnimatedContent(
                targetState = activeTab,
                transitionSpec = {
                    val forward = targetState.ordinal >= initialState.ordinal
                    val enter = fadeIn(tween(200, easing = FastOutSlowInEasing)) +
                        scaleIn(initialScale = 0.94f, animationSpec = tween(200, easing = FastOutSlowInEasing)) +
                        slideInHorizontally(tween(200, easing = FastOutSlowInEasing)) { width -> if (forward) width / 18 else -width / 18 }
                    val exit = fadeOut(tween(130, easing = FastOutSlowInEasing)) +
                        scaleOut(targetScale = 0.96f, animationSpec = tween(130, easing = FastOutSlowInEasing)) +
                        slideOutHorizontally(tween(130, easing = FastOutSlowInEasing)) { width -> if (forward) -width / 22 else width / 22 }
                    enter togetherWith exit
                },
                modifier = Modifier.fillMaxSize(),
                label = "controlTabs",
            ) { tab ->
                when (tab) {
                    ControlTab.GAMEPAD -> GamepadControl(
                        device = gamepadDevice,
                        sender = sender,
                        targetName = target.name,
                        mode = mode,
                        latencyMs = latencyMs,
                        connected = connected,
                        reconnecting = reconnecting,
                        onOpenKeyboard = { selectTab(ControlTab.KEYBOARD) },
                        onDisconnect = handleDisconnect,
                        modifier = Modifier.fillMaxSize(),
                        targetAddress = target.address,
                        audioCredentialsProvider = { rrrTransport?.currentAudioCredentials() },
                        arcadeProfile = arcadeProfile,
                        onArcadeProfileChange = onArcadeProfileChange,
                        playstationPcMode = playstationPcMode,
                        onPlaystationPcModeToggle = onPlaystationPcModeToggle,
                        onArcadeRedirect = { redirectTarget ->
                            when (redirectTarget) {
                                ArcadeRedirectTarget.PS4 -> onSwitchDevice(Device.PS4)
                                ArcadeRedirectTarget.PS5 -> onSwitchDevice(Device.PS5)
                                ArcadeRedirectTarget.DESKTOP -> onSwitchDevice(Device.KEYBOARD)
                            }
                        },
                    )

                    ControlTab.KEYBOARD -> KeyboardControl(
                        transport = transport,
                        sender = sender,
                        mouseEmulator = mouseEmulator,
                        targetName = target.name,
                        mode = mode,
                        latencyMs = latencyMs,
                        connected = connected,
                        reconnecting = reconnecting,
                        onSelectTab = ::selectTab,
                        onDisconnect = handleDisconnect,
                        onToggleOrientation = { currentlyPortrait ->
                            desktopForcedOrientation = ControlOrientationPolicy.toggleOrientation(currentlyPortrait)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )

                    ControlTab.MOUSE -> MouseControl(
                        transport = transport,
                        sender = sender,
                        mouseEmulator = mouseEmulator,
                        targetName = target.name,
                        mode = mode,
                        latencyMs = latencyMs,
                        connected = connected,
                        reconnecting = reconnecting,
                        onSelectTab = ::selectTab,
                        onDisconnect = handleDisconnect,
                        onToggleOrientation = { currentlyPortrait ->
                            desktopForcedOrientation = ControlOrientationPolicy.toggleOrientation(currentlyPortrait)
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            // §10.3 : pastille discrète non bloquante pendant la reconnexion ou le changement de mode PC.
            if (reconnecting || switchingPcMode) {
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xDD1A160B))
                        .border(1.dp, Color(0xFFF5B84B), RoundedCornerShape(50))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Color(0xFFF5B84B)))
                    Text(
                        text = if (switchingPcMode) "Changement de mode…" else "Reconnexion…",
                        color = Color(0xFFF5B84B),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            } else if (errorState != null) {
                val driverMissing = errorState.error.code == RrrErrorCode.DRIVER_MISSING
                val isPsNativeMode = (gamepadDevice == Device.PS4 || gamepadDevice == Device.PS5) &&
                    playstationPcMode == PlayStationPcMode.PLAYSTATION
                val isArcadePs4 = gamepadDevice == Device.ARCADE && arcadeProfile == ArcadeProfile.PS4
                val canOfferXbox = driverMissing && onUseXboxFallback != null && (isPsNativeMode || isArcadePs4)
                val bannerText = when {
                    errorState.error.code == RrrErrorCode.PC_BUSY -> "PC déjà utilisé par un autre téléphone"
                    canOfferXbox -> "Profil ${if (gamepadDevice == Device.PS5) "PS5" else "PS4"} indisponible sur ce PC"
                    driverMissing -> "Pilote manette manquant (installez usbip-win2 sur le PC)"
                    else -> "Connexion interrompue"
                }
                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 10.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xEE241014))
                        .border(1.dp, RrrRed, RoundedCornerShape(50))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(RrrRed))
                    Text(
                        text = bannerText,
                        color = RrrText,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (canOfferXbox) {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFF103824))
                                .border(1.dp, Color(0xFF5CE69A), RoundedCornerShape(50))
                                .clickable { onUseXboxFallback?.invoke() }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "Jouer en profil Xbox",
                                color = Color(0xFF5CE69A),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Color(0xFF103042))
                                .border(1.dp, RrrCyan, RoundedCornerShape(50))
                                .clickable(onClick = onReconnect)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "Reconnecter",
                                color = RrrCyan,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun acquireControlWifiLock(context: Context): WifiManager.WifiLock? = runCatching {
    val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        ?: return@runCatching null
    val wifiMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        WifiManager.WIFI_MODE_FULL_LOW_LATENCY
    } else {
        @Suppress("DEPRECATION")
        WifiManager.WIFI_MODE_FULL_HIGH_PERF
    }
    wifiManager.createWifiLock(wifiMode, "rrr:control-low-latency").apply {
        setReferenceCounted(false)
        acquire()
    }
}.getOrNull()

private fun releaseControlWifiLock(lock: WifiManager.WifiLock?) {
    runCatching {
        if (lock != null && lock.isHeld) {
            lock.release()
        }
    }
}

private fun Device.toControlTab(): ControlTab = when (this) {
    Device.KEYBOARD -> ControlTab.KEYBOARD
    Device.MOUSE -> ControlTab.MOUSE
    Device.XBOX, Device.ARCADE, Device.PS4, Device.PS5 -> ControlTab.GAMEPAD
}

@Composable
private fun ManageControlOrientation(
    activeTab: ControlTab,
    forcedOrientation: Int?,
) {
    val activity = LocalContext.current.findActivity() ?: return
    val view = LocalView.current

    // Sauvegarde unique à l'entrée dans l'écran de contrôle, restauration garantie à la sortie.
    DisposableEffect(activity, view) {
        val previous = activity.requestedOrientation
        val controller = WindowCompat.getInsetsController(activity.window, view)
        val previousBehavior = controller.systemBarsBehavior
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            controller.show(WindowInsetsCompat.Type.systemBars())
            controller.systemBarsBehavior = previousBehavior
            activity.requestedOrientation = previous
        }
    }

    LaunchedEffect(activity, activeTab, forcedOrientation) {
        activity.requestedOrientation = ControlOrientationPolicy.desiredOrientation(
            activeTab = activeTab,
            forcedOrientation = forcedOrientation,
        )
    }
}

tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
