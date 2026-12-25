package com.rrr.app.connection

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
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
import java.net.NetworkInterface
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
        val request = RrrDiscoveryCodec.request()
        val found = LinkedHashMap<String, Target>()
        if (networks.isNotEmpty()) {
            networks.forEach { (_, broadcasts) ->
                scanNetwork(broadcasts, request).forEach { target ->
                    found.putIfAbsent(target.companionId.orEmpty(), target)
                }
            }
        }
        // Certains appareils exposent une interface Wi-Fi ou USB locale sans la déclarer
        // correctement dans ConnectivityManager : si rien n'est trouvé (ou aucun réseau
        // déclaré), on balaie aussi les adresses de broadcast IPv4 du noyau.
        if (found.isEmpty()) {
            val broadcasts = localIpv4BroadcastAddresses()
            if (broadcasts.isEmpty() && networks.isEmpty()) {
                throw IOException("No local IPv4 network is available for companion discovery")
            }
            if (broadcasts.isNotEmpty()) {
                scanNetwork(broadcasts, request).forEach { target ->
                    found.putIfAbsent(target.companionId.orEmpty(), target)
                }
            }
        }
        found.values.toList()
    }

    private fun localIpv4BroadcastAddresses(): List<InetAddress> =
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual }
            .flatMap { it.interfaceAddresses.asSequence() }
            .mapNotNull { entry ->
                (entry.address as? Inet4Address)?.broadcastAddress(entry.networkPrefixLength.toInt())
            }
            .distinct()
            .toList()

    private fun scanNetwork(
        broadcasts: List<InetAddress>,
        request: ByteArray,
    ): List<Target> {
        val targets = LinkedHashMap<String, Target>()
        DatagramSocket(null).use { socket ->
            socket.broadcast = true
            // Le socket est lié sur wildcard ci-dessous ; un second bind via
            // Network.bindSocket rendrait le bind wildcard impossible.
            socket.bind(InetSocketAddress(0))
            broadcasts.forEach { address ->
                try {
                    socket.send(DatagramPacket(request, request.size, address, port))
                } catch (_: IOException) {
                    // Une interface secondaire peut refuser le broadcast sans bloquer les autres.
                }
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

                val address = normalizeHostAddress(packet.address) ?: continue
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

    private fun normalizeHostAddress(address: InetAddress): String? {
        val raw = address.hostAddress?.substringBefore('%') ?: return null
        return raw.removePrefix("::ffff:").removePrefix("::FFFF:").takeIf(String::isNotBlank)
    }

    private fun LinkProperties.ipv4BroadcastAddresses(): List<InetAddress> =
        linkAddresses.mapNotNull { it.ipv4BroadcastAddress() }

    private fun LinkAddress.ipv4BroadcastAddress(): InetAddress? =
        (address as? Inet4Address)?.broadcastAddress(prefixLength)

    private fun Inet4Address.broadcastAddress(prefixLength: Int): InetAddress? {
        if (prefixLength !in 0..30) return null
        val bytes = address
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
