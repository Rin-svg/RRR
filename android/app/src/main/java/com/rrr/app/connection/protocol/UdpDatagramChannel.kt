package com.rrr.app.connection.protocol

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.rrr.app.connection.AndroidLocalNetworks
import com.rrr.app.connection.Target
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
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
                val normalizedAddress = normalizeTargetAddress(target.address)
                val destination = InetAddress.getByName(normalizedAddress)
                bindToTargetNetwork(candidate, destination)
                candidate.connect(InetSocketAddress(destination, port))
                socket = candidate
                connected = true
            } finally {
                if (!connected) {
                    candidate.close()
                }
            }
        }
    }

    private fun normalizeTargetAddress(address: String): String =
        address.trim()
            .substringBefore('%')
            .removePrefix("::ffff:")
            .removePrefix("::FFFF:")

    private fun bindToTargetNetwork(socket: DatagramSocket, destination: InetAddress) {
        val appContext = context ?: return
        // Destination sur le lien de partage USB (rndis0/usb0) : le routage noyau de cette
        // interface fait foi. Sans ce garde-fou, un Wi-Fi dont le sous-réseau recouvre celui du
        // tethering ferait lier le socket au Wi-Fi et la session partirait sur la mauvaise
        // interface (le PC n'y répond pas : « compagnon introuvable »).
        val host = destination.hostAddress
        if (host != null && AndroidLocalNetworks.usbIpv4Subnets().any { it.contains(host) }) {
            return
        }
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
            ?: return
        val isLocalDestination = destination.isSiteLocalAddress ||
            destination.isLinkLocalAddress ||
            destination.isLoopbackAddress
        val matchingNetworks = manager.allNetworks.mapNotNull { network ->
            val capabilities = manager.getNetworkCapabilities(network)
            val isVpn = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            if (isLocalDestination && isVpn) {
                return@mapNotNull null
            }
            val routePrefixLength = manager.getLinkProperties(network)
                ?.routes
                ?.asSequence()
                ?.filter { route ->
                    val prefixLength = route.destination.prefixLength
                    route.matches(destination) && (!isLocalDestination || prefixLength > 0)
                }
                ?.maxOfOrNull { it.destination.prefixLength }
            routePrefixLength?.let { network to it }
        }
        // Ne jamais lier un socket LAN à une route par défaut (0.0.0.0/0) comme la 4G/5G ou un VPN.
        val bestPrefixLength = matchingNetworks.maxOfOrNull { it.second } ?: return
        val activeNetwork = manager.activeNetwork
        val targetNetwork = matchingNetworks.firstOrNull {
            it.second == bestPrefixLength && it.first == activeNetwork
        }?.first ?: matchingNetworks.firstOrNull { it.second == bestPrefixLength }?.first
            ?: return
        try {
            targetNetwork.bindSocket(socket)
        } catch (_: IOException) {
            // Repli sur le routage noyau si l'OEM refuse bindSocket sur ce réseau.
        } catch (_: SecurityException) {
            // Repli sur le routage noyau si la permission réseau est absente.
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
