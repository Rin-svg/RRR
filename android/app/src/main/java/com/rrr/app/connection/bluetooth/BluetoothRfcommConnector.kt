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
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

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
        // Libération immédiate du canal précédent : quand on passe du clavier/souris à la
        // manette, l'ancien socket RFCOMM est fermé explicitement (close()) avant d'en ouvrir
        // un nouveau vers le même PC, puis on laisse un court répit au lien pour se libérer.
        releasePreviousSocket()
        val remote = adapter.getRemoteDevice(target.address)
        val socket = remote.createRfcommSocketToServiceRecord(serviceUuid)
        var channelOwnsSocket = false
        try {
            connectSocket(socket)
            previousSocket.set(socket)
            val channel = RfcommStreamChannel(
                input = socket.inputStream,
                output = socket.outputStream,
                owner = socket,
            )
            channelOwnsSocket = true
            return channel
        } finally {
            if (!channelOwnsSocket) {
                runCatching { socket.close() }
            }
        }
    }

    private suspend fun releasePreviousSocket() {
        val previous = previousSocket.getAndSet(null) ?: return
        // Fermeture explicite de l'ancien socket (close() est idempotent)…
        runCatching { previous.close() }
        // …puis un répit de 150 à 250 ms si une fermeture vient d'avoir lieu, le temps que le
        // canal RFCOMM soit réellement libéré avant la reconnexion (le serveur Windows ferme
        // de son côté l'ancienne session dès que la nouvelle arrive).
        delay(RFCOMM_RECONNECT_GRACE_MILLIS)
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
        /** UUID RFCOMM partagé avec RRR Compagnon (voir [RrrRfcomm.SERVICE_UUID]). */
        val RRR_RFCOMM_SERVICE_UUID: UUID = RrrRfcomm.SERVICE_UUID
        private const val DEFAULT_TIMEOUT_MILLIS = 15_000L

        /**
         * Dernier socket RFCOMM ouvert par l'application : fermé explicitement avant toute
         * reconnexion pour ne jamais garder deux canaux ouverts vers le même PC.
         */
        private val previousSocket = AtomicReference<BluetoothSocket?>(null)

        /**
         * Répit (150 à 250 ms) laissé au lien après la fermeture d'un socket RFCOMM
         * précédent, le temps que le canal soit réellement libéré des deux côtés.
         */
        const val RFCOMM_RECONNECT_GRACE_MILLIS = 200L
    }
}
