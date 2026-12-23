package com.rrr.app.connection.hid

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.rrr.app.connection.ConnectionState
import com.rrr.app.connection.Device
import com.rrr.app.connection.InputState
import com.rrr.app.connection.RrrError
import com.rrr.app.connection.RrrErrorCode
import com.rrr.app.connection.Target
import com.rrr.app.connection.Transport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class BluetoothHidDeviceTransport(
    context: Context,
    private val deviceType: Device,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) : Transport, AutoCloseable {
    private val appContext = context.applicationContext
    private val reportEncoder = HidReportEncoder(deviceType)
    private val callbackExecutor: ExecutorService = Executors.newSingleThreadExecutor()
    private val mutableState = MutableStateFlow<ConnectionState>(
        ConnectionState.Disconnected,
    )
    private val closed = AtomicBoolean(false)
    private var adapter: BluetoothAdapter? = null
    private var hidDevice: BluetoothHidDevice? = null
    private var remoteDevice: BluetoothDevice? = null
    private var registrationSignal: CompletableDeferred<Boolean>? = null
    private var connectionSignal: CompletableDeferred<Boolean>? = null
    private var profileSignal: CompletableDeferred<BluetoothHidDevice>? = null

    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    private val callback = object : BluetoothHidDevice.Callback() {
        override fun onAppStatusChanged(
            pluggedDevice: BluetoothDevice?,
            registered: Boolean,
        ) {
            registrationSignal?.let { signal ->
                if (!signal.isCompleted) {
                    signal.complete(registered)
                }
            }
            if (!registered && mutableState.value == ConnectionState.Connected) {
                mutableState.value = ConnectionState.Error(
                    RrrError(RrrErrorCode.BT_HID_UNAVAILABLE, retryable = true),
                )
            }
        }

        override fun onConnectionStateChanged(device: BluetoothDevice?, connectionState: Int) {
            val target = remoteDevice
            if (target == null || device?.address != target.address) {
                return
            }
            when (connectionState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    mutableState.value = ConnectionState.Connected
                    connectionSignal?.let { if (!it.isCompleted) it.complete(true) }
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    if (mutableState.value != ConnectionState.Disconnected) {
                        mutableState.value = ConnectionState.Disconnected
                    }
                    connectionSignal?.let { if (!it.isCompleted) it.complete(false) }
                }
            }
        }
    }

    override suspend fun connect(target: Target) {
        check(!closed.get()) { "Bluetooth HID transport is closed" }
        check(mutableState.value == ConnectionState.Disconnected) {
            "Bluetooth HID transport is already connecting or connected"
        }
        reportEncoder.reset()
        mutableState.value = ConnectionState.Connecting

        try {
            requireBluetoothConnectPermission()
            val bluetoothManager = appContext.getSystemService(BluetoothManager::class.java)
                ?: throw BluetoothUnavailableException("Bluetooth service is unavailable")
            val currentAdapter = bluetoothManager.adapter
                ?: throw BluetoothUnavailableException("Bluetooth is unavailable on this phone")
            if (!currentAdapter.isEnabled) {
                throw BluetoothUnavailableException("Bluetooth is disabled")
            }
            adapter = currentAdapter
            remoteDevice = currentAdapter.getRemoteDevice(target.address)

            val profile = awaitProfile(currentAdapter)
            hidDevice = profile
            registrationSignal = CompletableDeferred()
            val settings = sdpSettings()
            if (!profile.registerApp(settings, null, null, callbackExecutor, callback)) {
                throw IOException("Android rejected Bluetooth HID app registration")
            }
            val registered = withTimeout(timeoutMillis) {
                registrationSignal?.await() ?: false
            }
            if (!registered) {
                throw IOException("Bluetooth HID app registration failed")
            }

            connectionSignal = CompletableDeferred()
            val remote = checkNotNull(remoteDevice)
            if (!profile.connect(remote)) {
                throw IOException("Android could not start the Bluetooth HID connection")
            }
            val connected = withTimeout(timeoutMillis) {
                connectionSignal?.await() ?: false
            }
            if (!connected) {
                throw IOException("Bluetooth HID connection was rejected")
            }
        } catch (exception: TimeoutCancellationException) {
            setConnectionError(RrrErrorCode.TIMEOUT)
            throw exception
        } catch (exception: CancellationException) {
            registrationSignal?.cancel(exception)
            connectionSignal?.cancel(exception)
            mutableState.value = ConnectionState.Disconnected
            throw exception
        } catch (exception: SecurityException) {
            setConnectionError(RrrErrorCode.BLUETOOTH_UNAVAILABLE)
            throw exception
        } catch (exception: BluetoothUnavailableException) {
            setConnectionError(RrrErrorCode.BLUETOOTH_UNAVAILABLE)
            throw exception
        } catch (exception: IllegalArgumentException) {
            setConnectionError(RrrErrorCode.BLUETOOTH_UNAVAILABLE)
            throw exception
        } catch (exception: IOException) {
            setConnectionError(RrrErrorCode.BT_HID_UNAVAILABLE)
            throw exception
        } catch (exception: IllegalStateException) {
            setConnectionError(RrrErrorCode.BT_HID_UNAVAILABLE)
            throw exception
        }
    }

    @SuppressLint("MissingPermission")
    override suspend fun send(input: InputState) {
        check(mutableState.value == ConnectionState.Connected) {
            "Bluetooth HID transport is not connected"
        }
        requireBluetoothConnectPermission()
        val report = reportEncoder.encode(input)
        val profile = checkNotNull(hidDevice) { "Bluetooth HID profile is unavailable" }
        val remote = checkNotNull(remoteDevice) { "Bluetooth HID target is unavailable" }
        val accepted = withContext(Dispatchers.IO) {
            profile.sendReport(remote, report.reportId, report.data)
        }
        if (!accepted) {
            throw IOException("Android did not accept the Bluetooth HID report")
        }
        reportEncoder.markSent(report)
    }

    @SuppressLint("MissingPermission")
    override suspend fun disconnect() {
        requireBluetoothConnectPermission()
        val profile = hidDevice
        val remote = remoteDevice
        var releaseFailed = false
        try {
            if (profile != null && remote != null) {
                if (mutableState.value == ConnectionState.Connected) {
                    val releaseReport = reportEncoder.releaseAll()
                    releaseFailed = !withContext(Dispatchers.IO) {
                        profile.sendReport(remote, releaseReport.reportId, releaseReport.data)
                    }
                    if (!releaseFailed) {
                        reportEncoder.markSent(releaseReport)
                    }
                }
            }
        } finally {
            try {
                if (profile != null && remote != null) {
                    profile.disconnect(remote)
                    profile.unregisterApp()
                }
            } finally {
                try {
                    closeProfileProxy()
                } finally {
                    remoteDevice = null
                    registrationSignal = null
                    connectionSignal = null
                    profileSignal?.cancel(CancellationException("Bluetooth HID transport disconnected"))
                    profileSignal = null
                    reportEncoder.reset()
                    mutableState.value = ConnectionState.Disconnected
                }
            }
        }
        if (releaseFailed) {
            throw IOException("Android did not accept the Bluetooth HID release report")
        }
    }

    @SuppressLint("MissingPermission")
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            try {
                requireBluetoothConnectPermission()
                val profile = hidDevice
                val remote = remoteDevice
                if (profile != null && remote != null) {
                    try {
                        if (mutableState.value == ConnectionState.Connected) {
                            val releaseReport = reportEncoder.releaseAll()
                            if (!profile.sendReport(remote, releaseReport.reportId, releaseReport.data)) {
                                throw IOException("Android did not accept the Bluetooth HID release report")
                            }
                            reportEncoder.markSent(releaseReport)
                        }
                    } finally {
                        profile.disconnect(remote)
                        profile.unregisterApp()
                    }
                }
            } finally {
                try {
                    closeProfileProxy()
                } finally {
                    callbackExecutor.shutdown()
                    remoteDevice = null
                    registrationSignal = null
                    connectionSignal = null
                    profileSignal?.cancel(CancellationException("Bluetooth HID transport closed"))
                    profileSignal = null
                    reportEncoder.reset()
                    mutableState.value = ConnectionState.Disconnected
                }
            }
        }
    }

    private suspend fun awaitProfile(currentAdapter: BluetoothAdapter): BluetoothHidDevice {
        val signal = CompletableDeferred<BluetoothHidDevice>()
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (profile == BluetoothProfile.HID_DEVICE && proxy is BluetoothHidDevice) {
                    hidDevice = proxy
                    if (!signal.isCompleted) signal.complete(proxy)
                }
            }

            override fun onServiceDisconnected(profile: Int) {
                if (profile == BluetoothProfile.HID_DEVICE) {
                    hidDevice = null
                    if (!signal.isCompleted) {
                        signal.completeExceptionally(
                            IOException("Bluetooth HID profile disconnected during startup"),
                        )
                    }
                    if (mutableState.value == ConnectionState.Connected) {
                        mutableState.value = ConnectionState.Disconnected
                    }
                }
            }
        }
        profileSignal = signal
        if (!currentAdapter.getProfileProxy(appContext, listener, BluetoothProfile.HID_DEVICE)) {
            throw IOException("Android could not open the Bluetooth HID profile")
        }
        return withTimeout(timeoutMillis) { signal.await() }
            .also { profileSignal = null }
    }

    private fun sdpSettings(): BluetoothHidDeviceAppSdpSettings {
        val keyboard = deviceType == Device.KEYBOARD
        return BluetoothHidDeviceAppSdpSettings(
            if (keyboard) "RRR Keyboard" else "RRR Mouse",
            "RRR Android HID device",
            "Rin-svg",
            if (keyboard) {
                BluetoothHidDevice.SUBCLASS1_KEYBOARD
            } else {
                BluetoothHidDevice.SUBCLASS1_MOUSE
            },
            if (keyboard) {
                HidReportEncoder.KEYBOARD_REPORT_DESCRIPTOR
            } else {
                HidReportEncoder.MOUSE_REPORT_DESCRIPTOR
            },
        )
    }

    private fun requireBluetoothConnectPermission() {
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            appContext.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("BLUETOOTH_CONNECT permission has not been granted")
        }
    }

    private fun setConnectionError(code: RrrErrorCode) {
        mutableState.value = ConnectionState.Error(
            RrrError(code, retryable = code != RrrErrorCode.DEVICE_MODE_UNSUPPORTED),
        )
    }

    private fun closeProfileProxy() {
        val currentAdapter = adapter
        val profile = hidDevice
        if (currentAdapter != null && profile != null) {
            requireBluetoothConnectPermission()
            currentAdapter.closeProfileProxy(BluetoothProfile.HID_DEVICE, profile)
        }
        hidDevice = null
        profileSignal?.cancel(CancellationException("Bluetooth HID profile closed"))
        profileSignal = null
    }

    private class BluetoothUnavailableException(message: String) : IOException(message)

    companion object {
        private const val DEFAULT_TIMEOUT_MILLIS = 15_000L
    }
}
