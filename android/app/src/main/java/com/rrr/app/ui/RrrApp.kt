package com.rrr.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.rrr.app.compatibility.CompatibilityMatrix
import com.rrr.app.compatibility.CompatibilityResult
import com.rrr.app.compatibility.IncompatibilityCode
import com.rrr.app.compatibility.Device
import com.rrr.app.compatibility.Mode
import com.rrr.app.connection.AndroidSavedTargetStore
import com.rrr.app.connection.PcDiscovery
import com.rrr.app.connection.PairingCodeReceiver
import com.rrr.app.connection.PlaceholderPcDiscovery
import com.rrr.app.connection.PlaceholderTransport
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
import com.rrr.app.connection.bluetooth.AndroidBluetoothDiscovery
import com.rrr.app.connection.protocol.RrrSessionTransport
import com.rrr.app.ui.components.NeonBackground
import com.rrr.app.ui.control.XboxFallbackStore
import com.rrr.app.ui.screens.ConnectingScreen
import com.rrr.app.ui.screens.DeviceSelectScreen
import com.rrr.app.ui.screens.ModeSelectScreen
import com.rrr.app.ui.screens.TargetSelectScreen
import com.rrr.app.ui.theme.RrrCyan
import com.rrr.app.ui.theme.RrrSurface
import com.rrr.app.ui.theme.RrrText
import com.rrr.app.ui.theme.RrrTextDim
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

