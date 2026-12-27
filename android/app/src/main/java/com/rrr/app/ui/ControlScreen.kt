package com.rrr.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
import com.rrr.app.emulation.MouseEmulator
import com.rrr.app.ui.components.NeonBackground
import com.rrr.app.ui.control.ControlTab
import com.rrr.app.ui.control.GamepadControl
import com.rrr.app.ui.control.KeyboardControl
import com.rrr.app.ui.control.MouseControl
import com.rrr.app.ui.control.gamepad.ArcadeRedirectTarget
import kotlinx.coroutines.launch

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
    arcadeProfile: ArcadeProfile = ArcadeProfile.XBOX,
    onArcadeProfileChange: (ArcadeProfile) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val sender = remember(transport) { ControlSender(transport, scope) }
    val mouseEmulator = remember(transport) { MouseEmulator() }
    LaunchedEffect(sender) { sender.resendLoop() }
    val connectionState by transport.state.collectAsState()
    val connected = connectionState is ConnectionState.Connected

    var activeTab by remember { mutableStateOf(initialDevice.toControlTab()) }
    var desktopForcedOrientation by remember { mutableStateOf<Int?>(null) }
    // Redirection directe depuis le stick arcade vers l'écran PS4 / PS5 sans couper la session.
    var redirectedGamepadDevice by remember { mutableStateOf<Device?>(null) }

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
                    device = redirectedGamepadDevice ?: gamepadDevice,
                    sender = sender,
                    targetName = target.name,
                    mode = mode,
                    latencyMs = latencyMs,
                    connected = connected,
                    onOpenKeyboard = { selectTab(ControlTab.KEYBOARD) },
                    onDisconnect = handleDisconnect,
                    modifier = Modifier.fillMaxSize(),
                    targetAddress = target.address,
                    arcadeProfile = arcadeProfile,
                    onArcadeProfileChange = onArcadeProfileChange,
                    onArcadeRedirect = { target ->
                        when (target) {
                            ArcadeRedirectTarget.PS4 -> {
                                redirectedGamepadDevice = Device.PS4
                                activeTab = ControlTab.GAMEPAD
                            }
                            ArcadeRedirectTarget.PS5 -> {
                                redirectedGamepadDevice = Device.PS5
                                activeTab = ControlTab.GAMEPAD
                            }
                            // Même PC appairé, sans écran de découverte ni code d'appairage :
                            // la session clavier/souris (desktop) est ouverte directement.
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
                    onSelectTab = ::selectTab,
                    onDisconnect = handleDisconnect,
                    onToggleOrientation = { currentlyPortrait ->
                        desktopForcedOrientation = ControlOrientationPolicy.toggleOrientation(currentlyPortrait)
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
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
