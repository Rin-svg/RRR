package com.rrr.app.connection

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class PlaceholderTransport(
    private val connectionDelayMs: Long = 700L,
) : Transport {
    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    override val state: StateFlow<ConnectionState> = _state

    var lastSent: InputState? = null
        private set
    var sentCount: Int = 0
        private set

    override suspend fun connect(target: Target) {
        _state.value = ConnectionState.Connecting
        delay(connectionDelayMs)
        _state.value = ConnectionState.Connected
    }

    override suspend fun send(input: InputState) {
        lastSent = input
        sentCount++
    }

    override suspend fun disconnect() {
        _state.value = ConnectionState.Disconnected
    }
}

class PlaceholderPcDiscovery(
    private val delayMs: Long = 400L,
) : PcDiscovery {
    override suspend fun findTargets(
        preferredSubnets: List<AndroidLocalNetworks.Subnet>,
    ): List<Target> {
        delay(delayMs)
        return listOf(Target(name = "PC Windows (demo)", address = "192.168.1.42", isDemo = true))
    }
}
