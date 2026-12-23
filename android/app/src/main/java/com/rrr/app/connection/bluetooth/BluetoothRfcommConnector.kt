package com.rrr.app.connection.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.rrr.app.connection.Target
import com.rrr.app.connection.protocol.RfcommStreamChannel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors

class BluetoothRfcommConnector(
    context: Context,
    private val serviceUuid: UUID = RRR_RFCOMM_SERVICE_UUID,
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MILLIS,
) {
    private val appContext = context.applicationContext

    init {
        require(timeoutMillis > 0) { "RFCOMM timeout must be positive" }
    }

    @SuppressLint("MissingPermission")
    suspend fun connect(target: Target): RfcommStreamChannel {
        requireBluetoothConnectPermission()
        val bluetoothManager = appContext.getSystemService(BluetoothManager::class.java)
            ?: throw IOException("Bluetooth service is unavailable")
        val adapter = bluetoothManager.adapter
            ?: throw IOException("Bluetooth is unavailable on this phone")
        if (!adapter.isEnabled) {
            throw IOException("Bluetooth is disabled")
        }
        val remote = adapter.getRemoteDevice(target.address)
        val socket = remote.createRfcommSocketToServiceRecord(serviceUuid)
        var channelOwnsSocket = false
        try {
            connectSocket(socket)
            val channel = RfcommStreamChannel(
                input = socket.inputStream,
                output = socket.outputStream,
                owner = socket,
            )
            channelOwnsSocket = true
            return channel
        } finally {
            if (!channelOwnsSocket) {
                socket.close()
            }
        }
    }

    private suspend fun connectSocket(socket: BluetoothSocket) {
        val executor = Executors.newSingleThreadExecutor()
        val result = CompletableDeferred<Unit>()
        val task = executor.submit {
            try {
                socket.connect()
                result.complete(Unit)
            } catch (exception: IOException) {
                result.completeExceptionally(exception)
            } catch (exception: SecurityException) {
                result.completeExceptionally(exception)
            } catch (exception: IllegalArgumentException) {
                result.completeExceptionally(exception)
            } catch (exception: IllegalStateException) {
                result.completeExceptionally(exception)
            }
        }
        try {
            withTimeout(timeoutMillis) { result.await() }
        } finally {
            task.cancel(true)
            executor.shutdownNow()
        }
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

    companion object {
        val RRR_RFCOMM_SERVICE_UUID: UUID =
            UUID.fromString("29bfd374-9d37-44da-958b-1d2f9bd5b7ea")
        private const val DEFAULT_TIMEOUT_MILLIS = 15_000L
    }
}
