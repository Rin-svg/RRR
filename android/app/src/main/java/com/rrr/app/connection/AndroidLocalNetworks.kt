package com.rrr.app.connection

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Décrit les sous-réseaux IPv4 des interfaces USB (partage de connexion RNDIS ou NCM :
 * rndis0/usb0 sur la plupart des téléphones, ncm0 sur le Pixel 6a).
 * Sert à vérifier qu'une adresse enregistrée appartient encore au réseau USB courant.
 */
object AndroidLocalNetworks {
    private val usbInterfaceNamePattern = Regex("^(rndis|usb|ncm)\\d*$")
    private val ipv4Pattern = Regex("^(?:\\d{1,3}\\.){3}\\d{1,3}$")

    fun isUsbInterfaceName(name: String): Boolean =
        usbInterfaceNamePattern.matches(name)

    fun usbIpv4Subnets(): List<Subnet> =
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { nic -> nic.isUp && !nic.isLoopback && isUsbInterfaceName(nic.name) }
            .flatMap { nic -> nic.interfaceAddresses.asSequence() }
            .mapNotNull { entry ->
                (entry.address as? Inet4Address)?.let { address ->
                    Subnet(address, entry.networkPrefixLength.toInt())
                }
            }
            .toList()

    data class Subnet(val address: Inet4Address, val prefixLength: Int) {
        fun contains(host: String): Boolean {
            val trimmed = host.trim().substringBefore('%')
            if (!ipv4Pattern.matches(trimmed)) return false
            val hostAddress = try {
                InetAddress.getByName(trimmed) as? Inet4Address
            } catch (_: Exception) {
                null
            } ?: return false
            if (prefixLength !in 1..32) return false

            val local = address.address
            val remote = hostAddress.address
            val fullBytes = prefixLength / 8
            for (index in 0 until fullBytes) {
                if (local[index] != remote[index]) return false
            }
            val remainingBits = prefixLength % 8
            if (remainingBits > 0) {
                val mask = (0xff shl (8 - remainingBits)) and 0xff
                if ((local[fullBytes].toInt() and mask) != (remote[fullBytes].toInt() and mask)) {
                    return false
                }
            }
            return true
        }
    }
}
