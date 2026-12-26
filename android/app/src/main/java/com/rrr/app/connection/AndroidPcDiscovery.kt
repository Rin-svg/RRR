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

    override suspend fun findTargets(
        preferredSubnets: List<AndroidLocalNetworks.Subnet>,
    ): List<Target> = withContext(Dispatchers.IO) {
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
        // Les réseaux déclarés par ConnectivityManager (Wi-Fi, cellulaire…)…
        val declaredBroadcasts = networks.flatMap { (_, broadcasts) -> broadcasts }
        // …ne couvrent jamais rndis0/usb0 : le partage de connexion n'expose pas d'objet Network.
        // On balaie donc aussi les broadcasts IPv4 vus par le noyau, sinon l'adresse USB du PC
        // n'est découverte que si le PC ne répond nulle part ailleurs (sinon l'IP Wi-Fi gagne).
        val broadcasts = (declaredBroadcasts + localIpv4BroadcastAddresses()).distinct()
        if (broadcasts.isEmpty() && networks.isEmpty()) {
            throw IOException("No local IPv4 network is available for companion discovery")
        }
        if (broadcasts.isNotEmpty()) {
            scanNetwork(broadcasts, request, preferredSubnets).forEach { target ->
                mergeDiscoveredTarget(found, target, preferredSubnets)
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
        preferredSubnets: List<AndroidLocalNetworks.Subnet>,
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
                mergeDiscoveredTarget(
                    targets,
                    Target(
                        name = response.name,
                        address = address,
                        companionId = response.companionId,
                        networkAddress = address,
                        bluetoothAddress = response.bluetoothAddress,
                    ),
                    preferredSubnets,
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

/**
 * Fusionne une réponse de découverte dans [found] (clé : identifiant du compagnon).
 *
 * En partage de connexion USB, le PC répond aussi sur son lien Wi-Fi : si l'IP Wi-Fi est reçue
 * en premier, elle remplaçait l'adresse USB et la session partait vers une adresse injoignable
 * (« compagnon introuvable »). Avec [preferredSubnets] (sous-réseaux rndis0/usb0 actifs),
 * l'adresse USB l'emporte ; sans préférence, la première réponse gagne comme avant.
 */
internal fun mergeDiscoveredTarget(
    found: MutableMap<String, Target>,
    candidate: Target,
    preferredSubnets: List<AndroidLocalNetworks.Subnet>,
) {
    val key = candidate.companionId.orEmpty()
    found[key] = pickPreferredTarget(found[key], candidate, preferredSubnets)
}

/** Renvoie [candidate] uniquement si son adresse est dans un sous-réseau privilégié et pas [existing]. */
internal fun pickPreferredTarget(
    existing: Target?,
    candidate: Target,
    preferredSubnets: List<AndroidLocalNetworks.Subnet>,
): Target {
    if (existing == null) return candidate
    if (preferredSubnets.isEmpty()) return existing
    val candidatePreferred = preferredSubnets.any { it.contains(candidate.address) }
    if (!candidatePreferred) return existing
    val existingPreferred = preferredSubnets.any { it.contains(existing.address) }
    return if (existingPreferred) existing else candidate
}
