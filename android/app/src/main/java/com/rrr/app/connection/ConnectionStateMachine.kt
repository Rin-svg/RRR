package com.rrr.app.connection

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class ConnectionStateMachine {
    private val mutableState = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)

    val state: StateFlow<ConnectionState> = mutableState.asStateFlow()

    fun transitionTo(next: ConnectionState): Boolean {
        if (!isAllowedTransition(mutableState.value, next)) {
            return false
        }
        mutableState.value = next
        return true
    }

    private fun isAllowedTransition(
        current: ConnectionState,
        next: ConnectionState,
    ): Boolean = when (current) {
        ConnectionState.Disconnected ->
            next == ConnectionState.Connecting
        ConnectionState.Connecting ->
            next == ConnectionState.Pairing ||
                next == ConnectionState.Connected ||
                next == ConnectionState.Disconnected ||
                next is ConnectionState.Error
        ConnectionState.Pairing ->
                next == ConnectionState.Connecting ||
            next == ConnectionState.Connected ||
                next == ConnectionState.Disconnected ||
                next is ConnectionState.Error
        ConnectionState.Connected ->
            next == ConnectionState.Reconnecting ||
                next == ConnectionState.Disconnected ||
                next is ConnectionState.Error
        ConnectionState.Reconnecting ->
            next == ConnectionState.Connected ||
                next == ConnectionState.Disconnected ||
                next is ConnectionState.Error
        is ConnectionState.Error ->
            next == ConnectionState.Connecting ||
                next == ConnectionState.Disconnected
    }
}