@OptIn(ExperimentalAnimationApi::class)
@Composable
fun RrrApp(
    checker: CompatibilityMatrix = remember { CompatibilityMatrix() },
    transport: Transport = remember { PlaceholderTransport() },
    discovery: PcDiscovery = remember { PlaceholderPcDiscovery() },
    bluetoothDiscovery: PcDiscovery? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val savedTargetStore = remember(context) { AndroidSavedTargetStore(context) }
    val xboxFallbackStore = remember(context) { XboxFallbackStore(context) }
    // Découverte dédiée Bluetooth (appareils appariés) : distincte de la découverte UDP/IPv4.
    val activeBluetoothDiscovery =
        bluetoothDiscovery ?: remember(context) { AndroidBluetoothDiscovery(context) }

    var route by remember { mutableStateOf<Route>(Route.DeviceSelect) }
    var incompatibility by remember { mutableStateOf<CompatibilityResult.Incompatible?>(null) }
    var savedTargetError by remember { mutableStateOf<String?>(null) }
    var activeSessionTransport by remember { mutableStateOf<Transport>(transport) }
    var pendingConnect by remember { mutableStateOf<Triple<Device, Mode, Target>?>(null) }
    var selectedGamepadDevice by remember { mutableStateOf(Device.XBOX) }
    var arcadeProfile by remember { mutableStateOf(ArcadeProfile.XBOX) }
    var playstationPcMode by remember { mutableStateOf(PlayStationPcMode.PLAYSTATION) }
    var switchingControlDevice by remember { mutableStateOf(false) }
    val noLatency = remember { MutableStateFlow<Double?>(null) }
    val latencyMs by ((activeSessionTransport as? RrrSessionTransport)?.latencyMs ?: noLatency)
        .collectAsState()

    fun closeOwnedTransportIfNeeded(old: Transport) {
        if (old !== transport && old is AutoCloseable) {
            runCatching { old.close() }
        }
    }

    fun startSession(device: Device, mode: Mode, target: Target) {
        var effectiveArcadeProfile = arcadeProfile
        var effectivePsPcMode = playstationPcMode
        if (device == Device.PS4 || device == Device.PS5) {
            // Garde l'habillage visuel PS4 / PS5 et applique le mode PC mémorisé pour ce PC.
            effectivePsPcMode = xboxFallbackStore.pcModeFor(target)
            playstationPcMode = effectivePsPcMode
        } else if (device == Device.ARCADE && arcadeProfile == ArcadeProfile.PS4 &&
            xboxFallbackStore.prefersXboxFallback(target)
        ) {
            effectiveArcadeProfile = ArcadeProfile.XBOX
            arcadeProfile = ArcadeProfile.XBOX
        }
        if (device in setOf(Device.XBOX, Device.ARCADE, Device.PS4, Device.PS5)) {
            selectedGamepadDevice = device
        }
        val previous = activeSessionTransport
        val next = TransportProvider.create(
            context = context,
            device = device,
            mode = mode,
            target = target,
            fallbackTransport = transport,
            arcadeProfile = effectiveArcadeProfile,
            playstationPcMode = effectivePsPcMode,
        )
        activeSessionTransport = next
        if (previous !== next) {
            closeOwnedTransportIfNeeded(previous)
        }
        route = Route.Connecting(device, mode, target)
    }

    fun switchControlDevice(device: Device, mode: Mode, target: Target) {
        if (switchingControlDevice) return
        switchingControlDevice = true
        scope.launch {
            try {
                try {
                    activeSessionTransport.disconnect()
                } catch (exception: kotlinx.coroutines.CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    println("RRR device switch disconnect failed: ${exception.message}")
                }
                startSession(device, mode, target)
            } finally {
                switchingControlDevice = false
            }
        }
    }

    /** §10.3 : reconnexion manuelle sans quitter l'écran de contrôle. */
    fun reconnectInPlace(target: Target) {
        scope.launch {
            runCatching { activeSessionTransport.connect(target) }
        }
    }

    /**
     * Bascule immédiatement « Mode PC : PlayStation » ↔ « Mode PC : Xbox » sur les écrans
     * PS4 et PS5 : ferme et libère l'ancien périphérique VIIPER (CLOSE 0x00), mémorise le
     * mode par PC, puis rouvre la session sur place sans repasser par la découverte ni
     * redemander le code à 6 chiffres.
     */
    fun switchPlayStationPcMode(visualDevice: Device, mode: Mode, target: Target): Boolean {
        if (switchingControlDevice) return false
        switchingControlDevice = true
        val nextMode = playstationPcMode.toggled()
        xboxFallbackStore.setPcMode(target, nextMode)
        playstationPcMode = nextMode
        scope.launch {
            try {
                val previous = activeSessionTransport
                try {
                    previous.disconnect()
                } catch (exception: kotlinx.coroutines.CancellationException) {
                    throw exception
                } catch (exception: Exception) {
                    println("RRR PC mode switch disconnect failed: ${exception.message}")
                }
                val nextTransport = TransportProvider.create(
                    context = context,
                    device = visualDevice,
                    mode = mode,
                    target = target,
                    fallbackTransport = transport,
                    arcadeProfile = arcadeProfile,
                    playstationPcMode = nextMode,
                )
                activeSessionTransport = nextTransport
                if (previous !== nextTransport) {
                    closeOwnedTransportIfNeeded(previous)
                }
                runCatching { nextTransport.connect(target) }
            } finally {
                switchingControlDevice = false
            }
        }
        return true
    }

    /** §6.7 : mémorise le repli Xbox pour ce PC et rouvre aussitôt en profil Xbox. */
    fun applyXboxFallback(device: Device, mode: Mode, target: Target) {
        when (device) {
            Device.ARCADE -> {
                xboxFallbackStore.setXboxFallback(target, true)
                arcadeProfile = ArcadeProfile.XBOX
                switchControlDevice(Device.ARCADE, mode, target)
            }
            Device.PS4, Device.PS5 -> {
                xboxFallbackStore.setPcMode(target, PlayStationPcMode.XBOX)
                playstationPcMode = PlayStationPcMode.XBOX
                switchControlDevice(device, mode, target)
            }
            else -> {
                selectedGamepadDevice = Device.XBOX
                switchControlDevice(Device.XBOX, mode, target)
            }
        }
    }

    /** Le sélecteur XBOX / PS4 du stick change le profil exposé au PC : on rouvre la session. */
    fun switchArcadeProfile(profile: ArcadeProfile, mode: Mode, target: Target) {
        if (profile == arcadeProfile) return
        arcadeProfile = profile
        switchControlDevice(Device.ARCADE, mode, target)
    }

    fun completePendingConnect(
        permissionGranted: Boolean,
        deniedPermission: IncompatibilityCode,
    ) {
        val pending = pendingConnect ?: return
        pendingConnect = null
        if (permissionGranted) {
            startSession(pending.first, pending.second, pending.third)
        } else {
            incompatibility = CompatibilityResult.Incompatible(
                deniedPermission,
            )
        }
    }

    val localNetworkPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        completePendingConnect(granted, IncompatibilityCode.LOCAL_NETWORK_PERMISSION)
    }

    val btPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        completePendingConnect(granted, IncompatibilityCode.BLUETOOTH_PERMISSION)
    }

    fun requestConnect(device: Device, mode: Mode, target: Target) {
        val needsLocalNetwork =
            mode in setOf(Mode.WIFI, Mode.USB) &&
                !target.isDemo &&
                Build.VERSION.SDK_INT >= 37 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) !=
                PackageManager.PERMISSION_GRANTED
        val needsBtConnect =
            mode == Mode.BLUETOOTH &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
                PackageManager.PERMISSION_GRANTED
        if (needsLocalNetwork) {
            pendingConnect = Triple(device, mode, target)
            localNetworkPermissionLauncher.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else if (needsBtConnect) {
            pendingConnect = Triple(device, mode, target)
            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            startSession(device, mode, target)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            closeOwnedTransportIfNeeded(activeSessionTransport)
        }
    }

    fun goBack() {
        route = when (val current = route) {
            Route.DeviceSelect -> Route.DeviceSelect
            is Route.ModeSelect -> Route.DeviceSelect
            is Route.TargetSelect -> Route.ModeSelect(current.device)
            is Route.Connecting -> {
                scope.launch { activeSessionTransport.disconnect() }
                Route.TargetSelect(current.device, current.mode)
            }
            is Route.Control -> {
                scope.launch { activeSessionTransport.disconnect() }
                closeOwnedTransportIfNeeded(activeSessionTransport)
                activeSessionTransport = transport
                Route.DeviceSelect
            }
        }
    }

    BackHandler(enabled = route != Route.DeviceSelect) { goBack() }

    NeonBackground {
        AnimatedContent(
            targetState = route,
            transitionSpec = {
                (fadeIn(tween(160)) + slideInHorizontally(tween(190)) { it / 16 }) togetherWith fadeOut(tween(110))
            },
            modifier = Modifier.fillMaxSize(),
            label = "routes",
        ) { current ->
            when (current) {
                Route.DeviceSelect -> DeviceSelectScreen(
                    onSelect = { device -> route = Route.ModeSelect(device) },
                )

                is Route.ModeSelect -> ModeSelectScreen(
                    device = current.device,
                    checker = checker,
                    onBack = { route = Route.DeviceSelect },
                    onContinue = { mode -> route = Route.TargetSelect(current.device, mode) },
                )

                is Route.TargetSelect -> TargetSelectScreen(
                    device = current.device,
                    mode = current.mode,
                    discovery = discovery,
                    bluetoothDiscovery = activeBluetoothDiscovery,
                    savedTargetStore = savedTargetStore,
                    onBack = { route = Route.ModeSelect(current.device) },
                    onSelect = { target ->
                        when (val result = checker.check(current.device, current.mode)) {
                            CompatibilityResult.Compatible -> requestConnect(current.device, current.mode, target)
                            is CompatibilityResult.Incompatible -> incompatibility = result
                        }
                    },
                )

                is Route.Connecting -> {
                    val isPsNative = (current.device == Device.PS4 || current.device == Device.PS5) &&
                        playstationPcMode == PlayStationPcMode.PLAYSTATION
                    val canOfferXbox = isPsNative ||
                        (current.device == Device.ARCADE && arcadeProfile == ArcadeProfile.PS4)
                    val pcModeLabel = if (current.device == Device.PS4 || current.device == Device.PS5) {
                        playstationPcMode.pillLabel
                    } else {
                        null
                    }
                    ConnectingScreen(
                        device = current.device,
                        mode = current.mode,
                        target = current.target,
                        transport = activeSessionTransport,
                        onBack = {
                            scope.launch { activeSessionTransport.disconnect() }
                            closeOwnedTransportIfNeeded(activeSessionTransport)
                            activeSessionTransport = transport
                            route = Route.TargetSelect(current.device, current.mode)
                        },
                        onSubmitPairingCode =
                            (activeSessionTransport as? PairingCodeReceiver)?.let { receiver ->
                                receiver::submitPairingCode
                            },
                        onUseXboxFallback = if (canOfferXbox) {
                            { applyXboxFallback(current.device, current.mode, current.target) }
                        } else {
                            null
                        },
                        pcModeLabel = pcModeLabel,
                        onConnected = {
                            scope.launch {
                                try {
                                    savedTargetStore.save(current.target)
                                } catch (exception: kotlinx.coroutines.CancellationException) {
                                    throw exception
                                } catch (exception: Exception) {
                                    savedTargetError = exception.message ?: "Impossible d'enregistrer ce PC."
                                }
                                route = Route.Control(current.device, current.mode, current.target)
                            }
                        },
                    )
                }

                is Route.Control -> {
                    val isPsNative = (selectedGamepadDevice == Device.PS4 || selectedGamepadDevice == Device.PS5) &&
                        playstationPcMode == PlayStationPcMode.PLAYSTATION
                    val canOfferXbox = isPsNative ||
                        (selectedGamepadDevice == Device.ARCADE && arcadeProfile == ArcadeProfile.PS4)
                    ControlScreen(
                        initialDevice = current.device,
                        gamepadDevice = selectedGamepadDevice,
                        mode = current.mode,
                        target = current.target,
                        transport = activeSessionTransport,
                        latencyMs = latencyMs,
                        onSwitchDevice = { device ->
                            switchControlDevice(device, current.mode, current.target)
                        },
                        onReconnect = { reconnectInPlace(current.target) },
                        onUseXboxFallback = if (canOfferXbox) {
                            { applyXboxFallback(selectedGamepadDevice, current.mode, current.target) }
                        } else {
                            null
                        },
                        arcadeProfile = arcadeProfile,
                        onArcadeProfileChange = { profile ->
                            switchArcadeProfile(profile, current.mode, current.target)
                        },
                        playstationPcMode = playstationPcMode,
                        switchingPcMode = switchingControlDevice,
                        onPlaystationPcModeToggle = {
                            if (selectedGamepadDevice == Device.PS4 || selectedGamepadDevice == Device.PS5) {
                                switchPlayStationPcMode(selectedGamepadDevice, current.mode, current.target)
                            } else {
                                false
                            }
                        },
                        onDisconnect = {
                            scope.launch {
                                activeSessionTransport.disconnect()
                                closeOwnedTransportIfNeeded(activeSessionTransport)
                                activeSessionTransport = transport
                                route = Route.DeviceSelect
                            }
                        },
                    )
                }
            }
        }

        incompatibility?.let { result ->
            AlertDialog(
                onDismissRequest = {
                    incompatibility = null
                    (route as? Route.TargetSelect)?.let { route = Route.ModeSelect(it.device) }
                },
                containerColor = RrrSurface,
                title = {
                    Text(text = "Connexion impossible", color = RrrText, fontWeight = FontWeight.Bold)
                },
                text = {
                    Text(text = result.message, color = RrrTextDim, fontSize = 14.sp)
                },
                confirmButton = {
                    TextButton(onClick = {
                        incompatibility = null
                        (route as? Route.TargetSelect)?.let { route = Route.ModeSelect(it.device) }
                    }) {
                        Text(
                            text = "Choisir un autre mode",
                            color = RrrCyan,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                },
            )
        }

        savedTargetError?.let { message ->
            AlertDialog(
                onDismissRequest = { savedTargetError = null },
                containerColor = RrrSurface,
                title = {
                    Text(text = "PC non enregistré", color = RrrText, fontWeight = FontWeight.Bold)
                },
                text = { Text(text = message, color = RrrTextDim, fontSize = 14.sp) },
                confirmButton = {
                    TextButton(onClick = { savedTargetError = null }) {
                        Text(text = "Compris", color = RrrCyan, fontWeight = FontWeight.SemiBold)
                    }
                },
            )
        }
    }
}
