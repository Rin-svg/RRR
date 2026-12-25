package com.rrr.app.connection.protocol

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.rrr.app.connection.Target
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress

/** Raw datagram I/O only; callers must encrypt and authenticate session messages before sending. */
class UdpDatagramChannel(
    private val receiveTimeoutMillis: Int = DEFAULT_RECEIVE_TIMEOUT_MILLIS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val context: Context? = null,
) : RrrFrameChannel {
    override val supportsDatagramRetransmission: Boolean = true

    @Volatile
    private var socket: DatagramSocket? = null

    init {
        require(receiveTimeoutMillis > 0) { "Receive timeout must be positive" }
    }

    suspend fun connect(target: Target, port: Int = DEFAULT_PORT) {
        require(port in 1..0xffff) { "UDP port must be between 1 and 65535" }
        check(socket == null) { "UDP channel is already connected" }

        withContext(ioDispatcher) {
            val candidate = DatagramSocket(null)
            var connected = false
            try {
                candidate.soTimeout = receiveTimeoutMillis
                bindToTargetNetwork(candidate, target.address)
                candidate.connect(InetSocketAddress(target.address, port))
                socket = candidate
                connected = true
            } finally {
                if (!connected) {
                    candidate.close()
                }
            }

        }
    }

    private fun bindToTargetNetwork(socket: DatagramSocket, targetAddress: String) {
        val destination = InetAddress.getByName(targetAddress)
        val appContext = context ?: return
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return
        val matchingNetworks = manager.allNetworks.mapNotNull { network ->
            val routePrefixLength = manager.getLinkProperties(network)
                ?.routes
                ?.asSequence()
                ?.filter { it.matches(destination) }
                ?.maxOfOrNull { it.destination.prefixLength }
            routePrefixLength?.let { network to it }
        }
        val bestPrefixLength = matchingNetworks.maxOfOrNull { it.second }
        val activeNetwork = manager.activeNetwork
        val targetNetwork = matchingNetworks.firstOrNull {
            it.second == bestPrefixLength && it.first == activeNetwork
        }?.first ?: matchingNetworks.firstOrNull { it.second == bestPrefixLength }?.first

        if (targetNetwork != null) {
            targetNetwork.bindSocket(socket)
        } else {
            val activeWifi = activeNetwork?.takeIf { network ->
                manager.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            }
            val wifiNetwork = activeWifi
                ?: manager.allNetworks.firstOrNull { network ->
                    manager.getNetworkCapabilities(network)
                        ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
                }
            wifiNetwork?.bindSocket(socket)
        }
    }

    override suspend fun send(frame: RrrFrame) {
        val current = checkNotNull(socket) { "UDP channel is not connected" }
        val datagram = RrrFrameCodec.encodeUdp(frame)
        withContext(ioDispatcher) {
            current.send(DatagramPacket(datagram, datagram.size))
        }
    }

    override suspend fun receive(timeoutMillis: Int?): RrrFrame {
        val timeout = timeoutMillis ?: receiveTimeoutMillis
        require(timeout > 0) { "Receive timeout must be positive" }
        val current = checkNotNull(socket) { "UDP channel is not connected" }
        return withContext(ioDispatcher) {
            current.soTimeout = timeout
            val buffer = ByteArray(RrrFrameCodec.MAX_MESSAGE_SIZE + 1)
            val packet = DatagramPacket(buffer, buffer.size)
            current.receive(packet)
            if (packet.length > RrrFrameCodec.MAX_MESSAGE_SIZE) {
                throw RrrProtocolException("Received oversized RRR datagram")
            }
            RrrFrameCodec.decodeUdp(packet.data.copyOf(packet.length))
        }
    }

    override fun close() {
        socket?.close()
        socket = null
    }

    companion object {
        const val DEFAULT_PORT = 45800
        const val DEFAULT_RECEIVE_TIMEOUT_MILLIS = 3000
    }
}
