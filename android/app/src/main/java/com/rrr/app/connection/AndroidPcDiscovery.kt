package com.rrr.app.connection

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.Network
import android.net.LinkProperties
import com.rrr.app.connection.protocol.RrrDiscoveryCodec
import com.rrr.app.connection.protocol.RrrFrameCodec
import com.rrr.app.connection.protocol.RrrMessageType
import com.rrr.app.connection.protocol.RrrProtocolException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

class AndroidPcDiscovery(
    context: Context,
    private val port: Int = DEFAULT_PORT,
    private val scanWindowMillis: Long = DEFAULT_SCAN_WINDOW_MILLIS,
) : PcDiscovery {
    private val appContext = context.applicationContext

    init {
        require(port in 1..0xffff)
        require(scanWindowMillis > 0)
    }

    override suspend fun findTargets(): List<Target> = withContext(Dispatchers.IO) {
        val manager = appContext.getSystemService(ConnectivityManager::class.java)
            ?: throw IOException("Android network service is unavailable")
        val networks = manager.allNetworks.mapNotNull { network ->
            val broadcasts = manager.getLinkProperties(network)
                ?.ipv4BroadcastAddresses()
                .orEmpty()
            broadcasts.takeIf { it.isNotEmpty() }?.let { network to it }
        }
        if (networks.isEmpty()) {
            throw IOException("No local IPv4 network is available for companion discovery")
        }

        val request = RrrDiscoveryCodec.request()
        val found = LinkedHashMap<String, Target>()
        networks.forEach { (network, broadcasts) ->
            scanNetwork(network, broadcasts, request).forEach { target ->
                found.putIfAbsent(target.companionId.orEmpty(), target)
            }
        }
        found.values.toList()
    }

    private fun scanNetwork(
        network: Network,
        broadcasts: List<InetAddress>,
        request: ByteArray,
    ): List<Target> {
        val targets = LinkedHashMap<String, Target>()
        DatagramSocket(null).use { socket ->
            socket.broadcast = true
            network.bindSocket(socket)
            socket.bind(InetSocketAddress(0))
            broadcasts.forEach { address ->
                socket.send(DatagramPacket(request, request.size, address, port))
            }

            val deadline = System.nanoTime() + scanWindowMillis * NANOS_PER_MILLI
            val buffer = ByteArray(RrrFrameCodec.MAX_MESSAGE_SIZE + 1)
            while (true) {
                val remainingNanos = deadline - System.nanoTime()
                if (remainingNanos <= 0) break
                socket.soTimeout = maxOf(1, ((remainingNanos + NANOS_PER_MILLI - 1) / NANOS_PER_MILLI).toInt())
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    break
                }
                if (packet.length > RrrFrameCodec.MAX_MESSAGE_SIZE) continue
                val response = try {
                    RrrDiscoveryCodec.decodeResponse(
                        RrrFrameCodec.decodeUdp(packet.data.copyOf(packet.length)),
                    )
                } catch (_: RrrProtocolException) {
                    null
                } ?: continue

                val address = packet.address.hostAddress ?: continue
                targets[response.companionId] = Target(
                    name = response.name,
                    address = address,
                    companionId = response.companionId,
                    networkAddress = address,
                    bluetoothAddress = response.bluetoothAddress,
                )
            }
        }
        return targets.values.toList()
    }

    private fun LinkProperties.ipv4BroadcastAddresses(): List<InetAddress> =
        linkAddresses.mapNotNull { it.ipv4BroadcastAddress() }

    private fun LinkAddress.ipv4BroadcastAddress(): InetAddress? {
        val ipv4Address = address as? Inet4Address ?: return null
        if (prefixLength !in 0..30) return null
        val bytes = ipv4Address.address
        val addressValue = bytes.fold(0) { result, byte -> (result shl 8) or (byte.toInt() and 0xff) }
        val mask = if (prefixLength == 0) 0 else (-1 shl (32 - prefixLength))
        val broadcast = (addressValue and mask) or mask.inv()
        val broadcastBytes = ByteArray(4) { index ->
            (broadcast ushr ((3 - index) * 8)).toByte()
        }
        return InetAddress.getByAddress(broadcastBytes)
    }

    companion object {
        const val DEFAULT_PORT = 45800
        private const val DEFAULT_SCAN_WINDOW_MILLIS = 500L
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
